package nl.tippie.phpserver.core.process

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

data class ExecResult(
    val exitCode: Int,
    val output: String,
    val timedOut: Boolean = false,
    val stderr: String = "",
    val outputTruncated: Boolean = false,
) {
    val ok: Boolean get() = exitCode == 0 && !timedOut
}

/**
 * A long-running server process. stdout/stderr go straight to a log file via
 * [ProcessBuilder.Redirect.appendTo], so no pump threads are needed while it runs.
 */
class ManagedProcess(
    val process: Process,
    val command: List<String>,
    val logFile: File,
    val startedAt: Long = System.currentTimeMillis(),
) {
    val pid: Int = pidOf(process)
    val isAlive: Boolean get() = process.isAlive

    suspend fun awaitExit(): Int = runInterruptible(Dispatchers.IO) { process.waitFor() }

    /**
     * SIGTERM, then SIGKILL after [graceMs]. Every server we run treats SIGTERM as
     * a clean shutdown (nginx: fast shutdown, mariadbd: flush and stop, ...).
     * Leftover children (workers) are killed as well.
     */
    suspend fun stop(graceMs: Long) = withContext(Dispatchers.IO) {
        val children = if (pid > 0) ProcFs.descendants(pid) else emptyList()
        process.destroy()
        val exited = withTimeoutOrNull(graceMs) { awaitExit() } != null
        if (!exited) process.destroyForcibly()
        delay(100)
        children.filter(ProcFs::isAlive).forEach { android.os.Process.sendSignal(it, SIGKILL) }
    }

    companion object {
        const val SIGKILL = 9
        const val SIGTERM = 15

        /** Process.pid() only exists on newer Android versions; fall back to toString(). */
        fun pidOf(p: Process): Int = runCatching { (Process::class.java.getMethod("pid").invoke(p) as Long).toInt() }
            .getOrNull()
            ?: Regex("pid=(\\d+)").find(p.toString())?.groupValues?.get(1)?.toIntOrNull()
            ?: -1
    }
}

object ProcessRunner {

    fun start(command: List<String>, env: Map<String, String>, workDir: File, logFile: File): ManagedProcess {
        logFile.parentFile?.mkdirs()
        val pb = ProcessBuilder(command)
            .directory(workDir)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
            .redirectInput(ProcessBuilder.Redirect.PIPE)
        pb.environment().apply { clear(); putAll(env) }
        val p = pb.start()
        p.outputStream.close() // daemons get EOF on stdin
        return ManagedProcess(p, command, logFile)
    }

    /**
     * Runs a short-lived command. stdout is captured (capped at [maxOutput]
     * bytes; [ExecResult.outputTruncated] tells when the cap was hit) or streamed
     * to [stdoutFile]. stderr is merged into the output unless [mergeStderr] is
     * false, in which case it is returned separately. [stdin] is streamed from
     * its own thread so large inputs (bootstrap SQL, imports) cannot deadlock
     * against the output pipes.
     */
    suspend fun exec(
        command: List<String>,
        env: Map<String, String>,
        workDir: File,
        timeoutMs: Long = 30_000,
        stdin: (() -> InputStream)? = null,
        maxOutput: Int = 512 * 1024,
        mergeStderr: Boolean = true,
        stdoutFile: File? = null,
    ): ExecResult = withContext(Dispatchers.IO) {
        val pb = ProcessBuilder(command).directory(workDir).redirectErrorStream(mergeStderr && stdoutFile == null)
        if (stdoutFile != null) pb.redirectOutput(ProcessBuilder.Redirect.to(stdoutFile))
        pb.environment().apply { clear(); putAll(env) }
        val p = pb.start()
        val writer = thread(name = "exec-stdin", isDaemon = true) {
            runCatching {
                p.outputStream.use { out -> stdin?.invoke()?.use { it.copyTo(out) } }
            }
        }
        val out = CappedBuffer(maxOutput)
        val err = CappedBuffer(64 * 1024)
        val readers = buildList {
            if (stdoutFile == null) add(thread(name = "exec-stdout", isDaemon = true) { out.drain(p.inputStream) })
            if (!pb.redirectErrorStream()) add(thread(name = "exec-stderr", isDaemon = true) { err.drain(p.errorStream) })
        }
        val finished = runInterruptible { p.waitFor(timeoutMs, TimeUnit.MILLISECONDS) }
        if (!finished) p.destroyForcibly()
        writer.join(1000); readers.forEach { it.join(2000) }
        ExecResult(
            exitCode = if (finished) p.exitValue() else -1,
            output = out.text(),
            timedOut = !finished,
            stderr = err.text(),
            outputTruncated = out.truncated,
        )
    }

    private class CappedBuffer(private val max: Int) {
        private val buf = ByteArrayOutputStream()
        @Volatile var truncated = false
            private set

        fun drain(input: InputStream) = runCatching {
            input.use {
                val chunk = ByteArray(16 * 1024)
                while (true) {
                    val n = it.read(chunk)
                    if (n < 0) break
                    synchronized(buf) {
                        val room = max - buf.size()
                        if (room > 0) buf.write(chunk, 0, minOf(n, room))
                        if (n > room) truncated = true
                    }
                }
            }
        }

        fun text(): String = synchronized(buf) { buf.toString(Charsets.UTF_8.name()) }
    }
}
