package nl.tippie.phpserver.core

import nl.tippie.phpserver.core.config.ConfigTemplates
import nl.tippie.phpserver.core.config.PhpSettings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ConfigTemplatesTest {
    private val p = ConfigTemplates.Paths("/r/usr", "/r/conf", "/r/logs", "/r/run", "/r/tmp")
    private val site = ConfigTemplates.Site(8080, "0.0.0.0", "/sdcard/htdocs", true, "/r/run/php-fpm.sock", "64M")

    @Test fun nginxSiteListensAndForwardsPhp() {
        val c = ConfigTemplates.nginxSite(p, site)
        assertTrue(c.contains("listen 0.0.0.0:8080;"))
        assertTrue(c.contains("root \"/sdcard/htdocs\";"))
        assertTrue(c.contains("fastcgi_pass unix:/r/run/php-fpm.sock;"))
        assertTrue(c.contains("client_max_body_size 64m;"))
        assertTrue("hidden files must be denied", c.contains("location ~ /\\.(ht|git|env|svn)"))
        assertFalse("directory listing must stay off", c.contains("autoindex on"))
        assertBalanced(c, '{', '}')
    }

    @Test fun nginxSiteWithoutPhpServesStaticOnly() {
        val c = ConfigTemplates.nginxSite(p, site.copy(phpEnabled = false))
        assertFalse(c.contains("fastcgi_pass"))
        assertTrue(c.contains("try_files \$uri \$uri/ =404;"))
    }

    @Test fun nginxMainRedirectsAllWritablePaths() {
        val c = ConfigTemplates.nginxMain(p)
        assertTrue(c.contains("daemon off;"))
        assertTrue(c.contains("pid /r/run/nginx.pid;"))
        listOf("client_body", "proxy", "fastcgi", "uwsgi", "scgi").forEach { assertTrue(c.contains("/r/tmp/nginx/$it")) }
        assertFalse("no Termux prefix may leak into configs", c.contains("com.termux"))
        assertBalanced(c, '{', '}')
    }

    @Test fun apacheLoadsRequiredModulesAndUsesFcgiSocket() {
        val main = ConfigTemplates.apacheMain(p)
        listOf("mpm_worker", "unixd", "proxy", "proxy_fcgi", "rewrite").forEach {
            assertTrue("missing $it", main.contains("LoadModule ${it}_module libexec/apache2/mod_$it.so"))
        }
        assertTrue(main.contains("ServerRoot \"/r/usr\""))
        val s = ConfigTemplates.apacheSite(site)
        assertTrue(s.contains("Listen 0.0.0.0:8080"))
        assertTrue(s.contains("SetHandler \"proxy:unix:/r/run/php-fpm.sock|fcgi://localhost\""))
    }

    @Test fun lighttpdConfig() {
        val s = ConfigTemplates.lighttpdSite(site)
        assertTrue(s.contains("server.port = 8080"))
        assertTrue(s.contains("\"socket\" => \"/r/run/php-fpm.sock\""))
        assertBalanced(s, '(', ')')
        assertBalanced(ConfigTemplates.lighttpdMain(p), '(', ')')
    }

    @Test fun phpManagedIniAppliesSettingsAndOpenBasedir() {
        val ini = ConfigTemplates.phpManagedIni(p, PhpSettings(memoryLimit = "512M", timezone = "Europe/Amsterdam"), "/sdcard/htdocs", "/r/run/mysqld.sock")
        assertTrue(ini.contains("memory_limit = 512M"))
        assertTrue(ini.contains("date.timezone = \"Europe/Amsterdam\""))
        assertTrue(ini.contains("open_basedir = \"/sdcard/htdocs:/r/tmp\""))
        val open = ConfigTemplates.phpManagedIni(p, PhpSettings(restrictToDocRoot = false), "/x", "/r/run/mysqld.sock")
        assertFalse(open.contains("open_basedir"))
    }

    /**
     * Regression (device report): php-fpm died with "Unable to create opcache lock file in
     * /data/data/com.termux/files/usr/tmp". Every directive whose compiled-in default points into
     * the Termux prefix must be set in the managed ini, which is rewritten on every start.
     */
    @Test fun managedIniOverridesAllCompiledInTermuxPaths() {
        val ini = ConfigTemplates.phpManagedIni(p, PhpSettings(), "/sdcard/htdocs", "/r/run/mysqld.sock")
        mapOf(
            "opcache.lockfile_path" to "\"/r/tmp\"",
            "sys_temp_dir" to "\"/r/tmp\"",
            "upload_tmp_dir" to "\"/r/tmp\"",
            "session.save_path" to "\"/r/tmp/sessions\"",
            "extension_dir" to "\"/r/usr/lib/php\"",
            "include_path" to "\".\"",
            "mysqli.default_socket" to "\"/r/run/mysqld.sock\"",
            "pdo_mysql.default_socket" to "\"/r/run/mysqld.sock\"",
            "openssl.cafile" to "\"/r/usr/etc/tls/cert.pem\"",
            "curl.cainfo" to "\"/r/usr/etc/tls/cert.pem\"",
        ).forEach { (k, v) -> assertTrue("missing $k = $v", ini.lines().contains("$k = $v")) }
    }

    @Test fun managedIniLoadsEnabledExtensionsOnly() {
        val on = ConfigTemplates.phpManagedIni(p, PhpSettings(), "/d", "/s", extensions = listOf("gd", "sodium"))
        assertTrue(on.lines().contains("extension=gd"))
        assertTrue(on.lines().contains("extension=sodium"))
        val off = ConfigTemplates.phpManagedIni(p, PhpSettings(), "/d", "/s", extensions = emptyList())
        assertFalse(off.contains("extension="))
        // Names are written into the ini: anything but a plain identifier is dropped.
        val evil = ConfigTemplates.phpManagedIni(p, PhpSettings(), "/d", "/s", extensions = listOf("gd\nopen_basedir=", "../x"))
        assertFalse(evil.contains("extension="))
    }

    @Test fun noTemplateReferencesTheTermuxPrefix() {
        listOf(
            ConfigTemplates.nginxMain(p), ConfigTemplates.nginxSite(p, site), ConfigTemplates.apacheMain(p),
            ConfigTemplates.apacheSite(site), ConfigTemplates.lighttpdMain(p), ConfigTemplates.lighttpdSite(site),
            ConfigTemplates.phpIni(p), ConfigTemplates.phpFpmMain(p, "/r/run/php-fpm.sock"), ConfigTemplates.mariadbMain(),
        ).forEach { assertFalse(it.lines().filterNot { l -> l.trimStart().startsWith(";") }.joinToString().contains("com.termux")) }
        assertTrue(ConfigTemplates.nginxMain(p).contains("lock_file /r/run/nginx.lock;"))
    }

    @Test fun fpmPoolIsSmallAndForeground() {
        val c = ConfigTemplates.phpFpmMain(p, "/r/run/php-fpm.sock")
        assertTrue(c.contains("daemonize = no"))
        assertTrue(c.contains("pm = ondemand"))
        assertTrue(c.contains("listen = /r/run/php-fpm.sock"))
    }

    /**
     * Writes every template with real paths to the directory given by the system
     * property `phpserver.renderDir`. scripts/validate_configs.sh uses this to
     * run the real nginx/apache/lighttpd/php-fpm config checkers on the host.
     */
    @Test fun renderForHostValidation() {
        val dir = System.getProperty("phpserver.renderDir") ?: return
        val root = File(dir).apply { mkdirs() }
        val paths = ConfigTemplates.Paths(
            prefix = "@PREFIX@", conf = "$root/conf", logs = "$root/logs", run = "$root/run", tmp = "$root/tmp",
        )
        // phpMyAdmin: installed through the app's own code path when the release zip is provided.
        val pmaDir = File(root, "apps/phpmyadmin")
        val pmaZip = System.getProperty("phpserver.pmaZip")?.let(::File)
        val mount = if (pmaZip != null) {
            nl.tippie.phpserver.core.apps.PhpMyAdminPackage.extract(pmaZip, pmaDir)
            nl.tippie.phpserver.core.apps.PhpMyAdminPackage.configure(
                pmaDir, nl.tippie.phpserver.core.apps.PhpMyAdminRelease.VERSION, "$root/run/mysqld.sock", File(root, "tmp/phpmyadmin"),
            )
            ConfigTemplates.AppMount("phpmyadmin", pmaDir.path, "$root/run/php-fpm-pma.sock")
        } else null
        val s = ConfigTemplates.Site(18080, "127.0.0.1", "$root/htdocs", true, "$root/run/php-fpm.sock", "64M", mount)
        fun w(rel: String, text: String) = File(root, rel).apply { parentFile!!.mkdirs(); writeText(text) }
        w("conf/nginx/nginx.conf", ConfigTemplates.nginxMain(paths))
        w("conf/nginx/managed/default-site.conf", ConfigTemplates.nginxSite(paths, s))
        File(root, "conf/nginx/conf.d").mkdirs()
        w("conf/php/fpm.d/00-readme.conf", "; generated pools\n")
        mount?.let { w("conf/php/fpm.d/phpmyadmin.conf", ConfigTemplates.phpMyAdminPool(paths, it)) }
        w("conf/apache/httpd.conf", ConfigTemplates.apacheMain(paths))
        w("conf/apache/managed/default-site.conf", ConfigTemplates.apacheSite(s.copy(port = 18081)))
        File(root, "conf/apache/conf.d").mkdirs()
        w("conf/lighttpd/lighttpd.conf", ConfigTemplates.lighttpdMain(paths))
        w("conf/lighttpd/managed.conf", ConfigTemplates.lighttpdSite(s.copy(port = 18082)))
        w("conf/php/php.ini", ConfigTemplates.phpIni(paths))
        w("conf/php/php-fpm.conf", ConfigTemplates.phpFpmMain(paths, "$root/run/php-fpm.sock"))
        w("conf/php/conf.d/99-phpserver.ini", ConfigTemplates.phpManagedIni(paths, PhpSettings(), "$root/htdocs", "$root/run/mysqld.sock", extensions = listOf("gd")))
        w("conf/mariadb/my.cnf", ConfigTemplates.mariadbMain())
    }

    private fun assertBalanced(text: String, open: Char, close: Char) {
        val noComments = text.lines().joinToString("\n") { it.substringBefore('#') }
        assertTrue("unbalanced $open$close", noComments.count { it == open } == noComments.count { it == close })
    }
}
