package nl.tippie.phpserver.core.database

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nl.tippie.phpserver.core.ServerError
import nl.tippie.phpserver.core.ServerException
import nl.tippie.phpserver.core.process.ExecResult
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * Runs the MariaDB command-line tools with credentials already applied.
 * Android: MariaDbClient (bundled binaries, 0600 option file). Tests: host binaries.
 */
interface SqlExecutor {
    /** `mariadb` with [args]; [stdin] is the SQL script. */
    suspend fun client(args: List<String>, stdin: (() -> InputStream)?, timeoutMs: Long, maxOutput: Int): ExecResult
    /** `mariadb-dump` with [args]; stdout goes to [out]. */
    suspend fun dump(args: List<String>, out: File, timeoutMs: Long): ExecResult
}

data class DatabaseInfo(
    val name: String,
    val charset: String,
    val collation: String,
    val tables: Int,
    val sizeBytes: Long,
    val system: Boolean,
)

data class TableInfo(val name: String, val engine: String?, val rows: Long?, val sizeBytes: Long, val type: String)

data class DbUser(val user: String, val host: String) {
    val isRoot: Boolean get() = user == "root"
    /** Accounts MariaDB itself relies on. */
    val isSystem: Boolean get() = user == "mariadb.sys" || user == "mysql" || user == "PUBLIC"
    val label: String get() = "$user@$host"
}

data class DbServerInfo(val version: String, val uptimeSeconds: Long, val connections: Int, val databases: Int)

data class BackupFile(val file: File, val database: String, val createdAt: Long, val sizeBytes: Long)

/**
 * All database administration used by the UI. Every statement is built from
 * validated names and escaped values; nothing user-provided is concatenated
 * into SQL unquoted. Destructive operations require the caller to have asked
 * the user (the UI confirms; this layer refuses system databases/accounts).
 */
class DatabaseService(
    private val exec: SqlExecutor,
    private val backupDir: File,
    private val tmpDir: File,
) {
    // ------------------------------------------------------------------ SQL editor

    /** Runs a script statement by statement and reports per-statement results. */
    suspend fun run(sql: String, database: String?, maxRows: Int = SqlResultParser.MAX_ROWS): SqlRunResult {
        if (SqlScript.usesDelimiterCommand(sql)) throw ServerException(
            ServerError(
                "DELIMITER is not supported here",
                "Scripts that change the delimiter (stored procedures, triggers) cannot be run in the SQL editor.",
                "Use Import on the database screen to run such a script file.",
            )
        )
        val statements = SqlScript.split(sql)
        if (statements.isEmpty()) return SqlRunResult(emptyList(), null, 0)
        // "DO 0" first: the client only treats words like `help`/`system` as its own
        // commands on the first line of input, which is then never user SQL.
        val script = buildString {
            append("DO 0;\n")
            statements.forEach { append(it).append(";\nSELECT ROW_COUNT() AS ").append(SqlResultParser.MARKER).append(";\n") }
        }
        val args = buildList {
            add("--xml")
            if (database != null) add("--database=$database")
        }
        val started = System.currentTimeMillis()
        val r = exec.client(args, { script.byteInputStream() }, timeoutMs = 120_000, maxOutput = 16 * 1024 * 1024)
        val duration = System.currentTimeMillis() - started
        val (tables, malformed) = SqlResultParser.parseResultSets(r.output, maxRows)
        val results = SqlResultParser.attribute(statements, tables)
        val error = when {
            r.timedOut -> SqlError(results.size, statements.getOrNull(results.size), null, null, "Timed out after 120 s")
            r.exitCode != 0 -> SqlResultParser.parseError(r.stderr, results.size, statements)
                ?: SqlError(results.size, statements.getOrNull(results.size), null, null, r.stderr.trim().ifBlank { "exit ${r.exitCode}" })
            else -> null
        }
        return SqlRunResult(results, error, duration, outputTruncated = r.outputTruncated || malformed)
    }

    /** Single statement returning one table; throws with the server's message on error. */
    private suspend fun query(sql: String, database: String? = null): ResultTable {
        val r = run(sql, database, maxRows = 100_000)
        r.error?.let { throw ServerException(ServerError("Database error", it.message, details = SqlScript.redactSecrets(sql))) }
        return r.statements.firstOrNull()?.tables?.firstOrNull() ?: ResultTable(emptyList(), emptyList(), false, 0)
    }

    private suspend fun execute(sql: String, database: String? = null) {
        val r = run(sql, database)
        r.error?.let { throw ServerException(ServerError("Database error", it.message)) }
    }

    // ------------------------------------------------------------------ server

    suspend fun serverInfo(): DbServerInfo {
        val t = query(
            "SELECT VERSION() v, " +
                "(SELECT VARIABLE_VALUE FROM information_schema.GLOBAL_STATUS WHERE VARIABLE_NAME='UPTIME') u, " +
                "(SELECT VARIABLE_VALUE FROM information_schema.GLOBAL_STATUS WHERE VARIABLE_NAME='THREADS_CONNECTED') c, " +
                "(SELECT COUNT(*) FROM information_schema.SCHEMATA) d"
        )
        val row = t.rows.firstOrNull() ?: error("No server information returned")
        return DbServerInfo(
            version = row[0].orEmpty(),
            uptimeSeconds = row[1]?.toLongOrNull() ?: 0,
            // Our own client connection is one of them.
            connections = ((row[2]?.toIntOrNull() ?: 1) - 1).coerceAtLeast(0),
            databases = row[3]?.toIntOrNull() ?: 0,
        )
    }

    // ------------------------------------------------------------------ databases

    suspend fun listDatabases(): List<DatabaseInfo> = query(
        "SELECT s.SCHEMA_NAME, s.DEFAULT_CHARACTER_SET_NAME, s.DEFAULT_COLLATION_NAME, COUNT(t.TABLE_NAME), " +
            "COALESCE(SUM(t.DATA_LENGTH + t.INDEX_LENGTH), 0) FROM information_schema.SCHEMATA s " +
            "LEFT JOIN information_schema.TABLES t ON t.TABLE_SCHEMA = s.SCHEMA_NAME " +
            "GROUP BY s.SCHEMA_NAME, s.DEFAULT_CHARACTER_SET_NAME, s.DEFAULT_COLLATION_NAME ORDER BY s.SCHEMA_NAME"
    ).rows.map { r ->
        val name = r[0].orEmpty()
        DatabaseInfo(name, r[1].orEmpty(), r[2].orEmpty(), r[3]?.toIntOrNull() ?: 0, r[4]?.toLongOrNull() ?: 0,
            system = name.lowercase() in SYSTEM_DATABASES)
    }.sortedWith(compareBy({ it.system }, { it.name.lowercase() }))

    suspend fun createDatabase(name: String, collation: String = "utf8mb4_unicode_ci") {
        SqlScript.validateDatabaseName(name)?.let { throw invalid(it) }
        require(Regex("^[a-z0-9_]+$").matches(collation)) { "Invalid collation" }
        val charset = collation.substringBefore('_')
        execute("CREATE DATABASE ${SqlScript.ident(name)} CHARACTER SET $charset COLLATE $collation")
    }

    suspend fun dropDatabase(name: String) {
        if (name.lowercase() in SYSTEM_DATABASES) throw invalid("System databases cannot be dropped")
        execute("DROP DATABASE ${SqlScript.ident(name)}")
    }

    suspend fun listTables(database: String): List<TableInfo> = query(
        "SELECT TABLE_NAME, ENGINE, TABLE_ROWS, COALESCE(DATA_LENGTH + INDEX_LENGTH, 0), TABLE_TYPE " +
            "FROM information_schema.TABLES WHERE TABLE_SCHEMA = ${SqlScript.string(database)} ORDER BY TABLE_NAME"
    ).rows.map { r ->
        TableInfo(r[0].orEmpty(), r[1], r[2]?.toLongOrNull(), r[3]?.toLongOrNull() ?: 0, r[4].orEmpty())
    }

    fun browseSql(database: String, table: String, limit: Int = 100) =
        "SELECT * FROM ${SqlScript.ident(database)}.${SqlScript.ident(table)} LIMIT $limit"

    // ------------------------------------------------------------------ users

    suspend fun listUsers(): List<DbUser> =
        query("SELECT User, Host FROM mysql.user ORDER BY User, Host").rows.map { DbUser(it[0].orEmpty(), it[1].orEmpty()) }

    suspend fun grants(u: DbUser): List<String> =
        query("SHOW GRANTS FOR ${SqlScript.account(u.user, u.host)}").rows.mapNotNull { it.firstOrNull() }
            .map(SqlScript::redactSecrets)

    suspend fun createUser(user: String, host: String, password: String, grantDatabase: String?) {
        SqlScript.validateUserName(user)?.let { throw invalid(it) }
        SqlScript.validateHost(host)?.let { throw invalid(it) }
        SqlScript.validatePassword(password)?.let { throw invalid(it) }
        val account = SqlScript.account(user, host)
        val sql = buildString {
            append("CREATE USER $account IDENTIFIED BY ${SqlScript.string(password)};")
            if (grantDatabase != null) append("GRANT ALL PRIVILEGES ON ${SqlScript.ident(grantDatabase)}.* TO $account;")
        }
        execute(sql)
    }

    suspend fun setPassword(u: DbUser, password: String) {
        if (u.isSystem) throw invalid("System accounts cannot be changed")
        if (u.isRoot) throw invalid("Use \"Change root password\" so the app keeps working")
        SqlScript.validatePassword(password)?.let { throw invalid(it) }
        execute("ALTER USER ${SqlScript.account(u.user, u.host)} IDENTIFIED BY ${SqlScript.string(password)}")
    }

    /** Changes the password of every root account. The caller must store [password] afterwards. */
    suspend fun changeRootPassword(password: String) {
        SqlScript.validatePassword(password)?.let { throw invalid(it) }
        val roots = listUsers().filter { it.isRoot }
        if (roots.isEmpty()) throw invalid("No root accounts found")
        // IF EXISTS: hostname-based root accounts (created by older installs) are not loaded under
        // skip-name-resolve, and a plain ALTER USER would fail on them.
        execute(roots.joinToString("") { "ALTER USER IF EXISTS ${SqlScript.account(it.user, it.host)} IDENTIFIED BY ${SqlScript.string(password)};" })
    }

    suspend fun grantAll(u: DbUser, database: String) {
        if (u.isSystem) throw invalid("System accounts cannot be changed")
        execute("GRANT ALL PRIVILEGES ON ${SqlScript.ident(database)}.* TO ${SqlScript.account(u.user, u.host)}")
    }

    suspend fun revokeAll(u: DbUser, database: String) {
        if (u.isSystem) throw invalid("System accounts cannot be changed")
        execute("REVOKE ALL PRIVILEGES ON ${SqlScript.ident(database)}.* FROM ${SqlScript.account(u.user, u.host)}")
    }

    suspend fun dropUser(u: DbUser) {
        if (u.isRoot || u.isSystem) throw invalid("${u.label} cannot be deleted")
        execute("DROP USER ${SqlScript.account(u.user, u.host)}")
    }

    // ------------------------------------------------------------------ backup / import

    /** Dumps [database] to [dest] (plain SQL, restorable into any database name). */
    suspend fun export(database: String, dest: File) = withContext(Dispatchers.IO) {
        dest.parentFile?.mkdirs()
        val partial = File(dest.parentFile, dest.name + ".partial")
        val r = exec.dump(
            listOf(
                "--single-transaction", "--routines", "--triggers", "--events", "--add-drop-table",
                "--default-character-set=utf8mb4", database,
            ),
            partial, timeoutMs = 30 * 60_000,
        )
        if (!r.ok) {
            partial.delete()
            throw ServerException(
                ServerError("Export failed", r.stderr.lines().firstOrNull { it.isNotBlank() } ?: "mariadb-dump exited with ${r.exitCode}",
                    details = r.stderr.take(4000))
            )
        }
        check(partial.renameTo(dest)) { "Could not save ${dest.name}" }
        dest
    }

    suspend fun backup(database: String): BackupFile {
        val stamp = SimpleDateFormat(STAMP, Locale.US).format(Date())
        val f = export(database, File(backupDir, "${database}_$stamp.sql"))
        return BackupFile(f, database, System.currentTimeMillis(), f.length())
    }

    fun listBackups(): List<BackupFile> =
        backupDir.listFiles { f -> f.isFile && f.name.endsWith(".sql") }.orEmpty().mapNotNull(::parseBackup)
            .sortedByDescending { it.createdAt }

    fun deleteBackup(b: BackupFile) {
        require(b.file.parentFile?.canonicalFile == backupDir.canonicalFile) { "Not a backup file" }
        b.file.delete()
    }

    /**
     * Executes an SQL file (plain or .gz) against [database] with the real client,
     * so DELIMITER and procedures work. Stops at the first error.
     */
    suspend fun import(database: String, source: () -> InputStream, gzip: Boolean): ImportResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val r = exec.client(
            listOf("--database=$database", "--batch"),
            { if (gzip) GZIPInputStream(source()) else source() },
            timeoutMs = 60 * 60_000, maxOutput = 64 * 1024,
        )
        ImportResult(
            ok = r.ok,
            message = if (r.ok) "Imported" else r.stderr.lines().firstOrNull { it.startsWith("ERROR") } ?: r.stderr.trim()
                .ifBlank { "mariadb exited with ${r.exitCode}" },
            durationMs = System.currentTimeMillis() - started,
        )
    }

    suspend fun restore(backup: BackupFile, database: String): ImportResult =
        import(database, { backup.file.inputStream().buffered() }, gzip = false)

    data class ImportResult(val ok: Boolean, val message: String, val durationMs: Long)

    private fun invalid(msg: String) = ServerException(ServerError("Not allowed", msg))

    companion object {
        val SYSTEM_DATABASES = setOf("mysql", "information_schema", "performance_schema", "sys")
        private const val STAMP = "yyyyMMdd-HHmmss"
        private val backupName = Regex("^(.+)_(\\d{8}-\\d{6})\\.sql$")

        fun parseBackup(f: File): BackupFile? {
            val m = backupName.matchEntire(f.name) ?: return null
            val time = runCatching { SimpleDateFormat(STAMP, Locale.US).parse(m.groupValues[2])!!.time }.getOrNull() ?: return null
            return BackupFile(f, m.groupValues[1], time, f.length())
        }
    }
}
