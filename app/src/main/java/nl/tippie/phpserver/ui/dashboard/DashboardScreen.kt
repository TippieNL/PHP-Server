package nl.tippie.phpserver.ui.dashboard

import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import nl.tippie.phpserver.core.ServerError
import nl.tippie.phpserver.core.config.ServerSettings
import nl.tippie.phpserver.core.runtime.RuntimeState
import nl.tippie.phpserver.core.server.OverallState
import nl.tippie.phpserver.core.server.OverallStatus
import nl.tippie.phpserver.core.server.ServerEvent
import nl.tippie.phpserver.core.server.ServiceId
import nl.tippie.phpserver.core.server.ServiceKind
import nl.tippie.phpserver.core.server.ServiceState
import nl.tippie.phpserver.core.server.ServiceStatus
import nl.tippie.phpserver.core.system.DeviceStats
import nl.tippie.phpserver.core.system.NetworkInfo
import nl.tippie.phpserver.core.system.Transport
import nl.tippie.phpserver.ui.components.ErrorCard
import nl.tippie.phpserver.ui.components.KeyValueRow
import nl.tippie.phpserver.ui.components.SectionCard
import nl.tippie.phpserver.ui.components.StatusChip
import nl.tippie.phpserver.ui.components.StatusDot
import nl.tippie.phpserver.ui.components.UsageBar
import nl.tippie.phpserver.ui.components.tone
import nl.tippie.phpserver.ui.components.toneColor
import nl.tippie.phpserver.ui.util.Format
import nl.tippie.phpserver.ui.util.appViewModel
import nl.tippie.phpserver.ui.util.copyToClipboard
import nl.tippie.phpserver.ui.util.openUrl
import nl.tippie.phpserver.ui.util.shareText
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    onOpenServer: (ServiceId) -> Unit,
    onOpenLogs: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSecurity: () -> Unit,
    onOpenPhpMyAdmin: () -> Unit,
) {
    val vm = appViewModel { DashboardViewModel(it) }
    val statuses by vm.statuses.collectAsStateWithLifecycle()
    val overall by vm.overall.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val network by vm.network.collectAsStateWithLifecycle()
    val stats by vm.deviceStats.collectAsStateWithLifecycle()
    val runtime by vm.runtime.collectAsStateWithLifecycle()
    val interrupted by vm.interrupted.collectAsStateWithLifecycle()
    val publicIp by vm.publicIp.collectAsStateWithLifecycle()
    val docRoot by vm.docRoot.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            when (e) {
                is ServerEvent.StartFailed -> snackbar.showSnackbar(e.error.title)
                is ServerEvent.UnexpectedExit -> snackbar.showSnackbar(e.error.title)
            }
        }
    }

    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); vm.messageShown() } }

    var batteryRestricted by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        vm.refreshDocRoot()
        val pm = context.getSystemService(PowerManager::class.java)
        batteryRestricted = !pm.isIgnoringBatteryOptimizations(context.packageName)
        onPauseOrDispose { }
    }

    val s = settings ?: return
    val webPort = s.port(s.webServer)
    val lanUrl = network.primaryAddress?.takeIf { s.webLanAccess }?.let { "http://$it:$webPort" }
    val localUrl = "http://127.0.0.1:$webPort"

    Scaffold(
        topBar = { TopAppBar(title = { Text("Dashboard") }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (runtime !is RuntimeState.Ready) item { RuntimeBanner(runtime, onOpenSettings) }
            if (interrupted.isNotEmpty()) item {
                ErrorCard(
                    ServerError(
                        title = "Servers were stopped unexpectedly",
                        message = "${interrupted.joinToString { it.displayName }} stopped around " +
                            "${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(vm.interruptedAt))} because " +
                            "the app was terminated (by Android's memory/battery management or a force stop).",
                        suggestion = "Disable battery optimisation for this app to make this less likely.",
                    ),
                    warning = true,
                ) {
                    TextButton(onClick = vm::dismissInterrupted) { Text("Dismiss") }
                    Button(onClick = vm::restartInterrupted) { Text("Restart") }
                }
            }
            item {
                OverviewCard(
                    overall, statuses, s, onStartAll = vm::startAll, onStopAll = vm::stopAll, onRestartAll = vm::restartAll,
                )
            }
            item {
                QuickActions(
                    webRunning = statuses[s.webServer]?.isRunning == true,
                    onOpenSite = { context.openUrl(localUrl) },
                    onLogs = onOpenLogs,
                    onDiagnostics = onOpenDiagnostics,
                    onSecurity = onOpenSecurity,
                    onPhpMyAdmin = onOpenPhpMyAdmin,
                )
            }
            docRoot?.let { d ->
                when {
                    !d.exists || !d.readable -> item {
                        ErrorCard(
                            ServerError(
                                title = "Document root not accessible",
                                message = "${d.path} ${if (!d.exists) "does not exist" else "cannot be read"}.",
                                suggestion = if (d.path.startsWith("/storage/") || d.path.startsWith("/sdcard"))
                                    "Grant \"All files access\" in Settings, or switch to app storage."
                                else "Choose another document root in Settings.",
                            ),
                        ) { TextButton(onClick = onOpenSettings) { Text("Settings") } }
                    }
                    d.missingIndex -> item {
                        ErrorCard(
                            ServerError(
                                title = "No start page in the document root",
                                message = "${d.path} contains ${d.entryCount} item${if (d.entryCount == 1) "" else "s"} but no " +
                                    "index.php or index.html, so opening the server address shows \"Not Found\". " +
                                    "Files are still served at their own paths, e.g. /folder/page.php.",
                                suggestion = "Add your own index file, or create a starter page (existing files are not changed).",
                            ),
                            warning = true,
                        ) { Button(onClick = vm::createStarterPage) { Text("Create starter page") } }
                    }
                }
            }
            item { AddressCard(lanUrl, localUrl, s, statuses[s.webServer], network) }
            item { Text("Services", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp)) }
            items(statuses.values.filter { it.state !is ServiceState.NotInstalled }.toList(), key = { it.id }) { st ->
                ServiceRow(st, isDefaultWeb = st.id == s.webServer, enabled = st.id in s.enabledServices,
                    onClick = { onOpenServer(st.id) }, onStart = { vm.start(st.id) }, onStop = { vm.stop(st.id) })
            }
            item { NetworkCard(network, s, statuses[s.webServer]?.isRunning == true, publicIp, vm::lookupPublicIp) }
            stats?.let { st -> item { DeviceCard(st) } }
            if (batteryRestricted) item {
                ErrorCard(
                    ServerError(
                        title = "Battery optimisation is on",
                        message = "Android may stop the servers when the screen is off or the app is in the background.",
                        suggestion = "Set this app's battery usage to \"Unrestricted\".",
                    ),
                    warning = true,
                ) {
                    TextButton(onClick = {
                        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }) { Icon(Icons.Outlined.BatteryAlert, null); Spacer(Modifier.width(6.dp)); Text("Open settings") }
                }
            }
        }
    }
}

@Composable
private fun RuntimeBanner(state: RuntimeState, onOpenSettings: () -> Unit) {
    val err = when (state) {
        is RuntimeState.Failed -> state.error
        is RuntimeState.NotBundled -> ServerError("No server runtimes in this build", state.reason)
        is RuntimeState.Installing -> ServerError("Installing runtimes…", state.step)
        RuntimeState.Checking -> ServerError("Checking runtimes…", "Verifying the bundled server binaries.")
        is RuntimeState.Ready -> return
    }
    ErrorCard(err, warning = state !is RuntimeState.Failed) {
        TextButton(onClick = onOpenSettings) { Text("Runtime settings") }
    }
}

@Composable
private fun OverviewCard(
    overall: OverallStatus,
    statuses: Map<ServiceId, ServiceStatus>,
    s: ServerSettings,
    onStartAll: () -> Unit,
    onStopAll: () -> Unit,
    onRestartAll: () -> Unit,
) {
    val tone = overall.state.tone()
    val since = overall.runningSince
    val uptime by produceState<Long?>(null, since) {
        value = null
        while (since != null) {
            value = System.currentTimeMillis() - since
            delay(1000)
        }
    }
    val busy = statuses.values.any { it.isBusy }
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(tone, size = 14)
                Spacer(Modifier.width(10.dp))
                Text(
                    when (overall.state) {
                        OverallState.RUNNING -> "All services running"
                        OverallState.PARTIAL -> "Partially running"
                        OverallState.ERROR -> "Attention needed"
                        OverallState.STOPPED -> "Servers stopped"
                        OverallState.NOT_INSTALLED -> "Runtimes not installed"
                    },
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Text(
                buildString {
                    append("${overall.running} running · ${statuses.values.count { it.state == ServiceState.Stopped }} stopped")
                    if (overall.failed.isNotEmpty()) append(" · ${overall.failed.size} failed")
                    uptime?.let { append(" · up ${Format.duration(it)}") }
                },
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            val php = statuses[ServiceId.PHP_FPM]?.version
            val db = statuses[ServiceId.MARIADB]?.version
            Text(
                listOfNotNull(
                    "${s.webServer.displayName} ${statuses[s.webServer]?.version.orEmpty()}".trim(),
                    php?.let { "PHP $it" }, db?.let { "MariaDB $it" },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onStartAll, enabled = !busy && overall.state != OverallState.NOT_INSTALLED) {
                    Icon(Icons.Outlined.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("Start all")
                }
                FilledTonalButton(onClick = onStopAll, enabled = !busy && overall.running > 0) {
                    Icon(Icons.Outlined.Stop, null); Spacer(Modifier.width(6.dp)); Text("Stop all")
                }
                OutlinedButton(onClick = onRestartAll, enabled = !busy && overall.running > 0) {
                    Icon(Icons.Outlined.RestartAlt, null); Spacer(Modifier.width(6.dp)); Text("Restart")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickActions(
    webRunning: Boolean,
    onOpenSite: () -> Unit,
    onLogs: () -> Unit,
    onDiagnostics: () -> Unit,
    onSecurity: () -> Unit,
    onPhpMyAdmin: () -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AssistChip(onClick = onPhpMyAdmin, label = { Text("phpMyAdmin") }, leadingIcon = { Icon(Icons.Outlined.Storage, null) })
        AssistChip(onClick = onOpenSite, enabled = webRunning, label = { Text("Open website") },
            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, null) })
        AssistChip(onClick = onLogs, label = { Text("View logs") }, leadingIcon = { Icon(Icons.AutoMirrored.Outlined.ReceiptLong, null) })
        AssistChip(onClick = onDiagnostics, label = { Text("Diagnostics") }, leadingIcon = { Icon(Icons.Outlined.NetworkCheck, null) })
        AssistChip(onClick = onSecurity, label = { Text("Security") }, leadingIcon = { Icon(Icons.Outlined.Security, null) })
    }
}

@Composable
private fun AddressCard(lanUrl: String?, localUrl: String, s: ServerSettings, web: ServiceStatus?, network: NetworkInfo) {
    val context = LocalContext.current
    val running = web?.isRunning == true
    SectionCard(title = "Server address") {
        val shown = lanUrl ?: localUrl
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(shown, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
                Text(
                    when {
                        !running -> "${s.webServer.displayName} is not running"
                        lanUrl != null -> "Open this address on another device in the same network"
                        !s.webLanAccess -> "LAN access is disabled — reachable from this device only"
                        else -> "No local network connection — reachable from this device only"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { context.copyToClipboard("Server URL", shown) }) { Icon(Icons.Outlined.ContentCopy, "Copy") }
            IconButton(onClick = { context.shareText(shown) }) { Icon(Icons.Outlined.Share, "Share") }
            IconButton(onClick = { context.openUrl(shown) }, enabled = running) { Icon(Icons.AutoMirrored.Outlined.OpenInNew, "Open") }
        }
        if (lanUrl != null) KeyValueRow("This device", localUrl, mono = true)
        KeyValueRow("Document root", s.documentRoot, mono = true)
        if (network.transport == Transport.CELLULAR && lanUrl == null) {
            Text("Mobile data does not provide a local network. Connect to Wi-Fi or enable the hotspot.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ServiceRow(
    st: ServiceStatus,
    isDefaultWeb: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(st.id.displayName, style = MaterialTheme.typography.titleSmall)
                Text(
                    listOfNotNull(
                        st.version,
                        st.port?.let { "port $it" } ?: if (st.id.kind == ServiceKind.PHP) "unix socket" else null,
                        "default".takeIf { isDefaultWeb },
                        "not in Start all".takeIf { !enabled },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusChip(st.state)
            Spacer(Modifier.width(4.dp))
            if (st.isRunning) IconButton(onClick = onStop) { Icon(Icons.Outlined.Stop, "Stop ${st.id.displayName}") }
            else IconButton(onClick = onStart, enabled = !st.isBusy) { Icon(Icons.Outlined.PlayArrow, "Start ${st.id.displayName}") }
        }
    }
}

@Composable
private fun NetworkCard(
    network: NetworkInfo,
    s: ServerSettings,
    webRunning: Boolean,
    publicIp: PublicIpState,
    onLookup: () -> Unit,
) {
    SectionCard(title = "Network", action = { Icon(Icons.Outlined.Lan, null, tint = MaterialTheme.colorScheme.primary) }) {
        KeyValueRow("Connection", network.transport.name.lowercase().replaceFirstChar { it.uppercase() } +
            if (network.hotspotLikely) " + hotspot" else "")
        KeyValueRow("Local IP", network.lanAddresses.joinToString().ifEmpty { "—" }, mono = true)
        KeyValueRow("Hostname", network.hostname)
        KeyValueRow("HTTP port", s.port(s.webServer).toString(), mono = true)
        KeyValueRow("HTTPS", "Not configured")
        Text("Accessibility", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
        AccessRow("This device (localhost)", if (webRunning) "Available" else "Server stopped", webRunning)
        AccessRow(
            "Local network (LAN)",
            when {
                !s.webLanAccess -> "Disabled in settings"
                network.primaryAddress == null -> "No LAN connection"
                !webRunning -> "Server stopped"
                else -> "Listening on all interfaces"
            },
            webRunning && s.webLanAccess && network.primaryAddress != null,
        )
        AccessRow("Internet", "Not verified — needs port forwarding and a public IP", null)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when (publicIp) {
                    PublicIpState.Unknown -> "Public IP: not looked up"
                    PublicIpState.Loading -> "Public IP: looking up…"
                    is PublicIpState.Known -> "Public IP: ${publicIp.ip}"
                    is PublicIpState.Failed -> "Public IP: ${publicIp.reason}"
                },
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onLookup, enabled = publicIp != PublicIpState.Loading) { Text("Look up") }
        }
        Text(
            "Looking up the public IP contacts api.ipify.org. A public IP does not mean the server is reachable from the internet.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AccessRow(label: String, value: String, ok: Boolean?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(
            when (ok) {
                true -> nl.tippie.phpserver.ui.components.StatusTone.RUNNING
                false -> nl.tippie.phpserver.ui.components.StatusTone.STOPPED
                null -> nl.tippie.phpserver.ui.components.StatusTone.WARNING
            }, size = 8,
        )
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(max = 220.dp))
    }
}

@Composable
private fun DeviceCard(st: DeviceStats) {
    SectionCard(title = "Device") {
        UsageBar("RAM", st.memTotal - st.memAvailable, st.memTotal,
            "${Format.bytes(st.memTotal - st.memAvailable)} / ${Format.bytes(st.memTotal)}")
        st.storage.forEach { sto ->
            UsageBar(sto.label, sto.usedBytes, sto.totalBytes, "${Format.bytes(sto.freeBytes)} free of ${Format.bytes(sto.totalBytes)}")
        }
        KeyValueRow("Server processes", "${st.serverProcessCount} · ${Format.bytes(st.serverRssBytes)} RAM · " +
            "${Format.percent(st.serverCpuPercent)} CPU")
        KeyValueRow("Device CPU", st.deviceCpuPercent?.let { Format.percent(it) } ?: "Not readable on this Android version")
        if (st.lowMemory) {
            Text("The device is low on memory; Android may stop background servers.",
                color = toneColor(nl.tippie.phpserver.ui.components.StatusTone.WARNING),
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
