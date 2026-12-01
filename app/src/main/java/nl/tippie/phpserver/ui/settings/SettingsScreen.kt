package nl.tippie.phpserver.ui.settings

import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nl.tippie.phpserver.core.config.ThemeMode
import nl.tippie.phpserver.core.runtime.RuntimeState
import nl.tippie.phpserver.core.server.ServiceId
import nl.tippie.phpserver.ui.components.ErrorCard
import nl.tippie.phpserver.ui.components.KeyValueRow
import nl.tippie.phpserver.ui.components.SectionCard
import nl.tippie.phpserver.ui.theme.LocalStatusColors
import nl.tippie.phpserver.ui.util.StorageAccess
import nl.tippie.phpserver.ui.util.appViewModel
import nl.tippie.phpserver.ui.util.rememberStorageAccessRequester

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onOpenAbout: () -> Unit, onOpenSecurity: () -> Unit, onOpenDiagnostics: () -> Unit) {
    val vm = appViewModel { SettingsViewModel(it) }
    val settings by vm.settings.collectAsStateWithLifecycle()
    val runtime by vm.runtime.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); vm.messageShown() } }

    var storageGranted by remember { mutableStateOf(StorageAccess.hasSharedStorageAccess(context)) }
    var batteryUnrestricted by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        storageGranted = StorageAccess.hasSharedStorageAccess(context)
        batteryUnrestricted = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        onPauseOrDispose { }
    }
    val requestStorage = rememberStorageAccessRequester { storageGranted = StorageAccess.hasSharedStorageAccess(context) }

    Scaffold(topBar = { TopAppBar(title = { Text("Settings") }) }, snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        val s = settings ?: return@Scaffold
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionCard(title = "Appearance") {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { i, m ->
                        SegmentedButton(
                            selected = s.themeMode == m, onClick = { vm.update { it.copy(themeMode = m) } },
                            shape = SegmentedButtonDefaults.itemShape(i, ThemeMode.entries.size),
                        ) { Text(m.name.lowercase().replaceFirstChar { it.uppercase() }) }
                    }
                }
                if (Build.VERSION.SDK_INT >= 31) {
                    ToggleRow("Dynamic colour", "Use colours from your wallpaper", s.dynamicColor) { v -> vm.update { it.copy(dynamicColor = v) } }
                }
                KeyValueRow("Language", "English (no other translations yet)")
            }

            SectionCard(title = "Document root") {
                val custom = s.documentRoot != vm.sharedDocRoot && s.documentRoot != vm.privateDocRoot
                RadioRow("Shared storage", vm.sharedDocRoot + "\nVisible to other apps and over USB. Needs \"All files access\".",
                    s.documentRoot == vm.sharedDocRoot) {
                    if (!storageGranted) requestStorage() else vm.setDocumentRoot(vm.sharedDocRoot)
                }
                RadioRow("App storage (private)", "Fastest, no permission needed. Manage files over the built-in tools only.",
                    s.documentRoot == vm.privateDocRoot) { vm.setDocumentRoot(vm.privateDocRoot) }
                var path by rememberSaveable(s.documentRoot) { mutableStateOf(s.documentRoot) }
                var error by remember { mutableStateOf<String?>(null) }
                OutlinedTextField(
                    value = path, onValueChange = { path = it; error = null }, singleLine = true,
                    label = { Text(if (custom) "Custom path (active)" else "Custom path") },
                    isError = error != null, supportingText = error?.let { { Text(it) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row {
                    TextButton(onClick = { error = vm.setDocumentRoot(path) }, enabled = path.trim() != s.documentRoot) { Text("Use this path") }
                }
                if (s.documentRoot.startsWith("/storage/") && !storageGranted) {
                    Text("The servers cannot read this folder until access is granted.", color = LocalStatusColors.current.error,
                        style = MaterialTheme.typography.bodySmall)
                    Button(onClick = requestStorage) { Text("Grant all files access") }
                }
            }

            SectionCard(title = "Servers") {
                Text("Default web server", style = MaterialTheme.typography.labelLarge)
                ServiceId.webServers.forEach { w ->
                    RadioRow(w.displayName, "Port ${s.port(w)}", s.webServer == w) {
                        vm.update { st ->
                            val clash = ServiceId.webServers.filter { it != w && st.port(it) == st.port(w) }.toSet()
                            st.copy(webServer = w, enabledServices = st.enabledServices - clash + w)
                        }
                    }
                }
                ToggleRow("Allow LAN access", "Web servers listen on all interfaces", s.webLanAccess) { v -> vm.update { it.copy(webLanAccess = v) } }
                ToggleRow("Restart crashed servers", "Up to 3 attempts in 5 minutes", s.autoRestart) { v -> vm.update { it.copy(autoRestart = v) } }
                ToggleRow("Start servers when the app opens", null, s.startOnLaunch) { v -> vm.update { it.copy(startOnLaunch = v) } }
                ToggleRow("Start servers after boot", "Starts the services included in \"Start all\"", s.startOnBoot) { v -> vm.update { it.copy(startOnBoot = v) } }
            }

            SectionCard(title = "Background & power") {
                ToggleRow("Keep Wi-Fi awake", "Wi-Fi lock while servers run, for responsive LAN access with the screen off",
                    s.wifiLock) { v -> vm.update { it.copy(wifiLock = v) } }
                ToggleRow("Keep CPU awake", "Partial wake lock while servers run. Uses more battery; only for long jobs.",
                    s.wakeLock) { v -> vm.update { it.copy(wakeLock = v) } }
                KeyValueRow("Battery optimisation", if (batteryUnrestricted) "Unrestricted" else "Restricted (servers may be stopped)")
                if (!batteryUnrestricted) OutlinedButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }) { Text("Open battery settings") }
                OutlinedButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }) { Text("Notification settings") }
            }

            SectionCard(title = "Logs & backups") {
                Text("Rotate server logs larger than", style = MaterialTheme.typography.bodyMedium)
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 5, 10, 25).forEach { mb ->
                        FilterChip(selected = s.logMaxSizeMb == mb, onClick = { vm.update { it.copy(logMaxSizeMb = mb) } }, label = { Text("$mb MB") })
                    }
                }
                KeyValueRow("Configuration backups", "Automatic before every change; last 20 per file")
            }

            SectionCard(title = "Runtime") {
                when (val r = runtime) {
                    is RuntimeState.Ready -> {
                        KeyValueRow("Status", "Installed (${r.manifest.abi})")
                        KeyValueRow("Packages", "${r.manifest.packages.size} from Termux")
                    }
                    is RuntimeState.Failed -> ErrorCard(r.error)
                    is RuntimeState.NotBundled -> Text(r.reason)
                    is RuntimeState.Installing -> Text("Installing: ${r.step}")
                    RuntimeState.Checking -> Text("Checking…")
                }
                OutlinedButton(onClick = vm::reinstallRuntime, enabled = runtime !is RuntimeState.Installing) { Text("Reinstall runtimes") }
            }

            SectionCard {
                LinkRow(Icons.Outlined.Security, "Security checklist", onOpenSecurity)
                LinkRow(Icons.Outlined.NetworkCheck, "Network diagnostics", onOpenDiagnostics)
                LinkRow(Icons.Outlined.Info, "About & licences", onOpenAbout)
            }
        }
    }
}

@Composable
internal fun ToggleRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
internal fun RadioRow(title: String, subtitle: String?, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, onClick = onSelect, role = Role.RadioButton).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun LinkRow(icon: ImageVector, title: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        leadingContent = { Icon(icon, null) },
        trailingContent = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.clickable(onClick = onClick),
    )
}
