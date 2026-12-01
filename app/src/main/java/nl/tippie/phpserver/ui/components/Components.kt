package nl.tippie.phpserver.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nl.tippie.phpserver.core.ServerError
import nl.tippie.phpserver.core.server.OverallState
import nl.tippie.phpserver.core.server.ServiceState
import nl.tippie.phpserver.service.Notifications
import nl.tippie.phpserver.ui.theme.LocalStatusColors
import nl.tippie.phpserver.ui.theme.MonoStyle

enum class StatusTone { RUNNING, ERROR, WARNING, STOPPED, BUSY }

fun ServiceState.tone(): StatusTone = when (this) {
    is ServiceState.Running -> StatusTone.RUNNING
    is ServiceState.Failed -> if (restarting) StatusTone.WARNING else StatusTone.ERROR
    ServiceState.Starting, ServiceState.Stopping -> StatusTone.BUSY
    ServiceState.Stopped, ServiceState.NotInstalled -> StatusTone.STOPPED
}

fun OverallState.tone(): StatusTone = when (this) {
    OverallState.RUNNING -> StatusTone.RUNNING
    OverallState.PARTIAL -> StatusTone.WARNING
    OverallState.ERROR -> StatusTone.ERROR
    OverallState.STOPPED, OverallState.NOT_INSTALLED -> StatusTone.STOPPED
}

@Composable
fun toneColor(tone: StatusTone): Color {
    val c = LocalStatusColors.current
    return when (tone) {
        StatusTone.RUNNING -> c.running
        StatusTone.ERROR -> c.error
        StatusTone.WARNING, StatusTone.BUSY -> c.warning
        StatusTone.STOPPED -> c.stopped
    }
}

/** Coloured dot; pulses while a service is starting/stopping. */
@Composable
fun StatusDot(tone: StatusTone, modifier: Modifier = Modifier, size: Int = 10) {
    val color by animateColorAsState(toneColor(tone), label = "status")
    val alpha = if (tone == StatusTone.BUSY) {
        val t = rememberInfiniteTransition(label = "pulse")
        t.animateFloat(0.3f, 1f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "a").value
    } else 1f
    Box(modifier.size(size.dp).alpha(alpha).background(color, CircleShape))
}

@Composable
fun StatusChip(state: ServiceState, modifier: Modifier = Modifier) {
    val tone = state.tone()
    val color = toneColor(tone)
    Surface(shape = RoundedCornerShape(50), color = color.copy(alpha = 0.14f), modifier = modifier) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusDot(tone, size = 8)
            Spacer(Modifier.width(6.dp))
            Text(Notifications.stateLabel(state), style = MaterialTheme.typography.labelMedium, color = color)
        }
    }
}

@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    action: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (title != null || action != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (title != null) Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    action?.invoke(this)
                }
            }
            content()
        }
    }
}

@Composable
fun KeyValueRow(key: String, value: String, modifier: Modifier = Modifier, mono: Boolean = false, trailing: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(key, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.42f))
        Text(
            value, style = if (mono) MonoStyle else MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(0.58f), maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        trailing?.invoke()
    }
}

/** Labelled usage bar (RAM, storage). */
@Composable
fun UsageBar(label: String, used: Long, total: Long, detail: String) {
    val fraction = if (total > 0) (used.toFloat() / total).coerceIn(0f, 1f) else 0f
    val c = LocalStatusColors.current
    val color = when {
        fraction > 0.9f -> c.error
        fraction > 0.75f -> c.warning
        else -> MaterialTheme.colorScheme.primary
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LinearProgressIndicator(
            progress = { fraction }, color = color, modifier = Modifier.fillMaxWidth(),
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
    }
}

/** Readable error first (title, message, suggestion), raw details on demand. */
@Composable
fun ErrorCard(error: ServerError, modifier: Modifier = Modifier, warning: Boolean = false, actions: (@Composable RowScope.() -> Unit)? = null) {
    val color = if (warning) LocalStatusColors.current.warning else MaterialTheme.colorScheme.error
    var expanded by rememberSaveable(error) { mutableStateOf(false) }
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.10f)),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (warning) Icons.Outlined.WarningAmber else Icons.Outlined.ErrorOutline, null, tint = color)
                Spacer(Modifier.width(8.dp))
                Text(error.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = color)
            }
            Text(error.message, style = MaterialTheme.typography.bodyMedium)
            error.suggestion?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (error.details != null) {
                    TextButton(onClick = { expanded = !expanded }) {
                        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
                        Text(if (expanded) "Hide details" else "Show details")
                    }
                }
                Spacer(Modifier.weight(1f))
                actions?.invoke(this)
            }
            AnimatedVisibility(expanded && error.details != null) {
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                    SelectionContainer {
                        Text(error.details.orEmpty(), style = MonoStyle, modifier = Modifier.padding(12.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirmLabel: String,
    destructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = { onConfirm(); onDismiss() }) {
                Text(confirmLabel, color = if (destructive) MaterialTheme.colorScheme.error else Color.Unspecified)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun BusyIndicator(modifier: Modifier = Modifier) {
    CircularProgressIndicator(modifier.size(18.dp), strokeWidth = 2.dp)
}

