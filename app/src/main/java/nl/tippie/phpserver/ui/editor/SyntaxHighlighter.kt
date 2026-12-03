package nl.tippie.phpserver.ui.editor

import nl.tippie.phpserver.core.server.ConfigLanguage

enum class TokenType { COMMENT, STRING, KEYWORD, SECTION, KEY, VARIABLE, NUMBER }

data class Token(val start: Int, val end: Int, val type: TokenType)

/**
 * Small line-based tokenizer for the config formats the app edits. It is
 * deliberately simple (no full grammar) but quote-aware, so a '#' inside a
 * string is not treated as a comment. Pure Kotlin: unit-tested on the JVM.
 */
object SyntaxHighlighter {
    private val number = Regex("""(?<![\w.$-])\d+(\.\d+)?[kKmMgGsSdhw]?(?![\w.])""")
    // Literal braces are escaped: Android's regex engine (ICU) rejects a bare '}', the JVM does not.
    private val nginxVar = Regex("""\$\{?\w+\}?""")
    private val apacheVar = Regex("""%\{[^}]*\}|\$\{\w+\}""")
    private val sqlKeywords = Regex(
        """(?i)\b(select|from|where|insert|into|values|update|set|delete|create|drop|alter|table|database|index|""" +
            """grant|revoke|on|to|identified|by|user|join|left|right|inner|outer|group|order|having|limit|and|or|not|""" +
            """null|primary|key|default|use|show|if|exists|as|distinct|union|all|begin|commit|rollback)\b"""
    )

    fun tokenize(text: String, language: ConfigLanguage): List<Token> {
        if (language == ConfigLanguage.PLAIN) return emptyList()
        val tokens = ArrayList<Token>()
        var lineStart = 0
        while (lineStart <= text.length) {
            val nl = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
            tokenizeLine(text, lineStart, nl, language, tokens)
            lineStart = nl + 1
        }
        return tokens
    }

    private fun commentStart(c: Char, next: Char?, lang: ConfigLanguage) = when (lang) {
        ConfigLanguage.INI -> c == ';' || c == '#'
        ConfigLanguage.SQL -> (c == '-' && next == '-') || c == '#'
        else -> c == '#'
    }

    private fun tokenizeLine(text: String, start: Int, end: Int, lang: ConfigLanguage, out: MutableList<Token>) {
        // 1) strings and comments, quote-aware
        val masked = BooleanArray(end - start)
        var i = start
        var quote: Char? = null
        var qStart = 0
        while (i < end) {
            val c = text[i]
            if (quote != null) {
                if (c == '\\') { i += 2; continue }
                if (c == quote) {
                    out += Token(qStart, i + 1, TokenType.STRING)
                    for (k in qStart until i + 1) masked[k - start] = true
                    quote = null
                }
            } else if (c == '"' || c == '\'') {
                quote = c; qStart = i
            } else if (commentStart(c, text.getOrNull(i + 1), lang) &&
                (i == start || text[i - 1].isWhitespace() || lang == ConfigLanguage.INI)
            ) {
                out += Token(i, end, TokenType.COMMENT)
                for (k in i until end) masked[k - start] = true
                break
            }
            i++
        }
        val line = text.substring(start, end)
        fun add(r: IntRange, type: TokenType) {
            val s = start + r.first
            val e = start + r.last + 1
            if ((s until e).none { masked[it - start] }) out += Token(s, e, type)
        }

        val trimmedOffset = line.indexOfFirst { !it.isWhitespace() }
        if (trimmedOffset < 0) return
        val firstWord = Regex("""[^\s;{}=]+""").find(line, trimmedOffset)

        when (lang) {
            ConfigLanguage.INI -> {
                if (line[trimmedOffset] == '[') {
                    add(trimmedOffset..(line.indexOf(']', trimmedOffset).takeIf { it > 0 } ?: line.lastIndex), TokenType.SECTION)
                } else {
                    val eq = line.indexOf('=')
                    if (eq > trimmedOffset) add(trimmedOffset until eq, TokenType.KEY)
                }
            }
            ConfigLanguage.APACHE -> {
                val tag = Regex("""</?[A-Za-z]+""").matchAt(line, trimmedOffset)
                if (tag != null) {
                    // Tag name and closing '>' only: arguments such as "/path" stay highlighted as strings.
                    add(tag.range, TokenType.SECTION)
                    val close = line.lastIndexOf('>')
                    if (close > tag.range.last) add(close..close, TokenType.SECTION)
                } else firstWord?.let { add(it.range, TokenType.KEYWORD) }
                apacheVar.findAll(line).forEach { add(it.range, TokenType.VARIABLE) }
            }
            ConfigLanguage.NGINX -> {
                firstWord?.let { add(it.range, TokenType.KEYWORD) }
                nginxVar.findAll(line).forEach { add(it.range, TokenType.VARIABLE) }
            }
            ConfigLanguage.LIGHTTPD -> {
                val eq = line.indexOf('=')
                if (eq > trimmedOffset) add(trimmedOffset until eq, TokenType.KEY)
                else firstWord?.let { add(it.range, TokenType.KEYWORD) }
            }
            ConfigLanguage.SQL -> sqlKeywords.findAll(line).forEach { add(it.range, TokenType.KEYWORD) }
            ConfigLanguage.PLAIN -> Unit
        }
        number.findAll(line).forEach { add(it.range, TokenType.NUMBER) }
    }
}
