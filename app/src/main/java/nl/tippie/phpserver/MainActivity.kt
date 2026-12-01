package nl.tippie.phpserver

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import nl.tippie.phpserver.core.config.ServerSettings
import nl.tippie.phpserver.ui.navigation.AppRoot
import nl.tippie.phpserver.ui.theme.PhpServerTheme

class MainActivity : ComponentActivity() {
    private var settingsLoaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Keep the splash until settings are read, so we never flash the wrong theme or the wizard.
        splash.setKeepOnScreenCondition { !settingsLoaded }

        val c = container
        lifecycleScope.launch {
            val s = c.core.settings.settings.first()
            settingsLoaded = true
            val nothingRunning = c.core.servers.statuses.value.values.none { it.isRunning || it.isBusy }
            if (savedInstanceState == null && s.setupCompleted && s.startOnLaunch && nothingRunning) {
                c.core.installer.ensureInstalled()
                c.controller.startAll()
            }
        }

        setContent {
            val settings by c.core.settings.settings.collectAsStateWithLifecycle(initialValue = null as ServerSettings?)
            val s = settings ?: return@setContent
            PhpServerTheme(s.themeMode, s.dynamicColor) {
                AppRoot(setupCompleted = s.setupCompleted)
            }
        }
    }
}
