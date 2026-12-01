package nl.tippie.phpserver.ui.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import android.net.Uri
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import nl.tippie.phpserver.core.server.ServiceId
import nl.tippie.phpserver.ui.config.ConfigEditorScreen
import nl.tippie.phpserver.ui.dashboard.DashboardScreen
import nl.tippie.phpserver.ui.database.DatabaseDetailScreen
import nl.tippie.phpserver.ui.database.DatabasesScreen
import nl.tippie.phpserver.ui.database.SqlEditorScreen
import nl.tippie.phpserver.ui.diagnostics.DiagnosticsScreen
import nl.tippie.phpserver.ui.logs.LogsScreen
import nl.tippie.phpserver.ui.phpmyadmin.PhpMyAdminScreen
import nl.tippie.phpserver.ui.servers.ServerDetailScreen
import nl.tippie.phpserver.ui.servers.ServersScreen
import nl.tippie.phpserver.ui.settings.AboutScreen
import nl.tippie.phpserver.ui.settings.SecurityScreen
import nl.tippie.phpserver.ui.settings.SettingsScreen
import nl.tippie.phpserver.ui.setup.SetupWizardScreen

object Routes {
    const val DASHBOARD = "dashboard"
    const val SERVERS = "servers"
    const val LOGS = "logs?source={source}"
    const val SETTINGS = "settings"
    const val SERVER = "server/{id}"
    const val CONFIG = "config/{id}/{index}"
    const val DIAGNOSTICS = "diagnostics"
    const val ABOUT = "about"
    const val SECURITY = "security"
    const val PHPMYADMIN = "phpmyadmin"
    const val DATABASES = "databases"
    const val DATABASE = "database/{name}"
    const val SQL = "sql?db={db}&sql={sql}"

    fun logs(source: String? = null) = if (source == null) "logs" else "logs?source=$source"
    fun server(id: ServiceId) = "server/${id.name}"
    fun config(id: ServiceId, index: Int) = "config/${id.name}/$index"
    fun database(name: String) = "database/${Uri.encode(name)}"
    fun sql(db: String? = null, sql: String? = null) = buildString {
        append("sql")
        val args = listOfNotNull(db?.let { "db=" + Uri.encode(it) }, sql?.let { "sql=" + Uri.encode(it) })
        if (args.isNotEmpty()) append("?").append(args.joinToString("&"))
    }
}

private enum class TopLevel(val route: String, val label: String, val icon: ImageVector) {
    DASHBOARD(Routes.DASHBOARD, "Dashboard", Icons.Outlined.Dashboard),
    SERVERS(Routes.SERVERS, "Servers", Icons.Outlined.Dns),
    DATABASES(Routes.DATABASES, "Databases", Icons.Outlined.Storage),
    LOGS(Routes.LOGS, "Logs", Icons.AutoMirrored.Outlined.ReceiptLong),
    SETTINGS(Routes.SETTINGS, "Settings", Icons.Outlined.Settings),
}

/** Sub-screens highlight their parent destination in the navigation bar/rail. */
private fun topLevelFor(route: String?): TopLevel = when {
    route == null -> TopLevel.DASHBOARD
    route.startsWith("server") || route.startsWith("config") || route == Routes.PHPMYADMIN -> TopLevel.SERVERS
    route.startsWith("logs") -> TopLevel.LOGS
    route == Routes.DATABASES || route.startsWith("database") || route.startsWith("sql") -> TopLevel.DATABASES
    route == Routes.SETTINGS || route == Routes.ABOUT || route == Routes.SECURITY -> TopLevel.SETTINGS
    else -> TopLevel.DASHBOARD
}

@Composable
fun AppRoot(setupCompleted: Boolean) {
    if (!setupCompleted) {
        SetupWizardScreen()
        return
    }
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val current = topLevelFor(entry?.destination?.route)

    // Bottom bar on phones, navigation rail on tablets / landscape (window-size adaptive).
    NavigationSuiteScaffold(
        navigationSuiteItems = {
            TopLevel.entries.forEach { item ->
                item(
                    selected = item == current,
                    onClick = { nav.navigateTopLevel(if (item == TopLevel.LOGS) Routes.logs() else item.route) },
                    icon = { Icon(item.icon, contentDescription = null) },
                    label = { Text(item.label) },
                )
            }
        },
    ) {
        AppNavHost(nav)
    }
}

private fun NavHostController.navigateTopLevel(route: String) = navigate(route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

@Composable
private fun AppNavHost(nav: NavHostController) {
    NavHost(nav, startDestination = Routes.DASHBOARD) {
        composable(Routes.DASHBOARD) {
            DashboardScreen(
                onOpenServer = { nav.navigate(Routes.server(it)) },
                onOpenLogs = { nav.navigateTopLevel(Routes.logs()) },
                onOpenDiagnostics = { nav.navigate(Routes.DIAGNOSTICS) },
                onOpenSettings = { nav.navigateTopLevel(Routes.SETTINGS) },
                onOpenSecurity = { nav.navigate(Routes.SECURITY) },
                onOpenPhpMyAdmin = { nav.navigate(Routes.PHPMYADMIN) },
            )
        }
        composable(Routes.SERVERS) { ServersScreen(onOpenServer = { nav.navigate(Routes.server(it)) }) }
        composable(
            Routes.LOGS,
            arguments = listOf(navArgument("source") { type = NavType.StringType; nullable = true; defaultValue = null }),
        ) { e -> LogsScreen(initialSource = e.arguments?.getString("source")) }
        composable(Routes.SETTINGS) {
            SettingsScreen(
                onOpenAbout = { nav.navigate(Routes.ABOUT) },
                onOpenSecurity = { nav.navigate(Routes.SECURITY) },
                onOpenDiagnostics = { nav.navigate(Routes.DIAGNOSTICS) },
            )
        }
        composable(Routes.SERVER, arguments = listOf(navArgument("id") { type = NavType.StringType })) { e ->
            val id = ServiceId.fromName(e.arguments?.getString("id")) ?: return@composable
            ServerDetailScreen(
                id = id,
                onBack = { nav.popBackStack() },
                onOpenConfig = { index -> nav.navigate(Routes.config(id, index)) },
                onOpenLog = { source -> nav.navigate(Routes.logs(source)) },
                onOpenPhpMyAdmin = { nav.navigate(Routes.PHPMYADMIN) },
            )
        }
        composable(
            Routes.CONFIG,
            arguments = listOf(navArgument("id") { type = NavType.StringType }, navArgument("index") { type = NavType.IntType }),
        ) { e ->
            val id = ServiceId.fromName(e.arguments?.getString("id")) ?: return@composable
            ConfigEditorScreen(id = id, index = e.arguments?.getInt("index") ?: 0, onBack = { nav.popBackStack() })
        }
        composable(Routes.DIAGNOSTICS) { DiagnosticsScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.ABOUT) { AboutScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.SECURITY) { SecurityScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.PHPMYADMIN) { PhpMyAdminScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.DATABASES) {
            DatabasesScreen(
                onOpenDatabase = { nav.navigate(Routes.database(it)) },
                onOpenSqlEditor = { nav.navigate(Routes.sql()) },
                onOpenPhpMyAdmin = { nav.navigate(Routes.PHPMYADMIN) },
            )
        }
        composable(Routes.DATABASE, arguments = listOf(navArgument("name") { type = NavType.StringType })) { e ->
            val name = e.arguments?.getString("name") ?: return@composable
            DatabaseDetailScreen(name, onBack = { nav.popBackStack() }, onOpenSql = { db, sql -> nav.navigate(Routes.sql(db, sql)) })
        }
        composable(
            Routes.SQL,
            arguments = listOf(
                navArgument("db") { type = NavType.StringType; nullable = true; defaultValue = null },
                navArgument("sql") { type = NavType.StringType; nullable = true; defaultValue = null },
            ),
        ) { e ->
            SqlEditorScreen(e.arguments?.getString("db"), e.arguments?.getString("sql"), onBack = { nav.popBackStack() })
        }
    }
}
