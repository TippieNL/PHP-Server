package nl.tippie.phpserver.core.config

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import nl.tippie.phpserver.core.server.ServiceId

private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(name = "server_settings")

class SettingsRepository(context: Context, private val defaultDocRoot: String) {
    private val store = context.applicationContext.settingsStore

    val settings: Flow<ServerSettings> = store.data.map { it.toSettings() }

    suspend fun current(): ServerSettings = settings.first()

    suspend fun update(transform: (ServerSettings) -> ServerSettings) {
        store.edit { prefs -> prefs.write(transform(prefs.toSettings())) }
    }

    private fun Preferences.toSettings(): ServerSettings {
        val d = ServerSettings()
        val php = PhpSettings()
        return ServerSettings(
            setupCompleted = this[K.setup] ?: false,
            themeMode = runCatching { ThemeMode.valueOf(this[K.theme] ?: "") }.getOrDefault(d.themeMode),
            dynamicColor = this[K.dynamic] ?: d.dynamicColor,
            documentRoot = this[K.docRoot] ?: defaultDocRoot,
            webServer = ServiceId.fromName(this[K.webServer]) ?: d.webServer,
            enabledServices = this[K.enabled]?.mapNotNull(ServiceId::fromName)?.toSet() ?: d.enabledServices,
            ports = ServiceId.entries.mapNotNull { s ->
                val p = this[intPreferencesKey("port_${s.name}")] ?: s.defaultPort
                p?.let { s to it }
            }.toMap(),
            webLanAccess = this[K.webLan] ?: d.webLanAccess,
            dbLanAccess = this[K.dbLan] ?: d.dbLanAccess,
            php = PhpSettings(
                memoryLimit = this[K.phpMem] ?: php.memoryLimit,
                uploadMaxFilesize = this[K.phpUpload] ?: php.uploadMaxFilesize,
                postMaxSize = this[K.phpPost] ?: php.postMaxSize,
                maxExecutionTime = this[K.phpExec] ?: php.maxExecutionTime,
                timezone = this[K.phpTz] ?: php.timezone,
                displayErrors = this[K.phpDisplay] ?: php.displayErrors,
                restrictToDocRoot = this[K.phpBasedir] ?: php.restrictToDocRoot,
            ),
            autoRestart = this[K.autoRestart] ?: d.autoRestart,
            startOnLaunch = this[K.startLaunch] ?: d.startOnLaunch,
            startOnBoot = this[K.startBoot] ?: d.startOnBoot,
            wifiLock = this[K.wifiLock] ?: d.wifiLock,
            wakeLock = this[K.wakeLock] ?: d.wakeLock,
            logMaxSizeMb = this[K.logMax] ?: d.logMaxSizeMb,
            phpMyAdminPath = this[K.pmaPath] ?: d.phpMyAdminPath,
            phpDisabledExtensions = this[K.phpExtOff] ?: d.phpDisabledExtensions,
        )
    }

    private fun MutablePreferences.write(s: ServerSettings) {
        this[K.setup] = s.setupCompleted
        this[K.theme] = s.themeMode.name
        this[K.dynamic] = s.dynamicColor
        this[K.docRoot] = s.documentRoot
        this[K.webServer] = s.webServer.name
        this[K.enabled] = s.enabledServices.map { it.name }.toSet()
        s.ports.forEach { (id, port) -> this[intPreferencesKey("port_${id.name}")] = port }
        this[K.webLan] = s.webLanAccess
        this[K.dbLan] = s.dbLanAccess
        this[K.phpMem] = s.php.memoryLimit
        this[K.phpUpload] = s.php.uploadMaxFilesize
        this[K.phpPost] = s.php.postMaxSize
        this[K.phpExec] = s.php.maxExecutionTime
        this[K.phpTz] = s.php.timezone
        this[K.phpDisplay] = s.php.displayErrors
        this[K.phpBasedir] = s.php.restrictToDocRoot
        this[K.autoRestart] = s.autoRestart
        this[K.startLaunch] = s.startOnLaunch
        this[K.startBoot] = s.startOnBoot
        this[K.wifiLock] = s.wifiLock
        this[K.wakeLock] = s.wakeLock
        this[K.logMax] = s.logMaxSizeMb
        this[K.pmaPath] = s.phpMyAdminPath
        this[K.phpExtOff] = s.phpDisabledExtensions
    }

    private object K {
        val setup = booleanPreferencesKey("setup_completed")
        val theme = stringPreferencesKey("theme_mode")
        val dynamic = booleanPreferencesKey("dynamic_color")
        val docRoot = stringPreferencesKey("document_root")
        val webServer = stringPreferencesKey("web_server")
        val enabled = stringSetPreferencesKey("enabled_services")
        val webLan = booleanPreferencesKey("web_lan_access")
        val dbLan = booleanPreferencesKey("db_lan_access")
        val phpMem = stringPreferencesKey("php_memory_limit")
        val phpUpload = stringPreferencesKey("php_upload_max")
        val phpPost = stringPreferencesKey("php_post_max")
        val phpExec = intPreferencesKey("php_max_exec")
        val phpTz = stringPreferencesKey("php_timezone")
        val phpDisplay = booleanPreferencesKey("php_display_errors")
        val phpBasedir = booleanPreferencesKey("php_open_basedir")
        val autoRestart = booleanPreferencesKey("auto_restart")
        val startLaunch = booleanPreferencesKey("start_on_launch")
        val startBoot = booleanPreferencesKey("start_on_boot")
        val wifiLock = booleanPreferencesKey("wifi_lock")
        val wakeLock = booleanPreferencesKey("wake_lock")
        val logMax = intPreferencesKey("log_max_mb")
        val pmaPath = stringPreferencesKey("phpmyadmin_path")
        val phpExtOff = stringSetPreferencesKey("php_disabled_extensions")
    }
}
