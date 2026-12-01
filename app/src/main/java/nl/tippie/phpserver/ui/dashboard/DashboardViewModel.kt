package nl.tippie.phpserver.ui.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import nl.tippie.phpserver.AppContainer
import nl.tippie.phpserver.core.server.ServiceId
import nl.tippie.phpserver.core.server.ServiceState
import nl.tippie.phpserver.core.system.DeviceStats

sealed interface PublicIpState {
    data object Unknown : PublicIpState
    data object Loading : PublicIpState
    data class Known(val ip: String) : PublicIpState
    data class Failed(val reason: String) : PublicIpState
}

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardViewModel(private val c: AppContainer) : ViewModel() {
    private val core = c.core
    private val stop = SharingStarted.WhileSubscribed(5_000)

    val statuses = core.servers.statuses
    val overall = core.servers.overall
    val runtime = core.installer.state
    val settings = core.settings.settings.stateIn(viewModelScope, stop, null)
    val network = core.network.observe().stateIn(viewModelScope, stop, core.network.current())
    val events = core.servers.events

    /** Services Android killed in a previous session that are not running again yet. */
    val interrupted: StateFlow<Set<ServiceId>> = combine(c.session.interrupted, statuses) { lost, st ->
        lost.filter { st[it]?.isRunning != true }.toSet()
    }.stateIn(viewModelScope, stop, emptySet())
    val interruptedAt get() = c.session.interruptedAt

    /** Sampled only while the dashboard is visible. */
    val deviceStats: StateFlow<DeviceStats?> = core.settings.settings.flatMapLatest { s ->
        core.deviceStats.observe(
            serverPids = { statuses.value.values.mapNotNull { (it.state as? ServiceState.Running)?.pid } },
            storagePaths = { listOf("App data" to core.paths.filesDir.path, "Document root" to s.documentRoot) },
        )
    }.stateIn(viewModelScope, stop, null)

    private val _publicIp = MutableStateFlow<PublicIpState>(PublicIpState.Unknown)
    val publicIp = _publicIp.asStateFlow()

    fun lookupPublicIp() {
        _publicIp.value = PublicIpState.Loading
        viewModelScope.launch {
            _publicIp.value = core.network.fetchPublicIp().fold(
                { PublicIpState.Known(it) },
                { PublicIpState.Failed(it.message ?: "Lookup failed") },
            )
        }
    }

    fun startAll() = c.controller.startAll()
    fun stopAll() = c.controller.stopAll()
    fun restartAll() = c.controller.restartAll()
    fun start(id: ServiceId) = c.controller.start(id)
    fun stop(id: ServiceId) = c.controller.stop(id)

    fun restartInterrupted() {
        interrupted.value.forEach { c.controller.start(it) }
        c.session.dismissInterrupted()
    }

    fun dismissInterrupted() = c.session.dismissInterrupted()
}
