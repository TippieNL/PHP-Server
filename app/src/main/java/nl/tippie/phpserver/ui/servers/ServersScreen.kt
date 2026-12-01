package nl.tippie.phpserver.ui.servers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import nl.tippie.phpserver.AppContainer
import nl.tippie.phpserver.core.server.ServiceId
import nl.tippie.phpserver.core.server.ServiceKind
import nl.tippie.phpserver.core.server.ServiceState
import nl.tippie.phpserver.core.server.ServiceStatus
import nl.tippie.phpserver.ui.components.StatusChip
import nl.tippie.phpserver.ui.util.appViewModel

class ServersViewModel(private val c: AppContainer) : ViewModel() {
    val statuses = c.core.servers.statuses
    val settings = c.core.settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    fun start(id: ServiceId) = c.controller.start(id)
    fun stop(id: ServiceId) = c.controller.stop(id)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServersScreen(onOpenServer: (ServiceId) -> Unit) {
    val vm = appViewModel { ServersViewModel(it) }
    val statuses by vm.statuses.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val groups = listOf(
        "Web servers" to ServiceKind.WEB,
        "PHP" to ServiceKind.PHP,
        "Database" to ServiceKind.DATABASE,
    )
    Scaffold(topBar = { TopAppBar(title = { Text("Servers") }) }) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            groups.forEach { (title, kind) ->
                item(key = title) {
                    Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
                }
                items(statuses.values.filter { it.id.kind == kind }, key = { it.id }) { st ->
                    ServerCard(
                        st,
                        isDefault = settings?.webServer == st.id,
                        inStartAll = settings?.enabledServices?.contains(st.id) == true,
                        onClick = { onOpenServer(st.id) },
                        onStart = { vm.start(st.id) },
                        onStop = { vm.stop(st.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ServerCard(
    st: ServiceStatus,
    isDefault: Boolean,
    inStartAll: Boolean,
    onClick: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val installed = st.state !is ServiceState.NotInstalled
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(st.id.displayName, style = MaterialTheme.typography.titleMedium)
                Text(
                    if (!installed) "Not included in the installed runtime bundle"
                    else listOfNotNull(
                        st.version?.let { "v$it" },
                        st.port?.let { "${st.listenAddress ?: ""}:$it" },
                        "default web server".takeIf { isDefault && st.id.kind == ServiceKind.WEB },
                        "starts with Start all".takeIf { inStartAll },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                StatusChip(st.state)
            }
            if (installed) {
                if (st.isRunning) IconButton(onClick = onStop) { Icon(Icons.Outlined.Stop, "Stop") }
                else IconButton(onClick = onStart, enabled = !st.isBusy) { Icon(Icons.Outlined.PlayArrow, "Start") }
            }
            Spacer(Modifier.width(4.dp))
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null)
        }
    }
}
