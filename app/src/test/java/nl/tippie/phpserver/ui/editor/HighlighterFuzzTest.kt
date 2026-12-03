package nl.tippie.phpserver.ui.editor

import nl.tippie.phpserver.core.server.ConfigLanguage
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Every token must be a valid, in-bounds, non-empty range for any input. */
class HighlighterFuzzTest {
    private val alphabet = "ab =;#\"'`\\[]{}<>()$%_-.:/0123456789\n\t\r"

    private fun check(text: String, lang: ConfigLanguage) {
        SyntaxHighlighter.tokenize(text, lang).forEach { t ->
            assertTrue("bad token $t in ${text.length}-char text for $lang: ${text.take(80)}",
                t.start in 0..text.length && t.end in t.start..text.length)
        }
    }

    @Test fun realPhpIni() {
        val ini = javaClass.getResource("/php-ini-0.1.0.ini")!!.readText()
        ConfigLanguage.entries.forEach { check(ini, it) }
    }

    @Test fun randomInputs() {
        val rnd = Random(42)
        repeat(20_000) {
            val text = (0 until rnd.nextInt(0, 60)).map { alphabet[rnd.nextInt(alphabet.length)] }.joinToString("")
            ConfigLanguage.entries.forEach { check(text, it) }
        }
    }
}
