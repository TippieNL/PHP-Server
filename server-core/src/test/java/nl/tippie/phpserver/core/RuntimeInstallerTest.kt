package nl.tippie.phpserver.core

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import nl.tippie.phpserver.core.logs.AppLog
import nl.tippie.phpserver.core.runtime.RuntimeEnvironment
import nl.tippie.phpserver.core.runtime.RuntimeInstaller
import nl.tippie.phpserver.core.runtime.RuntimeManifest
import nl.tippie.phpserver.core.runtime.RuntimeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.nio.file.Files

/** Installs the REAL runtime bundle produced by scripts/fetch_runtimes.py (skipped when absent). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RuntimeInstallerTest {
    private val dist = File("../runtime-dist")

    @Test fun installsRealBundleAndReinstallsAfterAppUpdate() = runBlocking {
        val manifestFile = File(dist, "assets/runtime/manifest.json")
        assumeTrue("run scripts/fetch_runtimes.py first", manifestFile.exists())
        val manifest = RuntimeManifest.parse(manifestFile.readText())
        val context = ApplicationProvider.getApplicationContext<Context>()
        ReflectionHelpers.setStaticField(Build::class.java, "SUPPORTED_ABIS", arrayOf(manifest.abi))
        context.applicationInfo.nativeLibraryDir = File(dist, "jniLibs/${manifest.abi}").absolutePath

        val paths = AppPaths(context)
        val log = AppLog(File(context.filesDir, "app.log"))
        var opened = 0
        val installer = RuntimeInstaller(context, paths, log) { name -> opened++; File(dist, "assets/$name").inputStream() }

        val state = installer.ensureInstalled()
        assertTrue(state.toString(), state is RuntimeState.Ready)

        // Every link exists, is a symlink, and resolves into nativeLibraryDir.
        for ((rel, lib) in manifest.links) {
            val link = File(paths.prefix, rel).toPath()
            assertTrue("not a symlink: $rel", Files.isSymbolicLink(link))
            assertEquals(File(paths.nativeLibDir, lib).toPath(), Files.readSymbolicLink(link))
            assertTrue("dangling: $rel", Files.exists(link))
        }
        manifest.dataFiles.forEach { assertTrue("missing data file $it", File(paths.prefix, it).isFile) }
        manifest.licenses.forEach { assertTrue("missing licence $it", File(paths.licensesDir, "$it.txt").isFile) }
        // MariaDB bootstrap SQL and errmsg must be there for first start.
        listOf("mariadb_system_tables.sql", "mariadb_system_tables_data.sql", "english/errmsg.sys", "charsets/Index.xml")
            .forEach { assertTrue("missing share/mariadb/$it", File(paths.prefix, "share/mariadb/$it").isFile) }
        // Apache modules resolvable at the paths the config uses.
        listOf("mod_mpm_worker", "mod_proxy_fcgi", "mod_alias", "mod_unixd").forEach {
            assertTrue(it, File(paths.prefix, "libexec/apache2/$it.so").exists())
        }

        // PHP's extension_dir (prefix/lib/php) contains every bundled loadable extension.
        manifest.phpExtensions().forEach { assertTrue("extension $it", File(paths.prefix, "lib/php/$it.so").exists()) }
        assertTrue(manifest.phpExtensions().contains("gd"))

        val env = RuntimeEnvironment(paths, installer)
        val ldPath = env.environment()["LD_LIBRARY_PATH"]!!.split(':')
        assertTrue(ldPath.any { it.endsWith("usr/lib") })
        assertTrue(ldPath.any { it.endsWith("libexec/apache2") })
        manifest.executables.keys.forEach { assertTrue("executable $it", env.executable(it).isFile) }

        // Second launch: up to date, nothing re-extracted.
        val before = opened
        assertTrue(installer.ensureInstalled() is RuntimeState.Ready)
        assertEquals("only the manifest is read on an up-to-date check", before + 1, opened)

        // App update: Android extracts native libs to a new directory → links must be rebuilt.
        val moved = File(context.cacheDir, "lib-after-update").apply { mkdirs() }
        File(dist, "jniLibs/${manifest.abi}").listFiles()!!.forEach { Files.createSymbolicLink(File(moved, it.name).toPath(), it.absoluteFile.toPath()) }
        context.applicationInfo.nativeLibraryDir = moved.absolutePath
        val paths2 = AppPaths(context)
        val installer2 = RuntimeInstaller(context, paths2, log) { name -> File(dist, "assets/$name").inputStream() }
        val s2 = installer2.ensureInstalled()
        assertTrue(s2.toString(), s2 is RuntimeState.Ready)
        val anyLink = manifest.links.entries.first()
        assertEquals(File(moved, anyLink.value).toPath(), Files.readSymbolicLink(File(paths2.prefix, anyLink.key).toPath()))
    }

    @Test fun missingNativeLibsAreReportedNotCrashed() = runBlocking {
        val manifestFile = File(dist, "assets/runtime/manifest.json")
        assumeTrue(manifestFile.exists())
        val manifest = RuntimeManifest.parse(manifestFile.readText())
        val context = ApplicationProvider.getApplicationContext<Context>()
        ReflectionHelpers.setStaticField(Build::class.java, "SUPPORTED_ABIS", arrayOf(manifest.abi))
        context.applicationInfo.nativeLibraryDir = File(context.cacheDir, "empty-lib").apply { mkdirs() }.absolutePath
        val paths = AppPaths(context)
        val installer = RuntimeInstaller(context, paths, AppLog(File(context.filesDir, "a.log"))) { File(dist, "assets/$it").inputStream() }
        val s = installer.ensureInstalled()
        assertTrue(s is RuntimeState.Failed && s.error.title == "Runtime binaries missing")
    }
}
