package nl.tippie.phpserver.ui.servers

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import nl.tippie.phpserver.core.config.PhpSettings
import nl.tippie.phpserver.core.config.ServerSettings
import nl.tippie.phpserver.core.runtime.RuntimeState
import nl.tippie.phpserver.core.server.ServiceId
import nl.tippie.phpserver.core.server.ServiceKind
import nl.tippie.phpserver.core.server.ServiceState
import nl.tippie.phpserver.core.server.ServiceStatus
import nl.tippie.phpserver.ui.components.BusyIndicator
import nl.tippie.phpserver.ui.components.ErrorCard
import nl.tippie.phpserver.ui.components.KeyValueRow
import nl.tippie.phpserver.ui.components.SectionCard
import nl.tippie.phpserver.ui.components.StatusChip
import nl.tippie.phpserver.ui.theme.LocalStatusColors
import nl.tippie.phpserver.ui.theme.MonoStyle
import nl.tippie.phpserver.ui.util.Format
import nl.tippie.phpserver.ui.util.appViewModel
import nl.tippie.phpserver.ui.util.copyToClipboard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerDetailScreen(
    id: ServiceId,
    onBack: () -> Unit,
    onOpenConfig: (Int) -> Unit,
    onOpenLog: (String) -> Unit,
    onOpenPhpMyAdmin: () -> Unit,
) {
    val vm = appViewModel(key = id.name) { ServerViewModel(it, id) }
    val status by vm.status.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val testResult by vm.testResult.collectAsStateWithLifecycle()
    val testing by vm.testing.collectAsStateWithLifecycle()
    val runtime by vm.runtime.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); vm.messageShown() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(id.displayName) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val s = settings ?: return@Scaffold
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatusCard(status, vm::start, vm::stop, vm::restart)
            (status.state as? ServiceState.Failed)?.let { f ->
                ErrorCard(f.error, warning = f.restarting) {
                    vm.logSources.firstOrNull()?.let { src -> TextButton(onClick = { onOpenLog(src.id) }) { Text("Open log") } }
                }
            }
            if (status.state is ServiceState.NotInstalled) {
                // Say why: a runtime problem is not the same as a component missing from the build.
                when (val r = runtime) {
                    is RuntimeState.Failed -> ErrorCard(r.error)
                    is RuntimeState.NotBundled -> SectionCard { Text(r.reason) }
                    is RuntimeState.Ready -> SectionCard {
                        Text("${id.displayName} is not part of the installed runtime bundle. Rebuild the app with this " +
                            "component included (scripts/fetch_runtimes.py --components ...).")
                    }
                    else -> SectionCard { Text("Checking the server runtimes…") }
                }
                return@Column
            }

            GeneralSection(id, s, status, vm)
            when (id.kind) {
                ServiceKind.WEB -> WebSection(id, s, vm)
                ServiceKind.PHP -> PhpSection(s, vm)
                ServiceKind.DATABASE -> MariaDbSection(s, vm, onOpenPhpMyAdmin)
            }

            SectionCard(title = "Configuration") {
                vm.configFiles.forEachIndexed { i, f ->
                    ListItem(
                        headlineContent = { Text(f.label) },
                        supportingContent = { Text(f.description + if (f.managed) " · generated" else "") },
                        leadingContent = { Icon(Icons.Outlined.Description, null) },
                        trailingContent = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth().clickable { onOpenConfig(i) },
                    )
                    if (i < vm.configFiles.lastIndex) HorizontalDivider()
                }
                OutlinedButton(onClick = vm::testConfiguration, enabled = !testing) {
                    if (testing) BusyIndicator() else Icon(Icons.AutoMirrored.Outlined.Rule, null)
                    Spacer(Modifier.width(8.dp)); Text("Test configuration")
                }
            }

            SectionCard(title = "Logs") {
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    vm.logSources.forEach { src ->
                        AssistChip(onClick = { onOpenLog(src.id) }, label = { Text(src.label.substringAfter("· ")) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.ReceiptLong, null) })
                    }
                }
            }
        }
    }

    testResult?.let { r ->
        AlertDialog(
            onDismissRequest = vm::dismissTest,
            title = { Text(if (r.ok) "Configuration OK" else "Configuration error") },
            text = { SelectionContainer { Text(r.output.take(4000), style = MonoStyle) } },
            confirmButton = { TextButton(onClick = vm::dismissTest) { Text("Close") } },
        )
    }
}

@Composable
private fun StatusCard(status: ServiceStatus, onStart: () -> Unit, onStop: () -> Unit, onRestart: () -> Unit) {
    val running = status.state as? ServiceState.Running
    val uptime by produceState<Long?>(null, running) {
        while (running != null) { value = System.currentTimeMillis() - running.since; delay(1000) }
        value = null
    }
    SectionCard(title = "Status", action = { StatusChip(status.state) }) {
        status.version?.let { KeyValueRow("Version", it) }
        status.port?.let { KeyValueRow("Listening on", "${status.listenAddress}:$it", mono = true) }
        running?.let { KeyValueRow("Process ID", it.pid.toString(), mono = true) }
        uptime?.let { KeyValueRow("Uptime", Format.duration(it)) }
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (status.isRunning) {
                FilledTonalButton(onClick = onStop) { Icon(Icons.Outlined.Stop, null); Spacer(Modifier.width(6.dp)); Text("Stop") }
                OutlinedButton(onClick = onRestart) { Icon(Icons.Outlined.RestartAlt, null); Spacer(Modifier.width(6.dp)); Text("Restart") }
            } else {
                Button(onClick = onStart, enabled = !status.isBusy && status.state !is ServiceState.NotInstalled) {
                    if (status.isBusy) BusyIndicator() else Icon(Icons.Outlined.PlayArrow, null)
                    Spacer(Modifier.width(6.dp)); Text(if (status.state == ServiceState.Starting) "Starting…" else "Start")
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun GeneralSection(id: ServiceId, s: ServerSettings, status: ServiceStatus, vm: ServerViewModel) {
    SectionCard(title = "General") {
        SwitchRow("Include in \"Start all\"", "Started by Start all, on app launch and on boot (if enabled)",
            id in s.enabledServices, vm::setInStartAll)
        if (id.defaultPort != null) PortField(s.port(id), status.isRunning, vm::setPort)
    }
}

@Composable
private fun PortField(current: Int, running: Boolean, onSave: (Int?) -> String?) {
    var text by rememberSaveable(current) { mutableStateOf(current.toString()) }
    var error by remember { mutableStateOf<String?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = text, onValueChange = { text = it.filter(Char::isDigit).take(5); error = null },
            label = { Text("Port") }, singleLine = true, isError = error != null,
            supportingText = { Text(error ?: if (running) "Changes apply after a restart" else "1024–65535") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        TextButton(onClick = { error = onSave(text.toIntOrNull()) }, enabled = text != current.toString()) { Text("Save") }
    }
}

@Composable
private fun WebSection(id: ServiceId, s: ServerSettings, vm: ServerViewModel) {
    SectionCard(title = "Web server") {
        KeyValueRow("Document root", s.documentRoot, mono = true)
        KeyValueRow("PHP", "Forwarded to PHP-FPM (FastCGI, unix socket)")
        if (s.webServer == id) {
            Text("This is the default web server.", style = MaterialTheme.typography.bodyMedium)
        } else {
            OutlinedButton(onClick = { vm.makeDefaultWebServer() }) { Text("Use as default web server") }
        }
        SwitchRow("Allow LAN access", "Listen on all interfaces so other devices in your network can connect " +
            "(applies to all web servers)", s.webLanAccess, vm::setWebLan)
        Text("Change the document root in Settings.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PhpSection(s: ServerSettings, vm: ServerViewModel) {
    val info by vm.phpInfo.collectAsStateWithLifecycle()
    var memory by rememberSaveable(s.php) { mutableStateOf(s.php.memoryLimit) }
    var upload by rememberSaveable(s.php) { mutableStateOf(s.php.uploadMaxFilesize) }
    var post by rememberSaveable(s.php) { mutableStateOf(s.php.postMaxSize) }
    var exec by rememberSaveable(s.php) { mutableStateOf(s.php.maxExecutionTime.toString()) }
    var tz by rememberSaveable(s.php) { mutableStateOf(s.php.timezone) }
    var display by rememberSaveable(s.php) { mutableStateOf(s.php.displayErrors) }
    var basedir by rememberSaveable(s.php) { mutableStateOf(s.php.restrictToDocRoot) }
    var errors by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

    SectionCard(title = "PHP settings") {
        Text("Written to conf.d/99-phpserver.ini, which overrides php.ini.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        PhpField("memory_limit", memory, errors["memory"]) { memory = it }
        PhpField("upload_max_filesize", upload, errors["upload"]) { upload = it }
        PhpField("post_max_size", post, errors["post"]) { post = it }
        PhpField("max_execution_time (s)", exec, errors["exec"], KeyboardType.Number) { exec = it.filter(Char::isDigit) }
        PhpField("date.timezone", tz, errors["tz"]) { tz = it }
        SwitchRow("display_errors", "Show errors in the browser. Turn off when the site is reachable by others.", display) { display = it }
        SwitchRow("Restrict PHP to the document root", "open_basedir: scripts cannot read the app's private files " +
            "(configs, database). Recommended.", basedir) { basedir = it }
        if (!basedir) {
            Text("Without this restriction any PHP script can read the database password and data files.",
                color = LocalStatusColors.current.warning, style = MaterialTheme.typography.bodySmall)
        }
        Button(onClick = {
            errors = vm.savePhp(
                PhpSettings(memory.trim(), upload.trim(), post.trim(), exec.toIntOrNull() ?: -1, tz.trim(), display, basedir)
            )
        }) { Text("Save PHP settings") }
    }

    if (vm.phpExtensions.isNotEmpty()) SectionCard(title = "Extensions") {
        Text("Loadable extensions bundled with PHP. Common ones (mysqli, pdo_mysql, mbstring, intl, curl, zip, " +
            "openssl, …) are built in and always available.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        vm.phpExtensions.forEach { ext ->
            SwitchRow(ext, EXTENSION_INFO[ext], ext !in s.phpDisabledExtensions) { vm.setExtensionEnabled(ext, it) }
        }
    }

    SectionCard(title = "PHP runtime") {
        when {
            info == null -> Text("Run the PHP binary to show its version and compiled-in extensions.")
            info!!.error != null -> ErrorCard(nl.tippie.phpserver.core.ServerError("PHP did not run", info!!.error!!))
            else -> {
                KeyValueRow("Version", info!!.version)
                Text("Extensions (${info!!.modules.size})", style = MaterialTheme.typography.labelLarge)
                Text(info!!.modules.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }
        }
        OutlinedButton(onClick = { vm.loadPhpInfo() }) { Text(if (info == null) "Load PHP info" else "Reload") }
    }
}

private val EXTENSION_INFO = mapOf(
    "gd" to "Image processing: thumbnails, resizing, captchas (JPEG, PNG, GIF, WebP, AVIF, BMP; FreeType text)",
    "sodium" to "Modern cryptography (libsodium)",
)

@Composable
private fun PhpField(label: String, value: String, error: String?, type: KeyboardType = KeyboardType.Text, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        isError = error != null, supportingText = error?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = type), modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun MariaDbSection(s: ServerSettings, vm: ServerViewModel, onOpenPhpMyAdmin: () -> Unit) {
    val context = LocalContext.current
    var reveal by rememberSaveable { mutableStateOf(false) }
    val password = remember { vm.mariaDbRootPassword() }
    SectionCard(title = "Database access") {
        SwitchRow("Allow LAN access", "Expose MariaDB on port ${s.port(ServiceId.MARIADB)} to your network. " +
            "Leave off unless you need remote SQL clients.", s.dbLanAccess, vm::setDbLan)
        if (s.dbLanAccess) {
            Text("Anyone on your network can try to log in to the database.", color = LocalStatusColors.current.warning,
                style = MaterialTheme.typography.bodySmall)
        }
        KeyValueRow("User", "root", mono = true)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = password, onValueChange = {}, readOnly = true, label = { Text("Root password") },
                visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                singleLine = true, modifier = Modifier.weight(1f), textStyle = MonoStyle,
            )
            IconButton(onClick = { reveal = !reveal }) {
                Icon(if (reveal) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (reveal) "Hide" else "Show")
            }
            IconButton(onClick = { context.copyToClipboard("MariaDB password", password) }) { Icon(Icons.Outlined.ContentCopy, "Copy") }
        }
        Text("Generated randomly and stored encrypted with the Android Keystore.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        KeyValueRow("PHP host", "localhost (socket) or 127.0.0.1:${s.port(ServiceId.MARIADB)}", mono = true)
        KeyValueRow("Socket", vm.mariaDbSocket, mono = true)
        KeyValueRow("Data directory", vm.mariaDbDataDir, mono = true)
        KeyValueRow("Initialised", if (vm.mariaDbInitialized) "Yes" else "On first start")
        Text(
            "Port ${s.port(ServiceId.MARIADB)} speaks the MySQL protocol for PHP and SQL clients — it is not a web page. " +
                "Use phpMyAdmin to manage databases in the browser.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = onOpenPhpMyAdmin) { Text("phpMyAdmin") }
    }
}
