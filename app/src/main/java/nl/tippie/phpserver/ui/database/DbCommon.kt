package nl.tippie.phpserver.ui.database

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nl.tippie.phpserver.core.ServerError
import nl.tippie.phpserver.core.ServerException
import nl.tippie.phpserver.ui.components.SectionCard
import nl.tippie.phpserver.ui.components.StatusDot
import nl.tippie.phpserver.ui.components.StatusTone
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream

/** Shown instead of database content while MariaDB is not running. */
@Composable
fun MariaDbStoppedCard(starting: Boolean, onStart: () -> Unit) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(if (starting) StatusTone.BUSY else StatusTone.STOPPED)
            Spacer(Modifier.width(8.dp))
            Text(if (starting) "MariaDB is starting…" else "MariaDB is not running", style = MaterialTheme.typography.titleSmall)
        }
        Text("Databases, users and the SQL editor need a running database server.", style = MaterialTheme.typography.bodyMedium)
        FilledTonalButton(onClick = onStart, enabled = !starting) { Text("Start MariaDB") }
    }
}

/** Requires the user to type [expected] before a destructive action is enabled. */
@Composable
fun TypeToConfirmDialog(title: String, text: String, expected: String, confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            androidx.compose.foundation.layout.Column {
                Text(text)
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(typed, { typed = it }, singleLine = true, label = { Text("Type $expected to confirm") })
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(); onDismiss() }, enabled = typed == expected) {
                Text(confirmLabel, color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Maps any failure to a user-facing error. */
fun Throwable.toServerError(title: String): ServerError =
    (this as? ServerException)?.error ?: ServerError(title, message ?: javaClass.simpleName)

object DbFiles {
    suspend fun copyToUri(context: Context, file: File, uri: Uri) = withContext(Dispatchers.IO) {
        val out = context.contentResolver.openOutputStream(uri, "wt") ?: error("Cannot write to the selected location")
        out.use { o -> file.inputStream().use { it.copyTo(o) } }
    }

    fun displayName(context: Context, uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment ?: "file"

    /** True when the stream starts with the gzip magic bytes (checked, then rewound). */
    fun isGzip(context: Context, uri: Uri): Boolean =
        context.contentResolver.openInputStream(uri)?.use { s ->
            val b = BufferedInputStream(s)
            b.read() == 0x1f && b.read() == 0x8b
        } ?: false

    fun opener(context: Context, uri: Uri): () -> InputStream = {
        context.contentResolver.openInputStream(uri)?.buffered() ?: error("Cannot read the selected file")
    }
}
