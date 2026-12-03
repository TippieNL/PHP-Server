package nl.tippie.phpserver.core.config

import nl.tippie.phpserver.core.server.ServiceId
import java.util.TimeZone

enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class PhpSettings(
    val memoryLimit: String = "256M",
    val uploadMaxFilesize: String = "64M",
    val postMaxSize: String = "64M",
    val maxExecutionTime: Int = 60,
    val timezone: String = TimeZone.getDefault().id,
    val displayErrors: Boolean = true,
    /** open_basedir = document root + temp: stops site code from reading app internals. */
    val restrictToDocRoot: Boolean = true,
)

data class ServerSettings(
    val setupCompleted: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val documentRoot: String = "",
    /** Web server used by "Start all" and the dashboard links. */
    val webServer: ServiceId = ServiceId.NGINX,
    /** Services started by "Start all". */
    val enabledServices: Set<ServiceId> = setOf(ServiceId.NGINX, ServiceId.PHP_FPM, ServiceId.MARIADB),
    val ports: Map<ServiceId, Int> = ServiceId.entries.mapNotNull { s -> s.defaultPort?.let { s to it } }.toMap(),
    /** Web servers listen on all interfaces (LAN reachable) instead of loopback only. */
    val webLanAccess: Boolean = true,
    /** MariaDB listens on all interfaces. Off by default: databases should not face the network. */
    val dbLanAccess: Boolean = false,
    val php: PhpSettings = PhpSettings(),
    val autoRestart: Boolean = true,
    val startOnLaunch: Boolean = false,
    val startOnBoot: Boolean = false,
    val wifiLock: Boolean = true,
    val wakeLock: Boolean = false,
    val logMaxSizeMb: Int = 5,
    /** Bundled loadable PHP extensions the user switched off (new extensions default to on). */
    val phpDisabledExtensions: Set<String> = emptySet(),
    /** URL path phpMyAdmin is served at, without slashes. */
    val phpMyAdminPath: String = "phpmyadmin",
) {
    fun port(id: ServiceId): Int = ports[id] ?: id.defaultPort ?: 0
}

object Validators {
    private const val FORBIDDEN_PATH_CHARS = "\"'\\\n\r{};\$`"
    private val sizeRegex = Regex("^\\d+[KMG]?$")

    fun port(value: Int): String? = when {
        value !in 1..65535 -> "Port must be between 1 and 65535"
        value < 1024 -> "Ports below 1024 require root on Android; use 1024 or higher"
        else -> null
    }

    fun phpSize(value: String): String? =
        if (value == "-1" || sizeRegex.matches(value.trim().uppercase())) null else "Use a size like 128M, 1G or -1"

    fun timezone(value: String): String? =
        if (value in TimeZone.getAvailableIDs()) null else "Unknown timezone (e.g. Europe/Amsterdam)"

    private val urlPathRegex = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$")

    /** Single URL path segment, e.g. "phpmyadmin" (used inside generated server configs). */
    fun urlPath(value: String): String? =
        if (urlPathRegex.matches(value)) null else "Use 1–64 letters, digits, '-' or '_' (no slashes)"

    /** Rejects relative paths and anything inside protected system areas. */
    fun documentRoot(value: String): String? = when {
        value.isBlank() -> "Document root is required"
        !value.startsWith("/") -> "Use an absolute path"
        value.split('/').any { it == ".." } -> "Path must not contain '..'"
        // These would break out of quoted strings in generated server configs.
        value.any { it in FORBIDDEN_PATH_CHARS } -> "Path contains characters that are not allowed: \" ' \\ { } ; \$ `"
        listOf("/system", "/proc", "/sys", "/dev", "/vendor", "/apex").any { value == it || value.startsWith("$it/") } ->
            "System directories cannot be used as document root"
        else -> null
    }
}
