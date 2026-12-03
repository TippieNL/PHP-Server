package nl.tippie.phpserver.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import nl.tippie.phpserver.PhpServerApp
import nl.tippie.phpserver.core.server.ServiceId
import nl.tippie.phpserver.ui.config.ConfigEditorScreen
import nl.tippie.phpserver.ui.database.DatabaseDetailScreen
import nl.tippie.phpserver.ui.database.SqlEditorScreen
import nl.tippie.phpserver.ui.theme.PhpServerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Deep screens rendered directly (they need a running runtime to be reached through navigation). */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreensUiTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<PhpServerApp>()

    private fun waitText(text: String, timeout: Long = 10_000) {
        try {
            rule.waitUntilAtLeastOneExists(hasText(text, substring = true), timeout)
        } catch (e: Throwable) {
            val texts = rule.onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes().flatMap { root ->
                fun walk(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
                    n.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }.map { it.text } +
                        n.children.flatMap(::walk)
                walk(root)
            }
            throw AssertionError("'$text' not shown. Visible texts: $texts", e)
        }
    }

    @Test fun configEditorEditsSavesWithBackupAndGuardsUnsavedChanges() {
        var backPressed = false
        val file = File(app.filesDir, "conf/nginx/nginx.conf").apply { parentFile!!.mkdirs(); writeText("worker_processes 1;\n") }
        rule.setContent { PhpServerTheme { ConfigEditorScreen(ServiceId.NGINX, 0, onBack = { backPressed = true }) } }
        waitText("nginx.conf")
        rule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("# edited\n")
        waitText("nginx.conf •")                          // dirty marker
        rule.onNodeWithContentDescription("Back").performClick()
        waitText("Discard changes?")                     // guard instead of silently losing edits
        rule.onAllNodesWithText("Cancel").onFirst().performClick()
        rule.onNodeWithContentDescription("Save").performClick()
        // Saving validates with the server's own checker; the runtime is unavailable here.
        waitText("Configuration error")
        assertTrue(file.readText().contains("# edited"))
        val backups = File(app.filesDir, "backups/config/nginx").listFiles().orEmpty()
        assertEquals("previous version backed up", 1, backups.size)
        assertEquals("worker_processes 1;\n", backups.single().readText())
        rule.onAllNodesWithText("Close").onFirst().performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.waitUntil(5_000) { backPressed }
    }

    /** Device report: opening php.ini crashed the app. Opens every config file of every server. */
    @Test fun everyConfigFileOpensInTheEditor() {
        val core = app.container.core
        val phpIni = javaClass.getResource("/php-ini-0.1.0.ini")!!.readText()
        val targets = ServiceId.entries.flatMap { id -> core.servers.component(id).configFiles().indices.map { id to it } }
        var current by androidx.compose.runtime.mutableStateOf(targets.first())
        targets.forEach { (id, i) ->
            val f = core.servers.component(id).configFiles()[i].file
            f.parentFile!!.mkdirs()
            f.writeText(if (f.name == "php.ini") phpIni else "# ${f.name}\nkey = \"value\"\n")
        }
        rule.setContent {
            PhpServerTheme {
                androidx.compose.runtime.key(current) { ConfigEditorScreen(current.first, current.second, onBack = {}) }
            }
        }
        targets.forEach { t ->
            current = t
            val name = core.servers.component(t.first).configFiles()[t.second].label
            waitText(name)
            if (name == "php.ini") waitText("opcache.revalidate_freq")
        }
    }

    @Test fun managedConfigIsReadOnly() {
        File(app.filesDir, "conf/nginx/managed/default-site.conf").apply { parentFile!!.mkdirs(); writeText("server {}\n") }
        rule.setContent { PhpServerTheme { ConfigEditorScreen(ServiceId.NGINX, 1, onBack = {}) } }
        waitText("read-only here")
        rule.waitForIdle()
        assertTrue("no Save action on generated files",
            rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Save")).fetchSemanticsNodes().isEmpty())
    }

    @Test fun sqlEditorReportsUnavailableDatabaseInsteadOfCrashing() {
        rule.setContent { PhpServerTheme { SqlEditorScreen(initialDb = null, initialSql = "SELECT 1", onBack = {}) } }
        waitText("MariaDB is not running.")
        rule.onNode(hasText("Run") and hasClickAction()).assertIsNotEnabled()
        waitText("Start MariaDB, then run the query again")  // clear error from the initial run, not a crash
        rule.onNodeWithContentDescription("History").performClick()
        waitText("History")
    }

    @Test fun databaseDetailWithoutServer() {
        rule.setContent { PhpServerTheme { DatabaseDetailScreen("wordpress", onBack = {}, onOpenSql = { _, _ -> }) } }
        waitText("MariaDB is not running")
        waitText("Drop database")
    }
}
