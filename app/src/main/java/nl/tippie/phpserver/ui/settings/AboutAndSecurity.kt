package nl.tippie.phpserver.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nl.tippie.phpserver.BuildConfig
import nl.tippie.phpserver.container
import nl.tippie.phpserver.core.runtime.RuntimeManifest
import nl.tippie.phpserver.core.security.Risk
import nl.tippie.phpserver.ui.components.KeyValueRow
import nl.tippie.phpserver.ui.components.SectionCard
import nl.tippie.phpserver.ui.components.StatusDot
import nl.tippie.phpserver.ui.components.StatusTone
import nl.tippie.phpserver.ui.theme.MonoStyle
import nl.tippie.phpserver.ui.util.appViewModel
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(onBack: () -> Unit) {
    val core = LocalContext.current.container.core
    val runtime by core.installer.state.collectAsStateWithLifecycle()
    val manifest = (runtime as? nl.tippie.phpserver.core.runtime.RuntimeState.Ready)?.manifest
    var licence by remember { mutableStateOf<File?>(null) }

    Scaffold(topBar = {
        TopAppBar(title = { Text("About") }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
        })
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                SectionCard(title = "PHP Server") {
                    KeyValueRow("Version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    Text(
                        "Runs real Nginx, Apache, Lighttpd, PHP-FPM and MariaDB processes on your device. The server " +
                            "binaries are unmodified Android builds from the Termux project, packaged as native libraries " +
                            "so Android allows them to be executed.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            if (manifest != null) {
                item {
                    SectionCard(title = "Bundled runtimes") {
                        listOf("php" to "PHP", "nginx" to "Nginx", "apache2" to "Apache", "lighttpd" to "Lighttpd", "mariadb" to "MariaDB", "openssl" to "OpenSSL")
                            .forEach { (pkg, label) -> manifest.packageVersion(pkg)?.let { KeyValueRow(label, it) } }
                        KeyValueRow("Architecture", manifest.abi)
                        KeyValueRow("Packages", manifest.packages.size.toString())
                    }
                }
                item { Text("Open-source licences", style = MaterialTheme.typography.titleMedium) }
                items(manifest.licenses) { name ->
                    TextButton(onClick = { licence = File(core.paths.licensesDir, "$name.txt") }) {
                        Text("$name ${manifest.packages[name]?.let(RuntimeManifest::cleanVersion).orEmpty()}")
                    }
                }
            }
        }
    }
    licence?.let { f ->
        AlertDialog(
            onDismissRequest = { licence = null },
            title = { Text(f.nameWithoutExtension) },
            text = {
                Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                    Text(runCatching { f.readText() }.getOrDefault("Licence text not available."), style = MonoStyle)
                }
            },
            confirmButton = { TextButton(onClick = { licence = null }) { Text("Close") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecurityScreen(onBack: () -> Unit) {
    val vm = appViewModel { SecurityViewModel(it) }
    val items by vm.items.collectAsStateWithLifecycle()
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Security checklist") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
            actions = { IconButton(onClick = { vm.refresh() }) { Icon(Icons.Outlined.Refresh, "Re-check") } },
        )
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(items.orEmpty()) { item ->
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusDot(
                            when (item.risk) {
                                Risk.OK -> StatusTone.RUNNING
                                Risk.INFO -> StatusTone.STOPPED
                                Risk.WARNING -> StatusTone.WARNING
                                Risk.CRITICAL -> StatusTone.ERROR
                            },
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(item.title, style = MaterialTheme.typography.titleSmall)
                    }
                    Text(item.detail, style = MaterialTheme.typography.bodyMedium)
                    item.fix?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }
}
