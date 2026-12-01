package nl.tippie.phpserver.core

import nl.tippie.phpserver.core.database.DatabaseService
import nl.tippie.phpserver.core.database.SqlResultParser
import nl.tippie.phpserver.core.database.SqlScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SqlScriptTest {
    @Test fun splitsOnTopLevelSemicolonsOnly() {
        val sql = """
            SELECT 'a;b', "c;d", `e;f`; -- comment; here
            INSERT INTO t VALUES ('it\'s; fine', 'O''Brien;');
            /* block; comment */ UPDATE t SET x = 1 # trailing; comment
            ;
            ;;
            SELECT 1
        """.trimIndent()
        val parts = SqlScript.split(sql)
        assertEquals(4, parts.size)
        assertTrue(parts[0].startsWith("SELECT 'a;b'"))
        assertTrue(parts[1].contains("'it\\'s; fine', 'O''Brien;'"))
        assertTrue(parts[2].contains("UPDATE t SET x = 1"))
        assertEquals("SELECT 1", parts[3])
    }

    @Test fun commentOnlyInputHasNoStatements() {
        assertTrue(SqlScript.split("-- just a comment\n/* and this */ ;").isEmpty())
    }

    @Test fun destructiveDetectionIgnoresCommentsAndStrings() {
        val found = SqlScript.destructiveStatements(
            "SELECT 'DROP TABLE x'; /* DELETE */ select 1; -- DROP\n delete from t where id=1; Drop database d; (ALTER TABLE a ADD b INT)"
        )
        assertEquals(3, found.size)
        assertTrue(SqlScript.destructiveStatements("SELECT * FROM t; SHOW TABLES; INSERT INTO t VALUES (1)").isEmpty())
        assertEquals("UPDATE", SqlScript.firstKeyword("/* c */ -- x\n  update t set a=1"))
    }

    @Test fun delimiterDetection() {
        assertTrue(SqlScript.usesDelimiterCommand("DELIMITER //\nCREATE PROCEDURE p() BEGIN SELECT 1; END//"))
        assertFalse(SqlScript.usesDelimiterCommand("SELECT 'DELIMITER'"))
    }

    @Test fun quoting() {
        assertEquals("`my``db`", SqlScript.ident("my`db"))
        assertEquals("'O\\'Brien \\\\ \\n'", SqlScript.string("O'Brien \\ \n"))
        assertEquals("'u'@'%'", SqlScript.account("u", "%"))
    }

    @Test fun validation() {
        assertNull(SqlScript.validateDatabaseName("wordpress_1"))
        listOf("", "my db", "a-b", "x".repeat(65), "mysql", "sys", "x;DROP").forEach { assertNotNull(it, SqlScript.validateDatabaseName(it)) }
        assertNull(SqlScript.validateUserName("wp.user-1"))
        assertNotNull(SqlScript.validateUserName("bad'user"))
        listOf("localhost", "%", "127.0.0.1", "192.168.1.%", "::1").forEach { assertNull(it, SqlScript.validateHost(it)) }
        assertNotNull(SqlScript.validateHost("a b"))
        assertNotNull(SqlScript.validatePassword("short"))
    }

    @Test fun secretsAreRedacted() {
        assertEquals("CREATE USER 'a'@'%' IDENTIFIED BY '***'",
            SqlScript.redactSecrets("CREATE USER 'a'@'%' IDENTIFIED BY 'hunter2'"))
        assertEquals("ALTER USER x IDENTIFIED BY '***'", SqlScript.redactSecrets("ALTER USER x IDENTIFIED BY 'it\\'s'"))
        assertEquals("SET PASSWORD FOR a = PASSWORD('***')", SqlScript.redactSecrets("SET PASSWORD FOR a = PASSWORD('pw')"))
        assertEquals("SELECT 1", SqlScript.redactSecrets("SELECT 1"))
    }

    @Test fun backupNames() {
        val b = DatabaseService.parseBackup(File("/x/word_press_20261201-201530.sql"))!!
        assertEquals("word_press", b.database)
        assertNull(DatabaseService.parseBackup(File("/x/notes.sql")))
    }

    // Captured from `mariadb --xml` (see DatabaseService for the marker scheme).
    private val sample = """
        <?xml version="1.0"?>

        <resultset statement="SELECT * FROM a" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
          <row>
        	<field name="id">1</field>
        	<field name="s">x&lt;&amp;&gt;&quot;</field>
        	<field name="n" xsi:nil="true" />
          </row>
          <row>
        	<field name="id">2</field>
        	<field name="s">NULL</field>
        	<field name="n">5</field>
          </row>
        </resultset>
        <?xml version="1.0"?>

        <resultset statement="SELECT ROW_COUNT() AS __phpserver_rc" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
          <row>
        	<field name="__phpserver_rc">-1</field>
          </row>
        </resultset>
        <?xml version="1.0"?>

        <resultset statement="SELECT ROW_COUNT() AS __phpserver_rc" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
          <row>
        	<field name="__phpserver_rc">2</field>
          </row>
        </resultset>
        <?xml version="1.0"?>

        <resultset statement="SELECT * FROM a WHERE id=9" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"></resultset>
        <?xml version="1.0"?>

        <resultset statement="SELECT ROW_COUNT() AS __phpserver_rc" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
          <row>
        	<field name="__phpserver_rc">-1</field>
          </row>
        </resultset>
    """.trimIndent()

    @Test fun parsesResultSetsNullsAndEntities() {
        val (tables, malformed) = SqlResultParser.parseResultSets(sample)
        assertFalse(malformed)
        assertEquals(5, tables.size)
        val t = tables[0]
        assertEquals(listOf("id", "s", "n"), t.columns)
        assertEquals(listOf("1", "x<&>\"", null), t.rows[0])
        assertEquals("NULL string is not SQL NULL", "NULL", t.rows[1][1])
    }

    @Test fun attributesResultsAndAffectedRowsToStatements() {
        val (tables, _) = SqlResultParser.parseResultSets(sample)
        val r = SqlResultParser.attribute(listOf("SELECT * FROM a", "UPDATE a SET n=1", "SELECT * FROM a WHERE id=9"), tables)
        assertEquals(3, r.size)
        assertEquals(1, r[0].tables.size); assertNull(r[0].affectedRows)
        assertTrue(r[1].tables.isEmpty()); assertEquals(2L, r[1].affectedRows)
        assertEquals(0, r[2].tables.single().rows.size)
    }

    @Test fun truncatedOutputKeepsCompleteResults() {
        val cut = sample.substring(0, sample.indexOf("<field name=\"__phpserver_rc\">2"))
        val (tables, malformed) = SqlResultParser.parseResultSets(cut)
        assertTrue(malformed)
        assertEquals(2, tables.size)
    }

    @Test fun rowLimit() {
        val (tables, _) = SqlResultParser.parseResultSets(sample, maxRows = 1)
        assertEquals(1, tables[0].rows.size)
        assertTrue(tables[0].truncated)
        assertEquals(2, tables[0].totalRows)
    }

    @Test fun errorParsing() {
        val e = SqlResultParser.parseError(
            "--------------\nSELEC oops\n--------------\n\nERROR 1064 (42000) at line 3: You have an error in your SQL syntax",
            1, listOf("SELECT 1", "SELEC oops"),
        )!!
        assertEquals(1064, e.code); assertEquals("42000", e.sqlState); assertEquals("SELEC oops", e.statement)
        assertEquals("You have an error in your SQL syntax", e.message)
    }
}
