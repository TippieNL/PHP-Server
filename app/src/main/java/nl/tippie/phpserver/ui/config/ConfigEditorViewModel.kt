package nl.tippie.phpserver.ui.config

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nl.tippie.phpserver.AppContainer
import nl.tippie.phpserver.core.server.ConfigTestResult
import nl.tippie.phpserver.core.server.ServiceId
import java.io.File

data class EditorState(
    val value: TextFieldValue = TextFieldValue(""),
    val original: String = "",
    val loaded: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
) {
    val dirty: Boolean get() = loaded && value.text != original
}

class ConfigEditorViewModel(private val c: AppContainer, id: ServiceId, index: Int) : ViewModel() {
    private val component = c.core.servers.component(id)
    val file = component.configFiles()[index]
    private val configs = c.core.configs

    private val _state = MutableStateFlow(EditorState())
    val state = _state.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()
    private val _test = MutableStateFlow<ConfigTestResult?>(null)
    val test = _test.asStateFlow()
    private val _backups = MutableStateFlow<List<File>>(emptyList())
    val backups = _backups.asStateFlow()

    // Undo history: snapshots of text; consecutive keystrokes within 800 ms are merged.
    private val undo = ArrayDeque<TextFieldValue>()
    private val redo = ArrayDeque<TextFieldValue>()
    private var lastEdit = 0L

    init { reload() }

    fun reload() = viewModelScope.launch {
        val text = withContext(Dispatchers.IO) { configs.read(file.file) }
        undo.clear(); redo.clear()
        _state.value = EditorState(TextFieldValue(text), text, loaded = true)
        _backups.value = withContext(Dispatchers.IO) { configs.backups(file.file) }
    }

    fun onChange(v: TextFieldValue) {
        val cur = _state.value.value
        if (v.text != cur.text) {
            val now = System.currentTimeMillis()
            if (now - lastEdit > 800 || undo.isEmpty()) {
                undo.addLast(cur)
                if (undo.size > 200) undo.removeFirst()
            }
            lastEdit = now
            redo.clear()
        }
        _state.update { it.copy(value = v, canUndo = undo.isNotEmpty(), canRedo = redo.isNotEmpty()) }
    }

    fun undo() {
        val prev = undo.removeLastOrNull() ?: return
        redo.addLast(_state.value.value)
        lastEdit = 0
        _state.update { it.copy(value = prev, canUndo = undo.isNotEmpty(), canRedo = true) }
    }

    fun redo() {
        val next = redo.removeLastOrNull() ?: return
        undo.addLast(_state.value.value)
        lastEdit = 0
        _state.update { it.copy(value = next, canUndo = true, canRedo = redo.isNotEmpty()) }
    }

    /** Saves (previous version is backed up by ConfigFileManager), then validates with the server's own checker. */
    fun save() = viewModelScope.launch {
        val text = _state.value.value.text
        runCatching { withContext(Dispatchers.IO) { configs.write(file.file, text) } }
            .onSuccess {
                _state.update { it.copy(original = text) }
                _backups.value = withContext(Dispatchers.IO) { configs.backups(file.file) }
                _test.value = component.testConfiguration()
                _message.value = "Saved. Restart ${component.id.displayName} to apply."
            }
            .onFailure { _message.value = "Save failed: ${it.message}" }
    }

    fun restoreDefault() = viewModelScope.launch {
        runCatching { withContext(Dispatchers.IO) { component.restoreDefault(file) } }
            .onSuccess { reload(); _message.value = "Default restored (previous version backed up)" }
            .onFailure { _message.value = "Restore failed: ${it.message}" }
    }

    fun restoreBackup(backup: File) = viewModelScope.launch {
        runCatching { withContext(Dispatchers.IO) { configs.restore(file.file, backup) } }
            .onSuccess { reload(); _message.value = "Restored ${backup.name}" }
            .onFailure { _message.value = "Restore failed: ${it.message}" }
    }

    fun runTest() = viewModelScope.launch { _test.value = component.testConfiguration() }
    fun dismissTest() { _test.value = null }
    fun messageShown() { _message.value = null }

    // ---------------------------------------------------------------- search

    fun findNext(query: String, backwards: Boolean = false) {
        if (query.isEmpty()) return
        val v = _state.value.value
        val text = v.text
        val idx = if (backwards) {
            text.lastIndexOf(query, (v.selection.min - 1).coerceAtLeast(0), ignoreCase = true)
                .takeIf { it >= 0 && it < v.selection.min } ?: text.lastIndexOf(query, ignoreCase = true)
        } else {
            text.indexOf(query, v.selection.max, ignoreCase = true).takeIf { it >= 0 } ?: text.indexOf(query, ignoreCase = true)
        }
        if (idx >= 0) _state.update { it.copy(value = v.copy(selection = TextRange(idx, idx + query.length))) }
        else _message.value = "\"$query\" not found"
    }

    fun replaceCurrent(query: String, replacement: String) {
        val v = _state.value.value
        val sel = v.text.substring(v.selection.min, v.selection.max)
        if (!sel.equals(query, ignoreCase = true)) { findNext(query); return }
        val text = v.text.replaceRange(v.selection.min, v.selection.max, replacement)
        onChange(TextFieldValue(text, TextRange(v.selection.min + replacement.length)))
        findNext(query)
    }

    fun replaceAll(query: String, replacement: String) {
        if (query.isEmpty()) return
        val v = _state.value.value
        val count = Regex(Regex.escape(query), RegexOption.IGNORE_CASE).findAll(v.text).count()
        if (count == 0) { _message.value = "\"$query\" not found"; return }
        lastEdit = 0
        onChange(TextFieldValue(v.text.replace(query, replacement, ignoreCase = true)))
        _message.value = "Replaced $count occurrence${if (count > 1) "s" else ""}"
    }

    fun occurrences(query: String): Int =
        if (query.isEmpty()) 0 else Regex(Regex.escape(query), RegexOption.IGNORE_CASE).findAll(_state.value.value.text).count()
}
