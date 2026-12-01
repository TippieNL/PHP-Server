package nl.tippie.phpserver.core.server

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import nl.tippie.phpserver.core.ServerError
import nl.tippie.phpserver.core.ServerException

enum class OverallState { STOPPED, RUNNING, PARTIAL, ERROR, NOT_INSTALLED }

data class OverallStatus(
    val state: OverallState,
    val running: Int,
    val enabled: Int,
    val failed: List<ServiceId>,
    /** Earliest start time of a running service, for uptime display. */
    val runningSince: Long?,
)

/**
 * Orchestrates all components: start order, dependencies and port conflicts
 * between web servers. Lives as long as the app process (owned by ServerCore).
 */
class ServerManager(
    private val ctx: ComponentContext,
    val nginx: NginxComponent,
    val apache: ApacheComponent,
    val lighttpd: LighttpdComponent,
    val phpFpm: PhpFpmComponent,
    val mariadb: MariaDbComponent,
) {
    val components: Map<ServiceId, ServerComponent> = linkedMapOf(
        ServiceId.NGINX to nginx,
        ServiceId.APACHE to apache,
        ServiceId.LIGHTTPD to lighttpd,
        ServiceId.PHP_FPM to phpFpm,
        ServiceId.MARIADB to mariadb,
    )

    val events: SharedFlow<ServerEvent> get() = ctx.events

    val statuses: StateFlow<Map<ServiceId, ServiceStatus>> =
        combine(components.values.map { it.status }) { arr -> arr.associateBy { it.id } }
            .stateIn(ctx.scope, SharingStarted.Eagerly, components.mapValues { it.value.status.value })

    val overall: StateFlow<OverallStatus> = combine(statuses, ctx.settings.settings) { st, settings ->
        val installed = st.values.filter { it.state !is ServiceState.NotInstalled }
        val enabled = settings.enabledServices.filter { st[it]?.state !is ServiceState.NotInstalled }
        val running = st.values.filter { it.isRunning }
        val failed = st.values.filter { it.state is ServiceState.Failed }.map { it.id }
        val state = when {
            installed.isEmpty() -> OverallState.NOT_INSTALLED
            failed.isNotEmpty() -> OverallState.ERROR
            running.isEmpty() -> OverallState.STOPPED
            enabled.all { st[it]?.isRunning == true } -> OverallState.RUNNING
            else -> OverallState.PARTIAL
        }
        OverallStatus(
            state, running.size, enabled.size, failed,
            running.mapNotNull { (it.state as? ServiceState.Running)?.since }.minOrNull(),
        )
    }.stateIn(ctx.scope, SharingStarted.Eagerly, OverallStatus(OverallState.STOPPED, 0, 0, emptyList(), null))

    val anyRunningOrBusy: Flow<Boolean> =
        statuses.map { m -> m.values.any { it.isRunning || it.isBusy || (it.state as? ServiceState.Failed)?.restarting == true } }
            .distinctUntilChanged()

    fun component(id: ServiceId): ServerComponent = components.getValue(id)

    fun refreshInstallState() = components.values.forEach { it.refreshInstallState() }

    suspend fun start(id: ServiceId): Result<Unit> {
        if (id.kind == ServiceKind.WEB) {
            conflictFor(id)?.let { return Result.failure(ServerException(it)) }
            // Web servers forward PHP to PHP-FPM: start it first when available.
            if (phpFpm.isInstalled() && !phpFpm.status.value.isRunning) phpFpm.start()
        }
        return component(id).start()
    }

    suspend fun stop(id: ServiceId) = component(id).stop()

    suspend fun restart(id: ServiceId): Result<Unit> {
        if (id.kind == ServiceKind.WEB) conflictFor(id)?.let { return Result.failure(ServerException(it)) }
        return component(id).restart()
    }

    /** Starts the enabled services: database and PHP first, web servers last. */
    suspend fun startAll(): List<Pair<ServiceId, Result<Unit>>> {
        val settings = ctx.settings.current()
        val order = listOf(ServiceKind.DATABASE, ServiceKind.PHP, ServiceKind.WEB)
        return settings.enabledServices
            .filter { component(it).isInstalled() }
            .sortedBy { order.indexOf(it.kind) }
            .map { it to start(it) }
    }

    suspend fun stopAll() {
        val order = listOf(ServiceKind.WEB, ServiceKind.PHP, ServiceKind.DATABASE)
        components.values.sortedBy { order.indexOf(it.id.kind) }.forEach { it.stop() }
    }

    suspend fun restartAll(): List<Pair<ServiceId, Result<Unit>>> {
        val wasRunning = statuses.value.values.filter { it.isRunning }.map { it.id }.toSet()
        stopAll()
        val settings = ctx.settings.current()
        val targets = (settings.enabledServices + wasRunning).filter { component(it).isInstalled() }
        val order = listOf(ServiceKind.DATABASE, ServiceKind.PHP, ServiceKind.WEB)
        return targets.sortedBy { order.indexOf(it.kind) }.map { it to start(it) }
    }

    /**
     * Re-applies generated configuration to whatever is running: PHP-FPM first
     * (pools), then the web servers (mounts). Stopped servers pick it up on start.
     */
    suspend fun applyConfigChanges() {
        if (phpFpm.status.value.isRunning) phpFpm.restart()
        ServiceId.webServers.map(::component).filter { it.status.value.isRunning }.forEach { it.restart() }
    }

    /** Two of our own web servers on the same port is a configuration error, reported clearly. */
    private suspend fun conflictFor(id: ServiceId): ServerError? {
        val settings = ctx.settings.current()
        val port = settings.port(id)
        val other = ServiceId.webServers.firstOrNull { it != id && component(it).status.value.isRunning && settings.port(it) == port }
            ?: return null
        return ServerError(
            title = "Port $port is used by ${other.displayName}",
            message = "${other.displayName} is already running on port $port. Only one web server can use a port.",
            suggestion = "Stop ${other.displayName} first, or give ${id.displayName} a different port.",
        )
    }
}
