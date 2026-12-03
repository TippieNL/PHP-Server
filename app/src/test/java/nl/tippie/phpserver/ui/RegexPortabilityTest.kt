package nl.tippie.phpserver.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Android's java.util.regex is backed by ICU, which is stricter than the JVM's
 * engine these tests run on. Device report: `\$\{?\w+}?` (a bare '}') compiled on
 * the JVM but crashed every code editor on Android.
 *
 * This test extracts every regex literal from production code and rejects
 * constructs ICU does not accept. It also writes them to build/regex-patterns.txt
 * for scripts/check_regex_icu.sh, which compiles them with the real ICU library.
 */
class RegexPortabilityTest {
    private val roots = listOf(File("src/main"), File("../server-core/src/main"))

    /** Literal patterns: Regex("""raw""") and Regex("escaped") (single-literal forms). */
    private fun patterns(): List<Pair<String, String>> {
        // (?!") so a raw string ending in a quote ("enable"""") keeps its last quote.
        val raw = Regex("Regex\\(\"\"\"(.*?)\"\"\"(?!\")")
        val esc = Regex("Regex\\(\"((?:[^\"\\\\]|\\\\.)*)\"")
        return roots.flatMap { r -> r.walkTopDown().filter { it.extension == "kt" }.toList() }.flatMap { f ->
            val text = f.readText()
            raw.findAll(text).map { f.name to it.groupValues[1] } +
                esc.findAll(text).filterNot { text.startsWith("\"\"", it.range.first + 6) }.map {
                    f.name to it.groupValues[1].replace("\\\\", "\u0000").replace("\\\"", "\"").replace("\\$", "$").replace("\u0000", "\\")
                }
        }.toList()
    }

    /** Returns a reason when [p] uses brace syntax ICU rejects; null when portable. */
    private fun icuProblem(p: String): String? {
        var i = 0
        var classDepth = 0
        while (i < p.length) {
            val c = p[i]
            when {
                c == '\\' -> { i += 2; continue }
                classDepth > 0 && c == '[' -> classDepth++
                classDepth > 0 && c == ']' -> classDepth--
                classDepth > 0 -> Unit
                c == '[' -> { classDepth = 1; if (p.getOrNull(i + 1) == '^') i++; if (p.getOrNull(i + 1) == ']') i++ }
                c == '{' -> {
                    val q = Regex("""\{\d+(,\d*)?\}""").matchAt(p, i) ?: return "unescaped '{' at $i (not a quantifier)"
                    i = q.range.last + 1; continue
                }
                c == '}' -> return "unescaped '}' at $i"
            }
            i++
        }
        return null
    }

    @Test fun everyRegexIsAcceptedByAndroidsEngine() {
        val all = patterns()
        assertTrue("found only ${all.size} patterns — extraction broken?", all.size >= 25)
        File("build").mkdirs()
        File("build/regex-patterns.txt").writeText(all.joinToString("\n") { it.second } + "\n")
        val problems = all.mapNotNull { (file, p) -> icuProblem(p)?.let { "$file: $p → $it" } }
        assertTrue("Patterns Android (ICU) rejects:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    @Test fun checkerCatchesTheOriginalBug() {
        assertTrue(icuProblem("""\$\{?\w+}?""") != null)
        assertTrue(icuProblem("""%\{[^}]*}""") != null)
        assertTrue(icuProblem("""\$\{?\w+\}?""") == null)
        assertTrue(icuProblem("""^\d{8}-\d{6}[{}]x{2,}""") == null)
    }
}
