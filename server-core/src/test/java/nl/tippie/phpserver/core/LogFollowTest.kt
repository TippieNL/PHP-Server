package nl.tippie.phpserver.core

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import nl.tippie.phpserver.core.logs.LogFiles
import nl.tippie.phpserver.core.logs.LogRepository
import nl.tippie.phpserver.core.logs.LogSource
import nl.tippie.phpserver.core.logs.Severity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LogFollowTest {
    @Test fun followHandlesPartialLinesTruncationAndRedaction() = runBlocking {
        val paths = AppPaths(ApplicationProvider.getApplicationContext())
        val repo = LogRepository(paths)
        val f = File(paths.logsDir, "t.log").apply { parentFile!!.mkdirs(); writeText("first line\n[error] boom\n") }
        val src = LogSource("t", "t", null, f)

        val chunks = async { withTimeout(15_000) { repo.follow(src).take(3).toList() } }
        delay(300)
        f.appendText("partial")                     // no newline yet: must not be emitted
        delay(1_500)
        f.appendText(" now complete\npassword=hunter2\n")
        delay(1_500)
        LogFiles.clear(f)                            // "Clear log": file truncated while followed
        f.appendText("after clear\n")
        val got = chunks.await()

        assertEquals(listOf("first line", "[error] boom"), got[0].map { it.text })
        assertEquals(Severity.ERROR, got[0][1].severity)
        // The partial line is held back until its newline arrives; secrets are redacted.
        assertEquals(listOf("partial now complete", "password=••••••"), got[1].map { it.text })
        assertTrue("line numbers increase", got[1].first().number > got[0].last().number)
        // After truncation the tail restarts from the beginning of the file.
        assertEquals(listOf("after clear"), got[2].map { it.text })
    }
}
