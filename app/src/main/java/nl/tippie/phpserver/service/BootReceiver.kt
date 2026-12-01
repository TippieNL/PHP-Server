package nl.tippie.phpserver.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.launch
import nl.tippie.phpserver.container

/** Starts the enabled servers after boot when the user turned that on in Settings. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val c = context.container
        val pending = goAsync()
        c.core.scope.launch {
            try {
                val s = c.core.settings.current()
                if (s.setupCompleted && s.startOnBoot) {
                    c.core.installer.ensureInstalled()
                    c.controller.startAll()
                }
            } finally {
                pending.finish()
            }
        }
    }
}
