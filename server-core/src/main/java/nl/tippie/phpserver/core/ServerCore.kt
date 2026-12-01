package nl.tippie.phpserver.core

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import nl.tippie.phpserver.core.apps.PhpMyAdmin
import nl.tippie.phpserver.core.config.ConfigFileManager
import nl.tippie.phpserver.core.config.SettingsRepository
import nl.tippie.phpserver.core.database.DatabaseService
import nl.tippie.phpserver.core.database.SqlHistory
import nl.tippie.phpserver.core.diagnostics.Diagnostics
import nl.tippie.phpserver.core.logs.AppLog
import nl.tippie.phpserver.core.logs.LogRepository
import nl.tippie.phpserver.core.runtime.RuntimeEnvironment
import nl.tippie.phpserver.core.runtime.RuntimeInstaller
import nl.tippie.phpserver.core.security.SecretStore
import nl.tippie.phpserver.core.security.SecurityChecklist
import nl.tippie.phpserver.core.server.ApacheComponent
import nl.tippie.phpserver.core.server.ComponentContext
import nl.tippie.phpserver.core.server.LighttpdComponent
import nl.tippie.phpserver.core.server.MariaDbClient
import nl.tippie.phpserver.core.server.MariaDbComponent
import nl.tippie.phpserver.core.server.NginxComponent
import nl.tippie.phpserver.core.server.PhpCli
import nl.tippie.phpserver.core.server.PhpFpmComponent
import nl.tippie.phpserver.core.server.ServerEvent
import nl.tippie.phpserver.core.server.ServerManager
import nl.tippie.phpserver.core.system.DeviceStatsProvider
import nl.tippie.phpserver.core.system.NetworkInfoProvider

/**
 * Manual dependency container for the server layer. One instance per app
 * process (created by the Application). Kept DI-framework free on purpose: the
 * graph is small and this avoids annotation processing in the build.
 */
class ServerCore(context: Context) {
    private val app = context.applicationContext

    /** Outlives screens and the service; server lifecycles run here. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val paths = AppPaths(app).also { it.ensureBaseDirs() }
    val log = AppLog(paths.logFile(LogRepository.APP_LOG))
    val settings = SettingsRepository(app, paths.defaultInternalDocRoot.absolutePath)
    val secrets = SecretStore(app)
    val installer = RuntimeInstaller(app, paths, log)
    val environment = RuntimeEnvironment(paths, installer)
    val configs = ConfigFileManager(paths.confDir, paths.configBackupDir, log)
    val logs = LogRepository(paths)
    val deviceStats = DeviceStatsProvider(app)
    val network = NetworkInfoProvider(app)

    private val events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val phpMyAdmin = PhpMyAdmin(paths, log, scope)
    private val componentContext =
        ComponentContext(paths, installer, environment, configs, settings, secrets, log, scope, events, phpMyAdmin)

    private val phpFpm = PhpFpmComponent(componentContext)
    private val mariadb = MariaDbComponent(componentContext)

    val servers = ServerManager(
        componentContext,
        NginxComponent(componentContext),
        ApacheComponent(componentContext),
        LighttpdComponent(componentContext),
        phpFpm,
        mariadb,
    )
    val php = PhpCli(componentContext, phpFpm)
    val database = MariaDbClient(componentContext, mariadb)
    val databases = DatabaseService(database, java.io.File(paths.filesDir, "backups/db"), paths.tmpDir)
    val sqlHistory = SqlHistory(java.io.File(paths.filesDir, "sql-history.json"))
    val diagnostics = Diagnostics(installer, settings, servers, php, database, network, secrets, phpMyAdmin)
    val security = SecurityChecklist(paths, secrets, phpMyAdmin)

    init {
        scope.launch { installer.state.collect { servers.refreshInstallState() } }
        scope.launch { installer.ensureInstalled() }
    }
}
