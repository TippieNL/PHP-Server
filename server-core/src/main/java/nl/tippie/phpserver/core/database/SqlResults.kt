package nl.tippie.phpserver.core.database

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.SAXParserFactory

data class ResultTable(
    val columns: List<String>,
    /** null = SQL NULL (distinct from the string "NULL"). */
    val rows: List<List<String?>>,
    /** More rows were returned than kept. [totalRows] is the real count when known. */
    val truncated: Boolean,
    val totalRows: Int,
)

data class StatementResult(
    val sql: String,
    val tables: List<ResultTable>,
    /** Rows changed by INSERT/UPDATE/DELETE…; null for statements that return rows or report nothing. */
    val affectedRows: Long?,
)

data class SqlError(val statementIndex: Int, val statement: String?, val code: Int?, val sqlState: String?, val message: String)

data class SqlRunResult(
    val statements: List<StatementResult>,
    val error: SqlError?,
    val durationMs: Long,
    /** Output exceeded the capture limit; later results may be missing. */
    val outputTruncated: Boolean = false,
)

/**
 * Parses `mariadb --xml` output. The client prints one XML document per result
 * set, back to back. [DatabaseService] appends a marker query after every
 * statement, so result sets can be attributed to statements and affected-row
 * counts recovered (the XML mode prints nothing for DML).
 */
object SqlResultParser {
    const val MARKER = "__phpserver_rc"
    const val MAX_ROWS = 1000

    /** Raw result sets in output order. Stops at the first malformed (e.g. truncated) document. */
    fun parseResultSets(output: String, maxRows: Int = MAX_ROWS): Pair<List<ResultTable>, Boolean> {
        val docs = output.split("<?xml version=\"1.0\"?>").map { it.trim() }.filter { it.isNotEmpty() }
        val tables = ArrayList<ResultTable>()
        for (doc in docs) {
            val t = runCatching { parseOne(doc, maxRows) }.getOrNull() ?: return tables to true
            tables += t
        }
        return tables to false
    }

    private fun factory(): SAXParserFactory = SAXParserFactory.newInstance().apply {
        isNamespaceAware = false
        runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
    }

    private fun parseOne(doc: String, maxRows: Int): ResultTable {
        val columns = ArrayList<String>()
        val rows = ArrayList<List<String?>>()
        var total = 0
        var row: MutableList<String?>? = null
        var firstRow = true
        var field: StringBuilder? = null
        var isNil = false
        val handler = object : DefaultHandler() {
            override fun startElement(uri: String?, localName: String?, qName: String, attrs: Attributes) {
                when (qName) {
                    "row" -> { row = ArrayList(); total++ }
                    "field" -> {
                        field = StringBuilder()
                        isNil = attrs.getValue("xsi:nil") == "true"
                        if (firstRow) columns += attrs.getValue("name").orEmpty()
                    }
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) { field?.append(ch, start, length) }
            override fun endElement(uri: String?, localName: String?, qName: String) {
                when (qName) {
                    "field" -> { row?.add(if (isNil) null else field.toString()); field = null }
                    "row" -> {
                        if (rows.size < maxRows) rows += row!!
                        row = null; firstRow = false
                    }
                }
            }
        }
        factory().newSAXParser().parse(InputSource(StringReader(doc)), handler)
        return ResultTable(columns, rows, truncated = total > rows.size, totalRows = total)
    }

    /**
     * Groups result sets per statement using the markers. Returns the per-statement
     * results for the statements that completed (markers seen).
     */
    fun attribute(statements: List<String>, tables: List<ResultTable>): List<StatementResult> {
        val out = ArrayList<StatementResult>()
        var pending = ArrayList<ResultTable>()
        for (t in tables) {
            if (t.columns == listOf(MARKER)) {
                val sql = statements.getOrNull(out.size) ?: break
                val rc = t.rows.firstOrNull()?.firstOrNull()?.toLongOrNull()
                // ROW_COUNT(): -1 after statements that return rows; >= 0 for DML/DDL.
                out += StatementResult(sql, pending, affectedRows = rc?.takeIf { it >= 0 && pending.isEmpty() })
                pending = ArrayList()
            } else pending += t
        }
        return out
    }

    private val errorRx = Regex("""ERROR (\d+) \(([0-9A-Z]{5})\)(?: at line \d+)?: (.*)""")

    /** Parses the client's "ERROR 1064 (42000) at line 1: …" message from stderr. */
    fun parseError(stderr: String, statementIndex: Int, statements: List<String>): SqlError? {
        val line = stderr.lines().firstOrNull { it.startsWith("ERROR") } ?: return null
        val m = errorRx.find(line)
        return SqlError(
            statementIndex = statementIndex,
            statement = statements.getOrNull(statementIndex),
            code = m?.groupValues?.get(1)?.toIntOrNull(),
            sqlState = m?.groupValues?.get(2),
            message = m?.groupValues?.get(3) ?: line,
        )
    }
}
