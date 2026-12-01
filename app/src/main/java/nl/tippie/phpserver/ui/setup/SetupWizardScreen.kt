package nl.tippie.phpserver.ui.setup

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import nl.tippie.phpserver.AppContainer
import nl.tippie.phpserver.core.AppPaths
import nl.tippie.phpserver.core.config.Validators
import nl.tippie.phpserver.core.runtime.RuntimeState
import nl.tippie.phpserver.core.server.ServiceId
import nl.tippie.phpserver.ui.components.ErrorCard
import nl.tippie.phpserver.ui.components.KeyValueRow
import nl.tippie.phpserver.ui.components.SectionCard
import nl.tippie.phpserver.ui.settings.RadioRow
import nl.tippie.phpserver.ui.settings.ToggleRow
import nl.tippie.phpserver.ui.util.StorageAccess
import nl.tippie.phpserver.ui.util.appViewModel
import nl.tippie.phpserver.ui.util.rememberStorageAccessRequester

class SetupViewModel(private val c: AppContainer) : ViewModel() {
    val runtime = c.core.installer.state
    val privateDocRoot = c.core.paths.defaultInternalDocRoot.path

    fun installRuntime() = viewModelScope.launch { c.core.installer.ensureInstalled() }

    fun isBundled(id: ServiceId) = c.core.servers.component(id).isInstalled()

    fun finish(config: SetupConfig, startNow: Boolean) = viewModelScope.launch {
        c.core.settings.update { s ->
            val enabled = buildSet {
                add(config.webServer)
                if (config.php && isBundled(ServiceId.PHP_FPM)) add(ServiceId.PHP_FPM)
                if (config.mariadb && isBundled(ServiceId.MARIADB)) add(ServiceId.MARIADB)
            }
            s.copy(
                setupCompleted = true,
                documentRoot = config.documentRoot,
                webServer = config.webServer,
                enabledServices = enabled,
                ports = s.ports + (config.webServer to config.httpPort) + (ServiceId.MARIADB to config.dbPort),
                webLanAccess = config.lan,
            )
        }
        if (startNow) c.controller.startAll()
    }
}

data class SetupConfig(
    val documentRoot: String,
    val webServer: ServiceId = ServiceId.NGINX,
    val httpPort: Int = 8080,
    val lan: Boolean = true,
    val php: Boolean = true,
    val mariadb: Boolean = true,
    val dbPort: Int = 3306,
)

private const val STEPS = 6

/** First-run wizard: welcome → permissions → storage → runtime → configuration → done. */
@Composable
fun SetupWizardScreen() {
    val vm = appViewModel { SetupViewModel(it) }
    var step by rememberSaveable { mutableStateOf(0) }
    var docRoot by rememberSaveable { mutableStateOf(vm.privateDocRoot) }
    var web by rememberSaveable { mutableStateOf(ServiceId.NGINX) }
    var port by rememberSaveable { mutableStateOf("8080") }
    var lan by rememberSaveable { mutableStateOf(true) }
    var php by rememberSaveable { mutableStateOf(true) }
    var db by rememberSaveable { mutableStateOf(true) }
    var dbPort by rememberSaveable { mutableStateOf("3306") }
    val runtime by vm.runtime.collectAsStateWithLifecycle()

    BackHandler(enabled = step > 0) { step-- }

    val portError = port.toIntOrNull()?.let(Validators::port) ?: "Enter a port"
    val dbPortError = dbPort.toIntOrNull()?.let(Validators::port) ?: "Enter a port"
    val portClash = db && port == dbPort
    val canContinue = when (step) {
        // Failed/NotBundled may continue: the dashboard explains the problem and Settings stay reachable.
        3 -> runtime is RuntimeState.Ready || runtime is RuntimeState.NotBundled || runtime is RuntimeState.Failed
        4 -> Validators.port(port.toIntOrNull() ?: 0) == null && (!db || Validators.port(dbPort.toIntOrNull() ?: 0) == null) && !portClash
        else -> true
    }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp)) {
            LinearProgressIndicator(progress = { (step + 1f) / STEPS }, modifier = Modifier.fillMaxWidth())
            Text("Step ${step + 1} of $STEPS", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
            AnimatedContent(step, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "step",
                modifier = Modifier.weight(1f).fillMaxWidth()) { s ->
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp).widthIn(max = 640.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    when (s) {
                        0 -> Welcome()
                        1 -> Permissions()
                        2 -> Storage(docRoot, vm.privateDocRoot) { docRoot = it }
                        3 -> Runtime(runtime, vm::installRuntime)
                        4 -> {
                            Text("Server configuration", style = MaterialTheme.typography.headlineSmall)
                            SectionCard(title = "Web server") {
                                ServiceId.webServers.forEach { w ->
                                    val bundled = vm.isBundled(w)
                                    RadioRow(w.displayName, if (bundled) null else "Not included in this build", web == w) {
                                        if (bundled) web = w
                                    }
                                }
                                PortInput("HTTP port", port, portError) { port = it }
                                ToggleRow("Allow LAN access", "Reachable from other devices on your Wi-Fi", lan) { lan = it }
                            }
                            SectionCard(title = "PHP & database") {
                                ToggleRow("PHP (PHP-FPM)", "Run .php files", php && vm.isBundled(ServiceId.PHP_FPM)) { php = it }
                                ToggleRow("MariaDB", "MySQL-compatible database, local access only", db && vm.isBundled(ServiceId.MARIADB)) { db = it }
                                if (db) PortInput("MariaDB port", dbPort, if (portClash) "Must differ from the HTTP port" else dbPortError) { dbPort = it }
                            }
                            Text("FTP is not available in this version.", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        else -> Done(docRoot, web, port, lan, php, db)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (step > 0) TextButton(onClick = { step-- }) { Text("Back") }
                Spacer(Modifier.weight(1f))
                val config = { SetupConfig(docRoot, web, port.toInt(), lan, php, db, dbPort.toIntOrNull() ?: 3306) }
                if (step < STEPS - 1) {
                    Button(onClick = { step++ }, enabled = canContinue) { Text("Continue") }
                } else {
                    OutlinedButton(onClick = { vm.finish(config(), startNow = false) }) { Text("Finish") }
                    Spacer(Modifier.size(8.dp))
                    Button(onClick = { vm.finish(config(), startNow = true) }) { Text("Start servers") }
                }
            }
        }
    }
}

@Composable
private fun PortInput(label: String, value: String, error: String?, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = { onChange(it.filter(Char::isDigit).take(5)) }, label = { Text(label) },
        singleLine = true, isError = error != null, supportingText = error?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun Welcome() {
    Icon(Icons.Outlined.Dns, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
    Text("Turn this device into a web server", style = MaterialTheme.typography.headlineSmall)
    Text(
        "PHP Server runs real Nginx, Apache or Lighttpd with PHP-FPM and MariaDB on your Android device. Host PHP " +
            "applications such as WordPress, test APIs and static sites, and open them from any device on your Wi-Fi.",
        style = MaterialTheme.typography.bodyLarge,
    )
    SectionCard {
        Text("Good to know", style = MaterialTheme.typography.titleSmall)
        Text("• Servers keep running in the background while a notification is shown.")
        Text("• Ports below 1024 (like 80) are not available without root; the default is 8080.")
        Text("• Android may still stop the servers under memory pressure; you will be told when that happens.")
    }
}

@Composable
private fun Permissions() {
    val context = LocalContext.current
    var notifGranted by remember { mutableStateOf(hasNotificationPermission(context)) }
    var batteryOk by remember { mutableStateOf(true) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notifGranted = it }
    LifecycleResumeEffect(Unit) {
        notifGranted = hasNotificationPermission(context)
        batteryOk = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        onPauseOrDispose { }
    }
    Text("Permissions", style = MaterialTheme.typography.headlineSmall)
    Text("Only what the servers need. Both are optional but recommended.", style = MaterialTheme.typography.bodyMedium)
    SectionCard(title = "Notifications") {
        Text("Shows server status, the server address and Stop/Restart controls, and warns when a server crashes.")
        if (notifGranted) Text("Granted ✓", color = MaterialTheme.colorScheme.primary)
        else Button(onClick = { if (Build.VERSION.SDK_INT >= 33) launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Allow notifications") }
    }
    SectionCard(title = "Unrestricted battery usage") {
        Text("Prevents Android from stopping the servers when the screen is off.")
        if (batteryOk) Text("Unrestricted ✓", color = MaterialTheme.colorScheme.primary)
        else OutlinedButton(onClick = { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }) {
            Text("Open battery settings")
        }
    }
}

private fun hasNotificationPermission(context: android.content.Context) =
    Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

@Composable
private fun Storage(docRoot: String, privateRoot: String, onChange: (String) -> Unit) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(StorageAccess.hasSharedStorageAccess(context)) }
    val request = rememberStorageAccessRequester {
        granted = StorageAccess.hasSharedStorageAccess(context)
        if (granted) onChange(AppPaths.SHARED_DOC_ROOT)
    }
    LifecycleResumeEffect(Unit) {
        granted = StorageAccess.hasSharedStorageAccess(context)
        onPauseOrDispose { }
    }
    Text("Website files", style = MaterialTheme.typography.headlineSmall)
    Text("Where the document root (htdocs) lives.", style = MaterialTheme.typography.bodyMedium)
    SectionCard {
        RadioRow(
            "Shared storage — ${AppPaths.SHARED_DOC_ROOT}",
            "Edit files with any app or over USB. Requires \"All files access\"" + if (granted) " (granted)." else ".",
            docRoot == AppPaths.SHARED_DOC_ROOT,
        ) { if (granted) onChange(AppPaths.SHARED_DOC_ROOT) else request() }
        RadioRow(
            "App storage (private)",
            "No permission needed and faster, but other apps cannot see the files.",
            docRoot == privateRoot,
        ) { onChange(privateRoot) }
    }
    Text(
        "The database is always stored in private app storage: MariaDB needs file locking that shared storage does not provide.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Runtime(state: RuntimeState, onInstall: () -> Unit) {
    Text("Server runtimes", style = MaterialTheme.typography.headlineSmall)
    when (state) {
        RuntimeState.Checking -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(20.dp)); Spacer(Modifier.size(12.dp)); Text("Checking bundled runtimes…")
        }
        is RuntimeState.Installing -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(20.dp)); Spacer(Modifier.size(12.dp)); Text(state.step)
        }
        is RuntimeState.Ready -> SectionCard(title = "Installed") {
            listOf("nginx" to "Nginx", "apache2" to "Apache", "lighttpd" to "Lighttpd", "php" to "PHP", "mariadb" to "MariaDB")
                .forEach { (pkg, label) -> KeyValueRow(label, state.manifest.packageVersion(pkg) ?: "not bundled") }
            KeyValueRow("Architecture", state.manifest.abi)
        }
        is RuntimeState.NotBundled -> {
            ErrorCard(nl.tippie.phpserver.core.ServerError("Runtimes missing from this build", state.reason,
                "Build the APK after running scripts/fetch_runtimes.py (see README)."))
        }
        is RuntimeState.Failed -> {
            ErrorCard(state.error)
            Button(onClick = onInstall) { Text("Retry") }
        }
    }
}

@Composable
private fun Done(docRoot: String, web: ServiceId, port: String, lan: Boolean, php: Boolean, db: Boolean) {
    Text("Ready", style = MaterialTheme.typography.headlineSmall)
    SectionCard(title = "Your environment") {
        KeyValueRow("Web server", "${web.displayName} on port $port")
        KeyValueRow("Access", if (lan) "This device + local network" else "This device only")
        KeyValueRow("PHP", if (php) "Enabled" else "Off")
        KeyValueRow("MariaDB", if (db) "Enabled (local only)" else "Off")
        KeyValueRow("Document root", docRoot, mono = true)
    }
    Text("An empty document root gets a small index.php so you can verify PHP works.", style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}
