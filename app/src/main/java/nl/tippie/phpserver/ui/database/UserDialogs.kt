package nl.tippie.phpserver.ui.database

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import nl.tippie.phpserver.core.database.DbUser
import nl.tippie.phpserver.core.database.SqlScript
import nl.tippie.phpserver.ui.components.ConfirmDialog
import nl.tippie.phpserver.ui.theme.LocalStatusColors
import nl.tippie.phpserver.ui.theme.MonoStyle

private val HOSTS = listOf("localhost" to "This device only", "%" to "Any host (LAN, if MariaDB LAN access is on)")

@Composable
fun PasswordField(value: String, onChange: (String) -> Unit, label: String, error: String?, onGenerate: () -> Unit) {
    var visible by remember { mutableStateOf(false) }
    Column {
        OutlinedTextField(
            value, onChange, singleLine = true, label = { Text(label) }, isError = error != null,
            supportingText = { Text(error ?: "At least 8 characters") },
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        Row {
            TextButton(onClick = { onGenerate(); visible = true }) { Text("Generate") }
            TextButton(onClick = { visible = !visible }) { Text(if (visible) "Hide" else "Show") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CreateUserDialog(
    databases: List<String>,
    generate: () -> String,
    onCreate: (user: String, host: String, password: String, grantDb: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var user by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("localhost") }
    var password by remember { mutableStateOf("") }
    var grantDb by remember { mutableStateOf(databases.firstOrNull()) }
    var expanded by remember { mutableStateOf(false) }
    val userErr = user.takeIf { it.isNotEmpty() }?.let(SqlScript::validateUserName)
    val pwErr = password.takeIf { it.isNotEmpty() }?.let(SqlScript::validatePassword)
    val valid = user.isNotEmpty() && userErr == null && SqlScript.validatePassword(password) == null && SqlScript.validateHost(host) == null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New user") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(user, { user = it.trim() }, singleLine = true, label = { Text("Username") },
                    isError = userErr != null, supportingText = userErr?.let { { Text(it) } }, modifier = Modifier.fillMaxWidth())
                Text("Connect from", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HOSTS.forEach { (h, _) -> FilterChip(selected = host == h, onClick = { host = h }, label = { Text(h) }) }
                }
                Text(HOSTS.firstOrNull { it.first == host }?.second.orEmpty(), style = MaterialTheme.typography.bodySmall)
                PasswordField(password, { password = it }, "Password", pwErr) { password = generate() }
                ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
                    OutlinedTextField(
                        value = grantDb ?: "No database (grant later)", onValueChange = {}, readOnly = true,
                        label = { Text("All privileges on") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
                        modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
                    )
                    ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        DropdownMenuItem(text = { Text("No database") }, onClick = { grantDb = null; expanded = false })
                        databases.forEach { d -> DropdownMenuItem(text = { Text(d) }, onClick = { grantDb = d; expanded = false }) }
                    }
                }
                Text("Tip: create one user per website (e.g. wordpress@localhost) instead of using root.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { onCreate(user, host, password, grantDb); onDismiss() }, enabled = valid) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun ChangePasswordDialog(title: String, warning: String?, generate: () -> String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var password by remember { mutableStateOf("") }
    val err = password.takeIf { it.isNotEmpty() }?.let(SqlScript::validatePassword)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                warning?.let { Text(it, color = LocalStatusColors.current.warning, style = MaterialTheme.typography.bodySmall) }
                PasswordField(password, { password = it }, "New password", err) { password = generate() }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(password); onDismiss() }, enabled = SqlScript.validatePassword(password) == null) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Grants, password, privileges per database and deletion for one account. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UserSheet(
    user: DbUser,
    grants: List<String>?,
    databases: List<String>,
    onLoadGrants: () -> Unit,
    onChangePassword: () -> Unit,
    onGrant: (String) -> Unit,
    onRevoke: (String) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmRevoke by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(user) { onLoadGrants() }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(user.label, style = MaterialTheme.typography.titleLarge)
            when {
                user.isSystem -> Text("Internal MariaDB account. It cannot be changed here.", style = MaterialTheme.typography.bodyMedium)
                user.isRoot -> Text("Administrator account used by the app, phpMyAdmin logins and the SQL editor.",
                    style = MaterialTheme.typography.bodyMedium)
            }
            Text("Grants", style = MaterialTheme.typography.labelLarge)
            SelectionContainer {
                Text(grants?.joinToString("\n") ?: "Loading…", style = MonoStyle)
            }
            if (!user.isSystem) {
                OutlinedButton(onClick = onChangePassword) { Text(if (user.isRoot) "Change root password" else "Change password") }
            }
            if (!user.isSystem && !user.isRoot && databases.isNotEmpty()) {
                Text("All privileges on a database", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    databases.forEach { d ->
                        val has = grants?.any { it.contains("`$d`.*") } == true
                        FilterChip(selected = has, onClick = { if (has) confirmRevoke = d else onGrant(d) }, label = { Text(d) })
                    }
                }
                Text("Tap to grant; tap a selected database to revoke.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!user.isSystem && !user.isRoot) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { confirmDelete = true }) { Text("Delete user", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
    if (confirmDelete) ConfirmDialog(
        "Delete ${user.label}?", "The account and all its privileges are removed. Applications using it will stop working.",
        "Delete", destructive = true, onConfirm = { onDelete(); onDismiss() }, onDismiss = { confirmDelete = false },
    )
    confirmRevoke?.let { d ->
        ConfirmDialog(
            "Revoke privileges?", "${user.label} loses all privileges on $d.", "Revoke", destructive = true,
            onConfirm = { onRevoke(d) }, onDismiss = { confirmRevoke = null },
        )
    }
}
