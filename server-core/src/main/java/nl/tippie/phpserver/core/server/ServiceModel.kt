package nl.tippie.phpserver.core.server

import nl.tippie.phpserver.core.ServerError

enum class ServiceKind { WEB, PHP, DATABASE }

/**
 * Every server component the app can manage.
 * [runtimeComponent] is the key in the runtime manifest that must be bundled.
 */
enum class ServiceId(
    val displayName: String,
    val kind: ServiceKind,
    val runtimeComponent: String,
    val defaultPort: Int?,
    val logFiles: List<String>,
) {
    NGINX("Nginx", ServiceKind.WEB, "nginx", 8080, listOf("nginx-error.log", "nginx-access.log")),
    APACHE("Apache HTTP Server", ServiceKind.WEB, "apache", 8080, listOf("apache-error.log", "apache-access.log")),
    LIGHTTPD("Lighttpd", ServiceKind.WEB, "lighttpd", 8080, listOf("lighttpd-error.log", "lighttpd-access.log")),
    PHP_FPM("PHP-FPM", ServiceKind.PHP, "php", null, listOf("php-fpm.log", "php-error.log")),
    MARIADB("MariaDB", ServiceKind.DATABASE, "mariadb", 3306, listOf("mariadb.log"));

    val configDirName: String get() = name.lowercase().replace('_', '-')

    companion object {
        val webServers = entries.filter { it.kind == ServiceKind.WEB }
        fun fromName(name: String?): ServiceId? = entries.firstOrNull { it.name == name }
    }
}

sealed interface ServiceState {
    /** The runtime for this component is not part of the installed bundle. */
    data object NotInstalled : ServiceState
    data object Stopped : ServiceState
    data object Starting : ServiceState
    data class Running(val pid: Int, val since: Long) : ServiceState
    data object Stopping : ServiceState
    /** Process died or failed to start. [restarting] is true while auto-recovery is pending. */
    data class Failed(val error: ServerError, val restarting: Boolean = false) : ServiceState
}

data class ServiceStatus(
    val id: ServiceId,
    val state: ServiceState,
    val port: Int? = null,
    val listenAddress: String? = null,
    val version: String? = null,
    val warning: String? = null,
) {
    val isRunning: Boolean get() = state is ServiceState.Running
    val isBusy: Boolean get() = state is ServiceState.Starting || state is ServiceState.Stopping
}

data class ConfigTestResult(val ok: Boolean, val output: String)

/** A configuration file exposed to the editor. [managed] files are regenerated from settings. */
data class ConfigFile(
    val label: String,
    val file: java.io.File,
    val language: ConfigLanguage,
    val managed: Boolean,
    val description: String,
)

enum class ConfigLanguage { NGINX, APACHE, LIGHTTPD, INI, SQL, PLAIN }
