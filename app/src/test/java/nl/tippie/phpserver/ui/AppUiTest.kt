package nl.tippie.phpserver.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import nl.tippie.phpserver.MainActivity
import nl.tippie.phpserver.PhpServerApp
import nl.tippie.phpserver.core.config.ServerSettings
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Drives the real app (MainActivity, navigation, ViewModels, ServerCore) on
 * Robolectric. The bundled runtimes cannot run on the JVM, so the app sees an
 * unsupported architecture / stopped servers: exactly the error paths that
 * must render without crashing.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class AppUiTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<PhpServerApp>()

    private fun setSettings(transform: (ServerSettings) -> ServerSettings) {
        runBlocking { app.container.core.settings.update(transform) }
        rule.waitForIdle()
    }

    private fun waitText(text: String, substring: Boolean = false, timeout: Long = 10_000) {
        try {
            rule.waitUntilAtLeastOneExists(hasText(text, substring = substring), timeout)
        } catch (e: Throwable) {
            // Show what was on screen instead of only "not found".
            val texts = rule.onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes().flatMap { root ->
                fun walk(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
                    n.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }.map { it.text } +
                        n.children.flatMap(::walk)
                walk(root)
            }
            throw AssertionError("'$text' not shown. Visible texts: $texts", e)
        }
    }

    private fun click(text: String) {
        waitText(text)
        rule.onAllNodesWithText(text).onFirst().performClick()
        rule.waitForIdle()
    }

    /** Scrolls the screen's main container (the first scrollable node) to [text]. */
    private fun scrollTo(matcher: androidx.compose.ui.test.SemanticsMatcher) {
        rule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(matcher)
        rule.waitForIdle()
    }

    private fun clickNav(label: String) {
        rule.onAllNodes(hasText(label) and hasClickAction()).onFirst().performClick()
        rule.waitForIdle()
    }

    @Test fun setupWizardCompletesAndOpensDashboard() {
        setSettings { it.copy(setupCompleted = false) }
        waitText("Turn this device into a web server")
        click("Continue")
        waitText("Permissions")
        click("Continue")
        waitText("Website files")
        click("Continue")
        waitText("Server runtimes")
        // The JVM cannot run the ARM runtimes: the wizard must still let the user continue.
        rule.waitUntil(10_000) {
            rule.onAllNodes(hasText("Continue") and hasClickAction()).fetchSemanticsNodes().any {
                it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled).not()
            }
        }
        click("Continue")
        waitText("Server configuration")
        click("Continue")
        waitText("Ready")
        click("Finish")
        waitText("Dashboard")
        rule.waitUntil(5_000) { runBlocking { app.container.core.settings.current().setupCompleted } }
    }

    @Test fun everyScreenRendersThroughNavigation() {
        setSettings { it.copy(setupCompleted = true) }
        waitText("Dashboard")
        waitText("Overview".takeIf { false } ?: "Start all")
        scrollTo(hasText("Server address"))
        waitText("Server address")
        // A fresh install must not show a document-root error (the folder is created on demand).
        rule.waitForIdle()
        assert(rule.onAllNodesWithText("Document root not accessible").fetchSemanticsNodes().isEmpty()) {
            "false 'document root not accessible' alarm on a fresh install"
        }

        // Top-level destinations
        clickNav("Servers"); waitText("Web servers"); waitText("Nginx")
        clickNav("Databases"); waitText("MariaDB is not running")
        click("Users"); waitText("MariaDB is not running")
        click("Backups"); waitText("No backups yet.")
        clickNav("Logs"); waitText("Live")
        click("Paused".takeIf { false } ?: "Live"); waitText("Paused")
        clickNav("Settings"); waitText("Appearance"); waitText("Document root")

        // Settings sub-screens
        scrollTo(hasText("Security checklist"))
        click("Security checklist"); waitText("Internet exposure", timeout = 15_000)
        rule.onNodeWithContentDescription("Back").performClick()
        scrollTo(hasText("About & licences"))
        click("About & licences"); waitText("PHP Server")
        rule.onNodeWithContentDescription("Back").performClick()
        scrollTo(hasText("Network diagnostics"))
        click("Network diagnostics"); click("Run diagnostics"); waitText("Runtime")
        rule.onNodeWithContentDescription("Back").performClick()

        // Server detail: runtime unusable here → must explain why and not offer Start.
        clickNav("Servers")
        click("Nginx")
        waitText("Unsupported device architecture")
        rule.onNode(hasText("Start") and hasClickAction()).assertIsNotEnabled()
        rule.onNodeWithContentDescription("Back").performClick()
        click("MariaDB")
        waitText("Unsupported device architecture")
        rule.onNodeWithContentDescription("Back").performClick()

        // Dashboard quick actions
        clickNav("Dashboard")
        click("phpMyAdmin"); waitText("Not installed"); waitText("Install phpMyAdmin")
        rule.onNodeWithContentDescription("Back").performClick()
        click("Diagnostics"); waitText("Run diagnostics")
        rule.onNodeWithContentDescription("Back").performClick()
        waitText("Start all")
    }

    @Test fun databaseScreensRenderWhenMariaDbIsStopped() {
        setSettings { it.copy(setupCompleted = true) }
        waitText("Dashboard")
        rule.runOnUiThread {
            // Direct navigation to the deep screens that are otherwise only reachable with a running database.
        }
        clickNav("Databases")
        waitText("MariaDB is not running")
        waitText("Start MariaDB")
    }
}
