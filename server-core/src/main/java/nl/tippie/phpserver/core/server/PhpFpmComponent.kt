package nl.tippie.phpserver.core.server

import nl.tippie.phpserver.core.config.ConfigTemplates
import nl.tippie.phpserver.core.config.ServerSettings
import nl.tippie.phpserver.core.net.PortProbe
import nl.tippie.phpserver.core.process.ExecResult
import nl.tippie.phpserver.core.process.ProcessRunner
import java.io.File

/**
 * PHP-FPM serving all web servers over a unix socket (no TCP port to clash
 * with, and not reachable from the network).
 */
class PhpFpmComponent(ctx: ComponentContext) : ProcessServerComponent(ServiceId.PHP_FPM, ctx) {
    override val executableId = "php-fpm"
    override val pidFile: File get() = ctx.paths.runFile("php-fpm.pid")
    override val outputLog: File get() = ctx.paths.logFile("php-fpm.log")

    private val confDir get() = ctx.paths.confDir("php")
    val phpIni: File get() = File(confDir, "php.ini")
    val fpmConf: File get() = File(confDir, "php-fpm.conf")
    val managedIni: File get() = File(confDir, "conf.d/99-phpserver.ini")
    val scanDir: File get() = File(confDir, "conf.d")

    override fun version(): String? = ctx.installer.manifest?.packageVersion("php")

    override fun extraEnv(settings: ServerSettings) = mapOf("PHP_INI_SCAN_DIR" to scanDir.absolutePath)

    override suspend fun prepare(settings: ServerSettings) = writeConfigs(settings)

    /** Also used by [PhpCli] so CLI diagnostics see exactly the same configuration. */
    fun writeConfigs(settings: ServerSettings) {
        val p = ctx.templatePaths
        scanDir.mkdirs()
        File(ctx.paths.tmpDir, "sessions").mkdirs()
        ctx.configs.ensure(phpIni, ConfigTemplates.phpIni(p, ctx.paths.mariadbSocket.absolutePath))
        ctx.configs.ensure(fpmConf, ConfigTemplates.phpFpmMain(p, ctx.paths.phpFpmSocket.absolutePath))
        ctx.configs.write(managedIni, ConfigTemplates.phpManagedIni(p, settings.php, settings.documentRoot.trimEnd('/')))
        // A socket left behind by a killed instance would make php-fpm refuse to bind.
        if (!pidAlive()) ctx.paths.phpFpmSocket.delete()
    }

    private fun pidAlive() = nl.tippie.phpserver.core.process.ProcFs.readPidFile(pidFile)
        ?.let(nl.tippie.phpserver.core.process.ProcFs::isAlive) == true

    private fun base() = listOf(
        ctx.env.executable(executableId).absolutePath,
        "-y", fpmConf.absolutePath,
        "-c", phpIni.absolutePath,
    )

    override fun command(settings: ServerSettings) = base() + "-F"
    override fun testCommand(settings: ServerSettings) = base() + "-t"

    override suspend fun isReady(settings: ServerSettings) = PortProbe.unixSocketAccepting(ctx.paths.phpFpmSocket)

    override fun configFiles() = listOf(
        ConfigFile("php.ini", phpIni, ConfigLanguage.INI, false, "PHP configuration"),
        ConfigFile("99-phpserver.ini", managedIni, ConfigLanguage.INI, true, "Generated from the PHP settings in the app"),
        ConfigFile("php-fpm.conf", fpmConf, ConfigLanguage.INI, false, "PHP-FPM process manager and pool"),
    )

    override suspend fun restoreDefault(file: ConfigFile) {
        val p = ctx.templatePaths
        when (file.file) {
            phpIni -> ctx.configs.write(phpIni, ConfigTemplates.phpIni(p, ctx.paths.mariadbSocket.absolutePath))
            fpmConf -> ctx.configs.write(fpmConf, ConfigTemplates.phpFpmMain(p, ctx.paths.phpFpmSocket.absolutePath))
            managedIni -> ctx.configs.write(
                managedIni,
                ConfigTemplates.phpManagedIni(p, ctx.settings.current().php, ctx.settings.current().documentRoot),
            )
        }
    }
}

/** Runs the PHP command-line binary with the same php.ini as PHP-FPM. */
class PhpCli(private val ctx: ComponentContext, private val fpm: PhpFpmComponent) {

    fun isInstalled(): Boolean = ctx.env.hasExecutable("php")

    suspend fun run(args: List<String>, timeoutMs: Long = 30_000, extraEnv: Map<String, String> = emptyMap()): ExecResult {
        val settings = ctx.settings.current()
        fpm.writeConfigs(settings)
        val cmd = listOf(ctx.env.executable("php").absolutePath, "-c", fpm.phpIni.absolutePath) + args
        val env = ctx.env.environment(mapOf("PHP_INI_SCAN_DIR" to fpm.scanDir.absolutePath) + extraEnv)
        return ProcessRunner.exec(cmd, env, ctx.paths.tmpDir, timeoutMs)
    }

    suspend fun version(): ExecResult = run(listOf("-r", "echo PHP_VERSION;"))
    suspend fun modules(): ExecResult = run(listOf("-m"))

    /** Values of selected ini settings as PHP actually sees them. */
    suspend fun iniValues(keys: List<String>): Map<String, String> {
        val code = keys.joinToString("") { "echo '$it=', ini_get('$it'), \"\\n\";" }
        val r = run(listOf("-r", code))
        if (!r.ok) return emptyMap()
        return r.output.lines().mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
    }

    /** Executes a script file and returns its output. The file must be inside an open_basedir path. */
    suspend fun runScript(file: File, timeoutMs: Long = 30_000, extraEnv: Map<String, String> = emptyMap()) =
        run(listOf(file.absolutePath), timeoutMs, extraEnv)
}
