package com.equationl.klippernoti

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

class MainActivity : ComponentActivity() {
    private val model by viewModels<MonitorViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MonitorTheme {
                val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                    model.setListening(true)
                }
                MonitorApp(model) { enabled ->
                    if (enabled && Build.VERSION.SDK_INT >= 33 &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        model.setListening(enabled)
                    }
                }
            }
        }
    }
}

private enum class Tab(val route: String, val label: String, val glyph: Glyph) {
    Dashboard("dashboard", "工作台", Glyph.Printer),
    History("history", "打印记录", Glyph.History),
    Rules("rules", "自动化", Glyph.Rule),
    Settings("settings", "设置", Glyph.Settings)
}

@Composable
private fun MonitorApp(model: MonitorViewModel, setListening: (Boolean) -> Unit) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val tab = Tab.entries.firstOrNull { it.route == entry?.destination?.route }
    val snackbar = remember { SnackbarHostState() }
    val notice by model.notice.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, model) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            model.restoreMonitor()
            while (isActive) {
                delay(1500)
                model.refreshSettings()
            }
        }
    }
    LaunchedEffect(notice) {
        notice?.let {
            snackbar.showSnackbar(it, withDismissAction = true)
            model.dismissNotice(it)
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (tab != null) {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp
                ) {
                    Tab.entries.forEach { item ->
                        NavigationBarItem(
                            selected = tab == item,
                            onClick = {
                                if (tab != item) {
                                    nav.navigate(item.route) {
                                        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                }
                            },
                            icon = {
                                GlyphIcon(
                                    item.glyph, Modifier.size(22.dp),
                                    if (tab == item) MaterialTheme.colorScheme.onPrimaryContainer
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            label = { Text(item.label) },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )
                    }
                }
            }
        }
    ) { padding ->
        NavHost(
            nav, startDestination = Tab.Dashboard.route,
            modifier = Modifier.padding(padding).consumeWindowInsets(padding).imePadding()
        ) {
            composable(Tab.Dashboard.route) {
                DashboardScreen(model, setListening, configure = { nav.navigate("connection") })
            }
            composable(Tab.History.route) { HistoryScreen(model) }
            composable(Tab.Rules.route) {
                RulesScreen(model, open = { rule ->
                    nav.navigate(if (rule == null) "rule"
                    else "rule?id=${rule.id()}&version=${rule.version()}")
                })
            }
            composable(Tab.Settings.route) {
                SettingsScreen(
                    model, setListening, openConnection = { nav.navigate("connection") },
                    openQq = { nav.navigate("qq") }, openLog = { nav.navigate("runtime-log") }
                )
            }
            composable("connection") { ConnectionScreen(model) { nav.popBackStack() } }
            composable("qq") { QqScreen(model) { nav.popBackStack() } }
            composable("runtime-log") { RuntimeLogScreen { nav.popBackStack() } }
            // Preserve the destination ID of editors restored after an app upgrade.
            composable(
                "rule?id={id}&version={version}&sample={sample}",
                arguments = listOf(
                    navArgument("id") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("version") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("sample") { type = NavType.BoolType; defaultValue = false }
                )
            ) { rule ->
                RuleEditorScreen(
                    model, id = rule.arguments?.getString("id"),
                    version = rule.arguments?.getString("version"),
                    onBack = { nav.popBackStack() }
                )
            }
        }
    }
}

@Composable
internal fun WhileVisible(intervalMillis: Long, action: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestAction by androidx.compose.runtime.rememberUpdatedState(action)
    LaunchedEffect(lifecycle, intervalMillis) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                latestAction()
                delay(intervalMillis)
            }
        }
    }
}
