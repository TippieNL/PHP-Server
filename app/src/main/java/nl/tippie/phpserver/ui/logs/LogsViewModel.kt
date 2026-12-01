package nl.tippie.phpserver.ui.logs

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import nl.tippie.phpserver.AppContainer
import nl.tippie.phpserver.core.logs.LogLine
import nl.tippie.phpserver.core.logs.LogSource
import nl.tippie.phpserver.core.logs.Severity

class LogsViewModel(private val c: AppContainer, initialSource: String?) : ViewModel() {
    private val repo = c.core.logs
    val sources: List<LogSource> = repo.sources()

    private val _source = MutableStateFlow(sources.firstOrNull { it.id == initialSource } ?: defaultSource())
    val source = _source.asStateFlow()
    private val _lines = MutableStateFlow<List<LogLine>>(emptyList())
    val lines = _lines.asStateFlow()
    private val _live = MutableStateFlow(true)
    val live = _live.asStateFlow()
    val severities = MutableStateFlow(Severity.entries.toSet())
    val query = MutableStateFlow("")

    private var job: Job? = null

    init { load() }

    /** The error log of the first service that has a non-empty one, else the app log. */
    private fun defaultSource(): LogSource =
        sources.firstOrNull { it.file.length() > 0 && ("error" in it.id || it.id.endsWith(".log") && it.service != null) }
            ?: sources.last()

    fun select(s: LogSource) { _source.value = s; load() }

    fun setLive(on: Boolean) { _live.value = on; load() }

    fun toggleSeverity(s: Severity) = severities.update { if (s in it && it.size > 1) it - s else it + s }

    fun load() {
        job?.cancel()
        val src = _source.value
        job = viewModelScope.launch {
            if (_live.value) {
                var first = true
                repo.follow(src).collect { chunk ->
                    _lines.value = if (first) chunk else (_lines.value + chunk).takeLast(MAX_LINES)
                    first = false
                }
            } else {
                _lines.value = repo.read(src).takeLast(MAX_LINES)
            }
        }
    }

    fun clear() = viewModelScope.launch {
        repo.clear(_source.value)
        load()
    }

    fun filtered(lines: List<LogLine>, sev: Set<Severity>, q: String): List<LogLine> =
        lines.filter { it.severity in sev && (q.isBlank() || it.text.contains(q, ignoreCase = true)) }

    private companion object { const val MAX_LINES = 5000 }
}
