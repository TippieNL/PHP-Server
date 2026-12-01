package nl.tippie.phpserver.core.server

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import nl.tippie.phpserver.core.AppPaths
import nl.tippie.phpserver.core.apps.PhpMyAdmin
import nl.tippie.phpserver.core.ServerError
import nl.tippie.phpserver.core.config.ConfigFileManager
import nl.tippie.phpserver.core.config.ConfigTemplates
import nl.tippie.phpserver.core.config.SettingsRepository
import nl.tippie.phpserver.core.logs.AppLog
import nl.tippie.phpserver.core.runtime.RuntimeEnvironment
import nl.tippie.phpserver.core.runtime.RuntimeInstaller
import nl.tippie.phpserver.core.security.SecretStore

/**
 * Uniform contract for every managed server. The UI only ever talks to this
 * interface (through ServerManager); it never touches processes or files.
 */
interface ServerComponent {
    val id: ServiceId
    val status: StateFlow<ServiceStatus>

    fun isInstalled(): Boolean
    suspend fun start(): Result<Unit>
    suspend fun stop()
    suspend fun restart(): Result<Unit>
    suspend fun testConfiguration(): ConfigTestResult
    fun configFiles(): List<ConfigFile>

    /** Regenerates the default content of [file] (current content is backed up first). */
    suspend fun restoreDefault(file: ConfigFile)

    /** Re-evaluates install state after the runtime was (re)installed. */
    fun refreshInstallState()
}

sealed interface ServerEvent {
    data class UnexpectedExit(val id: ServiceId, val error: ServerError, val willRestart: Boolean) : ServerEvent
    data class StartFailed(val id: ServiceId, val error: ServerError) : ServerEvent
}

/** Shared dependencies handed to every component. */
class ComponentContext(
    val paths: AppPaths,
    val installer: RuntimeInstaller,
    val env: RuntimeEnvironment,
    val configs: ConfigFileManager,
    val settings: SettingsRepository,
    val secrets: SecretStore,
    val log: AppLog,
    val scope: CoroutineScope,
    val events: MutableSharedFlow<ServerEvent>,
    val phpMyAdmin: PhpMyAdmin,
) {
    val templatePaths: ConfigTemplates.Paths
        get() = ConfigTemplates.Paths(
            prefix = paths.prefix.absolutePath,
            conf = paths.confDir.absolutePath,
            logs = paths.logsDir.absolutePath,
            run = paths.runDir.absolutePath,
            tmp = paths.tmpDir.absolutePath,
        )
}
