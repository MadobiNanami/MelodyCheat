// 设置页界面，包含 Root 增强、后台与磁贴快捷入口、设备记忆管理、语言入口与关于页跳转。
package com.nanamitech.melodycheat.ui.settings

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nanamitech.melodycheat.R
import com.nanamitech.melodycheat.global.AppConstants
import com.nanamitech.melodycheat.postLog.AppLogger
import com.nanamitech.melodycheat.service.LowLatencyTileService
import kotlinx.coroutines.launch

/**
 * 设置页 Composable。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    onSetRootEnabled: (Boolean) -> Unit,
    onSetAutoBindRoot: (Boolean) -> Unit,
    onReprobeRoot: () -> Unit,
    onSetKeepAlive: (Boolean) -> Unit,
    onSetAutoReconnect: (Boolean) -> Unit,
    onSetNotificationQuickToggle: (Boolean) -> Unit,
    onRemoveDeviceMemory: (String) -> Unit,
    onClearAllDeviceMemories: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showClearDialog by remember { mutableStateOf(false) }
    val manualTileHint = stringResource(R.string.settings_qs_tile_manual_hint)
    val tileLabel = stringResource(R.string.tile_label_low_latency)

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(title = { Text(text = stringResource(R.string.nav_settings)) })
        SnackbarHost(hostState = snackbarHostState)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SectionTitle(stringResource(R.string.settings_section_root))
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SwitchRow(
                        title = stringResource(R.string.settings_root_enable_title),
                        subtitle = stringResource(R.string.settings_root_enable_desc),
                        checked = uiState.settings.rootEnabled,
                        onCheckedChange = onSetRootEnabled,
                    )
                    HorizontalDivider()
                    SwitchRow(
                        title = stringResource(R.string.settings_root_autobind_title),
                        subtitle = stringResource(R.string.settings_root_autobind_desc),
                        checked = uiState.settings.autoBindRootOnStart,
                        enabled = uiState.settings.rootEnabled,
                        onCheckedChange = onSetAutoBindRoot,
                    )
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_root_reprobe_title),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = uiState.root.detailMessage.ifBlank { uiState.root.availability.name },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = onReprobeRoot, enabled = uiState.settings.rootEnabled) {
                            Text(stringResource(R.string.action_reprobe))
                        }
                    }
                }
            }

            SectionTitle(stringResource(R.string.settings_section_background))
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SwitchRow(
                        title = stringResource(R.string.settings_keep_alive_title),
                        subtitle = stringResource(R.string.settings_keep_alive_desc),
                        checked = uiState.settings.keepAliveEnabled,
                        onCheckedChange = onSetKeepAlive,
                    )
                    HorizontalDivider()
                    SwitchRow(
                        title = stringResource(R.string.settings_auto_reconnect_title),
                        subtitle = stringResource(R.string.settings_auto_reconnect_desc),
                        checked = uiState.settings.autoReconnectEnabled,
                        onCheckedChange = onSetAutoReconnect,
                    )
                    HorizontalDivider()
                    SwitchRow(
                        title = stringResource(R.string.settings_notif_toggle_title),
                        subtitle = stringResource(R.string.settings_notif_toggle_desc),
                        checked = uiState.settings.notificationQuickToggleEnabled,
                        onCheckedChange = onSetNotificationQuickToggle,
                    )
                    HorizontalDivider()
                    NavigationRow(
                        title = stringResource(R.string.settings_qs_tile_title),
                        subtitle = stringResource(R.string.settings_qs_tile_desc),
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                val statusBar = context.getSystemService(StatusBarManager::class.java)
                                statusBar?.requestAddTileService(
                                    ComponentName(context, LowLatencyTileService::class.java),
                                    tileLabel,
                                    Icon.createWithResource(context, R.drawable.ic_tile_low_latency),
                                    context.mainExecutor,
                                ) { _ -> }
                            } else {
                                scope.launch { snackbarHostState.showSnackbar(manualTileHint) }
                            }
                        },
                    )
                }
            }

            SectionTitle(stringResource(R.string.settings_section_memory))
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.settings_snapshots_count, uiState.restoreSnapshotCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (uiState.savedDevices.isEmpty()) {
                        Text(
                            text = stringResource(R.string.settings_memory_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        uiState.savedDevices.forEachIndexed { index, device ->
                            if (index > 0) HorizontalDivider()
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = device.cachedModelName ?: device.displayName.ifBlank { device.mac },
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                    val maskedMac = AppLogger.maskMacAddresses(device.mac)
                                    val uuidShort = AppConstants.shortUuidLabel(device.cachedUuid)
                                    Text(
                                        text = "$maskedMac · UUID $uuidShort · ${device.featureIdStrategy.name}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { onRemoveDeviceMemory(device.mac) }) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = stringResource(R.string.action_clear),
                                    )
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = { showClearDialog = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(text = stringResource(R.string.settings_clear_memories))
                        }
                    }
                }
            }

            SectionTitle(stringResource(R.string.settings_section_general))
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        NavigationRow(
                            title = stringResource(R.string.settings_language_title),
                            subtitle = stringResource(R.string.settings_language_desc),
                            onClick = {
                                val intent = Intent(Settings.ACTION_APP_LOCALE_SETTINGS).apply {
                                    data = Uri.fromParts("package", context.packageName, null)
                                }
                                runCatching { context.startActivity(intent) }
                            },
                        )
                        HorizontalDivider()
                    }
                    NavigationRow(
                        title = stringResource(R.string.nav_about),
                        subtitle = stringResource(R.string.settings_about_desc),
                        onClick = onOpenAbout,
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text(stringResource(R.string.settings_clear_dialog_title)) },
            text = { Text(stringResource(R.string.settings_clear_dialog_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDialog = false
                        onClearAllDeviceMemories()
                    },
                ) {
                    Text(stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun NavigationRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
