package nl.tippie.phpserver.core.security

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nl.tippie.phpserver.core.AppPaths
import nl.tippie.phpserver.core.config.ServerSettings
import java.io.File

enum class Risk { OK, INFO, WARNING, CRITICAL }

data class SecurityItem(val title: String, val risk: Risk, val detail: String, val fix: String? = null)

/**
 * Evaluates the current configuration against common mistakes when serving
 * from a phone. Reads real config files so manual edits are taken into account.
 */
class SecurityChecklist(
    private val paths: AppPaths,
    private val secrets: SecretStore,
    private val phpMyAdmin: nl.tippie.phpserver.core.apps.PhpMyAdmin,
) {

    suspend fun evaluate(s: ServerSettings): List<SecurityItem> = withContext(Dispatchers.IO) {
        val items = mutableListOf<SecurityItem>()
        val conf = { rel: String -> File(paths.confDir, rel).takeIf { it.isFile }?.readText().orEmpty() }
        val confDir = { rel: String ->
            File(paths.confDir, rel).listFiles { f -> f.isFile }?.joinToString("\n") { it.readText() }.orEmpty()
        }

        items += if (s.webLanAccess) SecurityItem(
            "Web server visible on your network", Risk.INFO,
            "Any device on the same Wi-Fi can open your sites on port ${s.port(s.webServer)}.",
            "Turn off LAN access when you only test on this device; avoid public/guest Wi-Fi.",
        ) else SecurityItem("Web server limited to this device", Risk.OK, "Listening on 127.0.0.1 only.")

        items += if (s.dbLanAccess) SecurityItem(
            "Database exposed to the network", Risk.CRITICAL,
            "MariaDB accepts connections from other devices on port ${s.port(nl.tippie.phpserver.core.server.ServiceId.MARIADB)}.",
            "Disable LAN access for MariaDB unless you need a remote SQL client.",
        ) else SecurityItem("Database only reachable locally", Risk.OK, "MariaDB listens on 127.0.0.1 and a unix socket.")

        val rootSecret = runCatching { secrets.get(SecretStore.MARIADB_ROOT_PASSWORD) }
        items += if (rootSecret.isFailure) SecurityItem(
            "Database password unreadable", Risk.CRITICAL,
            "The stored MariaDB root password cannot be decrypted, so the app cannot manage the database.",
            "Reinstalling the app resets the database. Export your databases with phpMyAdmin first if it still works.",
        ) else if (rootSecret.getOrNull() != null) SecurityItem(
            "No default database credentials", Risk.OK,
            "root uses a random 24-character password stored encrypted (Android Keystore); no anonymous accounts.",
        ) else SecurityItem("Database not initialised yet", Risk.INFO, "A random root password is generated on first start.")

        items += when {
            s.php.displayErrors && s.webLanAccess -> SecurityItem(
                "PHP errors shown to visitors", Risk.WARNING,
                "display_errors is on while the server is reachable from the network; errors can leak paths and queries.",
                "Turn off display_errors in PHP settings (errors are still written to php-error.log).",
            )
            s.php.displayErrors -> SecurityItem("PHP errors shown in the browser", Risk.INFO, "Fine for local development.")
            else -> SecurityItem("PHP errors hidden from visitors", Risk.OK, "Errors go to php-error.log.")
        }

        items += if (s.php.restrictToDocRoot) SecurityItem(
            "PHP restricted to the document root", Risk.OK, "open_basedir prevents scripts from reading app internals.",
        ) else SecurityItem(
            "PHP can read all app files", Risk.WARNING,
            "Without open_basedir, any PHP script can read the server configuration, database files and credentials.",
            "Enable \"Restrict PHP to the document root\" in PHP settings.",
        )

        val listing = Regex("""(?m)^\s*autoindex\s+on""").containsMatchIn(conf("nginx/nginx.conf") + confDir("nginx/conf.d")) ||
            Regex("""(?m)^\s*Options\s+.*(\+|\s)Indexes""").containsMatchIn(conf("apache/httpd.conf")) ||
            Regex("""dir-listing\.activate\s*=\s*"enable"""").containsMatchIn(conf("lighttpd/lighttpd.conf"))
        items += if (listing) SecurityItem(
            "Directory listing enabled", Risk.WARNING, "Visitors can browse folders without an index file.",
            "Remove 'autoindex on' / 'Options Indexes' / dir-listing from the configuration.",
        ) else SecurityItem("Directory listing disabled", Risk.OK, "Folders without an index file return 403/404.")

        val root = File(s.documentRoot)
        val infoFiles = root.listFiles { f -> f.isFile && f.name.lowercase() in setOf("phpinfo.php", "info.php", "test.php") }
            ?.map { it.name }.orEmpty()
        items += if (infoFiles.isNotEmpty()) SecurityItem(
            "Diagnostic scripts in the document root", Risk.WARNING,
            "${infoFiles.joinToString()} may expose phpinfo() output (paths, versions, environment).",
            "Delete them when you are done testing.",
        ) else SecurityItem("No phpinfo/test scripts found", Risk.OK, "Checked the top level of the document root.")

        if (phpMyAdmin.isInstalled()) {
            items += if (s.webLanAccess) SecurityItem(
                "phpMyAdmin reachable from the network", Risk.WARNING,
                "Anyone on your Wi-Fi can open /${s.phpMyAdminPath}/ and try to log in to the database.",
                "Use a less guessable URL path in the phpMyAdmin screen, or turn off LAN access when not needed.",
            ) else SecurityItem("phpMyAdmin local only", Risk.OK, "Served at /${s.phpMyAdminPath}/ on this device only.")
        }

        items += SecurityItem(
            "Hidden files blocked", Risk.OK,
            "Generated configurations deny .htaccess, .git and .env files.",
        )

        items += SecurityItem(
            "File uploads", Risk.INFO,
            "PHP accepts uploads up to ${s.php.uploadMaxFilesize}. Upload folders inside the document root can run uploaded .php files.",
            "Validate uploads in your application and store them outside the document root where possible.",
        )

        items += SecurityItem(
            "No HTTPS", Risk.INFO,
            "Traffic between devices is unencrypted. HTTPS support is not implemented yet.",
            "Do not send real passwords over untrusted networks.",
        )

        items += SecurityItem(
            "Internet exposure", Risk.INFO,
            "The app never opens ports on your router. Exposing a phone server to the internet (port forwarding, tunnels) " +
                "makes every weakness above remotely exploitable.",
            "Only expose it with strong passwords, display_errors off, no database LAN access and up-to-date apps.",
        )
        items.sortedByDescending { it.risk.ordinal }
    }
}
