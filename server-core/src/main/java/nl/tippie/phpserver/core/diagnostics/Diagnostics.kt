package nl.tippie.phpserver.core.diagnostics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flow
import nl.tippie.phpserver.core.apps.PhpMyAdmin
import nl.tippie.phpserver.core.config.SettingsRepository
import nl.tippie.phpserver.core.net.PortProbe
import nl.tippie.phpserver.core.runtime.RuntimeInstaller
import nl.tippie.phpserver.core.runtime.RuntimeState
import nl.tippie.phpserver.core.security.SecretStore
import nl.tippie.phpserver.core.server.DocumentRoots
import nl.tippie.phpserver.core.server.MariaDbClient
import nl.tippie.phpserver.core.server.PhpCli
import nl.tippie.phpserver.core.server.ServerManager
import nl.tippie.phpserver.core.server.ServiceId
import nl.tippie.phpserver.core.system.NetworkInfoProvider
import java.io.File
import java.security.SecureRandom

enum class CheckStatus { PASS, WARN, FAIL, SKIPPED }

data class CheckResult(
    val name: String,
    val status: CheckStatus,
    val detail: String,
    val suggestion: String? = null,
)

/**
 * End-to-end checks that exercise the real stack: processes, sockets, HTTP and
 * SQL. Results distinguish localhost, LAN and internet reachability explicitly —
 * a localhost success is never reported as network or public availability.
 */
class Diagnostics(
    private val installer: RuntimeInstaller,
    private val settings: SettingsRepository,
    private val manager: ServerManager,
    private val php: PhpCli,
    private val db: MariaDbClient,
    private val network: NetworkInfoProvider,
    private val secrets: SecretStore,
    private val phpMyAdmin: PhpMyAdmin,
) {
    fun run(): Flow<CheckResult> = flow {
        val s = settings.current()
        val rt = installer.state.value
        if (rt !is RuntimeState.Ready) {
            emit(CheckResult("Runtime", CheckStatus.FAIL, "Server runtimes are not installed.", "Install them in Settings."))
            return@flow
        }
        emit(CheckResult("Runtime", CheckStatus.PASS, "${rt.manifest.packages.size} packages (${rt.manifest.abi})"))

        val web = s.webServer
        val port = s.port(web)
        val webRunning = manager.component(web).status.value.isRunning
        emit(
            if (webRunning) CheckResult("${web.displayName} process", CheckStatus.PASS, "Running")
            else CheckResult("${web.displayName} process", CheckStatus.FAIL, "Not running", "Start ${web.displayName} first.")
        )

        val listening = PortProbe.isListening("127.0.0.1", port)
        emit(
            if (listening) CheckResult("Port $port", CheckStatus.PASS, "Accepting connections on 127.0.0.1:$port")
            else CheckResult("Port $port", CheckStatus.FAIL, "Nothing is listening on port $port")
        )

        val docRoot = DocumentRoots.inspect(s.documentRoot)
        val local = PortProbe.httpGet("http://127.0.0.1:$port/")
        val localServer = local.server?.let { " from $it" } ?: ""
        emit(
            when {
                local.code == null -> CheckResult("Localhost HTTP", CheckStatus.FAIL, local.error ?: "No response")
                local.code == 404 && docRoot.missingIndex -> CheckResult(
                    "Localhost HTTP", CheckStatus.WARN,
                    "HTTP 404$localServer: ${s.documentRoot} has no index.php or index.html, so the site root " +
                        "(\"/\") has nothing to show. Files are still served at their own paths.",
                    "Add an index.php/index.html, or use \"Create starter page\" on the dashboard.",
                )
                local.code == 403 || local.code == 404 -> CheckResult(
                    "Localhost HTTP", CheckStatus.WARN, "HTTP ${local.code}$localServer for \"/\"",
                    if (!docRoot.readable) "The server cannot read ${s.documentRoot}. Check storage permissions."
                    else "Check the document root and the web server's error log.",
                )
                local.code >= 500 -> CheckResult(
                    "Localhost HTTP", CheckStatus.WARN, "HTTP ${local.code}$localServer",
                    "The server answered with an error; check its error log and PHP-FPM.",
                )
                else -> CheckResult("Localhost HTTP", CheckStatus.PASS, "HTTP ${local.code}$localServer")
            }
        )

        val net = network.current()
        val lanIp = net.primaryAddress
        emit(
            when {
                !s.webLanAccess -> CheckResult(
                    "LAN access", CheckStatus.WARN, "Disabled: the web server only listens on 127.0.0.1.",
                    "Enable \"Allow LAN access\" in Settings to reach it from other devices.",
                )
                lanIp == null -> CheckResult(
                    "LAN access", CheckStatus.WARN, "No Wi-Fi/Ethernet/hotspot IPv4 address found.",
                    "Connect to a Wi-Fi network or enable the hotspot.",
                )
                else -> {
                    val lan = PortProbe.httpGet("http://$lanIp:$port/")
                    when {
                        lan.code == null -> CheckResult("LAN access", CheckStatus.FAIL, "http://$lanIp:$port: ${lan.error}")
                        // A different answer than on localhost means another process/device holds the address.
                        lan.server != local.server || lan.code != local.code -> CheckResult(
                            "LAN access", CheckStatus.WARN,
                            "http://$lanIp:$port answered HTTP ${lan.code} from ${lan.server ?: "an unknown server"}, " +
                                "but localhost answered HTTP ${local.code} from ${local.server ?: "an unknown server"}.",
                            "Another server may be using this address. Stop other server apps (KSWEB, Termux) and retry.",
                        )
                        else -> CheckResult(
                            "LAN access", CheckStatus.PASS,
                            "http://$lanIp:$port is answered by the same server as localhost (HTTP ${lan.code}).",
                            "Other devices can still be blocked by Wi-Fi client isolation or guest networks; " +
                                "open the URL from another device to confirm.",
                        )
                    }
                }
            }
        )

        emit(
            CheckResult(
                "Internet access", CheckStatus.SKIPPED,
                "Not tested. Public access needs router port forwarding and a public (non-CGNAT) IP; " +
                    "mobile networks almost never allow it.",
            )
        )

        // PHP ---------------------------------------------------------------
        if (!php.isInstalled()) {
            emit(CheckResult("PHP", CheckStatus.SKIPPED, "PHP is not bundled in this build."))
        } else {
            val v = php.version()
            emit(
                if (v.ok) CheckResult("PHP execution", CheckStatus.PASS, "PHP ${v.output.trim()} (CLI)")
                else CheckResult("PHP execution", CheckStatus.FAIL, v.output.take(500).ifBlank { "exit ${v.exitCode}" })
            )
            val wanted = manager.phpFpm.enabledExtensions(s)
            if (wanted.isNotEmpty()) {
                val m = php.modules()
                val loaded = m.output.lines().map { it.trim().lowercase() }.toSet()
                val missing = wanted.filterNot { it.lowercase() in loaded }
                emit(
                    if (m.ok && missing.isEmpty()) CheckResult("PHP extensions", CheckStatus.PASS, "Loaded: ${wanted.joinToString()}")
                    else CheckResult(
                        "PHP extensions", CheckStatus.FAIL,
                        "Not loaded: ${missing.joinToString().ifEmpty { wanted.joinToString() }}. " +
                            m.output.lines().filter { it.contains("Warning") || it.contains("Unable") }.joinToString(" ").take(400),
                        "Reinstall the runtimes in Settings; if it persists, switch the extension off in PHP-FPM › Extensions.",
                    )
                )
            }
            emit(phpThroughWebServer(s.documentRoot, port, listening))
        }

        // phpMyAdmin ---------------------------------------------------------
        if (phpMyAdmin.isInstalled()) {
            val path = s.phpMyAdminPath
            emit(
                if (!listening) CheckResult("phpMyAdmin", CheckStatus.SKIPPED, "Web server is not listening.")
                else {
                    val r = PortProbe.httpGet("http://127.0.0.1:$port/$path/")
                    when {
                        r.code == 200 && r.bodySnippet.contains("phpMyAdmin", ignoreCase = true) ->
                            CheckResult("phpMyAdmin", CheckStatus.PASS, "Login page served at /$path/")
                        r.code == 502 || r.code == 503 -> CheckResult(
                            "phpMyAdmin", CheckStatus.FAIL, "HTTP ${r.code}: its PHP pool is not reachable.",
                            "Restart PHP-FPM so it picks up the phpMyAdmin pool.",
                        )
                        r.code == 404 -> CheckResult(
                            "phpMyAdmin", CheckStatus.FAIL, "HTTP 404 at /$path/.",
                            "Restart the web server so it picks up the /$path mapping.",
                        )
                        else -> CheckResult("phpMyAdmin", CheckStatus.FAIL,
                            "HTTP ${r.code ?: "-"} ${r.error ?: r.bodySnippet.take(200)}")
                    }
                }
            )
        }

        // Database -----------------------------------------------------------
        val dbStatus = manager.component(ServiceId.MARIADB).status.value
        if (!manager.mariadb.isInstalled()) {
            emit(CheckResult("Database", CheckStatus.SKIPPED, "MariaDB is not bundled in this build."))
        } else if (!dbStatus.isRunning) {
            emit(CheckResult("Database", CheckStatus.SKIPPED, "MariaDB is not running."))
        } else {
            val ping = db.ping()
            emit(
                if (ping.ok) CheckResult("Database server", CheckStatus.PASS, ping.output.trim())
                else CheckResult("Database server", CheckStatus.FAIL, ping.output.take(500))
            )
            if (php.isInstalled()) {
                val r = php.run(
                    listOf("-r", "\$m=@new mysqli('localhost','root',getenv('PHPSERVER_DB_PW'));" +
                        "echo \$m->connect_errno ? 'ERR '.\$m->connect_error : 'OK '.\$m->server_info;"),
                    extraEnv = mapOf("PHPSERVER_DB_PW" to (runCatching { secrets.get(SecretStore.MARIADB_ROOT_PASSWORD) }.getOrNull() ?: "")),
                )
                emit(
                    if (r.output.startsWith("OK")) CheckResult("PHP → MariaDB", CheckStatus.PASS, "mysqli connected: ${r.output.removePrefix("OK ").trim()}")
                    else CheckResult("PHP → MariaDB", CheckStatus.FAIL, r.output.take(500), "Check that MariaDB runs and the socket path in php.ini.")
                )
            }
        }
    }.flowOn(Dispatchers.IO) // file and network I/O must never run on the caller's (main) thread

    /** Writes a throw-away script into the document root, requests it, and deletes it again. */
    private suspend fun phpThroughWebServer(docRoot: String, port: Int, listening: Boolean): CheckResult {
        if (!listening) return CheckResult("PHP via web server", CheckStatus.SKIPPED, "Web server is not listening.")
        val token = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val file = File(docRoot, "phpserver-diagnostic-$token.php")
        return try {
            file.writeText("<?php echo 'phpserver-ok:' . PHP_VERSION;")
            val r = PortProbe.httpGet("http://127.0.0.1:$port/${file.name}")
            when {
                r.bodySnippet.startsWith("phpserver-ok:") ->
                    CheckResult("PHP via web server", CheckStatus.PASS, "PHP ${r.bodySnippet.removePrefix("phpserver-ok:")} via FastCGI")
                r.bodySnippet.contains("<?php") -> CheckResult(
                    "PHP via web server", CheckStatus.FAIL, "PHP source was returned as plain text.",
                    "The web server is not passing .php files to PHP-FPM. Restore its default configuration.",
                )
                r.code == 502 || r.code == 503 -> CheckResult(
                    "PHP via web server", CheckStatus.FAIL, "HTTP ${r.code}: PHP-FPM not reachable.", "Start PHP-FPM.",
                )
                else -> CheckResult("PHP via web server", CheckStatus.FAIL, "HTTP ${r.code ?: "-"} ${r.error ?: r.bodySnippet.take(200)}")
            }
        } catch (e: Exception) {
            CheckResult(
                "PHP via web server", CheckStatus.FAIL, "Could not write a test file to the document root: ${e.message}",
                "Check storage permissions for $docRoot.",
            )
        } finally {
            file.delete()
        }
    }
}
