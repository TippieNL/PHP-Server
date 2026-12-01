package nl.tippie.phpserver.ui.database

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nl.tippie.phpserver.core.database.BackupFile
import nl.tippie.phpserver.core.database.DatabaseInfo
import nl.tippie.phpserver.core.database.DbUser
import nl.tippie.phpserver.core.database.SqlScript
import nl.tippie.phpserver.ui.components.ConfirmDialog
import nl.tippie.phpserver.ui.components.ErrorCard
import nl.tippie.phpserver.ui.components.KeyValueRow
import nl.tippie.phpserver.ui.components.SectionCard
import nl.tippie.phpserver.ui.util.Format
import nl.tippie.phpserver.ui.util.appViewModel
import java.text.DateFormat
import java.util.Date

private val COLLATIONS = listOf("utf8mb4_unicode_ci", "utf8mb4_general_ci", "utf8mb4_bin", "latin1_swedish_ci")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatabasesScreen(onOpenDatabase: (String) -> Unit, onOpenSqlEditor: () -> Unit, onOpenPhpMyAdmin: () -> Unit) {
    val vm = appViewModel { DatabasesViewModel(it) }
    val running by vm.running.collectAsStateWithLifecycle()
    val starting by vm.starting.collectAsStateWithLifecycle()
    val info by vm.info.collectAsStateWithLifecycle()
    val databases by vm.databases.collectAsStateWithLifecycle()
    val users by vm.users.collectAsStateWithLifecycle()
    val backups by vm.backups.collectAsStateWithLifecycle()
    val grants by vm.grants.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var tab by rememberSaveable { mutableStateOf(0) }
    var createDb by remember { mutableStateOf(false) }
    var createUser by remember { mutableStateOf(false) }
    var openUser by remember { mutableStateOf<DbUser?>(null) }
    var passwordFor by remember { mutableStateOf<DbUser?>(null) }
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); vm.messageShown() } }
    LaunchedEffect(Unit) { vm.refresh() }
    val userDbs = databases.filterNot { it.system }.map { it.name }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Databases") },
                actions = {
                    IconButton(onClick = onOpenSqlEditor, enabled = running) { Icon(Icons.Outlined.Code, "SQL editor") }
                    IconButton(onClick = vm::refresh) { Icon(Icons.Outlined.Refresh, "Refresh") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (loading || busy != null) LinearProgressIndicator(Modifier.fillMaxWidth())
            busy?.let { Text("$it…", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp)) }
            PrimaryTabRow(selectedTabIndex = tab) {
                listOf("Databases", "Users", "Backups").forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
            }
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                error?.let { e -> item { ErrorCard(e) { TextButton(onClick = vm::dismissError) { Text("Dismiss") } } } }
                if (!running && tab != 2) {
                    item { MariaDbStoppedCard(starting, vm::startMariaDb) }
                } else when (tab) {
                    0 -> {
                        info?.let { i ->
                            item {
                                SectionCard(title = "Server") {
                                    KeyValueRow("Version", i.version)
                                    KeyValueRow("Uptime", Format.duration(i.uptimeSeconds * 1000))
                                    KeyValueRow("Other connections", i.connections.toString())
                                    KeyValueRow("Databases", i.databases.toString())
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        FilledTonalButton(onClick = { createDb = true }) {
                                            Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(6.dp)); Text("New database")
                                        }
                                        OutlinedButton(onClick = onOpenPhpMyAdmin) { Text("phpMyAdmin") }
                                    }
                                }
                            }
                        }
                        items(databases, key = { it.name }) { d -> DatabaseRow(d) { onOpenDatabase(d.name) } }
                    }
                    1 -> {
                        item {
                            FilledTonalButton(onClick = { createUser = true }) {
                                Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(6.dp)); Text("New user")
                            }
                        }
                        items(users, key = { it.label }) { u -> UserRow(u) { openUser = u } }
                    }
                    else -> backupsTab(backups, userDbs, running, busy == null, vm)
                }
            }
        }
    }

    if (createDb) CreateDatabaseDialog(onCreate = vm::createDatabase, onDismiss = { createDb = false })
    if (createUser) CreateUserDialog(userDbs, vm::generatePassword, vm::createUser) { createUser = false }
    openUser?.let { u ->
        UserSheet(
            user = u, grants = grants[u], databases = userDbs,
            onLoadGrants = { vm.loadGrants(u) },
            onChangePassword = { passwordFor = u },
            onGrant = { vm.grantAll(u, it) }, onRevoke = { vm.revokeAll(u, it) },
            onDelete = { vm.dropUser(u) }, onDismiss = { openUser = null },
        )
    }
    passwordFor?.let { u ->
        ChangePasswordDialog(
            title = if (u.isRoot) "Change root password" else "Password for ${u.label}",
            warning = if (u.isRoot) "Changes every root account. The app stores the new password; update it anywhere else you use root." else null,
            generate = vm::generatePassword,
            onSave = { pw -> if (u.isRoot) vm.changeRootPassword(pw) else vm.setPassword(u, pw) },
            onDismiss = { passwordFor = null },
        )
    }
}

@Composable
private fun DatabaseRow(d: DatabaseInfo, onClick: () -> Unit) {
    Card(onClick = onClick, shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Storage, null, tint = if (d.system) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(d.name, style = MaterialTheme.typography.titleSmall)
                Text(
                    "${d.tables} table${if (d.tables == 1) "" else "s"} · ${Format.bytes(d.sizeBytes)} · ${d.collation}" +
                        if (d.system) " · system" else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null)
        }
    }
}

@Composable
private fun UserRow(u: DbUser, onClick: () -> Unit) {
    Card(onClick = onClick, shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Person, null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(u.user, style = MaterialTheme.typography.titleSmall)
                Text(
                    "@${u.host}" + when { u.isRoot -> " · administrator"; u.isSystem -> " · system"; else -> "" },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null)
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.backupsTab(
    backups: List<BackupFile>, userDbs: List<String>, running: Boolean, idle: Boolean, vm: DatabasesViewModel,
) {
    item {
        SectionCard(title = "Backups") {
            Text("SQL dumps (mariadb-dump) stored in app storage. Save them to your device to keep them safe if the app is uninstalled.",
                style = MaterialTheme.typography.bodySmall)
            FilledTonalButton(onClick = vm::backupAll, enabled = running && idle && userDbs.isNotEmpty()) {
                Icon(Icons.Outlined.Save, null); Spacer(Modifier.width(6.dp)); Text("Back up all databases")
            }
            if (!running) Text("Start MariaDB to create or restore backups.", style = MaterialTheme.typography.bodySmall)
        }
    }
    if (backups.isEmpty()) item { Text("No backups yet.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
    items(backups, key = { it.file.name }) { b -> BackupRow(b, userDbs, running, vm) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BackupRow(b: BackupFile, userDbs: List<String>, running: Boolean, vm: DatabasesViewModel) {
    val context = LocalContext.current
    var restore by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/sql")) { uri ->
        if (uri != null) vm.saveBackup(context, b, uri)
    }
    SectionCard {
        Text(b.database, style = MaterialTheme.typography.titleSmall)
        Text("${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(b.createdAt))} · ${Format.bytes(b.sizeBytes)}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row {
            TextButton(onClick = { restore = true }, enabled = running) {
                Icon(Icons.Outlined.Restore, null); Spacer(Modifier.width(4.dp)); Text("Restore")
            }
            TextButton(onClick = { save.launch(b.file.name) }) { Text("Save to device") }
            TextButton(onClick = { delete = true }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        }
    }
    if (restore) RestoreDialog(b, userDbs, onRestore = { vm.restore(b, it) }, onDismiss = { restore = false })
    if (delete) ConfirmDialog("Delete backup?", "${b.file.name} is deleted permanently.", "Delete", destructive = true,
        onConfirm = { vm.deleteBackup(b) }, onDismiss = { delete = false })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RestoreDialog(b: BackupFile, userDbs: List<String>, onRestore: (String) -> Unit, onDismiss: () -> Unit) {
    var target by remember { mutableStateOf(if (b.database in userDbs) b.database else userDbs.firstOrNull().orEmpty()) }
    var expanded by remember { mutableStateOf(false) }
    var confirmed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Restore backup") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Tables in the backup replace tables with the same name in the target database. Other tables are kept.")
                ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
                    OutlinedTextField(target, {}, readOnly = true, label = { Text("Into database") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
                        modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth())
                    ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        userDbs.forEach { d -> DropdownMenuItem(text = { Text(d) }, onClick = { target = d; expanded = false }) }
                    }
                }
                if (userDbs.isEmpty()) Text("Create the target database first.", color = MaterialTheme.colorScheme.error)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(confirmed, { confirmed = it })
                    Text("I understand existing tables are overwritten")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onRestore(target); onDismiss() }, enabled = confirmed && target.isNotEmpty()) {
                Text("Restore", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateDatabaseDialog(onCreate: (String, String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var collation by remember { mutableStateOf(COLLATIONS.first()) }
    var expanded by remember { mutableStateOf(false) }
    val err = name.takeIf { it.isNotEmpty() }?.let(SqlScript::validateDatabaseName)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New database") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.trim() }, singleLine = true, label = { Text("Name") },
                    isError = err != null, supportingText = { Text(err ?: "Letters, digits and _") }, modifier = Modifier.fillMaxWidth())
                ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
                    OutlinedTextField(collation, {}, readOnly = true, label = { Text("Collation") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
                        modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth())
                    ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        COLLATIONS.forEach { c -> DropdownMenuItem(text = { Text(c) }, onClick = { collation = c; expanded = false }) }
                    }
                }
                Text("utf8mb4_unicode_ci is right for WordPress and most PHP applications.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = { onCreate(name, collation); onDismiss() }, enabled = name.isNotEmpty() && err == null) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
