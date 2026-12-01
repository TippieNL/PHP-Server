package nl.tippie.phpserver.core

import kotlinx.coroutines.runBlocking
import nl.tippie.phpserver.core.database.DatabaseService
import nl.tippie.phpserver.core.database.DbUser
import nl.tippie.phpserver.core.database.SqlExecutor
import nl.tippie.phpserver.core.process.ExecResult
import nl.tippie.phpserver.core.process.ProcessRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.nio.file.Files

/**
 * End-to-end against a REAL MariaDB server and the real `mariadb`/`mariadb-dump`
 * clients. Runs only with -Pphpserver.mariadbSocket=… -Pphpserver.mariadbPassword=…
 * (scripts/validate_configs.sh starts a server initialised the way the app does).
 */
class DatabaseServiceHostTest {
    private val socket = System.getProperty("phpserver.mariadbSocket")
    private var password = System.getProperty("phpserver.mariadbPassword").orEmpty()
    private val work = Files.createTempDirectory("dbtest").toFile()

    private val exec = object : SqlExecutor {
        private fun cnf(): File = File(work, "c.cnf").apply {
            writeText("[client]\nuser=root\npassword=$password\nsocket=$socket\nprotocol=SOCKET\ndefault-character-set=utf8mb4\n")
        }
        override suspend fun client(args: List<String>, stdin: (() -> InputStream)?, timeoutMs: Long, maxOutput: Int): ExecResult =
            ProcessRunner.exec(listOf("mariadb", "--defaults-extra-file=${cnf()}") + args, System.getenv(), work, timeoutMs, stdin, maxOutput, mergeStderr = false)
        override suspend fun dump(args: List<String>, out: File, timeoutMs: Long): ExecResult =
            ProcessRunner.exec(listOf("mariadb-dump", "--defaults-extra-file=${cnf()}") + args, System.getenv(), work, timeoutMs, mergeStderr = false, stdoutFile = out)
    }
    private val db = DatabaseService(exec, File(work, "backups"), work)

    @Test fun fullWorkflow() = runBlocking {
        assumeTrue("needs -Pphpserver.mariadbSocket", socket != null)
        val name = "phpserver_e2e"
        runCatching { db.dropDatabase(name) }

        // server + databases
        val info = db.serverInfo()
        assertTrue(info.version.isNotBlank())
        db.createDatabase(name)
        val dbs = db.listDatabases()
        assertTrue(dbs.any { it.name == name && !it.system && it.charset == "utf8mb4" })
        assertTrue(dbs.single { it.name == "mysql" }.system)
        assertTrue(runCatching { db.createDatabase("bad name") }.isFailure)
        assertTrue(runCatching { db.dropDatabase("mysql") }.isFailure)

        // SQL editor: multi-statement, affected rows, NULL vs 'NULL', unicode, errors
        val r = db.run(
            """
            CREATE TABLE t (id INT PRIMARY KEY, s VARCHAR(50), n INT);
            INSERT INTO t VALUES (1, 'héllo 🚀 <&>', NULL), (2, 'NULL', 5);
            SELECT * FROM t ORDER BY id;
            UPDATE t SET n = 7 WHERE id IN (1, 2);
            SELECT * FROM t WHERE id = 99;
            """.trimIndent(), name,
        )
        assertNull(r.error)
        assertEquals(5, r.statements.size)
        assertEquals(2L, r.statements[1].affectedRows)
        val sel = r.statements[2].tables.single()
        assertEquals(listOf("id", "s", "n"), sel.columns)
        assertEquals(listOf("1", "héllo 🚀 <&>", null), sel.rows[0])
        assertEquals("NULL", sel.rows[1][1])
        assertEquals(2L, r.statements[3].affectedRows)
        assertEquals(0, r.statements[4].tables.single().rows.size)

        val bad = db.run("SELECT 1 AS a; SELEC oops; INSERT INTO t VALUES (3, 'never', 0)", name)
        assertEquals(1, bad.statements.size)
        assertEquals(1, bad.error!!.statementIndex)
        assertEquals(1064, bad.error!!.code)
        assertEquals("later statements must not run", "2", db.run("SELECT COUNT(*) FROM t", name).statements[0].tables[0].rows[0][0])

        assertEquals(listOf("t"), db.listTables(name).map { it.name })

        // users & grants
        val u = DbUser("e2e_user", "localhost")
        runCatching { db.dropUser(u) }
        db.createUser(u.user, u.host, "Secret-pass-1", name)
        assertTrue(db.listUsers().contains(u))
        val grants = db.grants(u)
        assertTrue(grants.joinToString(), grants.any { it.contains("`$name`") && it.contains("ALL PRIVILEGES") })
        assertFalse("grants must not leak password hashes", grants.joinToString().contains("Secret-pass-1"))
        db.setPassword(u, "Another-pass-2")
        db.revokeAll(u, name)
        assertFalse(db.grants(u).any { it.contains("`$name`") })
        assertTrue(runCatching { db.dropUser(DbUser("root", "localhost")) }.isFailure)
        db.dropUser(u)
        assertFalse(db.listUsers().contains(u))

        // backup → drop → restore
        val backup = db.backup(name)
        assertTrue(backup.file.readText().contains("CREATE TABLE `t`"))
        assertEquals(listOf(backup.file.name), db.listBackups().map { it.file.name })
        db.dropDatabase(name)
        db.createDatabase(name)
        val restored = db.restore(backup, name)
        assertTrue(restored.message, restored.ok)
        val after = db.run("SELECT s FROM t WHERE id = 1", name).statements[0].tables[0].rows[0][0]
        assertEquals("héllo 🚀 <&>", after)

        // import with DELIMITER (real client handles it; the editor refuses it)
        val proc = "DELIMITER //\nCREATE PROCEDURE p() BEGIN SELECT 42 AS answer; END//\nDELIMITER ;\n"
        assertTrue(db.import(name, { proc.byteInputStream() }, gzip = false).ok)
        assertEquals("42", db.run("CALL p()", name).statements[0].tables[0].rows[0][0])
        assertTrue(runCatching { db.run(proc, name) }.isFailure)
        val broken = db.import(name, { "CREATE TABLE x (;".byteInputStream() }, gzip = false)
        assertFalse(broken.ok); assertTrue(broken.message.startsWith("ERROR"))

        // root password rotation (and back)
        val original = password
        db.changeRootPassword("Rotated-pass-9")
        password = "Rotated-pass-9"
        assertNotNull(db.serverInfo())
        db.changeRootPassword(original)
        password = original

        db.deleteBackup(backup)
        db.dropDatabase(name)
        Unit
    }
}
