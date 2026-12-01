package nl.tippie.phpserver.ui.phpmyadmin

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import nl.tippie.phpserver.AppContainer
import nl.tippie.phpserver.core.apps.PhpMyAdminRelease
import nl.tippie.phpserver.core.apps.PhpMyAdminState
import nl.tippie.phpserver.core.config.Validators
import nl.tippie.phpserver.core.server.ServiceId
import nl.tippie.phpserver.ui.components.ConfirmDialog
import nl.tippie.phpserver.ui.components.ErrorCard
import nl.tippie.phpserver.ui.components.KeyValueRow
import nl.tippie.phpserver.ui.components.SectionCard
import nl.tippie.phpserver.ui.components.StatusDot
import nl.tippie.phpserver.ui.components.StatusTone
import nl.tippie.phpserver.ui.theme.LocalStatusColors
import nl.tippie.phpserver.ui.util.Format
import nl.tippie.phpserver.ui.util.appViewModel
import nl.tippie.phpserver.ui.util.copyToClipboard
import nl.tippie.phpserver.ui.util.openUrl

class PhpMyAdminViewModel(private val c: AppContainer) : ViewModel() {
    private val core = c.core
    val state = core.phpMyAdmin.state
    val statuses = core.servers.statuses
    val settings = core.settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val phpVersion: String? get() = core.installer.manifest?.packageVersion("php")

    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()
    fun messageShown() { _message.value = null }

    fun install() = core.phpMyAdmin.install { core.servers.applyConfigChanges() }
    fun cancel() = core.phpMyAdmin.cancel()

    fun uninstall() = viewModelScope.launch {
        core.phpMyAdmin.uninstall { core.servers.applyConfigChanges() }
        _message.value = "phpMyAdmin removed"
    }

    /** Returns a validation error, or null when saved. */
    fun setPath(path: String): String? {
        Validators.urlPath(path)?.let { return it }
        viewModelScope.launch {
            core.settings.update { it.copy(phpMyAdminPath = path) }
            // Restarting is done in the app scope: it must finish even if the screen closes.
            core.scope.launch { core.servers.applyConfigChanges() }
            _message.value = "phpMyAdmin is now at /$path/"
        }
        return null
    }

    fun rootPassword(): String = runCatching { core.servers.mariadb.rootPassword() }.getOrElse { "" }
    fun startDatabase() = c.controller.start(ServiceId.MARIADB)
    fun startWeb(id: ServiceId) = c.controller.start(id)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PhpMyAdminScreen(onBack: () -> Unit) {
    val vm = appViewModel { PhpMyAdminViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val statuses by vm.statuses.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    var confirmUninstall by remember { mutableStateOf(false) }
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); vm.messageShown() } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("phpMyAdmin") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val s = settings ?: return@Scaffold
        val web = s.webServer
        val port = s.port(web)
        val url = "http://127.0.0.1:$port/${s.phpMyAdminPath}/"
        val webRunning = statuses[web]?.isRunning == true
        val dbRunning = statuses[ServiceId.MARIADB]?.isRunning == true
        val installed = state is PhpMyAdminState.Installed ||
            (state as? PhpMyAdminState.Failed)?.installedVersion != null

        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionCard(title = "Status") {
                when (val st = state) {
                    PhpMyAdminState.NotInstalled -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusDot(StatusTone.STOPPED); Spacer(Modifier.width(8.dp)); Text("Not installed")
                        }
                        Text(
                            "Downloads phpMyAdmin ${PhpMyAdminRelease.VERSION} (${Format.bytes(PhpMyAdminRelease.SIZE_BYTES)}) " +
                                "from files.phpmyadmin.net, checks its SHA-256 checksum, and installs it in the app's " +
                                "private storage. Your document root is not touched.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Button(onClick = vm::install) {
                            Icon(Icons.Outlined.Download, null); Spacer(Modifier.width(8.dp)); Text("Install phpMyAdmin")
                        }
                    }
                    is PhpMyAdminState.Working -> {
                        Text(st.step)
                        val progress = st.progress
                        if (progress != null) {
                            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                            Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                        } else LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (st.step.startsWith("Downloading")) TextButton(onClick = vm::cancel) { Text("Cancel") }
                    }
                    is PhpMyAdminState.Installed -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusDot(StatusTone.RUNNING); Spacer(Modifier.width(8.dp)); Text("Installed · version ${st.version}")
                        }
                        KeyValueRow("Address", url, mono = true)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { context.openUrl(url) }, enabled = webRunning) {
                                Icon(Icons.AutoMirrored.Outlined.OpenInNew, null); Spacer(Modifier.width(8.dp)); Text("Open phpMyAdmin")
                            }
                            if (!webRunning) FilledTonalButton(onClick = { vm.startWeb(web) }) { Text("Start ${web.displayName}") }
                        }
                    }
                    is PhpMyAdminState.Failed -> {
                        ErrorCard(st.error) { Button(onClick = vm::install) { Text("Retry") } }
                        st.installedVersion?.let { Text("The previously installed version $it is still in place.") }
                    }
                }
            }

            if (installed) {
                SectionCard(title = "Log in") {
                    Text("phpMyAdmin uses the MariaDB accounts.", style = MaterialTheme.typography.bodyMedium)
                    KeyValueRow("Username", "root", mono = true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Password", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.42f))
                        Text("••••••••••••", modifier = Modifier.weight(0.58f))
                        IconButton(onClick = { context.copyToClipboard("MariaDB password", vm.rootPassword()) }) {
                            Icon(Icons.Outlined.ContentCopy, "Copy password")
                        }
                    }
                    if (!dbRunning) {
                        Text("MariaDB is not running; logging in will fail until it is started.",
                            color = LocalStatusColors.current.warning, style = MaterialTheme.typography.bodySmall)
                        FilledTonalButton(onClick = vm::startDatabase) { Text("Start MariaDB") }
                    }
                }

                SectionCard(title = "URL path") {
                    var path by rememberSaveable(s.phpMyAdminPath) { mutableStateOf(s.phpMyAdminPath) }
                    var error by remember { mutableStateOf<String?>(null) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = path, onValueChange = { path = it.trim(); error = null }, singleLine = true,
                            prefix = { Text("/") }, label = { Text("Path") }, isError = error != null,
                            supportingText = { Text(error ?: "A less guessable path reduces login attempts from the network.") },
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { error = vm.setPath(path) }, enabled = path != s.phpMyAdminPath) { Text("Save") }
                    }
                }

                SectionCard(title = "Compatibility") {
                    Text(
                        "phpMyAdmin ${PhpMyAdminRelease.VERSION} officially supports PHP up to ${PhpMyAdminRelease.SUPPORTED_PHP}; " +
                            "this app runs PHP ${vm.phpVersion ?: "8.5"}. It runs in its own PHP pool with deprecation notices " +
                            "hidden (the same combination Termux ships). If a page shows an error, check Logs › PHP errors.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }

                OutlinedButton(onClick = vm::install, enabled = state !is PhpMyAdminState.Working) { Text("Reinstall") }
                TextButton(onClick = { confirmUninstall = true }, enabled = state !is PhpMyAdminState.Working) {
                    Text("Uninstall", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    if (confirmUninstall) ConfirmDialog(
        "Uninstall phpMyAdmin?",
        "phpMyAdmin is removed from the app. Your databases are not affected.",
        "Uninstall", destructive = true, onConfirm = { vm.uninstall() }, onDismiss = { confirmUninstall = false },
    )
}
