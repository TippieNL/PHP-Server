package nl.tippie.phpserver.core.database

/**
 * Small, dependency-free SQL utilities. Not a parser: they only understand
 * enough lexical structure (quotes, comments) to split scripts safely, spot
 * destructive statements, and quote values. Covered by JVM unit tests.
 */
object SqlScript {

    /**
     * Splits [sql] on top-level semicolons. Semicolons inside '…', "…", `…`,
     * -- / # line comments and block comments do not split. Empty statements are dropped.
     */
    fun split(sql: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var i = 0
        while (i < sql.length) {
            val c = sql[i]
            val next = sql.getOrNull(i + 1)
            when {
                c == '\'' || c == '"' || c == '`' -> {
                    val end = skipQuoted(sql, i)
                    cur.append(sql, i, end); i = end; continue
                }
                c == '-' && next == '-' && (sql.getOrNull(i + 2)?.isWhitespace() != false) || c == '#' -> {
                    val end = sql.indexOf('\n', i).let { if (it < 0) sql.length else it }
                    cur.append(sql, i, end); i = end; continue
                }
                c == '/' && next == '*' -> {
                    val end = sql.indexOf("*/", i + 2).let { if (it < 0) sql.length else it + 2 }
                    cur.append(sql, i, end); i = end; continue
                }
                c == ';' -> {
                    cur.toString().trim().takeIf { stripComments(it).isNotBlank() }?.let(out::add)
                    cur.clear()
                }
                else -> cur.append(c)
            }
            i++
        }
        cur.toString().trim().takeIf { stripComments(it).isNotBlank() }?.let(out::add)
        return out
    }

    /** Index just past the closing quote (backslash escapes and doubled quotes are honoured). */
    private fun skipQuoted(s: String, start: Int): Int {
        val q = s[start]
        var i = start + 1
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && q != '`') { i += 2; continue }
            if (c == q) {
                if (s.getOrNull(i + 1) == q) { i += 2; continue }
                return i + 1
            }
            i++
        }
        return s.length
    }

    /** Removes comments (keeps string contents); used to find a statement's first keyword. */
    fun stripComments(sql: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < sql.length) {
            val c = sql[i]
            val next = sql.getOrNull(i + 1)
            when {
                c == '\'' || c == '"' || c == '`' -> { val e = skipQuoted(sql, i); sb.append(sql, i, e); i = e }
                c == '-' && next == '-' && (sql.getOrNull(i + 2)?.isWhitespace() != false) || c == '#' ->
                    i = sql.indexOf('\n', i).let { if (it < 0) sql.length else it }
                c == '/' && next == '*' && sql.getOrNull(i + 2) != '!' ->
                    i = sql.indexOf("*/", i + 2).let { if (it < 0) sql.length else it + 2 }
                else -> { sb.append(c); i++ }
            }
        }
        return sb.toString().trim()
    }

    fun firstKeyword(statement: String): String =
        Regex("^[A-Za-z]+").find(stripComments(statement).trimStart('('))?.value?.uppercase() ?: ""

    private val destructive = setOf("DROP", "TRUNCATE", "DELETE", "UPDATE", "ALTER", "RENAME", "REPLACE", "GRANT", "REVOKE")

    /** Statements that change or remove data/structure/privileges and need explicit confirmation. */
    fun destructiveStatements(sql: String): List<String> = split(sql).filter { firstKeyword(it) in destructive }

    /** The client's DELIMITER command cannot be combined with statement splitting. */
    fun usesDelimiterCommand(sql: String): Boolean =
        sql.lineSequence().any { it.trimStart().startsWith("DELIMITER", ignoreCase = true) }

    // ------------------------------------------------------------------ quoting

    /** `name` with embedded backticks doubled. */
    fun ident(name: String): String = "`" + name.replace("`", "``") + "`"

    /** 'value' safe for MariaDB in the default SQL mode (backslash and quote escaped). */
    fun string(value: String): String = buildString {
        append('\'')
        value.forEach { c ->
            when (c) {
                '\\' -> append("\\\\")
                '\'' -> append("\\'")
                '\u0000' -> append("\\0")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\u001a' -> append("\\Z")
                else -> append(c)
            }
        }
        append('\'')
    }

    fun account(user: String, host: String) = "${string(user)}@${string(host)}"

    // --------------------------------------------------------------- validation

    private val dbName = Regex("^[A-Za-z0-9_]{1,64}$")
    private val userName = Regex("^[A-Za-z0-9_.-]{1,80}$")
    private val hostName = Regex("^[A-Za-z0-9.%_:-]{1,255}$")

    fun validateDatabaseName(name: String): String? = when {
        !dbName.matches(name) -> "Use 1–64 letters, digits or '_'"
        name.lowercase() in DatabaseService.SYSTEM_DATABASES -> "That name is reserved"
        else -> null
    }

    fun validateUserName(name: String): String? = if (userName.matches(name)) null else "Use 1–80 letters, digits, '.', '-' or '_'"
    fun validateHost(host: String): String? = if (hostName.matches(host)) null else "Use localhost, 127.0.0.1, % or a host/IP pattern"
    fun validatePassword(pw: String): String? = when {
        pw.length < 8 -> "Use at least 8 characters"
        pw.length > 128 -> "At most 128 characters"
        else -> null
    }

    // ---------------------------------------------------------------- redaction

    private val secretPatterns = listOf(
        Regex("""(?i)(IDENTIFIED\s+(?:VIA\s+\w+\s+USING|BY(?:\s+PASSWORD)?)\s*)('(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*")"""),
        Regex("""(?i)(PASSWORD\s*\(\s*)('(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*")"""),
        Regex("""(?i)(SET\s+PASSWORD\b[^=]*=\s*)('(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*")"""),
    )

    /** Replaces password literals before SQL is stored in history or logs. */
    fun redactSecrets(sql: String): String = secretPatterns.fold(sql) { acc, rx -> rx.replace(acc) { "${it.groupValues[1]}'***'" } }
}
