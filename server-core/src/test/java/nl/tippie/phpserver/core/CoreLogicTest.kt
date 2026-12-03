package nl.tippie.phpserver.core

import nl.tippie.phpserver.core.config.ConfigFileManager
import nl.tippie.phpserver.core.config.Validators
import nl.tippie.phpserver.core.logs.AppLog
import nl.tippie.phpserver.core.logs.LogFiles
import nl.tippie.phpserver.core.logs.LogRepository
import nl.tippie.phpserver.core.logs.Severity
import nl.tippie.phpserver.core.runtime.RuntimeInstaller
import nl.tippie.phpserver.core.runtime.RuntimeManifest
import nl.tippie.phpserver.core.system.NetworkInfoProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CoreLogicTest {
    @get:Rule val tmp = TemporaryFolder()

    // ------------------------------------------------------------ validators
    @Test fun portValidation() {
        assertNull(Validators.port(8080))
        assertNotNull(Validators.port(80))
        assertNotNull(Validators.port(0))
        assertNotNull(Validators.port(70000))
    }

    @Test fun phpSizeValidation() {
        listOf("128M", "1G", "512k", "-1", "1024").forEach { assertNull(it, Validators.phpSize(it)) }
        listOf("lots", "12 MB", "", "1T").forEach { assertNotNull(it, Validators.phpSize(it)) }
    }

    @Test fun documentRootRejectsTraversalInjectionAndSystemDirs() {
        assertNull(Validators.documentRoot("/storage/emulated/0/htdocs"))
        assertNotNull(Validators.documentRoot("relative/path"))
        assertNotNull(Validators.documentRoot("/storage/../system"))
        assertNotNull(Validators.documentRoot("/system/app"))
        assertNotNull(Validators.documentRoot("/proc"))
        // Characters that would break out of quoted strings in generated configs
        listOf("/x\";deny", "/x;y", "/x{y}", "/x\$var", "/a\nb", "/a'b", "/a`b`").forEach {
            assertNotNull(it, Validators.documentRoot(it))
        }
    }

    // --------------------------------------------------------------- runtime
    @Test fun safeChildBlocksTraversal() {
        val root = tmp.newFolder("prefix")
        assertEquals(File(root, "lib/libz.so.1"), RuntimeInstaller.safeChild(root, "lib/libz.so.1"))
        assertThrows(IllegalArgumentException::class.java) { RuntimeInstaller.safeChild(root, "../evil") }
        assertThrows(IllegalArgumentException::class.java) { RuntimeInstaller.safeChild(root, "lib/../../evil") }
        assertThrows(IllegalArgumentException::class.java) { RuntimeInstaller.safeChild(root, "/etc/passwd") }
    }

    @Test fun manifestParsing() {
        val json = """
            {"format":1,"arch":"aarch64","abi":"arm64-v8a","source":"x","contentHash":"abc",
             "packages":[{"name":"php","version":"8.5.13"},{"name":"mariadb","version":"2:13.1.2-1"}],
             "components":{"php":{"packages":["php"],"executables":{"php":"bin/php"},"modules":[]}},
             "executables":{"php":{"path":"bin/php","lib":"libpx_bin__php.so"}},
             "libraryPaths":["lib","libexec/apache2"],
             "links":{"lib/libz.so.1":"libpx_lib__libz.so.1.3.so"},
             "dataFiles":["etc/tls/cert.pem"],"licenses":["php"]}
        """.trimIndent()
        val m = RuntimeManifest.parse(json)
        assertEquals("arm64-v8a", m.abi)
        assertEquals("13.1.2", m.packageVersion("mariadb"))
        assertEquals("8.5.13", m.packageVersion("php"))
        assertEquals("libpx_bin__php.so", m.executables["php"]?.lib)
        assertEquals(listOf("lib", "libexec/apache2"), m.libraryPaths)
        assertTrue(m.hasComponent("php"))
    }

    @Test fun manifestRejectsUnknownFormat() {
        assertThrows(IllegalArgumentException::class.java) { RuntimeManifest.parse("""{"format":2}""") }
    }

    /** Parses the real manifest when scripts/fetch_runtimes.py has been run. */
    @Test fun realManifestIsConsistent() {
        val f = File("../runtime-dist/assets/runtime/manifest.json")
        if (!f.exists()) return
        val m = RuntimeManifest.parse(f.readText())
        val libs = File("../runtime-dist/jniLibs/${m.abi}")
        m.executables.values.forEach { assertTrue("missing ${it.lib}", File(libs, it.lib).isFile) }
        m.links.values.toSet().forEach { assertTrue("missing $it", File(libs, it).isFile) }
        m.links.values.forEach { assertTrue("bad native lib name $it", Regex("^lib[A-Za-z0-9._+-]+\\.so$").matches(it)) }
        // GD is bundled as a loadable extension and linked where extension_dir points.
        assertTrue(m.phpExtensions().contains("gd"))
        assertTrue(m.links.containsKey("lib/php/gd.so"))
        assertTrue("libgd dependency linked", m.links.containsKey("lib/libgd.so"))
    }

    // ------------------------------------------------------------------ logs
    @Test fun severityClassification() {
        assertEquals(Severity.ERROR, LogFiles.classify("2026/01/01 [emerg] 123#0: bind() to 0.0.0.0:8080 failed"))
        assertEquals(Severity.ERROR, LogFiles.classify("PHP Fatal error:  Uncaught Error"))
        assertEquals(Severity.WARNING, LogFiles.classify("[01-Jan-2026] WARNING: [pool www] child exited"))
        assertEquals(Severity.WARNING, LogFiles.classify("2026/01/01 [notice] 1#1: signal process started"))
        assertEquals(Severity.INFO, LogFiles.classify("127.0.0.1 - - \"GET / HTTP/1.1\" 200 512"))
    }

    @Test fun tailRotateAndClear() {
        val f = tmp.newFile("x.log")
        f.writeText((1..1000).joinToString("\n") { "line $it" } + "\n")
        assertEquals("line 998\nline 999\nline 1000", LogFiles.tail(f, 3))
        LogFiles.rotateIfLarge(listOf(f), 100)
        assertFalse(f.exists())
        assertTrue(File(f.path + ".1").exists())
        f.writeText("new\n")
        LogFiles.clear(f)
        assertEquals(0, f.length())
        assertFalse(File(f.path + ".1").exists())
    }

    @Test fun redactsCredentials() {
        assertEquals("password=••••••", LogRepository.redact("password=hunter2"))
        assertEquals("login with PASSWORD: ••••••", LogRepository.redact("login with PASSWORD: s3cr3t"))
        assertEquals("GET / 200", LogRepository.redact("GET / 200"))
    }

    // --------------------------------------------------------------- configs
    @Test fun configWritesAreBackedUpAndRestorable() {
        val root = tmp.newFolder("conf")
        val backups = tmp.newFolder("backups")
        val mgr = ConfigFileManager(root, backups, AppLog(File(tmp.root, "app.log")), keepBackups = 3)
        val f = File(root, "nginx/nginx.conf")
        assertTrue(mgr.write(f, "v1"))
        assertTrue("first write has nothing to back up", mgr.backups(f).isEmpty())
        assertFalse("identical content is not rewritten", mgr.write(f, "v1"))
        mgr.write(f, "v2"); Thread.sleep(2)
        mgr.write(f, "v3"); Thread.sleep(2)
        mgr.write(f, "v4"); Thread.sleep(2)
        mgr.write(f, "v5")
        val list = mgr.backups(f)
        assertEquals("pruned to keepBackups", 3, list.size)
        assertEquals("v4", list.first().readText())
        mgr.restore(f, list.first())
        assertEquals("v4", f.readText())
        mgr.ensure(f, "ignored")
        assertEquals("ensure never overwrites", "v4", f.readText())
    }

    // --------------------------------------------------------------- network
    @Test fun privateAddressDetection() {
        listOf("192.168.1.20", "10.0.0.5", "172.16.3.4", "172.31.255.1", "100.64.1.1").forEach { assertTrue(it, NetworkInfoProvider.isPrivate(it)) }
        listOf("8.8.8.8", "172.32.0.1", "127.0.0.1", "fe80::1").forEach { assertFalse(it, NetworkInfoProvider.isPrivate(it)) }
    }
}
