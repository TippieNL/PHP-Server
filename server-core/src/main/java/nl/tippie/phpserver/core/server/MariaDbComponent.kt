package nl.tippie.phpserver.core.server

import nl.tippie.phpserver.core.ServerError
import nl.tippie.phpserver.core.ServerException
import nl.tippie.phpserver.core.config.ConfigTemplates
import nl.tippie.phpserver.core.config.ServerSettings
import nl.tippie.phpserver.core.process.ExecResult
import nl.tippie.phpserver.core.process.ProcessRunner
import nl.tippie.phpserver.core.security.SecretStore
import nl.tippie.phpserver.core.database.SqlExecutor
import java.io.File
import java.io.InputStream
import java.io.SequenceInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * MariaDB server. The data directory is initialised in-process the same way
 * `mariadb-install-db` does it (that tool is a shell script which cannot run
 * unmodified on Android): the system-table SQL is piped into `mariadbd --bootstrap`.
 *
 * root@localhost gets a random password from the Android Keystore-backed
 * [SecretStore]; anonymous accounts and the test database are not created.
 */
class MariaDbComponent(ctx: ComponentContext) : ProcessServerComponent(ServiceId.MARIADB, ctx) {
    override val executableId = "mariadbd"
    override val pidFile: File get() = ctx.paths.runFile("mariadb.pid")
    override val outputLog: File get() = ctx.paths.logFile("mariadb.log")
    override val startTimeoutMs = 90_000L
    override val stopGraceMs = 30_000L

    private val confDir get() = ctx.paths.confDir("mariadb")
    private val myCnf get() = File(confDir, "my.cnf")
    private val dataDir get() = ctx.paths.mariadbDataDir
    private val initMarker get() = File(dataDir, ".phpserver-initialized")
    private val share get() = File(ctx.paths.prefix, "share/mariadb")

    override fun port(settings: ServerSettings): Int = settings.port(id)
    override fun listenAddress(settings: ServerSettings) = if (settings.dbLanAccess) "0.0.0.0" else "127.0.0.1"
    override fun version(): String? = ctx.installer.manifest?.packageVersion("mariadb")

    val isInitialized: Boolean get() = initMarker.exists()

    fun rootPassword(): String = try {
        ctx.secrets.getOrCreate(SecretStore.MARIADB_ROOT_PASSWORD) { SecretStore.randomPassword() }
    } catch (e: Exception) {
        // Any keystore failure (undecryptable value, KeyStoreException, OEM ProviderException).
        throw ServerException(
            ServerError(
                "Database password unavailable",
                "The MariaDB root password cannot be read from the Android keystore.",
                "Restart the device and try again. If it persists, the keystore was reset; reinstalling the app resets the database.",
                details = "${e.javaClass.simpleName}: ${e.message}",
            )
        )
    }

    override suspend fun prepare(settings: ServerSettings) {
        ctx.configs.ensure(myCnf, ConfigTemplates.mariadbMain())
        if (!isInitialized) bootstrap()
    }

    override suspend fun prepareForTest(settings: ServerSettings) = ctx.configs.ensure(myCnf, ConfigTemplates.mariadbMain())

    private fun commonArgs() = listOf(
        "--defaults-file=${myCnf.absolutePath}", // must be the first option
        "--basedir=${ctx.paths.prefix.absolutePath}",
        "--datadir=${dataDir.absolutePath}",
        "--lc-messages-dir=${share.absolutePath}",
        "--lc-messages=en_US",
        "--character-sets-dir=${File(share, "charsets").absolutePath}/",
        "--plugin-dir=${File(ctx.paths.prefix, "lib/mysql/plugin").absolutePath}",
        "--tmpdir=${ctx.paths.tmpDir.absolutePath}",
    )

    override fun command(settings: ServerSettings) = listOf(ctx.env.executable(executableId).absolutePath) +
        commonArgs() + listOf(
            "--port=${port(settings)}",
            "--bind-address=${listenAddress(settings)}",
            "--socket=${ctx.paths.mariadbSocket.absolutePath}",
            "--pid-file=${pidFile.absolutePath}",
            "--log-error=${outputLog.absolutePath}",
        )

    private suspend fun bootstrap() {
        val sqlFiles = listOf(
            "mariadb_system_tables.sql", "mariadb_performance_tables.sql", "mariadb_system_tables_data.sql",
            "fill_help_tables.sql", "maria_add_gis_sp_bootstrap.sql", "mariadb_sys_schema.sql",
        ).map { File(share, it) }
        sqlFiles.firstOrNull { !it.exists() }?.let {
            throw ServerException(
                ServerError("MariaDB runtime incomplete", "Missing ${it.name}.", "Reinstall the runtimes from Settings.")
            )
        }

        // A directory with content but without our marker is a failed earlier initialisation:
        // move it aside rather than deleting anything.
        if (dataDir.exists() && !dataDir.list().isNullOrEmpty()) {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val aside = File(dataDir.parentFile, "mariadb.incomplete-$stamp")
            dataDir.renameTo(aside)
            ctx.log.w(id.name, "Moved incomplete data directory to ${aside.name}")
        }
        dataDir.mkdirs()
        ctx.log.i(id.name, "Initialising data directory")

        val password = rootPassword()
        val header = "create database if not exists mysql;\nuse mysql;\nSET @auth_root_socket=NULL;\n"
        val footer = """
            |
            |DELETE FROM mysql.global_priv WHERE User='';
            |-- root@<hostname> is unusable with skip-name-resolve (my.cnf) and only confuses user lists.
            |DELETE FROM mysql.global_priv WHERE User='root' AND Host NOT IN ('localhost', '127.0.0.1', '::1');
            |UPDATE mysql.global_priv SET Priv=JSON_SET(Priv, '$.plugin', 'mysql_native_password',
            |  '$.authentication_string', PASSWORD('$password')) WHERE User='root';
            |""".trimMargin()

        val cmd = listOf(ctx.env.executable(executableId).absolutePath) + commonArgs() + listOf(
            "--bootstrap", "--log-warnings=0", "--enforce-storage-engine=",
            "--max_allowed_packet=8M", "--net_buffer_length=16K", "--skip-networking",
        )
        val result = ProcessRunner.exec(
            cmd, ctx.env.environment(), ctx.paths.filesDir, timeoutMs = 300_000,
            stdin = {
                val parts = listOf(header.byteInputStream()) +
                    sqlFiles.flatMap { listOf(it.inputStream(), "\n".byteInputStream()) } +
                    footer.byteInputStream()
                SequenceInputStream(java.util.Collections.enumeration(parts))
            },
        )
        if (!result.ok) throw ServerException(
            ServerError(
                title = "MariaDB initialisation failed",
                message = "mariadbd --bootstrap exited with code ${result.exitCode}" +
                    if (result.timedOut) " (timed out)" else "",
                suggestion = "Check free storage space and the details below. The incomplete data directory " +
                    "will be moved aside automatically on the next attempt.",
                details = LogTail.of(result.output),
            )
        )
        initMarker.writeText("initialised ${Date()}\n")
        ctx.log.i(id.name, "Data directory initialised")
    }

    override fun configFiles() = listOf(
        ConfigFile("my.cnf", myCnf, ConfigLanguage.INI, false, "MariaDB server options"),
    )

    override suspend fun restoreDefault(file: ConfigFile) {
        if (file.file == myCnf) ctx.configs.write(myCnf, ConfigTemplates.mariadbMain())
    }
}

/**
 * Thin wrapper around the bundled `mariadb` / `mariadb-admin` clients.
 * Credentials are passed through a 0600 option file that exists only for the
 * duration of one command — never on the command line, where other processes
 * of this UID could read them from /proc.
 */
class MariaDbClient(private val ctx: ComponentContext, private val server: MariaDbComponent) : SqlExecutor {

    suspend fun ping(): ExecResult = withCredentials { cnf ->
        ProcessRunner.exec(
            listOf(ctx.env.executable("mariadb-admin").absolutePath, "--defaults-extra-file=${cnf.absolutePath}", "ping"),
            ctx.env.environment(), ctx.paths.tmpDir, 10_000,
        )
    }

    override suspend fun client(args: List<String>, stdin: (() -> InputStream)?, timeoutMs: Long, maxOutput: Int): ExecResult =
        withCredentials { cnf ->
            ProcessRunner.exec(
                listOf(ctx.env.executable("mariadb").absolutePath, "--defaults-extra-file=${cnf.absolutePath}") + args,
                ctx.env.environment(), ctx.paths.tmpDir, timeoutMs, stdin, maxOutput, mergeStderr = false,
            )
        }

    override suspend fun dump(args: List<String>, out: File, timeoutMs: Long): ExecResult = withCredentials { cnf ->
        ProcessRunner.exec(
            listOf(ctx.env.executable("mariadb-dump").absolutePath, "--defaults-extra-file=${cnf.absolutePath}") + args,
            ctx.env.environment(), ctx.paths.tmpDir, timeoutMs, mergeStderr = false, stdoutFile = out,
        )
    }

    private suspend fun <T> withCredentials(block: suspend (File) -> T): T {
        val cnf = File.createTempFile("client", ".cnf", ctx.paths.runDir)
        try {
            cnf.setReadable(false, false); cnf.setReadable(true, true)
            cnf.setWritable(false, false); cnf.setWritable(true, true)
            cnf.writeText(
                "[client]\nuser=root\npassword=${server.rootPassword()}\n" +
                    "socket=${ctx.paths.mariadbSocket.absolutePath}\nprotocol=SOCKET\ndefault-character-set=utf8mb4\n"
            )
            return block(cnf)
        } finally {
            cnf.delete()
        }
    }
}

internal object LogTail {
    fun of(output: String, lines: Int = 40) = output.lines().filter { it.isNotBlank() }.takeLast(lines).joinToString("\n")
}
