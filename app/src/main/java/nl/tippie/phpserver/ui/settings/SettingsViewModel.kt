package nl.tippie.phpserver.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import nl.tippie.phpserver.AppContainer
import nl.tippie.phpserver.core.AppPaths
import nl.tippie.phpserver.core.config.ServerSettings
import nl.tippie.phpserver.core.config.Validators
import nl.tippie.phpserver.core.security.SecurityItem

class SettingsViewModel(private val c: AppContainer) : ViewModel() {
    private val core = c.core
    val settings = core.settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val runtime = core.installer.state
    val privateDocRoot: String = core.paths.defaultInternalDocRoot.path
    val sharedDocRoot: String = AppPaths.SHARED_DOC_ROOT

    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()
    fun messageShown() { _message.value = null }

    fun update(transform: (ServerSettings) -> ServerSettings) = viewModelScope.launch { core.settings.update(transform) }

    /** Returns an error message, or null when the new document root was saved. */
    fun setDocumentRoot(path: String): String? {
        val clean = path.trim().trimEnd('/').ifEmpty { "/" }
        Validators.documentRoot(clean)?.let { return it }
        viewModelScope.launch {
            core.settings.update { it.copy(documentRoot = clean) }
            val running = core.servers.statuses.value.values.any { it.isRunning }
            _message.value = if (running) "Document root changed — restart the servers to apply" else "Document root changed"
        }
        return null
    }

    fun reinstallRuntime() = viewModelScope.launch {
        val running = core.servers.statuses.value.values.any { it.isRunning }
        if (running) { _message.value = "Stop all servers before reinstalling the runtimes"; return@launch }
        core.installer.ensureInstalled(force = true)
    }
}

class SecurityViewModel(private val c: AppContainer) : ViewModel() {
    private val _items = MutableStateFlow<List<SecurityItem>?>(null)
    val items = _items.asStateFlow()

    init { refresh() }

    fun refresh() = viewModelScope.launch {
        _items.value = c.core.security.evaluate(c.core.settings.current())
    }
}
