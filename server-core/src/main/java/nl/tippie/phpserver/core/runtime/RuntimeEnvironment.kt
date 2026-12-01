package nl.tippie.phpserver.core.runtime

import nl.tippie.phpserver.core.AppPaths
import nl.tippie.phpserver.core.ServerError
import nl.tippie.phpserver.core.ServerException
import java.io.File

/**
 * Builds the execution environment for native runtime processes.
 *
 * The Termux binaries have `/data/data/com.termux/files/usr` compiled in as
 * their prefix. Everything that matters is redirected:
 *  - shared libraries: LD_LIBRARY_PATH -> our symlink tree (RUNPATH points at a
 *    non-existent Termux dir and is simply skipped by the linker),
 *  - config locations: explicit command-line flags per server (-c, -p, -f, -d ...),
 *  - temp files, TLS trust store, OpenSSL config: environment variables below.
 */
class RuntimeEnvironment(private val paths: AppPaths, private val installer: RuntimeInstaller) {

    fun requireManifest(): RuntimeManifest = installer.manifest ?: throw ServerException(
        ServerError(
            title = "Runtime not installed",
            message = "Server runtimes are not installed yet.",
            suggestion = "Open the setup wizard or Settings › Runtime and install the runtimes.",
        )
    )

    /** Absolute path of an executable inside nativeLibraryDir (the only place exec() is allowed). */
    fun executable(id: String): File {
        val exe = requireManifest().executables[id] ?: throw ServerException(
            ServerError(
                title = "Component not bundled",
                message = "'$id' is not part of this build's runtime bundle.",
                suggestion = "Rebuild with scripts/fetch_runtimes.py including the component.",
            )
        )
        return File(paths.nativeLibDir, exe.lib)
    }

    fun hasExecutable(id: String): Boolean = installer.manifest?.executables?.containsKey(id) == true

    fun environment(extra: Map<String, String> = emptyMap()): Map<String, String> {
        val manifest = installer.manifest
        val libPath = (manifest?.libraryPaths ?: listOf("lib"))
            .joinToString(":") { File(paths.prefix, it).absolutePath }
        val env = LinkedHashMap<String, String>()
        // Keep Android's own variables (ANDROID_ROOT, ANDROID_DATA, BOOTCLASSPATH ...).
        System.getenv().forEach { (k, v) -> if (k !in STRIPPED) env[k] = v }
        env["PATH"] = "${File(paths.prefix, "bin").absolutePath}:/system/bin:/system/xbin"
        env["LD_LIBRARY_PATH"] = libPath
        env["HOME"] = paths.filesDir.absolutePath
        env["TMPDIR"] = paths.tmpDir.absolutePath
        env["PREFIX"] = paths.prefix.absolutePath
        env["LANG"] = "C.UTF-8"
        env["SSL_CERT_FILE"] = File(paths.prefix, "etc/tls/cert.pem").absolutePath
        env["CURL_CA_BUNDLE"] = File(paths.prefix, "etc/tls/cert.pem").absolutePath
        env["OPENSSL_CONF"] = File(paths.prefix, "etc/tls/openssl.cnf").absolutePath
        env.putAll(extra)
        return env
    }

    private companion object {
        val STRIPPED = setOf("LD_PRELOAD", "LD_LIBRARY_PATH", "PATH")
    }
}
