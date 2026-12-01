package nl.tippie.phpserver.ui.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import nl.tippie.phpserver.AppContainer
import nl.tippie.phpserver.core.diagnostics.CheckResult
import nl.tippie.phpserver.core.diagnostics.CheckStatus
import nl.tippie.phpserver.ui.components.SectionCard
import nl.tippie.phpserver.ui.components.StatusDot
import nl.tippie.phpserver.ui.components.StatusTone
import nl.tippie.phpserver.ui.util.appViewModel

class DiagnosticsViewModel(private val c: AppContainer) : ViewModel() {
    private val _results = MutableStateFlow<List<CheckResult>>(emptyList())
    val results = _results.asStateFlow()
    private val _running = MutableStateFlow(false)
    val running = _running.asStateFlow()

    fun run() {
        if (_running.value) return
        _running.value = true
        _results.value = emptyList()
        viewModelScope.launch {
            try {
                c.core.diagnostics.run().collect { _results.value = _results.value + it }
            } catch (e: Exception) {
                _results.value = _results.value + CheckResult("Diagnostics", CheckStatus.FAIL, e.message ?: e.toString())
            } finally {
                _running.value = false
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val vm = appViewModel { DiagnosticsViewModel(it) }
    val results by vm.results.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()

    Scaffold(topBar = {
        TopAppBar(title = { Text("Diagnostics") }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
        })
    }) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                SectionCard {
                    Text(
                        "Tests the running stack end to end: process, port, HTTP on localhost and on the LAN address, " +
                            "PHP execution, PHP through the web server, and database connectivity. A temporary PHP file " +
                            "is written to the document root and deleted afterwards.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(onClick = vm::run, enabled = !running) {
                        Icon(Icons.Outlined.PlayArrow, null); Spacer(Modifier.width(6.dp))
                        Text(if (results.isEmpty()) "Run diagnostics" else "Run again")
                    }
                    if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            items(results) { r ->
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusDot(
                            when (r.status) {
                                CheckStatus.PASS -> StatusTone.RUNNING
                                CheckStatus.WARN -> StatusTone.WARNING
                                CheckStatus.FAIL -> StatusTone.ERROR
                                CheckStatus.SKIPPED -> StatusTone.STOPPED
                            },
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.name, style = MaterialTheme.typography.titleSmall)
                            Text(r.status.name, style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text(r.detail, style = MaterialTheme.typography.bodyMedium)
                    r.suggestion?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
