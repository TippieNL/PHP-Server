package nl.tippie.phpserver.ui.database

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import nl.tippie.phpserver.AppContainer
import nl.tippie.phpserver.core.ServerError
import nl.tippie.phpserver.core.database.BackupFile
import nl.tippie.phpserver.core.database.DatabaseInfo
import nl.tippie.phpserver.core.database.DbServerInfo
import nl.tippie.phpserver.core.database.DbUser
import nl.tippie.phpserver.core.security.SecretStore
import nl.tippie.phpserver.core.server.ServiceId
import nl.tippie.phpserver.core.server.ServiceState

/**
 * Databases overview, users and backups. Long-running work (backups, restores)
 * runs in the app scope so it finishes even if the screen is closed.
 */
class DatabasesViewModel(private val c: AppContainer) : ViewModel() {
    private val core = c.core
    private val db = core.databases

    val running: StateFlow<Boolean> = core.servers.statuses.map { it[ServiceId.MARIADB]?.isRunning == true }
        .distinctUntilChanged().stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val starting: StateFlow<Boolean> = core.servers.statuses.map { it[ServiceId.MARIADB]?.state == ServiceState.Starting }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _info = MutableStateFlow<DbServerInfo?>(null)
    val info = _info.asStateFlow()
    private val _databases = MutableStateFlow<List<DatabaseInfo>>(emptyList())
    val databases = _databases.asStateFlow()
    private val _users = MutableStateFlow<List<DbUser>>(emptyList())
    val users = _users.asStateFlow()
    private val _backups = MutableStateFlow(db.listBackups())
    val backups = _backups.asStateFlow()
    private val _grants = MutableStateFlow<Map<DbUser, List<String>>>(emptyMap())
    val grants = _grants.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading = _loading.asStateFlow()
    private val _busy = MutableStateFlow<String?>(null)
    val busy = _busy.asStateFlow()
    private val _error = MutableStateFlow<ServerError?>(null)
    val error = _error.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()
    fun messageShown() { _message.value = null }
    fun dismissError() { _error.value = null }

    init {
        viewModelScope.launch { running.collect { if (it) refresh() } }
    }

    fun startMariaDb() = c.controller.start(ServiceId.MARIADB)

    fun refresh() {
        _backups.value = db.listBackups()
        if (!running.value) return
        viewModelScope.launch {
            _loading.value = true
            try {
                val i = async { db.serverInfo() }
                val d = async { db.listDatabases() }
                val u = async { db.listUsers() }
                _info.value = i.await(); _databases.value = d.await(); _users.value = u.await()
                _error.value = null
            } catch (e: Exception) {
                _error.value = e.toServerError("Could not read the database server")
            } finally {
                _loading.value = false
            }
        }
    }

    /** Runs [block] with a busy label, reports success/failure, refreshes lists. */
    private fun task(label: String, success: String, block: suspend () -> Unit) {
        if (_busy.value != null) return
        _busy.value = label
        core.scope.launch {
            try {
                block()
                _message.value = success
            } catch (e: Exception) {
                _error.value = e.toServerError("$label failed")
            } finally {
                _busy.value = null
                refresh()
            }
        }
    }

    // --------------------------------------------------------------- databases
    fun createDatabase(name: String, collation: String) =
        task("Creating $name", "Database $name created") { db.createDatabase(name, collation) }

    // ------------------------------------------------------------------- users
    fun loadGrants(u: DbUser) = viewModelScope.launch {
        _grants.value = _grants.value + (u to runCatching { db.grants(u) }.getOrElse { listOf("Could not read grants: ${it.message}") })
    }

    fun createUser(user: String, host: String, password: String, grantDb: String?) =
        task("Creating $user@$host", "User $user@$host created") { db.createUser(user, host, password, grantDb) }

    fun setPassword(u: DbUser, password: String) =
        task("Changing password", "Password changed for ${u.label}") { db.setPassword(u, password) }

    /** Changes root on the server first, then stores it; the app keeps using the stored one. */
    fun changeRootPassword(password: String) = task("Changing root password", "Root password changed") {
        db.changeRootPassword(password)
        core.secrets.put(SecretStore.MARIADB_ROOT_PASSWORD, password)
    }

    fun grantAll(u: DbUser, database: String) =
        task("Granting", "${u.label} now has all privileges on $database") { db.grantAll(u, database); loadGrants(u) }

    fun revokeAll(u: DbUser, database: String) =
        task("Revoking", "Privileges on $database revoked from ${u.label}") { db.revokeAll(u, database); loadGrants(u) }

    fun dropUser(u: DbUser) = task("Deleting ${u.label}", "${u.label} deleted") { db.dropUser(u) }

    // ----------------------------------------------------------------- backups
    fun backupAll() = task("Backing up", "Backed up all databases") {
        db.listDatabases().filterNot { it.system }.forEach { db.backup(it.name) }
    }

    fun restore(b: BackupFile, target: String) = task("Restoring ${b.file.name}", "Restored into $target") {
        val r = db.restore(b, target)
        if (!r.ok) throw IllegalStateException(r.message)
    }

    fun deleteBackup(b: BackupFile) = task("Deleting backup", "Backup deleted") { db.deleteBackup(b) }

    fun saveBackup(context: Context, b: BackupFile, uri: Uri) =
        task("Saving ${b.file.name}", "Saved ${b.file.name}") { DbFiles.copyToUri(context.applicationContext, b.file, uri) }

    fun generatePassword(): String = SecretStore.randomPassword(20)
}
