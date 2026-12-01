package nl.tippie.phpserver.core.server

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import nl.tippie.phpserver.core.ServerError
import nl.tippie.phpserver.core.ServerException
import nl.tippie.phpserver.core.config.ServerSettings
import nl.tippie.phpserver.core.logs.LogFiles
import nl.tippie.phpserver.core.net.PortProbe
import nl.tippie.phpserver.core.process.ExecResult
import nl.tippie.phpserver.core.process.ManagedProcess
import nl.tippie.phpserver.core.process.ProcFs
import nl.tippie.phpserver.core.process.ProcessRunner
import java.io.File

/**
 * Lifecycle shared by every server that runs as a native child process:
 *
 *  start: kill stale instance -> port check -> write configs -> config test ->
 *         spawn -> wait until it accepts connections -> watch for exit
 *  exit while not stopping: mark Failed, emit event, optionally auto-restart
 *         (max [MAX_RESTARTS] within [RESTART_WINDOW_MS], with back-off)
 *  stop:  SIGTERM, then SIGKILL after [stopGraceMs], kill leftover workers
 *
 * Status is only reported as Running after a real readiness probe succeeded.
 */
abstract class ProcessServerComponent(
    final override val id: ServiceId,
    protected val ctx: ComponentContext,
) : ServerComponent {

    private val _status = MutableStateFlow(ServiceStatus(id, ServiceState.NotInstalled))
    final override val status: StateFlow<ServiceStatus> = _status.asStateFlow()

    private val lock = Mutex()
    private var process: ManagedProcess? = null
    private var watcher: Job? = null
    @Volatile private var stopRequested = false
    private val restartTimes = ArrayDeque<Long>()

    /** Logical executable id from the runtime manifest. */
    protected abstract val executableId: String
    protected abstract val pidFile: File
    /** File that receives the process' stdout/stderr. */
    protected abstract val outputLog: File
    protected open val startTimeoutMs: Long = 15_000
    protected open val stopGraceMs: Long = 8_000

    /** Writes/refreshes config files and creates directories. */
    protected abstract suspend fun prepare(settings: ServerSettings)

    /** Preparation for an offline config test; must not have side effects beyond writing configs. */
    protected open suspend fun prepareForTest(settings: ServerSettings) = prepare(settings)
    protected abstract fun command(settings: ServerSettings): List<String>
    protected open fun testCommand(settings: ServerSettings): List<String>? = null
    protected open fun extraEnv(settings: ServerSettings): Map<String, String> = emptyMap()
    protected open fun port(settings: ServerSettings): Int? = null
    protected open fun listenAddress(settings: ServerSettings): String? = null
    protected open fun version(): String? = null

    /** Default readiness: the TCP port accepts connections on loopback. */
    protected open suspend fun isReady(settings: ServerSettings): Boolean {
        val port = port(settings) ?: return true
        return PortProbe.isListening("127.0.0.1", port)
    }

    /** Hook run once the process is ready (e.g. database post-init). */
    protected open suspend fun afterStart(settings: ServerSettings) {}

    override fun isInstalled(): Boolean = ctx.env.hasExecutable(executableId)

    override fun refreshInstallState() {
        _status.update { s ->
            when {
                !isInstalled() -> s.copy(state = ServiceState.NotInstalled, version = null)
                s.state is ServiceState.NotInstalled -> s.copy(state = ServiceState.Stopped, version = version())
                else -> s.copy(version = version())
            }
        }
    }

    override suspend fun start(): Result<Unit> = lock.withLock {
        restartTimes.clear()
        startLocked()
    }

    override suspend fun stop() = lock.withLock { stopLocked() }

    override suspend fun restart(): Result<Unit> = lock.withLock {
        stopLocked()
        restartTimes.clear()
        startLocked()
    }

    override suspend fun testConfiguration(): ConfigTestResult {
        if (!isInstalled()) return ConfigTestResult(false, "${id.displayName} runtime is not installed.")
        return try {
            val settings = ctx.settings.current()
            prepareForTest(settings)
            val cmd = testCommand(settings)
                ?: return ConfigTestResult(true, "${id.displayName} has no offline configuration check; " +
                    "errors are reported in its log when it starts.")
            val r = exec(cmd, settings)
            ConfigTestResult(r.ok, r.output.ifBlank { if (r.ok) "Configuration OK" else "Exit code ${r.exitCode}" })
        } catch (e: ServerException) {
            ConfigTestResult(false, e.error.message + (e.error.details?.let { "\n\n$it" } ?: ""))
        } catch (e: Exception) {
            ConfigTestResult(false, e.message ?: e.toString())
        }
    }

    // ------------------------------------------------------------------ internals

    private suspend fun startLocked(): Result<Unit> {
        if (process?.isAlive == true) return Result.success(Unit)
        if (!isInstalled()) {
            val err = ServerError(
                "${id.displayName} is not installed",
                "The ${id.displayName} runtime is not part of the installed runtime bundle.",
                "Install the runtimes from the setup wizard or Settings.",
            )
            return fail(err, emitEvent = false)
        }
        stopRequested = false
        val settings = ctx.settings.current()
        _status.value = ServiceStatus(id, ServiceState.Starting, port(settings), listenAddress(settings), version())
        return try {
            killStaleInstance()
            port(settings)?.let { checkPortFree(it) }
            prepare(settings)
            LogFiles.rotateIfLarge(logFilesToRotate(), settings.logMaxSizeMb * 1024L * 1024L)
            testCommand(settings)?.let { cmd ->
                val r = exec(cmd, settings)
                if (!r.ok) throw ServerException(
                    ServerError(
                        title = "${id.displayName}: invalid configuration",
                        message = LogFiles.firstErrorLine(r.output) ?: "Configuration test failed (exit ${r.exitCode}).",
                        suggestion = "Fix the configuration in the editor, or use \"Restore defaults\".",
                        details = r.output.takeLast(4000),
                    )
                )
            }
            val logStart = outputLog.length()
            val p = ProcessRunner.start(
                command(settings), ctx.env.environment(extraEnv(settings)), ctx.paths.filesDir, outputLog,
            )
            process = p
            if (!awaitReady(settings, p)) {
                val alive = p.isAlive
                p.stop(2_000)
                process = null
                val tail = LogFiles.readFrom(outputLog, logStart).ifBlank { LogFiles.tail(outputLog, 40) }
                throw ServerException(
                    ServerError(
                        title = "${id.displayName} failed to start",
                        message = if (alive) "It did not accept connections within ${startTimeoutMs / 1000}s."
                        else "The process exited during startup (exit code ${runCatching { p.process.exitValue() }.getOrNull()}).",
                        suggestion = LogFiles.firstErrorLine(tail)?.let { suggestionFor(it) }
                            ?: "Check the log below and the configuration file.",
                        details = tail.takeLast(4000),
                    )
                )
            }
            _status.value = ServiceStatus(
                id, ServiceState.Running(p.pid, p.startedAt), port(settings), listenAddress(settings), version(),
            )
            ctx.log.i(id.name, "Started (pid ${p.pid})")
            watch(p)
            runCatching { afterStart(settings) }.onFailure { ctx.log.w(id.name, "Post-start step failed", it) }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ServerException) {
            fail(e.error)
        } catch (e: Exception) {
            fail(ServerError.fromException("${id.displayName} failed to start", e))
        }
    }

    private suspend fun awaitReady(settings: ServerSettings, p: ManagedProcess): Boolean {
        val deadline = System.currentTimeMillis() + startTimeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!p.isAlive) return false
            if (isReady(settings)) return p.isAlive
            delay(200)
        }
        return false
    }

    private fun fail(error: ServerError, emitEvent: Boolean = true): Result<Unit> {
        _status.update { it.copy(state = ServiceState.Failed(error)) }
        ctx.log.e(id.name, "${error.title}: ${error.message}")
        if (emitEvent) ctx.events.tryEmit(ServerEvent.StartFailed(id, error))
        return Result.failure(ServerException(error))
    }

    private suspend fun stopLocked() {
        stopRequested = true
        val p = process
        if (p == null) {
            if (_status.value.state !is ServiceState.NotInstalled) {
                _status.update { it.copy(state = ServiceState.Stopped) }
            }
            return
        }
        _status.update { it.copy(state = ServiceState.Stopping) }
        watcher?.cancel()
        watcher = null
        p.stop(stopGraceMs)
        process = null
        pidFile.delete()
        _status.update { it.copy(state = ServiceState.Stopped) }
        ctx.log.i(id.name, "Stopped")
    }

    private fun watch(p: ManagedProcess) {
        watcher = ctx.scope.launch {
            val code = p.awaitExit()
            if (stopRequested || process !== p) return@launch
            val settings = ctx.settings.current()
            val now = System.currentTimeMillis()
            restartTimes.removeAll { now - it > RESTART_WINDOW_MS }
            val willRestart = settings.autoRestart && restartTimes.size < MAX_RESTARTS
            val error = ServerError(
                title = "${id.displayName} stopped unexpectedly",
                message = "The process exited with code $code" +
                    if (code == 137 || code == 9) " (killed — possibly by Android's process limits)." else ".",
                suggestion = if (willRestart) "Restarting automatically…" else
                    "Check the log. If Android keeps killing the server, disable battery optimisation for this app.",
                details = LogFiles.tail(outputLog, 30),
            )
            ctx.log.e(id.name, error.message)
            _status.update { it.copy(state = ServiceState.Failed(error, restarting = willRestart)) }
            ctx.events.tryEmit(ServerEvent.UnexpectedExit(id, error, willRestart))
            if (willRestart) {
                restartTimes.addLast(now)
                delay(BACKOFF_MS[(restartTimes.size - 1).coerceIn(0, BACKOFF_MS.lastIndex)])
                lock.withLock {
                    if (!stopRequested && process === p) {
                        process = null
                        startLocked()
                    }
                }
            } else {
                process = null
            }
        }
    }

    /** A previous app process may have died while its children kept running (and the port). */
    private suspend fun killStaleInstance() {
        val pid = ProcFs.readPidFile(pidFile) ?: return
        val exe = runCatching { ctx.env.executable(executableId) }.getOrNull() ?: return
        if (!ProcFs.isInstanceOf(pid, exe)) { pidFile.delete(); return }
        ctx.log.w(id.name, "Terminating stale instance (pid $pid) left by a previous session")
        val children = ProcFs.descendants(pid)
        ProcFs.signal(pid, ManagedProcess.SIGTERM)
        for (i in 0 until 50) {
            if (!ProcFs.isAlive(pid)) break
            delay(100)
        }
        (listOf(pid) + children).filter(ProcFs::isAlive).forEach { ProcFs.signal(it, ManagedProcess.SIGKILL) }
        pidFile.delete()
    }

    /** True when the pid file points at a live instance of this server (possibly from a previous app session). */
    protected fun instanceAlive(): Boolean {
        val pid = ProcFs.readPidFile(pidFile) ?: return false
        val exe = runCatching { ctx.env.executable(executableId) }.getOrNull() ?: return false
        return ProcFs.isInstanceOf(pid, exe)
    }

    private suspend fun checkPortFree(port: Int) {
        if (!PortProbe.isFree(port)) throw ServerException(
            ServerError(
                title = "Port $port is already in use",
                message = "${id.displayName} cannot listen on port $port because another server or app is using it.",
                suggestion = "Stop the other server using port $port, or change the port in ${id.displayName}'s settings.",
            )
        )
    }

    protected suspend fun exec(cmd: List<String>, settings: ServerSettings, timeoutMs: Long = 30_000): ExecResult =
        ProcessRunner.exec(cmd, ctx.env.environment(extraEnv(settings)), ctx.paths.filesDir, timeoutMs)

    protected open fun logFilesToRotate(): List<File> = id.logFiles.map(ctx.paths::logFile)

    private fun suggestionFor(line: String): String = when {
        "Address already in use" in line || "bind()" in line -> "Another process holds the port. Change the port or stop the other server."
        "Permission denied" in line -> "A file or directory is not accessible. If the document root is on shared " +
            "storage, grant \"All files access\" in Settings."
        "No such file" in line -> "A configured path does not exist. Check the document root and configuration."
        else -> "Check the configuration and the log for details."
    }

    private companion object {
        const val MAX_RESTARTS = 3
        const val RESTART_WINDOW_MS = 5 * 60_000L
        val BACKOFF_MS = longArrayOf(2_000, 5_000, 15_000)
    }
}
