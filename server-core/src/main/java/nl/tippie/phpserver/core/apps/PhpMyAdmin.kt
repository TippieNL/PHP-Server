package nl.tippie.phpserver.core.apps

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import nl.tippie.phpserver.core.AppPaths
import nl.tippie.phpserver.core.ServerError
import nl.tippie.phpserver.core.config.ConfigTemplates
import nl.tippie.phpserver.core.config.ServerSettings
import nl.tippie.phpserver.core.logs.AppLog
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext

/**
 * The phpMyAdmin release the app installs. Pinned: the SHA-256 was checked
 * against the value published by phpmyadmin.net when this version was added, so
 * a tampered or truncated download is rejected even though it comes over the network.
 */
object PhpMyAdminRelease {
    const val VERSION = "5.2.3"
    const val URL = "https://files.phpmyadmin.net/phpMyAdmin/5.2.3/phpMyAdmin-5.2.3-english.zip"
    const val SHA256 = "a59e54436489a9676edc0a8b2294ade4092bdad1c25919f857b20ec96b944920"
    const val SIZE_BYTES = 11_274_263L
    /** Highest PHP version phpMyAdmin declares support for (version.json: ">=7.2,<8.4"). */
    const val SUPPORTED_PHP = "8.3"
}

/** Platform-independent install steps (covered by JVM tests). */
object PhpMyAdminPackage {
    const val VERSION_FILE = ".phpserver-version"

    /** Streams [url] to [dest], hashing on the fly. Fails on HTTP errors or a checksum mismatch. */
    suspend fun download(url: String, dest: File, expectedSha256: String, onProgress: (Long, Long) -> Unit) =
        withContext(Dispatchers.IO) {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", "PHP-Server-Android")
            try {
                if (conn.responseCode != 200) error("Download failed: HTTP ${conn.responseCode}")
                val total = conn.contentLengthLong
                val md = MessageDigest.getInstance("SHA-256")
                dest.parentFile?.mkdirs()
                conn.inputStream.use { input ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            md.update(buf, 0, n)
                            done += n
                            onProgress(done, total)
                        }
                    }
                }
                val actual = md.digest().joinToString("") { "%02x".format(it) }
                if (!actual.equals(expectedSha256, ignoreCase = true)) {
                    dest.delete()
                    error("Checksum mismatch: the download is corrupt or was modified (got $actual)")
                }
            } finally {
                conn.disconnect()
            }
        }

    fun sha256(file: File): String = FileInputStream(file).use { input ->
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Extracts the release zip into [target], stripping the single top-level
     * folder. Entries that would escape [target] are rejected. Returns the number of files.
     */
    fun extract(zip: File, target: File): Int {
        target.mkdirs()
        val root = target.canonicalFile
        var count = 0
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val rel = e.name.substringAfter('/', "")
                if (rel.isEmpty()) continue
                require(!rel.startsWith("/") && rel.split('/').none { it == ".." }) { "Unsafe entry: ${e.name}" }
                val out = File(root, rel)
                require(out.canonicalPath.startsWith(root.path + File.separator)) { "Entry escapes target: ${e.name}" }
                if (e.isDirectory) { out.mkdirs(); continue }
                out.parentFile?.mkdirs()
                out.outputStream().use { z.copyTo(it) }
                count++
            }
        }
        require(File(root, "index.php").isFile) { "Not a phpMyAdmin release (index.php missing)" }
        return count
    }

    /**
     * Turns an extracted release into an installation: removes the setup wizard
     * (configuration is generated), writes config.inc.php and the version marker.
     */
    fun configure(dir: File, version: String, mysqlSocket: String, tempDir: File, secret: String = randomSecret()) {
        File(dir, "setup").deleteRecursively()
        File(dir, "config.inc.php").writeText(ConfigTemplates.phpMyAdminConfig(secret, mysqlSocket, tempDir.absolutePath))
        tempDir.mkdirs()
        File(dir, VERSION_FILE).writeText(version)
    }

    /** Replaces [dir] with [staged] so a failed update never leaves a half-installed copy. */
    fun swapInto(staged: File, dir: File) {
        val old = File(dir.parentFile, dir.name + ".old")
        old.deleteRecursively()
        if (dir.exists()) check(dir.renameTo(old)) { "Could not move the previous installation aside" }
        check(staged.renameTo(dir)) { "Could not activate the new installation" }
        old.deleteRecursively()
    }

    fun randomSecret(): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val rnd = SecureRandom()
        return (1..32).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
    }
}

sealed interface PhpMyAdminState {
    data object NotInstalled : PhpMyAdminState
    data class Working(val step: String, val progress: Float?) : PhpMyAdminState
    data class Installed(val version: String) : PhpMyAdminState
    data class Failed(val error: ServerError, val installedVersion: String?) : PhpMyAdminState
}

/**
 * Installs phpMyAdmin into app-private storage (not the user's document root).
 * Web servers map it to /<path>/ and run it in a separate PHP-FPM pool; see
 * ConfigTemplates.phpMyAdminPool.
 */
class PhpMyAdmin(private val paths: AppPaths, private val log: AppLog, private val scope: CoroutineScope) {
    val dir: File = File(paths.filesDir, "apps/phpmyadmin")
    val socket: File get() = paths.runFile("php-fpm-pma.sock")
    private val tempDir: File get() = File(paths.tmpDir, "phpmyadmin")
    private val mutex = Mutex()
    private var job: Job? = null

    private val _state = MutableStateFlow(currentState())
    val state: StateFlow<PhpMyAdminState> = _state.asStateFlow()

    fun installedVersion(): String? =
        File(dir, PhpMyAdminPackage.VERSION_FILE).takeIf { it.isFile && File(dir, "index.php").isFile }?.readText()?.trim()

    fun isInstalled(): Boolean = installedVersion() != null

    private fun currentState(): PhpMyAdminState =
        installedVersion()?.let { PhpMyAdminState.Installed(it) } ?: PhpMyAdminState.NotInstalled

    /** Mount for the web server configs, or null when not installed. */
    fun mount(settings: ServerSettings): ConfigTemplates.AppMount? =
        if (isInstalled()) ConfigTemplates.AppMount(settings.phpMyAdminPath, dir.absolutePath, socket.absolutePath) else null

    /**
     * Downloads, verifies and installs the pinned release in the app scope (it
     * survives leaving the screen). [onInstalled] runs after success, e.g. to
     * reload running servers.
     */
    fun install(onInstalled: suspend () -> Unit) {
        if (job?.isActive == true) return
        job = scope.launch {
            mutex.withLock {
                val previous = installedVersion()
                val zip = File(paths.tmpDir, "phpmyadmin-${PhpMyAdminRelease.VERSION}.zip")
                val staged = File(dir.parentFile, "phpmyadmin.new")
                try {
                    _state.value = PhpMyAdminState.Working("Downloading phpMyAdmin ${PhpMyAdminRelease.VERSION}", 0f)
                    val cached = zip.isFile && PhpMyAdminPackage.sha256(zip) == PhpMyAdminRelease.SHA256
                    if (!cached) {
                        PhpMyAdminPackage.download(PhpMyAdminRelease.URL, zip, PhpMyAdminRelease.SHA256) { done, total ->
                            val t = if (total > 0) total else PhpMyAdminRelease.SIZE_BYTES
                            _state.value = PhpMyAdminState.Working(
                                "Downloading phpMyAdmin ${PhpMyAdminRelease.VERSION}", (done.toFloat() / t).coerceIn(0f, 1f),
                            )
                        }
                    }
                    _state.value = PhpMyAdminState.Working("Extracting", null)
                    withContext(Dispatchers.IO) {
                        staged.deleteRecursively()
                        val files = PhpMyAdminPackage.extract(zip, staged)
                        PhpMyAdminPackage.configure(staged, PhpMyAdminRelease.VERSION, paths.mariadbSocket.absolutePath, tempDir)
                        PhpMyAdminPackage.swapInto(staged, dir)
                        zip.delete()
                        log.i("phpmyadmin", "Installed phpMyAdmin ${PhpMyAdminRelease.VERSION} ($files files)")
                    }
                    _state.value = PhpMyAdminState.Working("Applying web server configuration", null)
                    onInstalled()
                    _state.value = PhpMyAdminState.Installed(PhpMyAdminRelease.VERSION)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    staged.deleteRecursively()
                    _state.value = currentState()
                    throw e
                } catch (e: Exception) {
                    staged.deleteRecursively()
                    log.e("phpmyadmin", "Installation failed", e)
                    _state.value = PhpMyAdminState.Failed(
                        ServerError(
                            title = "phpMyAdmin installation failed",
                            message = e.message ?: e.javaClass.simpleName,
                            suggestion = if (e is java.io.IOException) "Check the internet connection and retry." else
                                "Retry. If it keeps failing, check free storage space.",
                        ),
                        installedVersion = previous,
                    )
                }
            }
        }
    }

    fun cancel() { job?.cancel() }

    suspend fun uninstall(onRemoved: suspend () -> Unit) = mutex.withLock {
        withContext(Dispatchers.IO) {
            dir.deleteRecursively()
            tempDir.deleteRecursively()
        }
        log.i("phpmyadmin", "Uninstalled")
        onRemoved()
        _state.value = PhpMyAdminState.NotInstalled
    }
}
