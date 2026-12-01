package nl.tippie.phpserver.ui.logs

import android.content.Intent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nl.tippie.phpserver.core.logs.Severity
import nl.tippie.phpserver.ui.components.ConfirmDialog
import nl.tippie.phpserver.ui.theme.LocalStatusColors
import nl.tippie.phpserver.ui.theme.MonoStyle
import nl.tippie.phpserver.ui.util.Format
import nl.tippie.phpserver.ui.util.appViewModel
import nl.tippie.phpserver.ui.util.copyToClipboard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(initialSource: String?) {
    val vm = appViewModel(key = "logs/$initialSource") { LogsViewModel(it, initialSource) }
    val source by vm.source.collectAsStateWithLifecycle()
    val lines by vm.lines.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val severities by vm.severities.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val shown = remember(lines, severities, query) { vm.filtered(lines, severities, query) }

    // Follow the tail while live and the user is at the bottom.
    LaunchedEffect(shown.size, live) {
        if (live && shown.isNotEmpty()) listState.scrollToItem(shown.lastIndex)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Logs")
                        Text("${source.label} · ${Format.bytes(source.file.length())}", style = MaterialTheme.typography.bodySmall)
                    }
                },
                actions = {
                    IconButton(onClick = { searchOpen = !searchOpen }) { Icon(Icons.Outlined.Search, "Search") }
                    IconButton(onClick = vm::load) { Icon(Icons.Outlined.Refresh, "Refresh") }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("Copy visible lines") }, leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) },
                            onClick = { menu = false; context.copyToClipboard("Log", shown.joinToString("\n") { it.text }) },
                        )
                        DropdownMenuItem(
                            text = { Text("Share log file") }, leadingIcon = { Icon(Icons.Outlined.Share, null) },
                            enabled = source.file.exists(),
                            onClick = {
                                menu = false
                                val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", source.file)
                                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                context.startActivity(Intent.createChooser(send, source.file.name))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Clear log…") }, leadingIcon = { Icon(Icons.Outlined.DeleteSweep, null) },
                            onClick = { menu = false; confirmClear = true },
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                vm.sources.forEach { s ->
                    FilterChip(selected = s == source, onClick = { vm.select(s) }, label = { Text(s.label) })
                }
            }
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(selected = live, onClick = { vm.setLive(!live) }, label = { Text(if (live) "Live" else "Paused") })
                Severity.entries.reversed().forEach { sev ->
                    FilterChip(selected = sev in severities, onClick = { vm.toggleSeverity(sev) }, label = { Text(sev.name) })
                }
            }
            if (searchOpen) {
                OutlinedTextField(
                    value = query, onValueChange = { vm.query.value = it }, singleLine = true, label = { Text("Filter text") },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                )
            }
            if (shown.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (lines.isEmpty()) "This log is empty." else "No lines match the filters.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                val colors = LocalStatusColors.current
                SelectionContainer(Modifier.weight(1f)) {
                    LazyColumn(state = listState, contentPadding = PaddingValues(12.dp)) {
                        items(shown, key = { it.number }) { line ->
                            Text(
                                line.text, style = MonoStyle,
                                color = when (line.severity) {
                                    Severity.ERROR -> colors.error
                                    Severity.WARNING -> colors.warning
                                    Severity.DEBUG -> MaterialTheme.colorScheme.onSurfaceVariant
                                    Severity.INFO -> MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.padding(vertical = 1.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) ConfirmDialog(
        "Clear log?", "All entries in ${source.file.name} will be deleted. This cannot be undone.", "Clear",
        destructive = true, onConfirm = vm::clear, onDismiss = { confirmClear = false },
    )
}
