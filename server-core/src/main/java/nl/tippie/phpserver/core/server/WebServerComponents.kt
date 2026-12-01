package nl.tippie.phpserver.core.server

import nl.tippie.phpserver.core.ServerError
import nl.tippie.phpserver.core.ServerException
import nl.tippie.phpserver.core.config.ConfigTemplates
import nl.tippie.phpserver.core.config.ServerSettings
import java.io.File

/** Behaviour common to Nginx, Apache and Lighttpd. */
abstract class WebServerComponent(id: ServiceId, ctx: ComponentContext) : ProcessServerComponent(id, ctx) {

    protected val confDir: File get() = ctx.paths.confDir(configDirName)
    protected open val configDirName: String = id.configDirName

    override fun port(settings: ServerSettings): Int = settings.port(id)
    override fun listenAddress(settings: ServerSettings): String = if (settings.webLanAccess) "0.0.0.0" else "127.0.0.1"
    override fun version(): String? = ctx.installer.manifest?.packageVersion(runtimePackage)
    protected abstract val runtimePackage: String

    protected fun site(settings: ServerSettings) = ConfigTemplates.Site(
        port = port(settings),
        bindAddress = listenAddress(settings),
        documentRoot = settings.documentRoot.trimEnd('/'),
        phpEnabled = ctx.env.hasExecutable("php-fpm"),
        phpSocket = ctx.paths.phpFpmSocket.absolutePath,
        maxBodySize = settings.php.postMaxSize,
        phpMyAdmin = if (ctx.env.hasExecutable("php-fpm")) ctx.phpMyAdmin.mount(settings) else null,
    )

    /** Writes this server's main (once) and managed (every time) configuration files. */
    protected abstract fun writeConfigs(settings: ServerSettings)

    final override suspend fun prepare(settings: ServerSettings) {
        prepareDocumentRoot(settings)
        writeConfigs(settings)
    }

    /** Config tests must not touch the document root (no starter page, no directory creation). */
    final override suspend fun prepareForTest(settings: ServerSettings) = writeConfigs(settings)

    private fun prepareDocumentRoot(settings: ServerSettings) {
        val root = File(settings.documentRoot)
        if (!root.isDirectory && !root.mkdirs()) throw ServerException(
            ServerError(
                title = "Document root not accessible",
                message = "Cannot create or open ${root.path}.",
                suggestion = if (root.path.startsWith("/storage/")) "Grant \"All files access\" to the app " +
                    "(Settings › Storage), or switch to the app-private document root." else
                    "Choose another document root in Settings.",
            )
        )
        // Only an empty folder gets the starter page; existing sites are never touched.
        if (root.list().isNullOrEmpty()) DefaultSite.write(root)
        else if (DocumentRoots.inspect(root.path).missingIndex) {
            ctx.log.w(id.name, "${root.path} has no index.php/index.html: requests for / will return 404")
        }
    }
}

class NginxComponent(ctx: ComponentContext) : WebServerComponent(ServiceId.NGINX, ctx) {
    override val executableId = "nginx"
    override val runtimePackage = "nginx"
    override val pidFile: File get() = ctx.paths.runFile("nginx.pid")
    override val outputLog: File get() = ctx.paths.logFile("nginx-error.log")
    private val mainConf get() = File(confDir, "nginx.conf")
    private val siteConf get() = File(confDir, "managed/default-site.conf")

    override fun writeConfigs(settings: ServerSettings) {
        val p = ctx.templatePaths
        listOf("client_body", "proxy", "fastcgi", "uwsgi", "scgi").forEach { File(ctx.paths.tmpDir, "nginx/$it").mkdirs() }
        File(confDir, "conf.d").mkdirs()
        ctx.configs.ensure(mainConf, ConfigTemplates.nginxMain(p))
        ctx.configs.write(siteConf, ConfigTemplates.nginxSite(p, site(settings)))
    }

    private fun base() = listOf(
        ctx.env.executable(executableId).absolutePath,
        "-p", ctx.paths.prefix.absolutePath + "/",
        "-e", outputLog.absolutePath,
        "-c", mainConf.absolutePath,
    )

    override fun command(settings: ServerSettings) = base()
    override fun testCommand(settings: ServerSettings) = base() + "-t"

    override fun configFiles() = listOf(
        ConfigFile("nginx.conf", mainConf, ConfigLanguage.NGINX, false, "Main configuration (http block, includes)"),
        ConfigFile("default-site.conf", siteConf, ConfigLanguage.NGINX, true, "Generated from port, document root and PHP settings"),
    )

    override suspend fun restoreDefault(file: ConfigFile) {
        when (file.file) {
            mainConf -> ctx.configs.write(mainConf, ConfigTemplates.nginxMain(ctx.templatePaths))
            siteConf -> ctx.configs.write(siteConf, ConfigTemplates.nginxSite(ctx.templatePaths, site(ctx.settings.current())))
        }
    }
}

class ApacheComponent(ctx: ComponentContext) : WebServerComponent(ServiceId.APACHE, ctx) {
    override val executableId = "httpd"
    override val runtimePackage = "apache2"
    override val configDirName = "apache"
    override val pidFile: File get() = ctx.paths.runFile("httpd.pid")
    override val outputLog: File get() = ctx.paths.logFile("apache-error.log")
    private val mainConf get() = File(confDir, "httpd.conf")
    private val siteConf get() = File(confDir, "managed/default-site.conf")

    override fun writeConfigs(settings: ServerSettings) {
        File(confDir, "conf.d").mkdirs()
        ctx.configs.ensure(mainConf, ConfigTemplates.apacheMain(ctx.templatePaths))
        ctx.configs.write(siteConf, ConfigTemplates.apacheSite(site(settings)))
    }

    private fun base() = listOf(
        ctx.env.executable(executableId).absolutePath,
        "-d", ctx.paths.prefix.absolutePath,
        "-f", mainConf.absolutePath,
    )

    override fun command(settings: ServerSettings) = base() + "-DFOREGROUND"
    override fun testCommand(settings: ServerSettings) = base() + "-t"

    override fun configFiles() = listOf(
        ConfigFile("httpd.conf", mainConf, ConfigLanguage.APACHE, false, "Main configuration (modules, logging, MPM)"),
        ConfigFile("default-site.conf", siteConf, ConfigLanguage.APACHE, true, "Generated from port, document root and PHP settings"),
    )

    override suspend fun restoreDefault(file: ConfigFile) {
        when (file.file) {
            mainConf -> ctx.configs.write(mainConf, ConfigTemplates.apacheMain(ctx.templatePaths))
            siteConf -> ctx.configs.write(siteConf, ConfigTemplates.apacheSite(site(ctx.settings.current())))
        }
    }
}

class LighttpdComponent(ctx: ComponentContext) : WebServerComponent(ServiceId.LIGHTTPD, ctx) {
    override val executableId = "lighttpd"
    override val runtimePackage = "lighttpd"
    override val pidFile: File get() = ctx.paths.runFile("lighttpd.pid")
    override val outputLog: File get() = ctx.paths.logFile("lighttpd-error.log")
    private val mainConf get() = File(confDir, "lighttpd.conf")
    private val siteConf get() = File(confDir, "managed.conf")

    override fun writeConfigs(settings: ServerSettings) {
        ctx.configs.ensure(mainConf, ConfigTemplates.lighttpdMain(ctx.templatePaths))
        ctx.configs.write(siteConf, ConfigTemplates.lighttpdSite(site(settings)))
    }

    private fun base() = listOf(
        ctx.env.executable(executableId).absolutePath,
        "-f", mainConf.absolutePath,
        "-m", File(ctx.paths.prefix, "lib/lighttpd").absolutePath,
    )

    override fun command(settings: ServerSettings) = base() + "-D"
    override fun testCommand(settings: ServerSettings) = base() + "-tt"

    override fun configFiles() = listOf(
        ConfigFile("lighttpd.conf", mainConf, ConfigLanguage.LIGHTTPD, false, "Main configuration (modules, logging)"),
        ConfigFile("managed.conf", siteConf, ConfigLanguage.LIGHTTPD, true, "Generated from port, document root and PHP settings"),
    )

    override suspend fun restoreDefault(file: ConfigFile) {
        when (file.file) {
            mainConf -> ctx.configs.write(mainConf, ConfigTemplates.lighttpdMain(ctx.templatePaths))
            siteConf -> ctx.configs.write(siteConf, ConfigTemplates.lighttpdSite(site(ctx.settings.current())))
        }
    }
}

/** Starter page written into an empty document root. */
object DefaultSite {
    fun write(root: File) {
        File(root, "index.php").writeText(
            """
            |<!doctype html>
            |<html lang="en">
            |<head>
            |  <meta charset="utf-8">
            |  <meta name="viewport" content="width=device-width, initial-scale=1">
            |  <title>PHP Server is running</title>
            |  <style>
            |    body{font-family:system-ui,sans-serif;max-width:40rem;margin:4rem auto;padding:0 1rem;color:#1b1b1f}
            |    code{background:#eef;padding:.1rem .3rem;border-radius:.25rem}
            |  </style>
            |</head>
            |<body>
            |  <h1>It works!</h1>
            |  <p>This page is served from your Android device by
            |     <?= htmlspecialchars(${'$'}_SERVER['SERVER_SOFTWARE'] ?? 'the web server') ?>
            |     with PHP <?= PHP_VERSION ?>.</p>
            |  <p>Replace <code>index.php</code> in your document root with your own site.</p>
            |</body>
            |</html>
            |""".trimMargin()
        )
    }
}
