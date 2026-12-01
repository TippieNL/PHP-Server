package nl.tippie.phpserver.service

import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import nl.tippie.phpserver.PhpServerApp
import nl.tippie.phpserver.core.runtime.RuntimeState
import nl.tippie.phpserver.core.server.ServiceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ServiceTest {
    private val app get() = ApplicationProvider.getApplicationContext<PhpServerApp>()

    /** Runs the main looper while background work (real threads) progresses. */
    private fun idleUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            if (condition()) return true
            Thread.sleep(50)
        }
        return condition()
    }

    private fun awaitRuntimeChecked() = runBlocking { app.container.core.installer.ensureInstalled() }

    @Test fun serviceGoesForegroundAndStopsItselfWhenNothingCanStart() {
        awaitRuntimeChecked()
        val intent = Intent(app, ServerService::class.java).setAction(ServerService.ACTION_START_ALL)
        val controller = Robolectric.buildService(ServerService::class.java, intent).create().startCommand(0, 1)
        val service = controller.get()
        assertNotNull("foreground notification posted", shadowOf(service).lastForegroundNotification)
        // Every start fails here (runtimes cannot run on the JVM): the service must not linger.
        assertTrue("service stopped itself", idleUntil(15_000) { shadowOf(service).isStoppedBySelf })
        controller.destroy()
    }

    @Test fun stickyRestartRecoversInterruptedServicesWithoutCrashing() {
        // Previous process died while MariaDB and Nginx were running.
        SessionTracker(app).record(setOf(ServiceId.NGINX, ServiceId.MARIADB))
        val tracker = SessionTracker(app)
        assertEquals(setOf(ServiceId.NGINX, ServiceId.MARIADB), tracker.interrupted.value)
        // Sticky restart: null intent.
        val controller = Robolectric.buildService(ServerService::class.java, null).create().startCommand(0, 1)
        val service = controller.get()
        assertTrue(idleUntil(20_000) { shadowOf(service).isStoppedBySelf })
        // The runtime check ran before the start attempts (no "not installed" race).
        assertTrue(app.container.core.installer.state.value !is RuntimeState.Checking)
        controller.destroy()
    }

    @Test fun notInstalledFailuresDoNotSpamAlerts() {
        awaitRuntimeChecked()
        val intent = Intent(app, ServerService::class.java).setAction(ServerService.ACTION_START).putExtra(ServerService.EXTRA_SERVICE, "NGINX")
        val controller = Robolectric.buildService(ServerService::class.java, intent).create().startCommand(0, 1)
        idleUntil(15_000) { shadowOf(controller.get()).isStoppedBySelf }
        val nm = app.getSystemService(NotificationManager::class.java)
        // "not installed" failures are not alerts (no event emitted), so no crash and no spam:
        assertTrue(shadowOf(nm).allNotifications.none { it.extras.getString("android.title")?.contains("stopped unexpectedly") == true })
        controller.destroy()
    }

    @Test fun bootReceiverRespectsSetting() {
        runBlocking { app.container.core.settings.update { it.copy(setupCompleted = true, startOnBoot = false) } }
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        idleUntil(3_000) { false }
        assertNull("no service when start-on-boot is off", shadowOf(app).nextStartedService)

        runBlocking { app.container.core.settings.update { it.copy(startOnBoot = true) } }
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(idleUntil(10_000) { shadowOf(app).peekNextStartedService() != null })
        assertEquals(ServerService.ACTION_START_ALL, shadowOf(app).nextStartedService.action)

        // Other broadcasts are ignored.
        BootReceiver().onReceive(app, Intent("some.other.ACTION"))
        idleUntil(1_000) { false }
        assertNull(shadowOf(app).nextStartedService)
    }
}
