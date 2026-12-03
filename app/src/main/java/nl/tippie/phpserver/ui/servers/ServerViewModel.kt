package nl.tippie.phpserver.ui.servers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import nl.tippie.phpserver.AppContainer
import nl.tippie.phpserver.core.config.PhpSettings
import nl.tippie.phpserver.core.config.ServerSettings
import nl.tippie.phpserver.core.config.Validators
import nl.tippie.phpserver.core.server.ConfigTestResult
import nl.tippie.phpserver.core.server.ServiceId
import nl.tippie.phpserver.core.server.ServiceStatus

data class PhpInfo(val version: String, val modules: List<String>, val error: String? = null)

class ServerViewModel(private val c: AppContainer, val id: ServiceId) : ViewModel() {
    private val core = c.core
    private val component = core.servers.component(id)

    val status: StateFlow<ServiceStatus> = component.status
    val settings: StateFlow<ServerSettings?> = core.settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val configFiles = component.configFiles()
    val runtime = core.installer.state
    val logSources = core.logs.sources().filter { it.service == id }

    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()
    fun messageShown() { _message.value = null }

    private val _testResult = MutableStateFlow<ConfigTestResult?>(null)
    val testResult = _testResult.asStateFlow()
    private val _testing = MutableStateFlow(false)
    val testing = _testing.asStateFlow()

    private val _phpInfo = MutableStateFlow<PhpInfo?>(null)
    val phpInfo = _phpInfo.asStateFlow()

    fun start() = c.controller.start(id)
    fun stop() = c.controller.stop(id)
    fun restart() = c.controller.restart(id)

    fun testConfiguration() {
        _testing.value = true
        viewModelScope.launch {
            _testResult.value = component.testConfiguration()
            _testing.value = false
        }
    }
    fun dismissTest() { _testResult.value = null }

    /** Returns a validation error or null on success. */
    fun setPort(port: Int?): String? {
        if (port == null) return "Enter a number"
        Validators.port(port)?.let { return it }
        viewModelScope.launch {
            core.settings.update { it.copy(ports = it.ports + (id to port)) }
            _message.value = if (status.value.isRunning) "Port saved — restart ${id.displayName} to apply" else "Port saved"
        }
        return null
    }

    fun setInStartAll(enabled: Boolean) = viewModelScope.launch {
        core.settings.update { s -> s.copy(enabledServices = if (enabled) s.enabledServices + id else s.enabledServices - id) }
    }

    /** Makes this the default web server; the previous default is removed from "Start all" to avoid port clashes. */
    fun makeDefaultWebServer() = viewModelScope.launch {
        core.settings.update { s ->
            val others = ServiceId.webServers.filter { it != id && s.port(it) == s.port(id) }.toSet()
            s.copy(webServer = id, enabledServices = s.enabledServices - others + id)
        }
        _message.value = "${id.displayName} is now the default web server"
    }

    fun setWebLan(on: Boolean) = viewModelScope.launch {
        core.settings.update { it.copy(webLanAccess = on) }
        if (status.value.isRunning) _message.value = "Restart the web server to apply"
    }

    fun setDbLan(on: Boolean) = viewModelScope.launch {
        core.settings.update { it.copy(dbLanAccess = on) }
        if (status.value.isRunning) _message.value = "Restart MariaDB to apply"
    }

    /** Returns field -> error for invalid values; saves when everything is valid. */
    fun savePhp(php: PhpSettings): Map<String, String> {
        val errors = buildMap {
            Validators.phpSize(php.memoryLimit)?.let { put("memory", it) }
            Validators.phpSize(php.uploadMaxFilesize)?.let { put("upload", it) }
            Validators.phpSize(php.postMaxSize)?.let { put("post", it) }
            Validators.timezone(php.timezone)?.let { put("tz", it) }
            if (php.maxExecutionTime < 0) put("exec", "Must be 0 (unlimited) or more")
        }
        if (errors.isEmpty()) viewModelScope.launch {
            core.settings.update { it.copy(php = php) }
            _message.value = if (status.value.isRunning) "Saved — restart PHP-FPM (and the web server for upload limits) to apply" else "Saved"
        }
        return errors
    }

    /** Loadable PHP extensions bundled with the runtime (e.g. gd). */
    val phpExtensions: List<String> get() = core.servers.phpFpm.availableExtensions()

    fun setExtensionEnabled(name: String, enabled: Boolean) = viewModelScope.launch {
        core.settings.update { s ->
            s.copy(phpDisabledExtensions = if (enabled) s.phpDisabledExtensions - name else s.phpDisabledExtensions + name)
        }
        _message.value = if (status.value.isRunning) "Restart PHP-FPM to ${if (enabled) "load" else "unload"} $name" else
            "$name will be ${if (enabled) "loaded" else "skipped"} when PHP-FPM starts"
    }

    fun loadPhpInfo() = viewModelScope.launch {
        val v = core.php.version()
        val m = core.php.modules()
        _phpInfo.value = if (v.ok && m.ok) {
            PhpInfo(v.output.trim(), m.output.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("[") })
        } else PhpInfo("", emptyList(), (v.output + "\n" + m.output).trim().take(2000).ifBlank { "PHP exited with ${v.exitCode}" })
    }

    fun mariaDbRootPassword(): String = runCatching { core.servers.mariadb.rootPassword() }.getOrElse { "(unavailable: ${it.message})" }
    val mariaDbDataDir: String get() = core.paths.mariadbDataDir.path
    val mariaDbInitialized: Boolean get() = core.servers.mariadb.isInitialized
    val mariaDbSocket: String get() = core.paths.mariadbSocket.path
}
