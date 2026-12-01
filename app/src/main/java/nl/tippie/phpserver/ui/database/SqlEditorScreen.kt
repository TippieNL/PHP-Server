package nl.tippie.phpserver.ui.database

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import nl.tippie.phpserver.AppContainer
import nl.tippie.phpserver.core.ServerError
import nl.tippie.phpserver.core.database.HistoryEntry
import nl.tippie.phpserver.core.database.ResultTable
import nl.tippie.phpserver.core.database.SqlRunResult
import nl.tippie.phpserver.core.database.SqlScript
import nl.tippie.phpserver.core.server.ConfigLanguage
import nl.tippie.phpserver.core.server.ServiceId
import nl.tippie.phpserver.ui.components.ErrorCard
import nl.tippie.phpserver.ui.editor.CodeEditor
import nl.tippie.phpserver.ui.theme.LocalStatusColors
import nl.tippie.phpserver.ui.theme.MonoStyle
import nl.tippie.phpserver.ui.util.appViewModel
import nl.tippie.phpserver.ui.util.copyToClipboard
import java.text.DateFormat
import java.util.Date

class SqlEditorViewModel(private val c: AppContainer, initialDb: String?, initialSql: String?) : ViewModel() {
    private val db = c.core.databases
    private val history = c.core.sqlHistory

    val text = MutableStateFlow(TextFieldValue(initialSql.orEmpty()))
    private val _database = MutableStateFlow(initialDb)
    val database = _database.asStateFlow()
    private val _databases = MutableStateFlow<List<String>>(emptyList())
    val databases = _databases.asStateFlow()
    private val _running = MutableStateFlow(false)
    val running = _running.asStateFlow()
    private val _result = MutableStateFlow<SqlRunResult?>(null)
    val result = _result.asStateFlow()
    private val _error = MutableStateFlow<ServerError?>(null)
    val error = _error.asStateFlow()
    /** Destructive statements awaiting confirmation (and the SQL to run afterwards). */
    private val _confirm = MutableStateFlow<Pair<List<String>, String>?>(null)
    val confirm = _confirm.asStateFlow()
    private val _history = MutableStateFlow(history.load())
    val historyEntries = _history.asStateFlow()

    val mariaDbRunning get() = c.core.servers.statuses.value[ServiceId.MARIADB]?.isRunning == true

    init {
        viewModelScope.launch {
            runCatching { db.listDatabases().map { it.name } }.onSuccess { _databases.value = it }
        }
        if (!initialSql.isNullOrBlank()) run()
    }

    fun selectDatabase(name: String?) { _database.value = name }
    fun setText(v: TextFieldValue) { text.value = v }

    /** Runs the selection if there is one, otherwise the whole editor content. */
    fun run() {
        val v = text.value
        val sql = if (!v.selection.collapsed) v.text.substring(v.selection.min, v.selection.max) else v.text
        if (sql.isBlank()) return
        val destructive = SqlScript.destructiveStatements(sql)
        if (destructive.isNotEmpty()) _confirm.value = destructive to sql else execute(sql)
    }

    fun confirmRun() { _confirm.value?.second?.let(::execute); _confirm.value = null }
    fun cancelRun() { _confirm.value = null }

    private fun execute(sql: String) {
        if (_running.value) return
        if (!mariaDbRunning) {
            _error.value = ServerError("MariaDB is not running", "Start MariaDB, then run the query again.")
            return
        }
        _running.value = true
        _error.value = null
        viewModelScope.launch {
            try {
                val r = db.run(sql, _database.value)
                _result.value = r
                _history.value = history.add(sql, _database.value, r.error == null)
            } catch (e: Exception) {
                _error.value = e.toServerError("Query failed")
                _result.value = null
            } finally {
                _running.value = false
            }
        }
    }

    fun loadHistory(e: HistoryEntry) {
        text.value = TextFieldValue(e.sql)
        _database.value = e.database
    }

    fun clearHistory() { history.clear(); _history.value = emptyList() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SqlEditorScreen(initialDb: String?, initialSql: String?, onBack: () -> Unit) {
    val vm = appViewModel(key = "sql/$initialDb/${initialSql.hashCode()}") { SqlEditorViewModel(it, initialDb, initialSql) }
    val text by vm.text.collectAsStateWithLifecycle()
    val database by vm.database.collectAsStateWithLifecycle()
    val databases by vm.databases.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()
    val result by vm.result.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val confirm by vm.confirm.collectAsStateWithLifecycle()
    val history by vm.historyEntries.collectAsStateWithLifecycle()
    var dbMenu by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var cell by remember { mutableStateOf<Pair<String, String?>?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("SQL editor") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
                actions = { IconButton(onClick = { showHistory = true }) { Icon(Icons.Outlined.History, "History") } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box {
                    OutlinedButton(onClick = { dbMenu = true }) { Text(database ?: "No database", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    DropdownMenu(expanded = dbMenu, onDismissRequest = { dbMenu = false }) {
                        DropdownMenuItem(text = { Text("No database") }, onClick = { vm.selectDatabase(null); dbMenu = false })
                        databases.forEach { d -> DropdownMenuItem(text = { Text(d) }, onClick = { vm.selectDatabase(d); dbMenu = false }) }
                    }
                }
                Spacer(Modifier.weight(1f))
                Button(onClick = vm::run, enabled = !running && vm.mariaDbRunning) {
                    Icon(Icons.Outlined.PlayArrow, null); Spacer(Modifier.width(4.dp))
                    Text(if (text.selection.collapsed) "Run" else "Run selection")
                }
            }
            if (!vm.mariaDbRunning) Text("MariaDB is not running.", color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
            CodeEditor(
                value = text, onValueChange = vm::setText, language = ConfigLanguage.SQL,
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp).weight(0.4f),
            )
            HorizontalDivider()
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(Modifier.weight(0.6f), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                error?.let { e -> item { ErrorCard(e) } }
                result?.let { r -> results(r) { col, value -> cell = col to value } }
                if (result == null && error == null && !running) item {
                    Text("Write SQL and press Run. Separate statements with ';'. Select text to run only that part.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    confirm?.let { (stmts, _) ->
        AlertDialog(
            onDismissRequest = vm::cancelRun,
            title = { Text("Run ${stmts.size} destructive statement${if (stmts.size > 1) "s" else ""}?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("These change or delete data, structure or privileges and cannot be undone:")
                    Spacer(Modifier.width(8.dp))
                    stmts.forEach { Text("• " + it.take(200), style = MonoStyle, modifier = Modifier.padding(top = 4.dp)) }
                }
            },
            confirmButton = { TextButton(onClick = vm::confirmRun) { Text("Run", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = vm::cancelRun) { Text("Cancel") } },
        )
    }
    cell?.let { (col, value) ->
        val context = LocalContext.current
        AlertDialog(
            onDismissRequest = { cell = null },
            title = { Text(col) },
            text = {
                SelectionContainer(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                    Text(value ?: "NULL", style = MonoStyle, fontStyle = if (value == null) FontStyle.Italic else FontStyle.Normal)
                }
            },
            confirmButton = { TextButton(onClick = { cell = null }) { Text("Close") } },
            dismissButton = {
                if (value != null) TextButton(onClick = { context.copyToClipboard(col, value) }) {
                    Icon(Icons.Outlined.ContentCopy, null); Spacer(Modifier.width(4.dp)); Text("Copy")
                }
            },
        )
    }
    if (showHistory) ModalBottomSheet(onDismissRequest = { showHistory = false }) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("History", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (history.isNotEmpty()) TextButton(onClick = vm::clearHistory) { Text("Clear") }
            }
            if (history.isEmpty()) Text("No queries yet.", modifier = Modifier.padding(16.dp))
            LazyColumn {
                items(history) { e ->
                    ListItem(
                        headlineContent = { Text(e.sql, style = MonoStyle, maxLines = 3, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            Text("${e.database ?: "no database"} · ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(e.time))}" +
                                if (e.ok) "" else " · failed")
                        },
                        modifier = Modifier.clickable { vm.loadHistory(e); showHistory = false },
                    )
                }
            }
            Text("Passwords in statements are stored as '***'.", style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.results(r: SqlRunResult, onCell: (String, String?) -> Unit) {
    item {
        Text(
            "${r.statements.size} statement${if (r.statements.size == 1) "" else "s"} · ${r.durationMs} ms" +
                if (r.outputTruncated) " · output too large, some results omitted" else "",
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    r.statements.forEachIndexed { i, s ->
        item(key = "s$i") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(s.sql.lineSequence().first().take(120), style = MonoStyle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                when {
                    s.tables.isNotEmpty() -> s.tables.forEach { ResultGrid(it, onCell) }
                    s.affectedRows != null -> Text("${s.affectedRows} row${if (s.affectedRows == 1L) "" else "s"} affected",
                        color = LocalStatusColors.current.running)
                    else -> Text("OK", color = LocalStatusColors.current.running)
                }
            }
        }
    }
    r.error?.let { e ->
        item(key = "err") {
            ErrorCard(
                ServerError(
                    title = "Statement ${e.statementIndex + 1} failed" + (e.code?.let { " (error $it)" } ?: ""),
                    message = e.message,
                    suggestion = "Statements after it were not executed.",
                    details = e.statement,
                ),
            )
        }
    }
}

/** Monospace grid; long values are clipped (tap a cell for the full value). */
@Composable
private fun ResultGrid(t: ResultTable, onCell: (String, String?) -> Unit) {
    if (t.rows.isEmpty()) { Text("Empty result (0 rows)", fontStyle = FontStyle.Italic); return }
    var shown by remember(t) { mutableIntStateOf(200) }
    val widths = remember(t) {
        t.columns.indices.map { c ->
            val longest = (listOf(t.columns[c].length) + t.rows.take(100).map { (it.getOrNull(c) ?: "NULL").length }).max()
            (longest.coerceIn(4, 40) * 8 + 16).dp
        }
    }
    val header = MaterialTheme.colorScheme.surfaceContainerHigh
    Column {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            Column {
                Row(Modifier.background(header)) {
                    t.columns.forEachIndexed { c, name ->
                        Text(name, style = MonoStyle, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.width(widths[c]).padding(6.dp))
                    }
                }
                t.rows.take(shown).forEachIndexed { r, row ->
                    Row(Modifier.background(if (r % 2 == 1) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surface)) {
                        row.forEachIndexed { c, v ->
                            Text(
                                (v ?: "NULL").replace('\n', ' '), style = MonoStyle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                fontStyle = if (v == null) FontStyle.Italic else FontStyle.Normal,
                                color = if (v == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.width(widths[c]).clickable { onCell(t.columns[c], v) }.padding(6.dp),
                            )
                        }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${t.totalRows} row${if (t.totalRows == 1) "" else "s"}" +
                    when {
                        t.truncated -> " · first ${t.rows.size} kept (add LIMIT to see others)"
                        shown < t.rows.size -> " · showing $shown"
                        else -> ""
                    },
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
            )
            if (shown < t.rows.size) TextButton(onClick = { shown += 200 }) { Text("Show more") }
        }
    }
}
