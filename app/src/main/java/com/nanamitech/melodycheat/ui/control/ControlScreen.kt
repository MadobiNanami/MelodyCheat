// 主控制页界面，提供耳机状态卡片、低延迟闭环主开关、协议与音频流摘要及单设备快捷配置。
package com.nanamitech.melodycheat.ui.control

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nanamitech.melodycheat.R
import com.nanamitech.melodycheat.bluetooth.DiscoveredBluetoothDevice
import com.nanamitech.melodycheat.bluetooth.SessionPhase
import com.nanamitech.melodycheat.global.AppConstants
import com.nanamitech.melodycheat.global.FeatureIdStrategy
import com.nanamitech.melodycheat.global.RootAudioPolicyMode
import com.nanamitech.melodycheat.protocol.BatteryItem
import com.nanamitech.melodycheat.root.AudioRouteType

/**
 * 控制主页 Composable。
 * @param uiState 控制页聚合状态
 * @param onRequestBluetoothPermission 请求系统蓝牙连接权限回调
 * @param onRefreshDevices 刷新蓝牙设备列表回调
 * @param onSelectDevice 用户从弹窗选定耳机并连接回调
 * @param onToggleLowLatency 切换低延迟开关回调
 * @param onRefreshStatus 手动刷新当前耳机状态回调
 * @param onDisconnect 断开当前 RFCOMM 会话回调
 * @param onAutoEnableChanged 单设备连接自动开启开关回调
 * @param onFeatureStrategyChanged 单设备 Feature ID 策略变更回调
 * @param onRootPolicyChanged 单设备 Root 音频流协同策略变更回调
 * @param onDismissBanner 关闭横幅提示回调
 * @param onOpenDiagnostics 跳转至诊断页排查冲突回调
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ControlScreen(
    uiState: ControlUiState,
    onRequestBluetoothPermission: () -> Unit,
    onRefreshDevices: () -> Unit,
    onSelectDevice: (DiscoveredBluetoothDevice) -> Unit,
    onToggleLowLatency: (Boolean) -> Unit,
    onRefreshStatus: () -> Unit,
    onDisconnect: () -> Unit,
    onAutoEnableChanged: (Boolean) -> Unit,
    onFeatureStrategyChanged: (FeatureIdStrategy) -> Unit,
    onRootPolicyChanged: (RootAudioPolicyMode) -> Unit,
    onDismissBanner: () -> Unit,
    onOpenDiagnostics: () -> Unit,
) {
    var showDevicePicker by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(text = AppConstants.APP_NAME) },
            actions = {
                if (uiState.session.phase == SessionPhase.READY) {
                    IconButton(onClick = onRefreshStatus) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.action_refresh),
                        )
                    }
                }
            },
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!uiState.hasBluetoothPermission) {
                PermissionCard(onGrant = onRequestBluetoothPermission)
            }

            DeviceStatusCard(
                uiState = uiState,
                onOpenPicker = {
                    onRefreshDevices()
                    showDevicePicker = true
                },
                onDisconnect = onDisconnect,
            )

            val conflicts = uiState.root.conflictingPackages
            AnimatedVisibility(visible = uiState.session.possibleConflict || conflicts.isNotEmpty()) {
                ConflictWarningCard(
                    packages = conflicts.ifEmpty { AppConstants.CONFLICT_PACKAGES },
                    onOpenDiagnostics = onOpenDiagnostics,
                )
            }

            LowLatencyControlCard(
                uiState = uiState,
                onToggle = onToggleLowLatency,
                onDismissBanner = onDismissBanner,
            )

            AnimatedVisibility(visible = uiState.session.deviceMac != null) {
                DeviceOptionsCard(
                    uiState = uiState,
                    onAutoEnableChanged = onAutoEnableChanged,
                    onFeatureStrategyChanged = onFeatureStrategyChanged,
                    onRootPolicyChanged = onRootPolicyChanged,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    if (showDevicePicker) {
        DevicePickerSheet(
            devices = uiState.discoveredDevices,
            isRefreshing = uiState.isRefreshingDevices,
            onRefresh = onRefreshDevices,
            onSelect = { device ->
                showDevicePicker = false
                onSelectDevice(device)
            },
            onDismiss = { showDevicePicker = false },
        )
    }
}

@Composable
private fun PermissionCard(onGrant: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.perm_bt_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                text = stringResource(R.string.perm_bt_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Button(onClick = onGrant) {
                Text(text = stringResource(R.string.action_grant))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceStatusCard(
    uiState: ControlUiState,
    onOpenPicker: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val session = uiState.session
    val displayTitle = session.matchedModel?.name
        ?: session.deviceName
        ?: stringResource(R.string.control_no_device)
    val subtitle = when {
        session.productId != null && session.matchedModel != null ->
            "${session.matchedModel.name} · ${session.productId}"
        session.productId != null ->
            "PID ${session.productId}"
        session.deviceMac != null -> session.deviceMac
        else -> stringResource(R.string.control_no_device_hint)
    }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = if (session.phase == SessionPhase.READY) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Headphones,
                        contentDescription = null,
                        modifier = Modifier
                            .padding(12.dp)
                            .size(28.dp),
                        tint = if (session.phase == SessionPhase.READY) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StatusBadge(
                    text = phaseLabel(session.phase),
                    highlighted = session.phase == SessionPhase.READY,
                )
                StatusBadge(
                    text = if (uiState.root.isReady) {
                        stringResource(R.string.control_badge_root_ready)
                    } else {
                        stringResource(R.string.control_badge_rfcomm_only)
                    },
                    highlighted = uiState.root.isReady,
                )
            }

            val battery = session.battery
            if (battery.left != null || battery.right != null || battery.case != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    battery.left?.let { BatteryChip("L", it) }
                    battery.right?.let { BatteryChip("R", it) }
                    battery.case?.let { BatteryChip("Case", it) }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onOpenPicker,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SwapHoriz,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.control_select_device))
                }
                if (session.phase != SessionPhase.IDLE) {
                    OutlinedButton(onClick = onDisconnect) {
                        Text(text = stringResource(R.string.action_disconnect))
                    }
                }
            }
        }
    }
}

@Composable
private fun ConflictWarningCard(
    packages: List<String>,
    onOpenDiagnostics: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                )
                Text(
                    text = stringResource(R.string.control_conflict_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            Text(
                text = stringResource(R.string.control_conflict_desc, packages.joinToString(", ")),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            TextButton(onClick = onOpenDiagnostics) {
                Text(text = stringResource(R.string.control_open_diagnostics))
            }
        }
    }
}

@Composable
private fun LowLatencyControlCard(
    uiState: ControlUiState,
    onToggle: (Boolean) -> Unit,
    onDismissBanner: () -> Unit,
) {
    val session = uiState.session
    val isReady = session.phase == SessionPhase.READY
    val isOn = session.lowLatencyEnabled == true
    val containerColor by animateColorAsState(
        targetValue = if (isReady && isOn) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        label = "lowLatencyCardColor",
    )
    val contentColor = if (isReady && isOn) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerColor),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Bolt,
                    contentDescription = null,
                    modifier = Modifier.size(30.dp),
                    tint = contentColor,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.control_ll_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = contentColor,
                    )
                    AnimatedContent(
                        targetState = Triple(isReady, session.isToggling, isOn),
                        label = "lowLatencySubtitle",
                    ) { (ready, toggling, enabled) ->
                        val text = when {
                            toggling -> stringResource(R.string.control_ll_subtitle_pending)
                            !ready -> stringResource(R.string.control_ll_subtitle_disconnected)
                            enabled -> stringResource(R.string.control_ll_subtitle_on)
                            else -> stringResource(R.string.control_ll_subtitle_off)
                        }
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = contentColor.copy(alpha = 0.8f),
                        )
                    }
                }
                if (session.isToggling) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        strokeWidth = 3.dp,
                    )
                } else {
                    Switch(
                        checked = isOn,
                        onCheckedChange = onToggle,
                        enabled = isReady,
                    )
                }
            }

            if (session.activeUuid != null || session.deviceMac != null) {
                HorizontalDivider(color = contentColor.copy(alpha = 0.14f))
                val featureHex = session.activeFeatureId.toString(16).uppercase().padStart(2, '0')
                Text(
                    text = stringResource(
                        R.string.control_protocol_summary,
                        AppConstants.shortUuidLabel(session.activeUuid),
                        featureHex,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = contentColor.copy(alpha = 0.85f),
                )
                if (uiState.root.isReady && uiState.audioSnapshot.routeType != AudioRouteType.NONE) {
                    Text(
                        text = "${stringResource(R.string.control_audio_stream_label)}: ${uiState.audioSnapshot.summaryLine()}",
                        style = MaterialTheme.typography.labelMedium,
                        color = contentColor.copy(alpha = 0.85f),
                    )
                }
            }

            AnimatedVisibility(visible = !uiState.bannerMessage.isNullOrBlank()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = uiState.bannerMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = onDismissBanner,
                            modifier = Modifier.size(24.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceOptionsCard(
    uiState: ControlUiState,
    onAutoEnableChanged: (Boolean) -> Unit,
    onFeatureStrategyChanged: (FeatureIdStrategy) -> Unit,
    onRootPolicyChanged: (RootAudioPolicyMode) -> Unit,
) {
    val memory = uiState.currentDeviceMemory ?: return
    val rootReady = uiState.root.isReady

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.control_options_title),
                style = MaterialTheme.typography.titleMedium,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.control_auto_enable_title),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = stringResource(R.string.control_auto_enable_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = memory.autoEnableLowLatency,
                    onCheckedChange = onAutoEnableChanged,
                )
            }

            HorizontalDivider()

            Text(
                text = stringResource(R.string.control_feature_strategy_title),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val strategies = listOf(
                    FeatureIdStrategy.AUTO to R.string.strategy_auto,
                    FeatureIdStrategy.FORCE_MAIN_28 to R.string.strategy_force_28,
                    FeatureIdStrategy.FORCE_LOW_LATENCY_06 to R.string.strategy_force_06,
                    FeatureIdStrategy.DUAL_SEND to R.string.strategy_dual,
                )
                for ((strategy, labelRes) in strategies) {
                    FilterChip(
                        selected = memory.featureIdStrategy == strategy,
                        onClick = { onFeatureStrategyChanged(strategy) },
                        label = { Text(text = stringResource(labelRes)) },
                    )
                }
            }

            HorizontalDivider()

            Text(
                text = stringResource(R.string.control_root_policy_title),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            if (!rootReady) {
                Text(
                    text = stringResource(R.string.control_root_policy_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val policies = listOf(
                    RootAudioPolicyMode.RFCOMM_ONLY to R.string.policy_rfcomm_only,
                    RootAudioPolicyMode.LHDC_LL_PREFER to R.string.policy_lhdc_ll,
                    RootAudioPolicyMode.A2DP_LOW_BUFFER to R.string.policy_a2dp_low_buffer,
                    RootAudioPolicyMode.STANDARD_LEA_SWITCH to R.string.policy_standard_lea,
                )
                for ((policy, labelRes) in policies) {
                    val enabled = policy == RootAudioPolicyMode.RFCOMM_ONLY || rootReady
                    FilterChip(
                        selected = memory.rootPolicyMode == policy,
                        enabled = enabled,
                        onClick = { onRootPolicyChanged(policy) },
                        label = { Text(text = stringResource(labelRes)) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DevicePickerSheet(
    devices: List<DiscoveredBluetoothDevice>,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onSelect: (DiscoveredBluetoothDevice) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val connected = devices.filter { it.isConnected }
    val pairedOnly = devices.filterNot { it.isConnected }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.control_sheet_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                if (isRefreshing) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    TextButton(onClick = onRefresh) {
                        Text(text = stringResource(R.string.action_refresh))
                    }
                }
            }

            if (devices.isEmpty()) {
                Text(
                    text = stringResource(R.string.control_no_candidates),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(360.dp),
                ) {
                    if (connected.isNotEmpty()) {
                        item {
                            Text(
                                text = stringResource(R.string.control_section_connected),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                        }
                        items(connected, key = { "c_${it.mac}" }) { device ->
                            DeviceRowItem(device = device, onClick = { onSelect(device) })
                        }
                    }
                    if (pairedOnly.isNotEmpty()) {
                        item {
                            Text(
                                text = stringResource(R.string.control_section_paired),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 12.dp, bottom = 8.dp),
                            )
                        }
                        items(pairedOnly, key = { "p_${it.mac}" }) { device ->
                            DeviceRowItem(device = device, onClick = { onSelect(device) })
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun DeviceRowItem(
    device: DiscoveredBluetoothDevice,
    onClick: () -> Unit,
) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        leadingContent = {
            Icon(
                imageVector = if (device.isConnected) Icons.Rounded.BluetoothConnected else Icons.Rounded.Bluetooth,
                contentDescription = null,
                tint = if (device.isConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        headlineContent = { Text(text = device.matchedModelName ?: device.name) },
        supportingContent = {
            val extra = device.preferredUuid?.let { " · UUID ${AppConstants.shortUuidLabel(it)}" }.orEmpty()
            Text(text = "${device.mac}$extra")
        },
    )
}

@Composable
private fun StatusBadge(text: String, highlighted: Boolean) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (highlighted) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = if (highlighted) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun BatteryChip(label: String, item: BatteryItem) {
    AssistChip(
        onClick = {},
        label = { Text(text = "$label ${item.level}%") },
        leadingIcon = {
            Icon(
                imageVector = if (item.isCharging) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryStd,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
        },
    )
}

@Composable
private fun phaseLabel(phase: SessionPhase): String = when (phase) {
    SessionPhase.READY -> stringResource(R.string.control_badge_rfcomm_ready)
    SessionPhase.CONNECTING -> stringResource(R.string.control_badge_connecting)
    SessionPhase.HANDSHAKING -> stringResource(R.string.control_badge_handshaking)
    SessionPhase.RECONNECTING -> stringResource(R.string.control_badge_reconnecting)
    SessionPhase.ERROR -> stringResource(R.string.control_badge_error)
    SessionPhase.IDLE -> stringResource(R.string.control_badge_idle)
}
