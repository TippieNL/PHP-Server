package nl.tippie.phpserver.core

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import nl.tippie.phpserver.core.apps.PhpMyAdmin
import nl.tippie.phpserver.core.config.ConfigFileManager
import nl.tippie.phpserver.core.config.SettingsRepository
import nl.tippie.phpserver.core.logs.AppLog
import nl.tippie.phpserver.core.net.PortProbe
import nl.tippie.phpserver.core.process.ProcFs
import nl.tippie.phpserver.core.runtime.RuntimeEnvironment
import nl.tippie.phpserver.core.runtime.RuntimeInstaller
import nl.tippie.phpserver.core.runtime.RuntimeState
import nl.tippie.phpserver.core.security.SecretStore
import nl.tippie.phpserver.core.server.ApacheComponent
import nl.tippie.phpserver.core.server.ComponentContext
import nl.tippie.phpserver.core.server.LighttpdComponent
import nl.tippie.phpserver.core.server.MariaDbComponent
import nl.tippie.phpserver.core.server.NginxComponent
import nl.tippie.phpserver.core.server.PhpFpmComponent
import nl.tippie.phpserver.core.server.ServerEvent
import nl.tippie.phpserver.core.server.ServerManager
import nl.tippie.phpserver.core.server.ServiceId
import nl.tippie.phpserver.core.server.ServiceState
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.util.zip.ZipOutputStream

/**
 * Exercises the real supervision code (ProcessServerComponent / ServerManager /
 * ProcessRunner / ProcFs) with real child processes: a fake server that
 * behaves like nginx/lighttpd, driven through every lifecycle path.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProcessLifecycleTest {
    private lateinit var context: Context
    private lateinit var nativeDir: File
    private lateinit var scope: CoroutineScope
    private lateinit var settings: SettingsRepository
    private lateinit var manager: ServerManager
    private lateinit var paths: AppPaths
    private val events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val seenEvents = mutableListOf<ServerEvent>()
    private var port = 0

    @Before
    fun setUp() = runBlocking {
        assumeTrue("needs python3", File("/usr/bin/python3").canExecute())
        // Robolectric stubs android.os.Process.sendSignal; use the host's kill(1) instead.
        ProcFs.signalSender = { pid, sig -> ProcessBuilder("kill", "-$sig", "$pid").start().waitFor() }
        context = ApplicationProvider.getApplicationContext()
        nativeDir = File(context.cacheDir, "native-${System.nanoTime()}").apply { mkdirs() }
        context.applicationInfo.nativeLibraryDir = nativeDir.absolutePath
        val fake = javaClass.getResource("/fakes/fake_server.py")!!.readText()
        for (name in listOf("libpx_bin__nginx.so", "libpx_bin__lighttpd.so", "libpx_bin__httpd.so")) {
            File(nativeDir, name).apply { writeText(fake); setExecutable(true) }
        }
        control("ok")

        val manifest = JSONObject()
            .put("format", 1).put("arch", "test").put("abi", Build.SUPPORTED_ABIS.first()).put("source", "test")
            .put("contentHash", "test-${System.nanoTime()}")
            .put("packages", org.json.JSONArray().put(JSONObject().put("name", "nginx").put("version", "1.0")))
            .put("components", JSONObject())
            .put("executables", JSONObject()
                .put("nginx", JSONObject().put("path", "bin/nginx").put("lib", "libpx_bin__nginx.so"))
                .put("lighttpd", JSONObject().put("path", "bin/lighttpd").put("lib", "libpx_bin__lighttpd.so"))
                .put("httpd", JSONObject().put("path", "bin/httpd").put("lib", "libpx_bin__httpd.so")))
            .put("links", JSONObject()).put("libraryPaths", org.json.JSONArray().put("lib"))
            .put("dataFiles", org.json.JSONArray()).put("licenses", org.json.JSONArray())
            .toString()
        val emptyZip = ByteArrayOutputStream().also { ZipOutputStream(it).close() }.toByteArray()

        paths = AppPaths(context).also { it.ensureBaseDirs() }
        val log = AppLog(paths.logFile("app.log"))
        settings = SettingsRepository(context, File(context.filesDir, "htdocs-${System.nanoTime()}").path)
        val installer = RuntimeInstaller(context, paths, log) { name ->
            if (name == RuntimeInstaller.MANIFEST_ASSET) manifest.byteInputStream() else emptyZip.inputStream()
        }
        assertTrue(installer.ensureInstalled(force = true) is RuntimeState.Ready)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val ctx = ComponentContext(
            paths, installer, RuntimeEnvironment(paths, installer), ConfigFileManager(paths.confDir, paths.configBackupDir, log),
            settings, SecretStore(context), log, scope, events, PhpMyAdmin(paths, log, scope),
        )
        manager = ServerManager(ctx, NginxComponent(ctx), ApacheComponent(ctx), LighttpdComponent(ctx), PhpFpmComponent(ctx), MariaDbComponent(ctx))
        manager.refreshInstallState()
        port = freePort()
        // DataStore is a process-wide singleton under Robolectric: reset everything each test uses.
        settings.update {
            it.copy(
                webLanAccess = false, autoRestart = true,
                documentRoot = File(context.filesDir, "htdocs-${System.nanoTime()}").path,
                ports = it.ports + (ServiceId.NGINX to port) + (ServiceId.LIGHTTPD to port),
            )
        }
        Thread { runBlocking { events.collect { synchronized(seenEvents) { seenEvents += it } } } }.apply { isDaemon = true }.start()
    }

    @After
    fun tearDown() = runBlocking {
        if (::manager.isInitialized) manager.stopAll()
        if (::scope.isInitialized) scope.cancel()
    }

    private fun control(mode: String, seconds: Int = 1, workers: Int = 0) {
        File(nativeDir, "fake-control.json").writeText(JSONObject().put("mode", mode).put("seconds", seconds).put("workers", workers).toString())
    }

    private fun freePort() = ServerSocket(0).use { it.localPort }

    /** Events are delivered asynchronously to the collector thread. */
    private suspend fun awaitEvent(timeoutMs: Long = 3_000, predicate: (ServerEvent) -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (synchronized(seenEvents) { seenEvents.any(predicate) }) return true
            delay(50)
        }
        return false
    }
    private val nginx get() = manager.component(ServiceId.NGINX)
    private fun state() = nginx.status.value.state

    private suspend fun awaitState(timeoutMs: Long, predicate: (ServiceState) -> Boolean): ServiceState =
        withTimeout(timeoutMs) { nginx.status.first { predicate(it.state) }.state }

    @Test fun startStopKillsWorkersAndReleasesPort() = runBlocking {
        control("ok", workers = 2)
        assertTrue(manager.start(ServiceId.NGINX).isSuccess)
        val running = state() as ServiceState.Running
        assertTrue(PortProbe.isListening("127.0.0.1", port))
        delay(300)
        val workers = ProcFs.descendants(running.pid)
        assertEquals("fake forks 2 workers", 2, workers.size)

        manager.stop(ServiceId.NGINX)
        assertEquals(ServiceState.Stopped, state())
        delay(200)
        assertFalse(ProcFs.isAlive(running.pid))
        workers.forEach { assertFalse("worker $it left running", ProcFs.isAlive(it)) }
        assertFalse(PortProbe.isListening("127.0.0.1", port))
        assertFalse("pid file removed", paths.runFile("nginx.pid").exists())
    }

    @Test fun invalidConfigurationFailsBeforeSpawning() = runBlocking {
        control("config_invalid")
        val r = manager.start(ServiceId.NGINX)
        assertTrue(r.isFailure)
        val f = state() as ServiceState.Failed
        assertTrue(f.error.title, f.error.title.contains("invalid configuration"))
        assertTrue(f.error.message, f.error.message.contains("unknown directive"))
        assertFalse(paths.runFile("nginx.pid").exists())
        assertTrue("StartFailed event emitted", awaitEvent { it is ServerEvent.StartFailed })
    }

    @Test fun processExitingDuringStartupIsReportedWithLogAndSuggestion() = runBlocking {
        control("exit_immediately")
        assertTrue(manager.start(ServiceId.NGINX).isFailure)
        val f = state() as ServiceState.Failed
        assertTrue(f.error.message, f.error.message.contains("exited during startup"))
        assertTrue(f.error.details.orEmpty().contains("Address already in use"))
        assertTrue(f.error.suggestion.orEmpty().contains("port", ignoreCase = true))
    }

    @Test fun neverListeningTimesOutAndIsKilled() = runBlocking {
        control("no_listen")
        val started = System.currentTimeMillis()
        assertTrue(manager.start(ServiceId.NGINX).isFailure)
        assertTrue(System.currentTimeMillis() - started >= 14_000)
        val f = state() as ServiceState.Failed
        assertTrue(f.error.message, f.error.message.contains("did not accept connections"))
        delay(300)
        val pid = ProcFs.readPidFile(paths.runFile("nginx.pid"))
        assertTrue("timed-out process must be killed", pid == null || !ProcFs.isAlive(pid))
    }

    @Test fun portAlreadyInUseIsDetectedUpFront() = runBlocking {
        ServerSocket(port).use {
            assertTrue(manager.start(ServiceId.NGINX).isFailure)
            val f = state() as ServiceState.Failed
            assertEquals("Port $port is already in use", f.error.title)
        }
    }

    @Test fun secondWebServerOnSamePortIsRefusedWithClearMessage() = runBlocking {
        assertTrue(manager.start(ServiceId.NGINX).isSuccess)
        val r = manager.start(ServiceId.LIGHTTPD)
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull()!!.message!!.contains("Nginx is already running on port $port"))
        assertTrue(nginx.status.value.isRunning)
    }

    @Test fun crashIsDetectedAndAutoRestartedThenGivesUp() = runBlocking {
        control("crash_after", seconds = 1)
        assertTrue(manager.start(ServiceId.NGINX).isSuccess)
        val firstPid = (state() as ServiceState.Running).pid
        // crash → Failed(restarting) → restarted with a new pid
        assertTrue((awaitState(5_000) { it is ServiceState.Failed } as ServiceState.Failed).restarting)
        val second = awaitState(10_000) { it is ServiceState.Running } as ServiceState.Running
        assertNotEquals(firstPid, second.pid)
        assertTrue(awaitEvent { it is ServerEvent.UnexpectedExit && it.willRestart })
        // Back-off 2 s, 5 s, 15 s; after 3 restarts within 5 minutes it stops trying.
        val final = awaitState(60_000) { it is ServiceState.Failed && !it.restarting } as ServiceState.Failed
        assertTrue(final.error.message.contains("exited with code 3"))
        assertTrue(final.error.details.orEmpty().contains("simulated crash"))
    }

    @Test fun noAutoRestartWhenDisabled() = runBlocking {
        settings.update { it.copy(autoRestart = false) }
        control("crash_after", seconds = 1)
        assertTrue(manager.start(ServiceId.NGINX).isSuccess)
        val f = awaitState(5_000) { it is ServiceState.Failed } as ServiceState.Failed
        assertFalse(f.restarting)
        delay(3_000)
        assertTrue("must stay failed", state() is ServiceState.Failed)
    }

    @Test fun stopEscalatesToSigkillWhenSigtermIsIgnored() = runBlocking {
        control("ignore_term")
        assertTrue(manager.start(ServiceId.NGINX).isSuccess)
        val pid = (state() as ServiceState.Running).pid
        val t = System.currentTimeMillis()
        manager.stop(ServiceId.NGINX)
        val took = System.currentTimeMillis() - t
        assertTrue("waited for the grace period ($took ms)", took >= 7_500)
        delay(200)
        assertFalse(ProcFs.isAlive(pid))
        assertEquals(ServiceState.Stopped, state())
    }

    @Test fun staleInstanceFromPreviousSessionIsTerminated() = runBlocking {
        // Simulate an app crash: the server keeps running, the app loses track of it.
        assertTrue(manager.start(ServiceId.NGINX).isSuccess)
        val orphan = (state() as ServiceState.Running).pid
        val fresh = ServerManagerFactory.rebuild(this@ProcessLifecycleTest)
        assertTrue("new session starts despite the orphan holding the port", fresh.start(ServiceId.NGINX).isSuccess)
        assertFalse("orphan terminated", ProcFs.isAlive(orphan))
        fresh.stopAll()
    }

    @Test fun restartGivesNewProcess() = runBlocking {
        assertTrue(manager.start(ServiceId.NGINX).isSuccess)
        val a = (state() as ServiceState.Running).pid
        assertTrue(manager.restart(ServiceId.NGINX).isSuccess)
        val b = (state() as ServiceState.Running).pid
        assertNotEquals(a, b)
        assertFalse(ProcFs.isAlive(a))
    }

    @Test fun configTestHasNoSideEffectsOnDocumentRoot() = runBlocking {
        val root = File(settings.current().documentRoot)
        assertFalse(root.exists())
        assertTrue(nginx.testConfiguration().ok)
        assertFalse("config test must not create the document root", root.exists())
        assertTrue(manager.start(ServiceId.NGINX).isSuccess)
        assertTrue("start creates the starter page", File(root, "index.php").exists())
    }

    /** Builds a second, independent manager on the same files (= a new app process). */
    private object ServerManagerFactory {
        fun rebuild(t: ProcessLifecycleTest): ServerManager = with(t) {
            val log = AppLog(paths.logFile("app.log"))
            val installer = RuntimeInstaller(context, paths, log) { error("not needed") }
            // Reuse the installed runtime from the first session.
            val field = RuntimeInstaller::class.java.getDeclaredField("_state").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (field.get(installer) as kotlinx.coroutines.flow.MutableStateFlow<RuntimeState>).value =
                (manager.component(ServiceId.NGINX).let { _ -> firstInstallerState() })
            val ctx = ComponentContext(
                paths, installer, RuntimeEnvironment(paths, installer), ConfigFileManager(paths.confDir, paths.configBackupDir, log),
                settings, SecretStore(context), log, scope, MutableSharedFlow(extraBufferCapacity = 8), PhpMyAdmin(paths, log, scope),
            )
            ServerManager(ctx, NginxComponent(ctx), ApacheComponent(ctx), LighttpdComponent(ctx), PhpFpmComponent(ctx), MariaDbComponent(ctx))
                .also { it.refreshInstallState() }
        }
    }

    private fun firstInstallerState(): RuntimeState {
        val f = ServerManager::class.java.getDeclaredField("ctx").apply { isAccessible = true }
        return (f.get(manager) as ComponentContext).installer.state.value
    }
}
