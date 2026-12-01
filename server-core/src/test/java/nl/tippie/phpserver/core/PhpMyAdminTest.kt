package nl.tippie.phpserver.core

import kotlinx.coroutines.runBlocking
import nl.tippie.phpserver.core.apps.PhpMyAdminPackage
import nl.tippie.phpserver.core.apps.PhpMyAdminRelease
import nl.tippie.phpserver.core.config.ConfigTemplates
import nl.tippie.phpserver.core.config.Validators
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PhpMyAdminTest {
    @get:Rule val tmp = TemporaryFolder()

    private val p = ConfigTemplates.Paths("/r/usr", "/r/conf", "/r/logs", "/r/run", "/r/tmp")
    private val mount = ConfigTemplates.AppMount("phpmyadmin", "/r/apps/phpmyadmin", "/r/run/php-fpm-pma.sock")
    private val site = ConfigTemplates.Site(8080, "0.0.0.0", "/sdcard/htdocs", true, "/r/run/php-fpm.sock", "64M", mount)

    // ---------------------------------------------------------------- templates
    @Test fun nginxMountUsesTrailingSlashAliasAndOwnPool() {
        val c = ConfigTemplates.nginxSite(p, site)
        assertTrue(c.contains("location = /phpmyadmin {"))
        assertTrue(c.contains("return 301 /phpmyadmin/;"))
        assertTrue("trailing slashes prevent alias traversal", c.contains("location ^~ /phpmyadmin/ {"))
        assertTrue(c.contains("alias \"/r/apps/phpmyadmin/\";"))
        assertTrue(c.contains("fastcgi_pass unix:/r/run/php-fpm-pma.sock;"))
        assertTrue(c.contains("location ~ ^/phpmyadmin/(libraries|templates|vendor|setup|sql|tmp)/"))
        assertTrue("site PHP still goes to the main pool", c.contains("fastcgi_pass unix:/r/run/php-fpm.sock;"))
        val open = c.count { it == '{' }; val close = c.count { it == '}' }
        assertEquals(open, close)
    }

    @Test fun apacheMountAndScopedHandlers() {
        val c = ConfigTemplates.apacheSite(site)
        assertTrue(c.contains("Alias \"/phpmyadmin\" \"/r/apps/phpmyadmin\""))
        assertTrue(c.contains("SetHandler \"proxy:unix:/r/run/php-fpm-pma.sock|fcgi://localhost\""))
        assertTrue(c.contains("<Directory \"/r/apps/phpmyadmin/libraries\">"))
        // The site handler is inside the document root's <Directory>, so it cannot capture phpMyAdmin.
        val docRootBlock = c.substringAfter("<Directory \"/sdcard/htdocs\">").substringBefore("</Directory>")
        assertTrue(docRootBlock.contains("proxy:unix:/r/run/php-fpm.sock"))
        assertEquals(c.split("<Directory").size - 1, c.split("</Directory>").size - 1)
    }

    @Test fun lighttpdMount() {
        val c = ConfigTemplates.lighttpdSite(site)
        assertTrue(c.contains("server.modules += ( \"mod_alias\", \"mod_redirect\" )"))
        assertTrue(c.contains("alias.url += ( \"/phpmyadmin/\" => \"/r/apps/phpmyadmin/\" )"))
        assertTrue(c.contains("\$HTTP[\"url\"] =~ \"^/phpmyadmin/\" {"))
        assertTrue(c.contains("\"socket\" => \"/r/run/php-fpm-pma.sock\""))
        assertEquals(c.count { it == '(' }, c.count { it == ')' })
        assertEquals(c.count { it == '{' }, c.count { it == '}' })
    }

    @Test fun noMountWithoutPhpMyAdmin() {
        val plain = site.copy(phpMyAdmin = null)
        listOf(ConfigTemplates.nginxSite(p, plain), ConfigTemplates.apacheSite(plain), ConfigTemplates.lighttpdSite(plain))
            .forEach { assertFalse(it.contains("phpmyadmin")) }
    }

    @Test fun poolIsIsolatedAndQuiet() {
        val c = ConfigTemplates.phpMyAdminPool(p, mount)
        assertTrue(c.contains("[phpmyadmin]"))
        assertTrue(c.contains("listen = /r/run/php-fpm-pma.sock"))
        assertTrue(c.contains("php_admin_value[open_basedir] = \"/r/apps/phpmyadmin:/r/tmp\""))
        assertTrue(c.contains("php_admin_flag[display_errors] = off"))
        assertTrue("E_ALL & ~E_DEPRECATED & ~E_USER_DEPRECATED", c.contains("php_admin_value[error_reporting] = ${32767 and 8192.inv() and 16384.inv()}"))
    }

    @Test fun configIncPhp() {
        val secret = PhpMyAdminPackage.randomSecret()
        assertEquals(32, secret.length)
        val c = ConfigTemplates.phpMyAdminConfig(secret, "/r/run/mysqld.sock", "/r/tmp/phpmyadmin")
        assertTrue(c.contains("\$cfg['blowfish_secret'] = '$secret';"))
        assertTrue(c.contains("\$cfg['Servers'][\$i]['auth_type'] = 'cookie';"))
        assertTrue(c.contains("\$cfg['Servers'][\$i]['socket'] = '/r/run/mysqld.sock';"))
        assertTrue(c.contains("\$cfg['Servers'][\$i]['AllowNoPassword'] = false;"))
        assertTrue(c.contains("\$cfg['VersionCheck'] = false;"))
        assertThrows(IllegalArgumentException::class.java) { ConfigTemplates.phpMyAdminConfig("short", "/s", "/t") }
        assertThrows(IllegalArgumentException::class.java) { ConfigTemplates.phpMyAdminConfig("x'; evil();//" + "a".repeat(19), "/s", "/t") }
    }

    @Test fun urlPathValidation() {
        listOf("phpmyadmin", "db-admin_2", "PMA").forEach { assertNull(it, Validators.urlPath(it)) }
        listOf("", "/pma", "a/b", "..", "pma;", "pma space", "a".repeat(65), "-x").forEach { assertNotNull(it, Validators.urlPath(it)) }
    }

    // ---------------------------------------------------------------- FPM migration
    @Test fun includeIsInsertedAtEndOfGlobalSection() {
        val old = ConfigTemplates.phpFpmMain(p, "/r/run/php-fpm.sock").lines().filterNot { it.startsWith("include") || it.contains("Pools generated") }.joinToString("\n")
        val migrated = ConfigTemplates.addFpmInclude(old, "include = /r/conf/php/fpm.d/*.conf")!!
        val lines = migrated.lines()
        val inc = lines.indexOfFirst { it.startsWith("include") }
        val www = lines.indexOfFirst { it.trim() == "[www]" }
        val lastGlobal = lines.indexOfFirst { it.startsWith("daemonize") }
        assertTrue("include after the global directives", inc > lastGlobal)
        assertTrue("include before the first pool", inc < www)
        assertNull("idempotent", ConfigTemplates.addFpmInclude(migrated, "include = x"))
        assertNull("new template already has it", ConfigTemplates.addFpmInclude(ConfigTemplates.phpFpmMain(p, "/s"), "include = x"))
    }

    // ---------------------------------------------------------------- package
    private fun zip(entries: Map<String, String>): File {
        val f = tmp.newFile("pma.zip")
        ZipOutputStream(f.outputStream()).use { z ->
            entries.forEach { (name, body) -> z.putNextEntry(ZipEntry(name)); z.write(body.toByteArray()); z.closeEntry() }
        }
        return f
    }

    @Test fun extractStripsTopFolderAndConfigures() {
        val z = zip(mapOf(
            "phpMyAdmin-5.2.3-english/" to "",
            "phpMyAdmin-5.2.3-english/index.php" to "<?php",
            "phpMyAdmin-5.2.3-english/libraries/x.php" to "<?php",
            "phpMyAdmin-5.2.3-english/setup/index.php" to "<?php",
        ))
        val target = File(tmp.root, "staged")
        assertEquals(3, PhpMyAdminPackage.extract(z, target))
        assertTrue(File(target, "index.php").isFile)
        assertTrue(File(target, "libraries/x.php").isFile)
        PhpMyAdminPackage.configure(target, "5.2.3", "/s/mysqld.sock", File(tmp.root, "t"))
        assertFalse("setup wizard removed", File(target, "setup").exists())
        assertTrue(File(target, "config.inc.php").readText().contains("/s/mysqld.sock"))
        assertEquals("5.2.3", File(target, PhpMyAdminPackage.VERSION_FILE).readText())
    }

    @Test fun extractRejectsTraversalAndNonReleases() {
        val evil = zip(mapOf("top/index.php" to "x", "top/../../escape.php" to "x"))
        assertThrows(IllegalArgumentException::class.java) { PhpMyAdminPackage.extract(evil, File(tmp.root, "a")) }
        assertFalse(File(tmp.root, "escape.php").exists())
        tmp.root.listFiles()!!.filter { it.name == "pma.zip" }.forEach { it.delete() }
        val notPma = zip(mapOf("top/readme.txt" to "x"))
        assertThrows(IllegalArgumentException::class.java) { PhpMyAdminPackage.extract(notPma, File(tmp.root, "b")) }
    }

    @Test fun swapReplacesPreviousInstallation() {
        val dir = File(tmp.root, "apps/phpmyadmin").apply { mkdirs(); File(this, "old.txt").writeText("old") }
        val staged = File(tmp.root, "apps/phpmyadmin.new").apply { mkdirs(); File(this, "index.php").writeText("new") }
        PhpMyAdminPackage.swapInto(staged, dir)
        assertTrue(File(dir, "index.php").isFile)
        assertFalse(File(dir, "old.txt").exists())
        assertFalse(staged.exists())
        assertFalse(File(tmp.root, "apps/phpmyadmin.old").exists())
    }

    /** Network test, only when -Pphpserver.pmaDownloadTo=<file> is given: real download + pinned checksum. */
    @Test fun realDownloadMatchesPinnedChecksum() {
        val dest = System.getProperty("phpserver.pmaDownloadTo") ?: return
        val f = File(dest)
        if (!(f.isFile && PhpMyAdminPackage.sha256(f) == PhpMyAdminRelease.SHA256)) {
            runBlocking { PhpMyAdminPackage.download(PhpMyAdminRelease.URL, f, PhpMyAdminRelease.SHA256) { _, _ -> } }
        }
        assertEquals(PhpMyAdminRelease.SHA256, PhpMyAdminPackage.sha256(f))
    }
}
