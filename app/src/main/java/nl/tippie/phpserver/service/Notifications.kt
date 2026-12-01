package nl.tippie.phpserver.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import nl.tippie.phpserver.MainActivity
import nl.tippie.phpserver.R
import nl.tippie.phpserver.core.server.OverallStatus
import nl.tippie.phpserver.core.server.ServiceId
import nl.tippie.phpserver.core.server.ServiceState
import nl.tippie.phpserver.core.server.ServiceStatus

object Notifications {
    const val CHANNEL_STATUS = "status"
    const val CHANNEL_ALERTS = "alerts"
    const val ID_FOREGROUND = 1
    private const val ID_ALERT_BASE = 100

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_STATUS, context.getString(R.string.channel_status), NotificationManager.IMPORTANCE_LOW)
                .apply { description = context.getString(R.string.channel_status_desc); setShowBadge(false) }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, context.getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = context.getString(R.string.channel_alerts_desc) }
        )
    }

    private fun openApp(context: Context) = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun serviceAction(context: Context, action: String, code: Int) = PendingIntent.getService(
        context, code, Intent(context, ServerService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun foreground(context: Context, statuses: Collection<ServiceStatus>, overall: OverallStatus, url: String?): Notification {
        val running = statuses.filter { it.isRunning }
        val busy = statuses.firstOrNull { it.isBusy }
        val title = when {
            busy != null && running.isEmpty() -> "Starting servers…"
            running.isEmpty() -> "No servers running"
            else -> "${running.size} server${if (running.size > 1) "s" else ""} running"
        }
        val text = buildString {
            if (url != null && running.any { it.id.kind == nl.tippie.phpserver.core.server.ServiceKind.WEB }) append(url).append(" · ")
            append(running.joinToString { it.id.displayName }.ifEmpty { "Waiting" })
            if (overall.failed.isNotEmpty()) append(" · ${overall.failed.joinToString { it.displayName }} failed")
        }
        return NotificationCompat.Builder(context, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_stat_server)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openApp(context))
            .addAction(0, "Stop all", serviceAction(context, ServerService.ACTION_STOP_ALL, 1))
            .addAction(0, "Restart", serviceAction(context, ServerService.ACTION_RESTART_ALL, 2))
            .build()
    }

    fun alert(context: Context, id: ServiceId, title: String, message: String) {
        val n = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_server)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java).notify(ID_ALERT_BASE + id.ordinal, n)
        }
    }

    fun stateLabel(state: ServiceState): String = when (state) {
        ServiceState.NotInstalled -> "Not installed"
        ServiceState.Stopped -> "Stopped"
        ServiceState.Starting -> "Starting"
        is ServiceState.Running -> "Running"
        ServiceState.Stopping -> "Stopping"
        is ServiceState.Failed -> if (state.restarting) "Restarting" else "Error"
    }
}
