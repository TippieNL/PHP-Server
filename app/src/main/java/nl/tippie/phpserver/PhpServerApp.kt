package nl.tippie.phpserver

import android.app.Application
import android.content.Context
import nl.tippie.phpserver.core.ServerCore
import nl.tippie.phpserver.service.Notifications
import nl.tippie.phpserver.service.ServerController
import nl.tippie.phpserver.service.SessionTracker

class PhpServerApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Notifications.createChannels(this)
    }
}

/** App-level object graph: the server layer plus Android glue that the UI uses. */
class AppContainer(context: Context) {
    val core = ServerCore(context)
    val controller = ServerController(context, core)
    val session = SessionTracker(context)
}

val Context.container: AppContainer get() = (applicationContext as PhpServerApp).container
