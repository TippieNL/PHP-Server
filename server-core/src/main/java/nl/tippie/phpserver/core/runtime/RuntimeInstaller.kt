package nl.tippie.phpserver.core.runtime

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import nl.tippie.phpserver.core.AppPaths
import nl.tippie.phpserver.core.ServerError
import nl.tippie.phpserver.core.logs.AppLog
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.util.zip.ZipInputStream

sealed interface RuntimeState {
    data object Checking : RuntimeState
    data class NotBundled(val reason: String) : RuntimeState
    data class Installing(val step: String) : RuntimeState
    data class Ready(val manifest: RuntimeManifest) : RuntimeState
    data class Failed(val error: ServerError) : RuntimeState
}

/**
 * Materialises the runtime prefix (filesDir/runtime/usr) from what is bundled in
 * the APK:
 *  - every ELF file is a native lib in [AppPaths.nativeLibDir]; a symlink is
 *    created at its original prefix path so the dynamic linker and module
 *    loaders find it,
 *  - non-ELF data files are extracted from `assets/runtime/runtime-data.zip`.
 *
 * Re-runs automatically after an app update because nativeLibraryDir changes
 * between installs and the stamp records both the directory and content hash.
 */
class RuntimeInstaller(
    context: Context,
    private val paths: AppPaths,
    private val log: AppLog,
    /** Opens a bundled asset; replaceable in tests. */
    private val openAsset: (String) -> java.io.InputStream = context.applicationContext.assets::open,
) {
    private val _state = MutableStateFlow<RuntimeState>(RuntimeState.Checking)
    val state: StateFlow<RuntimeState> = _state.asStateFlow()
    private val mutex = Mutex()

    val manifest: RuntimeManifest? get() = (state.value as? RuntimeState.Ready)?.manifest

    /** Idempotent: verifies the installation and repairs it when outdated. */
    suspend fun ensureInstalled(force: Boolean = false): RuntimeState = mutex.withLock {
        withContext(Dispatchers.IO) {
            val result = runCatching { doEnsure(force) }.getOrElse { t ->
                log.e("runtime", "Runtime installation failed", t)
                RuntimeState.Failed(
                    ServerError.fromException(
                        "Runtime installation failed", t,
                        "Free some storage space and retry. If it keeps failing, reinstall the app.",
                    )
                )
            }
            _state.value = result
            result
        }
    }

    private fun doEnsure(force: Boolean): RuntimeState {
        _state.value = RuntimeState.Checking
        val manifest = try {
            openAsset(MANIFEST_ASSET).bufferedReader().use { RuntimeManifest.parse(it.readText()) }
        } catch (_: FileNotFoundException) {
            return RuntimeState.NotBundled(
                "This build does not contain server runtimes. Run scripts/fetch_runtimes.py before building."
            )
        }

        if (manifest.abi !in Build.SUPPORTED_ABIS) {
            return RuntimeState.Failed(
                ServerError(
                    title = "Unsupported device architecture",
                    message = "The bundled runtimes are built for ${manifest.abi}, this device supports " +
                        Build.SUPPORTED_ABIS.joinToString(),
                    suggestion = "Install the APK built for your device's architecture.",
                )
            )
        }

        val missing = manifest.executables.values.filterNot { File(paths.nativeLibDir, it.lib).isFile }
        if (missing.isNotEmpty()) {
            return RuntimeState.Failed(
                ServerError(
                    title = "Runtime binaries missing",
                    message = "Android did not extract ${missing.size} server binaries (e.g. ${missing.first().lib}).",
                    suggestion = "This usually means the APK was built without legacy native-lib packaging " +
                        "(extractNativeLibs). Reinstall a correctly built APK.",
                    details = "nativeLibraryDir=${paths.nativeLibDir}",
                )
            )
        }

        if (!force && isUpToDate(manifest)) return RuntimeState.Ready(manifest)

        _state.value = RuntimeState.Installing("Preparing runtime directory")
        paths.ensureBaseDirs()
        // Only our own generated tree is removed; user data (conf, htdocs, databases) is untouched.
        paths.runtimeRoot.deleteRecursively()
        paths.prefix.mkdirs()

        _state.value = RuntimeState.Installing("Linking ${manifest.links.size} native files")
        for ((rel, lib) in manifest.links) {
            val target = File(paths.nativeLibDir, lib)
            val link = safeChild(paths.prefix, rel)
            link.parentFile?.mkdirs()
            if (link.exists() || isSymlink(link)) link.delete()
            Files.createSymbolicLink(link.toPath(), target.toPath())
        }
        // Executables are also exposed under bin/ for diagnostics and PATH lookups.
        for (exe in manifest.executables.values) {
            val link = safeChild(paths.prefix, exe.path)
            if (!isSymlink(link)) {
                link.parentFile?.mkdirs()
                Files.createSymbolicLink(link.toPath(), File(paths.nativeLibDir, exe.lib).toPath())
            }
        }

        _state.value = RuntimeState.Installing("Extracting configuration data")
        openAsset(DATA_ASSET).use { input ->
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val dest = when {
                        entry.name.startsWith("usr/") -> safeChild(paths.prefix, entry.name.removePrefix("usr/"))
                        entry.name.startsWith("licenses/") ->
                            safeChild(paths.licensesDir, entry.name.removePrefix("licenses/"))
                        else -> continue
                    }
                    dest.parentFile?.mkdirs()
                    dest.outputStream().use { zip.copyTo(it) }
                }
            }
        }

        paths.runtimeStamp.writeText(
            JSONObject()
                .put("contentHash", manifest.contentHash)
                .put("nativeLibDir", paths.nativeLibDir.absolutePath)
                .toString()
        )
        log.i("runtime", "Runtime installed (${manifest.packages.size} packages, hash ${manifest.contentHash})")
        return RuntimeState.Ready(manifest)
    }

    private fun isUpToDate(manifest: RuntimeManifest): Boolean = runCatching {
        val stamp = JSONObject(paths.runtimeStamp.readText())
        stamp.getString("contentHash") == manifest.contentHash &&
            stamp.getString("nativeLibDir") == paths.nativeLibDir.absolutePath &&
            manifest.executables.values.all { File(paths.prefix, it.path).exists() }
    }.getOrDefault(false)

    private fun isSymlink(f: File): Boolean = Files.isSymbolicLink(f.toPath())

    companion object {
        const val MANIFEST_ASSET = "runtime/manifest.json"
        const val DATA_ASSET = "runtime/runtime-data.zip"

        /** Resolves [rel] under [root], rejecting traversal ("../") and absolute paths. */
        fun safeChild(root: File, rel: String): File {
            require(!rel.startsWith("/") && rel.split('/').none { it == ".." }) { "Unsafe path: $rel" }
            val f = File(root, rel)
            val rootPath = root.canonicalFile.path + File.separator
            // Parent is checked (not the file) because the file itself may be a symlink out of root by design.
            val parent = f.parentFile!!.canonicalFile.path + File.separator
            require(parent.startsWith(rootPath) || f.parentFile!!.canonicalFile == root.canonicalFile) {
                "Path escapes runtime root: $rel"
            }
            return f
        }
    }
}
