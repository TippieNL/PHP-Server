package nl.tippie.phpserver.ui.editor

import nl.tippie.phpserver.core.server.ConfigLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyntaxHighlighterTest {
    private fun spans(text: String, lang: ConfigLanguage, type: TokenType) =
        SyntaxHighlighter.tokenize(text, lang).filter { it.type == type }.map { text.substring(it.start, it.end) }

    @Test fun nginxDirectivesCommentsAndVariables() {
        val t = "server {\n    listen 8080; # http\n    try_files \$uri =404;\n}"
        assertEquals(listOf("server", "listen", "try_files"), spans(t, ConfigLanguage.NGINX, TokenType.KEYWORD))
        assertEquals(listOf("# http"), spans(t, ConfigLanguage.NGINX, TokenType.COMMENT))
        assertEquals(listOf("\$uri"), spans(t, ConfigLanguage.NGINX, TokenType.VARIABLE))
        assertTrue(spans(t, ConfigLanguage.NGINX, TokenType.NUMBER).contains("8080"))
    }

    @Test fun hashInsideStringIsNotAComment() {
        val t = "root \"/data/a#b\";"
        assertEquals(emptyList<String>(), spans(t, ConfigLanguage.NGINX, TokenType.COMMENT))
        assertEquals(listOf("\"/data/a#b\""), spans(t, ConfigLanguage.NGINX, TokenType.STRING))
    }

    @Test fun iniSectionsKeysAndSemicolonComments() {
        val t = "[PHP]\nmemory_limit = 256M ; comment"
        assertEquals(listOf("[PHP]"), spans(t, ConfigLanguage.INI, TokenType.SECTION))
        assertEquals(listOf("memory_limit "), spans(t, ConfigLanguage.INI, TokenType.KEY))
        assertEquals(listOf("; comment"), spans(t, ConfigLanguage.INI, TokenType.COMMENT))
    }

    @Test fun apacheSectionsAndSqlKeywords() {
        assertEquals(listOf("<Directory", ">"), spans("<Directory \"/x\">", ConfigLanguage.APACHE, TokenType.SECTION))
        assertEquals(listOf("</Directory", ">"), spans("</Directory>", ConfigLanguage.APACHE, TokenType.SECTION))
        assertEquals(listOf("SELECT", "FROM", "WHERE"), spans("SELECT a FROM t WHERE b = 1", ConfigLanguage.SQL, TokenType.KEYWORD))
    }

    @Test fun tokensNeverOverlapStringsOrComments() {
        val t = "listen 80; # listen 90\nroot \"listen 70\";"
        val tokens = SyntaxHighlighter.tokenize(t, ConfigLanguage.NGINX)
        val masked = tokens.filter { it.type == TokenType.COMMENT || it.type == TokenType.STRING }
        val others = tokens - masked.toSet()
        others.forEach { o -> masked.forEach { m -> assertTrue("$o overlaps $m", o.end <= m.start || o.start >= m.end) } }
    }
}
