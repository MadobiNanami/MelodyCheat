// 诊断与调试页界面，展示环境权限状态、实时协议 Hex 日志流、手动发包工具与 Root 蓝牙栈快照。
package com.nanamitech.melodycheat.ui.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nanamitech.melodycheat.R
import com.nanamitech.melodycheat.postLog.LogEntry
import com.nanamitech.melodycheat.postLog.LogLevel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 诊断页 Composable。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsScreen(
    uiState: DiagnosticsUiState,
    onFilterSelected: (LogFilter) -> Unit,
    onHexInputChanged: (String) -> Unit,
    onSendCustomHex: () -> Unit,
    onQuickQueryPid: () -> Unit,
    onQuickQueryStatus: () -> Unit,
    onQuickQueryBattery: () -> Unit,
    onClearLogs: () -> Unit,
    onExportMaskedLogs: () -> String,
    onReprobeRoot: () -> Unit,
    onRefreshStackSnapshot: () -> Unit,
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var hexExpanded by remember { mutableStateOf(false) }
    var stackExpanded by remember { mutableStateOf(false) }
    val copiedMsg = stringResource(R.string.diag_logs_copied)

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(text = stringResource(R.string.nav_diagnostics)) },
            actions = {
                IconButton(
                    onClick = {
                        val exported = onExportMaskedLogs()
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(ClipData.newPlainText("MelodyCheat Logs", exported))
                        scope.launch { snackbarHostState.showSnackbar(copiedMsg) }
                    },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = stringResource(R.string.action_copy_export),
                    )
                }
                IconButton(onClick = onClearLogs) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.action_clear),
                    )
                }
            },
        )

        SnackbarHost(hostState = snackbarHostState)

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                EnvironmentCard(uiState = uiState, onReprobeRoot = onReprobeRoot)
            }

            item {
                HexDebugCard(
                    expanded = hexExpanded,
                    onToggleExpand = { hexExpanded = !hexExpanded },
                    uiState = uiState,
                    onHexInputChanged = onHexInputChanged,
                    onSendCustomHex = onSendCustomHex,
                    onQuickQueryPid = onQuickQueryPid,
                    onQuickQueryStatus = onQuickQueryStatus,
                    onQuickQueryBattery = onQuickQueryBattery,
                )
            }

            item {
                StackSnapshotCard(
                    expanded = stackExpanded,
                    onToggleExpand = { stackExpanded = !stackExpanded },
                    uiState = uiState,
                    onRefresh = onRefreshStackSnapshot,
                )
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.diag_logs_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = uiState.logFilter == LogFilter.ALL,
                            onClick = { onFilterSelected(LogFilter.ALL) },
                            label = { Text(stringResource(R.string.diag_filter_all)) },
                        )
                        FilterChip(
                            selected = uiState.logFilter == LogFilter.HEX_ONLY,
                            onClick = { onFilterSelected(LogFilter.HEX_ONLY) },
                            label = { Text(stringResource(R.string.diag_filter_hex)) },
                        )
                        FilterChip(
                            selected = uiState.logFilter == LogFilter.ERRORS_ONLY,
                            onClick = { onFilterSelected(LogFilter.ERRORS_ONLY) },
                            label = { Text(stringResource(R.string.diag_filter_errors)) },
                        )
                    }
                }
            }

            if (uiState.logs.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.diag_logs_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                }
            } else {
                items(uiState.logs, key = { it.id }) { entry ->
                    LogEntryRow(entry = entry)
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun EnvironmentCard(
    uiState: DiagnosticsUiState,
    onReprobeRoot: () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.diag_env_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                TextButton(onClick = onReprobeRoot) {
                    Text(text = stringResource(R.string.action_reprobe))
                }
            }
            EnvRow(
                label = stringResource(R.string.diag_bt_perm),
                value = if (uiState.hasBluetoothPermission) {
                    stringResource(R.string.diag_bt_granted)
                } else {
                    stringResource(R.string.diag_bt_denied)
                },
            )
            EnvRow(
                label = stringResource(R.string.diag_root_status),
                value = uiState.root.detailMessage.ifBlank { uiState.root.availability.name },
            )
            EnvRow(
                label = stringResource(R.string.diag_conflict_status),
                value = if (uiState.root.conflictingPackages.isEmpty()) {
                    stringResource(R.string.diag_conflict_none)
                } else {
                    uiState.root.conflictingPackages.joinToString(", ")
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HexDebugCard(
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    uiState: DiagnosticsUiState,
    onHexInputChanged: (String) -> Unit,
    onSendCustomHex: () -> Unit,
    onQuickQueryPid: () -> Unit,
    onQuickQueryStatus: () -> Unit,
    onQuickQueryBattery: () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.diag_hex_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(
                            onClick = onQuickQueryPid,
                            enabled = uiState.isSessionReady,
                            label = { Text(stringResource(R.string.diag_quick_pid)) },
                        )
                        AssistChip(
                            onClick = onQuickQueryStatus,
                            enabled = uiState.isSessionReady,
                            label = { Text(stringResource(R.string.diag_quick_status)) },
                        )
                        AssistChip(
                            onClick = onQuickQueryBattery,
                            enabled = uiState.isSessionReady,
                            label = { Text(stringResource(R.string.diag_quick_battery)) },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = uiState.hexInput,
                            onValueChange = onHexInputChanged,
                            placeholder = { Text(stringResource(R.string.diag_hex_placeholder)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = onSendCustomHex,
                            enabled = uiState.isSessionReady && uiState.hexInput.isNotBlank(),
                        ) {
                            Text(stringResource(R.string.action_send))
                        }
                    }
                    uiState.debugFeedback?.let { feedback ->
                        Text(
                            text = feedback,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StackSnapshotCard(
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    uiState: DiagnosticsUiState,
    onRefresh: () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.diag_stack_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!uiState.root.isReady) {
                        Text(
                            text = stringResource(R.string.diag_stack_root_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (uiState.isCollectingStack) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            } else {
                                TextButton(onClick = onRefresh) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(text = stringResource(R.string.action_refresh))
                                }
                            }
                        }
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = uiState.stackDiagnostics.ifBlank {
                                    stringResource(R.string.diag_stack_empty)
                                },
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EnvRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun LogEntryRow(entry: LogEntry) {
    val timeText = remember(entry.timestampMs) {
        SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(Date(entry.timestampMs))
    }
    val badgeColor = when (entry.level) {
        LogLevel.TX -> MaterialTheme.colorScheme.primaryContainer
        LogLevel.RX -> MaterialTheme.colorScheme.secondaryContainer
        LogLevel.ERROR -> MaterialTheme.colorScheme.errorContainer
        LogLevel.WARN -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val badgeTextColor = when (entry.level) {
        LogLevel.TX -> MaterialTheme.colorScheme.onPrimaryContainer
        LogLevel.RX -> MaterialTheme.colorScheme.onSecondaryContainer
        LogLevel.ERROR -> MaterialTheme.colorScheme.onErrorContainer
        LogLevel.WARN -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(shape = MaterialTheme.shapes.extraSmall, color = badgeColor) {
                Text(
                    text = entry.level.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeTextColor,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            Text(
                text = "$timeText · ${entry.tag}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = entry.decodedLabel ?: entry.message,
            style = MaterialTheme.typography.bodySmall,
        )
        if (!entry.hexPayload.isNullOrBlank()) {
            Text(
                text = entry.hexPayload,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        HorizontalDivider(modifier = Modifier.padding(top = 4.dp))
    }
}
