package nl.tippie.phpserver.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import nl.tippie.phpserver.core.ServerCore
import nl.tippie.phpserver.core.server.ServiceId

/**
 * Entry point the UI uses to control servers.
 *
 * Starting always goes through [ServerService] so that processes are only ever
 * spawned while a foreground service keeps the app process alive. Stopping does
 * not need that, so it runs directly; the service notices nothing is running
 * any more and removes itself.
 */
class ServerController(private val context: Context, private val core: ServerCore) {

    fun startAll() = send(ServerService.ACTION_START_ALL)
    fun restartAll() = send(ServerService.ACTION_RESTART_ALL)
    fun start(id: ServiceId) = send(ServerService.ACTION_START, id)
    fun restart(id: ServiceId) = send(ServerService.ACTION_RESTART, id)

    fun stop(id: ServiceId) {
        core.scope.launch { core.servers.stop(id) }
    }

    fun stopAll() {
        core.scope.launch { core.servers.stopAll() }
    }

    private fun send(action: String, id: ServiceId? = null) {
        val intent = Intent(context, ServerService::class.java).setAction(action)
        if (id != null) intent.putExtra(ServerService.EXTRA_SERVICE, id.name)
        ContextCompat.startForegroundService(context, intent)
    }
}
