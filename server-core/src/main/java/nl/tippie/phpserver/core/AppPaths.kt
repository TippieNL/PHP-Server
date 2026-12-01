package nl.tippie.phpserver.core

import android.content.Context
import java.io.File

/**
 * Single source of truth for every on-disk location used by the server stack.
 *
 * Everything except the document root lives in the app's private internal
 * storage: native server processes run with the app's UID, and internal storage
 * is the only place with proper POSIX semantics (locking, permissions, unix
 * sockets) — MariaDB in particular cannot run its data directory on shared storage.
 */
class AppPaths(context: Context) {
    val filesDir: File = context.filesDir

    /** Read-only, executable directory where the package manager extracted jniLibs. */
    val nativeLibDir: File = context.applicationInfo.nativeLibraryDir?.let(::File)
        // Documented as nullable; never crash at startup — the installer then reports missing binaries.
        ?: File(context.filesDir.parentFile, "lib")

    /** Mirror of the Termux prefix: symlinks into [nativeLibDir] + extracted data files. */
    val runtimeRoot: File = File(filesDir, "runtime")
    val prefix: File = File(runtimeRoot, "usr")
    val runtimeStamp: File = File(runtimeRoot, "installed.json")
    val licensesDir: File = File(runtimeRoot, "licenses")

    val confDir: File = File(filesDir, "conf")
    val logsDir: File = File(filesDir, "logs")
    val runDir: File = File(filesDir, "run")
    val tmpDir: File = File(filesDir, "tmp")
    val dataDir: File = File(filesDir, "data")
    val mariadbDataDir: File = File(dataDir, "mariadb")
    val configBackupDir: File = File(filesDir, "backups/config")
    val defaultInternalDocRoot: File = File(filesDir, "htdocs")

    fun confDir(service: String): File = File(confDir, service)
    fun logFile(name: String): File = File(logsDir, name)
    fun runFile(name: String): File = File(runDir, name)

    val phpFpmSocket: File get() = runFile("php-fpm.sock")
    val mariadbSocket: File get() = runFile("mysqld.sock")

    fun ensureBaseDirs() {
        listOf(confDir, logsDir, runDir, tmpDir, dataDir, configBackupDir, File(tmpDir, "sessions"))
            .forEach { it.mkdirs() }
    }

    companion object {
        /** Shared-storage document root, as used by KSWEB. Requires "All files access" on Android 11+. */
        const val SHARED_DOC_ROOT = "/storage/emulated/0/htdocs"
    }
}
