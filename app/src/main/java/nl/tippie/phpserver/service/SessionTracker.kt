package nl.tippie.phpserver.service

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import nl.tippie.phpserver.core.server.ServiceId

/**
 * Remembers which services were running, persistently. If the app process is
 * killed (low memory, force stop, OEM battery manager) the set survives, so
 * on the next launch we can tell the user that Android stopped the servers —
 * instead of them silently being gone — and offer to restart them.
 */
class SessionTracker(context: Context) {
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)

    /** Services that were running when the previous app process died; empty if it shut down cleanly. */
    private val _interrupted = MutableStateFlow(load())
    val interrupted: StateFlow<Set<ServiceId>> = _interrupted.asStateFlow()
    val interruptedAt: Long = prefs.getLong(KEY_TIME, 0)

    fun record(running: Set<ServiceId>) {
        prefs.edit().putStringSet(KEY_RUNNING, running.map { it.name }.toSet())
            .putLong(KEY_TIME, System.currentTimeMillis()).apply()
    }

    fun dismissInterrupted() {
        _interrupted.value = emptySet()
    }

    private fun load(): Set<ServiceId> =
        prefs.getStringSet(KEY_RUNNING, emptySet()).orEmpty().mapNotNull(ServiceId::fromName).toSet()

    private companion object {
        const val KEY_RUNNING = "running"
        const val KEY_TIME = "time"
    }
}
