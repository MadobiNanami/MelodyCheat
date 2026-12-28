// 单 Activity Compose 宿主，承载类型安全 Navigation Compose 底部导航栏与蓝牙/通知权限引导。
package com.nanamitech.melodycheat

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.nanamitech.melodycheat.ui.about.AboutScreen
import com.nanamitech.melodycheat.ui.control.ControlScreen
import com.nanamitech.melodycheat.ui.control.ControlViewModel
import com.nanamitech.melodycheat.ui.diagnostics.DiagnosticsScreen
import com.nanamitech.melodycheat.ui.diagnostics.DiagnosticsViewModel
import com.nanamitech.melodycheat.ui.settings.SettingsScreen
import com.nanamitech.melodycheat.ui.settings.SettingsViewModel
import com.nanamitech.melodycheat.ui.theme.MelodyCheatTheme
import kotlinx.serialization.Serializable

/** 类型安全导航路由定义。 */
@Serializable
data object ControlRoute

@Serializable
data object DiagnosticsRoute

@Serializable
data object SettingsRoute

@Serializable
data object AboutRoute

private data class BottomNavTab(
    val route: Any,
    val labelRes: Int,
    val icon: ImageVector,
)

/**
 * MelodyCheat 唯一入口 Activity。
 * 保持精简，不堆积全局常量或业务逻辑，所有状态流由各页面 ViewModel 与 Repository 驱动。
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MelodyCheatTheme {
                MelodyCheatRootApp()
            }
        }
    }
}

@Composable
private fun MelodyCheatRootApp() {
    val navController = rememberNavController()
    val controlViewModel: ControlViewModel = viewModel()
    val diagnosticsViewModel: DiagnosticsViewModel = viewModel()
    val settingsViewModel: SettingsViewModel = viewModel()

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        controlViewModel.onPermissionUpdated()
    }

    val requestPermissions = {
        val required = buildList {
            add(Manifest.permission.BLUETOOTH_CONNECT)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
        permissionLauncher.launch(required)
    }

    LaunchedEffect(Unit) {
        controlViewModel.onPermissionUpdated()
    }

    val tabs = listOf(
        BottomNavTab(ControlRoute, R.string.nav_control, Icons.Rounded.Tune),
        BottomNavTab(DiagnosticsRoute, R.string.nav_diagnostics, Icons.Rounded.BugReport),
        BottomNavTab(SettingsRoute, R.string.nav_settings, Icons.Rounded.Settings),
    )

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val showBottomBar = currentDestination?.hasRoute(AboutRoute::class) != true

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    tabs.forEach { tab ->
                        val selected = when (tab.route) {
                            ControlRoute -> currentDestination?.hasRoute(ControlRoute::class) == true
                            DiagnosticsRoute -> currentDestination?.hasRoute(DiagnosticsRoute::class) == true
                            SettingsRoute -> currentDestination?.hasRoute(SettingsRoute::class) == true
                            else -> false
                        }
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                navController.navigate(tab.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(imageVector = tab.icon, contentDescription = stringResource(tab.labelRes)) },
                            label = { Text(text = stringResource(tab.labelRes)) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = ControlRoute,
            modifier = Modifier.padding(innerPadding),
            enterTransition = { fadeIn() },
            exitTransition = { fadeOut() },
        ) {
            composable<ControlRoute> {
                val state by controlViewModel.uiState.collectAsStateWithLifecycle()
                ControlScreen(
                    uiState = state,
                    onRequestBluetoothPermission = requestPermissions,
                    onRefreshDevices = { controlViewModel.refreshDevices(autoConnect = false) },
                    onSelectDevice = controlViewModel::selectAndConnectDevice,
                    onToggleLowLatency = controlViewModel::toggleLowLatency,
                    onRefreshStatus = controlViewModel::refreshActiveStatus,
                    onDisconnect = controlViewModel::disconnectCurrent,
                    onAutoEnableChanged = controlViewModel::setAutoEnableOnConnect,
                    onFeatureStrategyChanged = controlViewModel::setFeatureIdStrategy,
                    onRootPolicyChanged = controlViewModel::setRootAudioPolicy,
                    onDismissBanner = controlViewModel::dismissBanner,
                    onOpenDiagnostics = {
                        navController.navigate(DiagnosticsRoute) {
                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                )
            }

            composable<DiagnosticsRoute> {
                val state by diagnosticsViewModel.uiState.collectAsStateWithLifecycle()
                DiagnosticsScreen(
                    uiState = state,
                    onFilterSelected = diagnosticsViewModel::setLogFilter,
                    onHexInputChanged = diagnosticsViewModel::onHexInputChanged,
                    onSendCustomHex = diagnosticsViewModel::sendCustomHex,
                    onQuickQueryPid = diagnosticsViewModel::sendQuickQueryPid,
                    onQuickQueryStatus = diagnosticsViewModel::sendQuickQueryStatus,
                    onQuickQueryBattery = diagnosticsViewModel::sendQuickQueryBattery,
                    onClearLogs = diagnosticsViewModel::clearLogs,
                    onExportMaskedLogs = diagnosticsViewModel::exportMaskedLogs,
                    onReprobeRoot = diagnosticsViewModel::reprobeRootAndConflicts,
                    onRefreshStackSnapshot = diagnosticsViewModel::refreshBluetoothStackSnapshot,
                )
            }

            composable<SettingsRoute> {
                val state by settingsViewModel.uiState.collectAsStateWithLifecycle()
                SettingsScreen(
                    uiState = state,
                    onSetRootEnabled = settingsViewModel::setRootEnabled,
                    onSetAutoBindRoot = settingsViewModel::setAutoBindRoot,
                    onReprobeRoot = settingsViewModel::reprobeRoot,
                    onSetKeepAlive = settingsViewModel::setKeepAliveEnabled,
                    onSetAutoReconnect = settingsViewModel::setAutoReconnectEnabled,
                    onSetNotificationQuickToggle = settingsViewModel::setNotificationQuickToggle,
                    onRemoveDeviceMemory = settingsViewModel::removeDeviceMemory,
                    onClearAllDeviceMemories = settingsViewModel::clearAllDeviceMemories,
                    onOpenAbout = { navController.navigate(AboutRoute) },
                )
            }

            composable<AboutRoute> {
                AboutScreen(onBack = { navController.popBackStack() })
            }
        }
    }
}
