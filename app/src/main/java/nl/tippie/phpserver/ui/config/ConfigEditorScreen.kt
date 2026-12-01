package nl.tippie.phpserver.ui.config

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nl.tippie.phpserver.core.server.ServiceId
import nl.tippie.phpserver.ui.components.ConfirmDialog
import nl.tippie.phpserver.ui.editor.CodeEditor
import nl.tippie.phpserver.ui.theme.MonoStyle
import nl.tippie.phpserver.ui.util.appViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfigEditorScreen(id: ServiceId, index: Int, onBack: () -> Unit) {
    val vm = appViewModel(key = "${id.name}/$index") { ConfigEditorViewModel(it, id, index) }
    val state by vm.state.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val test by vm.test.collectAsStateWithLifecycle()
    val backups by vm.backups.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val readOnly = vm.file.managed

    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var replacement by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    var confirmRestore by remember { mutableStateOf(false) }
    var showBackups by remember { mutableStateOf(false) }

    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); vm.messageShown() } }
    BackHandler(enabled = state.dirty) { confirmLeave = true }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(vm.file.label + if (state.dirty) " •" else "")
                        Text(id.displayName, style = MaterialTheme.typography.bodySmall)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { if (state.dirty) confirmLeave = true else onBack() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back")
                    }
                },
                actions = {
                    if (!readOnly) {
                        IconButton(onClick = vm::undo, enabled = state.canUndo) { Icon(Icons.AutoMirrored.Outlined.Undo, "Undo") }
                        IconButton(onClick = vm::redo, enabled = state.canRedo) { Icon(Icons.AutoMirrored.Outlined.Redo, "Redo") }
                    }
                    IconButton(onClick = { searchOpen = !searchOpen }) { Icon(Icons.Outlined.Search, "Search") }
                    if (!readOnly) IconButton(onClick = vm::save, enabled = state.dirty) { Icon(Icons.Outlined.Save, "Save") }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Test configuration") }, onClick = { menu = false; vm.runTest() })
                        if (!readOnly) {
                            DropdownMenuItem(text = { Text("Restore default…") }, onClick = { menu = false; confirmRestore = true })
                            DropdownMenuItem(
                                text = { Text("Backups (${backups.size})") }, enabled = backups.isNotEmpty(),
                                onClick = { menu = false; showBackups = true },
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            if (readOnly) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(
                        "Generated from the app settings and rewritten on every start, so it is read-only here. " +
                            "Change the settings, or add overrides in the main configuration file.",
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(12.dp),
                    )
                }
            }
            if (searchOpen) {
                SearchBar(
                    query, { query = it }, replacement, { replacement = it }, readOnly,
                    count = vm.occurrences(query),
                    onNext = { vm.findNext(query) }, onPrev = { vm.findNext(query, backwards = true) },
                    onReplace = { vm.replaceCurrent(query, replacement) }, onReplaceAll = { vm.replaceAll(query, replacement) },
                    onClose = { searchOpen = false; query = "" },
                )
            }
            HorizontalDivider()
            if (state.loaded) {
                CodeEditor(
                    value = state.value, onValueChange = vm::onChange, language = vm.file.language,
                    search = if (searchOpen) query else "", readOnly = readOnly, modifier = Modifier.weight(1f),
                )
            }
        }
    }

    if (confirmLeave) ConfirmDialog(
        "Discard changes?", "Your edits to ${vm.file.label} have not been saved.", "Discard", destructive = true,
        onConfirm = onBack, onDismiss = { confirmLeave = false },
    )
    if (confirmRestore) ConfirmDialog(
        "Restore default?", "${vm.file.label} will be replaced by the default configuration. The current version is backed up first.",
        "Restore", destructive = true, onConfirm = vm::restoreDefault, onDismiss = { confirmRestore = false },
    )
    if (showBackups) AlertDialog(
        onDismissRequest = { showBackups = false },
        title = { Text("Backups") },
        text = {
            LazyColumn {
                items(backups) { b ->
                    ListItem(
                        headlineContent = { Text(b.name.removePrefix(vm.file.file.name + ".").removeSuffix(".bak")) },
                        supportingContent = { Text("${b.length()} bytes") },
                        trailingContent = { TextButton(onClick = { showBackups = false; vm.restoreBackup(b) }) { Text("Restore") } },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { showBackups = false }) { Text("Close") } },
    )
    test?.let { r ->
        AlertDialog(
            onDismissRequest = vm::dismissTest,
            title = { Text(if (r.ok) "Configuration valid" else "Configuration error") },
            text = { SelectionContainer { Text(r.output.take(4000), style = MonoStyle) } },
            confirmButton = { TextButton(onClick = vm::dismissTest) { Text("Close") } },
        )
    }
}

@Composable
private fun SearchBar(
    query: String, onQuery: (String) -> Unit,
    replacement: String, onReplacement: (String) -> Unit,
    readOnly: Boolean, count: Int,
    onNext: () -> Unit, onPrev: () -> Unit, onReplace: () -> Unit, onReplaceAll: () -> Unit, onClose: () -> Unit,
) {
    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                query, onQuery, singleLine = true, label = { Text("Find") }, modifier = Modifier.weight(1f),
                supportingText = if (query.isNotEmpty()) ({ Text("$count match${if (count == 1) "" else "es"}") }) else null,
            )
            IconButton(onClick = onPrev, enabled = count > 0) { Icon(Icons.Outlined.KeyboardArrowUp, "Previous") }
            IconButton(onClick = onNext, enabled = count > 0) { Icon(Icons.Outlined.KeyboardArrowDown, "Next") }
            IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Close search") }
        }
        if (!readOnly) Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(replacement, onReplacement, singleLine = true, label = { Text("Replace with") }, modifier = Modifier.weight(1f))
            TextButton(onClick = onReplace, enabled = count > 0) { Text("Replace") }
            TextButton(onClick = onReplaceAll, enabled = count > 0) { Text("All") }
        }
    }
}
