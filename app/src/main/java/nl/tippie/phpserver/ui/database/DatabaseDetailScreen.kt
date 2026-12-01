package nl.tippie.phpserver.ui.database

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import nl.tippie.phpserver.AppContainer
import nl.tippie.phpserver.core.ServerError
import nl.tippie.phpserver.core.database.DatabaseService
import nl.tippie.phpserver.core.database.TableInfo
import nl.tippie.phpserver.core.server.ServiceId
import nl.tippie.phpserver.ui.components.ConfirmDialog
import nl.tippie.phpserver.ui.components.ErrorCard
import nl.tippie.phpserver.ui.components.SectionCard
import nl.tippie.phpserver.ui.util.Format
import nl.tippie.phpserver.ui.util.appViewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DatabaseDetailViewModel(private val c: AppContainer, val name: String) : ViewModel() {
    private val db = c.core.databases
    val system = name.lowercase() in DatabaseService.SYSTEM_DATABASES
    val running get() = c.core.servers.statuses.value[ServiceId.MARIADB]?.isRunning == true

    private val _tables = MutableStateFlow<List<TableInfo>?>(null)
    val tables = _tables.asStateFlow()
    private val _busy = MutableStateFlow<String?>(null)
    val busy = _busy.asStateFlow()
    private val _error = MutableStateFlow<ServerError?>(null)
    val error = _error.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()
    private val _dropped = MutableStateFlow(false)
    val dropped = _dropped.asStateFlow()
    fun messageShown() { _message.value = null }
    fun dismissError() { _error.value = null }

    init { refresh() }

    fun refresh() = viewModelScope.launch {
        if (!running) { _error.value = ServerError("MariaDB is not running", "Start MariaDB to manage this database."); return@launch }
        runCatching { db.listTables(name) }
            .onSuccess { _tables.value = it; _error.value = null }
            .onFailure { _error.value = it.toServerError("Could not list tables") }
    }

    private fun task(label: String, block: suspend () -> String) {
        if (_busy.value != null) return
        _busy.value = label
        c.core.scope.launch {
            try { _message.value = block() } catch (e: Exception) { _error.value = e.toServerError("$label failed") }
            finally { _busy.value = null; refresh() }
        }
    }

    fun suggestedExportName(): String =
        "${name}_${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.sql"

    fun exportTo(context: Context, uri: Uri) = task("Exporting") {
        val tmp = File(c.core.paths.tmpDir, "export-${System.nanoTime()}.sql")
        try {
            db.export(name, tmp)
            DbFiles.copyToUri(context.applicationContext, tmp, uri)
            "Exported $name (${Format.bytes(tmp.length())})"
        } finally { tmp.delete() }
    }

    fun backup() = task("Backing up") { val b = db.backup(name); "Backup saved (${Format.bytes(b.sizeBytes)})" }

    fun import(context: Context, uri: Uri) = task("Importing") {
        val app = context.applicationContext
        val file = DbFiles.displayName(app, uri)
        val r = db.import(name, DbFiles.opener(app, uri), gzip = DbFiles.isGzip(app, uri))
        if (!r.ok) throw IllegalStateException("$file: ${r.message}")
        "Imported $file in ${Format.duration(r.durationMs)}"
    }

    fun drop() = task("Dropping") { db.dropDatabase(name); _dropped.value = true; "Database $name dropped" }

    fun browseSql(table: String) = db.browseSql(name, table)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DatabaseDetailScreen(name: String, onBack: () -> Unit, onOpenSql: (db: String, sql: String?) -> Unit) {
    val vm = appViewModel(key = "db/$name") { DatabaseDetailViewModel(it, name) }
    val tables by vm.tables.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val dropped by vm.dropped.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    var confirmDrop by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<Uri?>(null) }

    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); vm.messageShown() } }
    LaunchedEffect(dropped) { if (dropped) onBack() }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/sql")) { uri ->
        if (uri != null) vm.exportTo(context, uri)
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> pendingImport = uri }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(name) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
                actions = { IconButton(onClick = { onOpenSql(name, null) }) { Icon(Icons.Outlined.Code, "SQL editor") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (busy != null) item { Column { Text("$busy…"); LinearProgressIndicator(Modifier.fillMaxWidth()) } }
            error?.let { e -> item { ErrorCard(e) { TextButton(onClick = vm::dismissError) { Text("Dismiss") } } } }
            item {
                SectionCard(title = "Actions") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onOpenSql(name, null) }) { Icon(Icons.Outlined.Code, null); Spacer(Modifier.width(6.dp)); Text("SQL editor") }
                        FilledTonalButton(onClick = { export.launch(vm.suggestedExportName()) }, enabled = busy == null) {
                            Icon(Icons.Outlined.FileDownload, null); Spacer(Modifier.width(6.dp)); Text("Export…")
                        }
                        FilledTonalButton(onClick = vm::backup, enabled = busy == null && !vm.system) {
                            Icon(Icons.Outlined.Save, null); Spacer(Modifier.width(6.dp)); Text("Back up")
                        }
                        if (!vm.system) OutlinedButton(onClick = { import.launch(arrayOf("*/*")) }, enabled = busy == null) {
                            Icon(Icons.Outlined.FileUpload, null); Spacer(Modifier.width(6.dp)); Text("Import .sql…")
                        }
                    }
                    if (vm.system) Text("System database: read-only here.", style = MaterialTheme.typography.bodySmall)
                    else TextButton(onClick = { confirmDrop = true }, enabled = busy == null) {
                        Text("Drop database…", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            item { Text("Tables (${tables?.size ?: "…"})", style = MaterialTheme.typography.titleMedium) }
            if (tables?.isEmpty() == true) item { Text("No tables yet. Import an .sql file or create tables in the SQL editor.",
                color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(tables.orEmpty(), key = { it.name }) { t ->
                ListItem(
                    headlineContent = { Text(t.name) },
                    supportingContent = {
                        Text(listOfNotNull(
                            t.rows?.let { "≈$it rows" }, Format.bytes(t.sizeBytes), t.engine,
                            "view".takeIf { t.type.contains("VIEW") },
                        ).joinToString(" · "))
                    },
                    leadingContent = { Icon(Icons.Outlined.TableChart, null) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.clickable { onOpenSql(name, vm.browseSql(t.name)) },
                )
                HorizontalDivider()
            }
        }
    }

    if (confirmDrop) TypeToConfirmDialog(
        "Drop $name?", "All tables and data in $name are deleted permanently. Consider a backup first.",
        expected = name, confirmLabel = "Drop", onConfirm = vm::drop, onDismiss = { confirmDrop = false },
    )
    pendingImport?.let { uri ->
        ConfirmDialog(
            "Import into $name?",
            "${DbFiles.displayName(context, uri)} is executed against $name. Statements in the file may create, replace or delete tables.",
            "Import", destructive = true, onConfirm = { vm.import(context, uri) }, onDismiss = { pendingImport = null },
        )
    }
}
