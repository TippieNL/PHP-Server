package nl.tippie.phpserver.service

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import nl.tippie.phpserver.container
import nl.tippie.phpserver.core.server.ServerEvent
import nl.tippie.phpserver.core.server.ServiceId

/**
 * Foreground service that keeps the app process — and therefore the server
 * child processes — alive while the user is in other apps.
 *
 * Server operations run in ServerCore's process-wide scope, not here, so a
 * service restart never interrupts a start/stop sequence half-way.
 */
class ServerService : LifecycleService() {
    private val core by lazy { container.core }
    private val session by lazy { container.session }
    private var observers: Job? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    /** Start/stop sequences still in flight; the service must not stop itself while > 0. */
    private val pendingOps = MutableStateFlow(0)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (!goForeground()) {
            // Android 12+ can refuse a foreground start (e.g. a system restart while the app is in
            // the background). Never crash: keep the interrupted state so the app shows the banner.
            Notifications.alert(
                this, ServiceId.NGINX, "Servers are not running",
                "Android did not allow restarting the servers in the background. Open the app to start them.",
            )
            stopSelf()
            return START_NOT_STICKY
        }
        startObservers()

        val id = intent?.getStringExtra(EXTRA_SERVICE)?.let(ServiceId::fromName)
        when (intent?.action) {
            ACTION_START_ALL -> startOp { core.servers.startAll() }
            ACTION_RESTART_ALL -> startOp { core.servers.restartAll() }
            ACTION_STOP_ALL -> op { core.servers.stopAll() }
            ACTION_START -> id?.let { startOp { core.servers.start(it) } }
            ACTION_RESTART -> id?.let { startOp { core.servers.restart(it) } }
            null -> {
                // Restarted by the system (START_STICKY) after our process was killed:
                // bring back what was running before.
                val previous = session.interrupted.value
                if (previous.isNotEmpty()) {
                    core.log.w("service", "Recovering after process restart: ${previous.joinToString()}")
                    session.dismissInterrupted()
                    startOp { previous.forEach { core.servers.start(it) } }
                }
            }
        }
        return START_STICKY
    }

    private fun op(block: suspend () -> Unit) {
        pendingOps.update { it + 1 }
        core.scope.launch {
            try { block() } finally { pendingOps.update { it - 1 } }
        }
    }

    /**
     * Starts must wait for the runtime check: after a process restart (sticky service,
     * boot) the installer is still verifying, and components would report "not installed".
     */
    private fun startOp(block: suspend () -> Unit) = op {
        core.installer.ensureInstalled()
        block()
    }

    private fun goForeground(): Boolean = try {
        val n = Notifications.foreground(this, core.servers.statuses.value.values, core.servers.overall.value, null)
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, Notifications.ID_FOREGROUND, n, type)
        true
    } catch (e: Exception) {
        // ForegroundServiceStartNotAllowedException (API 31+) or a missing FGS permission.
        core.log.e("service", "Could not enter the foreground", e)
        false
    }

    private fun startObservers() {
        if (observers != null) return
        observers = lifecycleScope.launch {
            launch {
                combine(core.servers.statuses, core.servers.overall, core.settings.settings, core.network.observe()) { st, ov, s, net ->
                    val url = net.primaryAddress?.takeIf { s.webLanAccess }?.let { "http://$it:${s.port(s.webServer)}" }
                        ?: "http://127.0.0.1:${s.port(s.webServer)}"
                    Triple(st, ov, url)
                }.collectLatest { (st, ov, url) ->
                    getSystemService(NotificationManager::class.java)
                        .notify(Notifications.ID_FOREGROUND, Notifications.foreground(this@ServerService, st.values, ov, url))
                    session.record(st.values.filter { it.isRunning }.map { it.id }.toSet())
                }
            }
            launch {
                core.servers.events.collect { e ->
                    when (e) {
                        is ServerEvent.UnexpectedExit -> Notifications.alert(
                            this@ServerService, e.id, e.error.title,
                            e.error.message + if (e.willRestart) " Restarting automatically." else "",
                        )
                        is ServerEvent.StartFailed -> Notifications.alert(this@ServerService, e.id, e.error.title, e.error.message)
                    }
                }
            }
            launch {
                core.settings.settings.collect { s -> updateLocks(s.wifiLock, s.wakeLock) }
            }
            launch {
                // Leave the foreground once nothing runs and no operation is pending.
                combine(core.servers.anyRunningOrBusy, pendingOps) { running, ops -> running || ops > 0 }
                    .distinctUntilChanged()
                    .collectLatest { active ->
                        if (!active) {
                            delay(1500)
                            session.record(emptySet())
                            ServiceCompat.stopForeground(this@ServerService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    }
            }
        }
    }

    @SuppressLint("WakelockTimeout")
    @Suppress("DEPRECATION")
    private fun updateLocks(wifi: Boolean, wake: Boolean) {
        if (wifi && wifiLock == null) {
            // Keeps Wi-Fi from going into power save so LAN clients get timely responses
            // with the screen off. (Has reduced effect on Android 14+.)
            wifiLock = getSystemService(WifiManager::class.java)
                ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "phpserver:wifi")
                ?.apply { setReferenceCounted(false); acquire() }
        } else if (!wifi) {
            wifiLock?.takeIf { it.isHeld }?.release(); wifiLock = null
        }
        if (wake && wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phpserver:cpu")
                .apply { setReferenceCounted(false); acquire() }
        } else if (!wake) {
            wakeLock?.takeIf { it.isHeld }?.release(); wakeLock = null
        }
    }

    override fun onDestroy() {
        updateLocks(wifi = false, wake = false)
        super.onDestroy()
    }

    companion object {
        const val ACTION_START_ALL = "nl.tippie.phpserver.START_ALL"
        const val ACTION_RESTART_ALL = "nl.tippie.phpserver.RESTART_ALL"
        const val ACTION_STOP_ALL = "nl.tippie.phpserver.STOP_ALL"
        const val ACTION_START = "nl.tippie.phpserver.START"
        const val ACTION_RESTART = "nl.tippie.phpserver.RESTART"
        const val EXTRA_SERVICE = "service"
    }
}
