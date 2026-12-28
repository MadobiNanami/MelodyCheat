// 诊断页 ViewModel，管理环境状态、实时 Hex 日志筛选、手动发包与 Root 蓝牙栈 dumpsys 采集。
package com.nanamitech.melodycheat.ui.diagnostics

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nanamitech.melodycheat.MelodyCheatApp
import com.nanamitech.melodycheat.bluetooth.SessionPhase
import com.nanamitech.melodycheat.postLog.AppLogger
import com.nanamitech.melodycheat.postLog.LogEntry
import com.nanamitech.melodycheat.postLog.LogLevel
import com.nanamitech.melodycheat.root.RootClientState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 诊断日志筛选维度。 */
enum class LogFilter {
    ALL,
    HEX_ONLY,
    ERRORS_ONLY,
}

/** 诊断页 UI 状态模型。 */
data class DiagnosticsUiState(
    val hasBluetoothPermission: Boolean = false,
    val isSessionReady: Boolean = false,
    val activeDeviceMac: String? = null,
    val root: RootClientState = RootClientState(),
    val logFilter: LogFilter = LogFilter.ALL,
    val logs: List<LogEntry> = emptyList(),
    val hexInput: String = "",
    val debugFeedback: String? = null,
    val stackDiagnostics: String = "",
    val isCollectingStack: Boolean = false,
)

/** 诊断页 ViewModel，遵循单向数据流将日志、Hex 调试与蓝牙栈快照统一暴露给 Compose。 */
class DiagnosticsViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = MelodyCheatApp.repositoryOf(application)
    private val logFilter = MutableStateFlow(LogFilter.ALL)
    private val hexInput = MutableStateFlow("")
    private val debugFeedback = MutableStateFlow<String?>(null)
    private val stackDiagnostics = MutableStateFlow("")
    private val isCollectingStack = MutableStateFlow(false)

    private val envFlow = combine(
        repository.sessionState,
        repository.rootState,
        AppLogger.entries,
        logFilter,
    ) { session, root, entries, filter ->
        val filtered = when (filter) {
            LogFilter.ALL -> entries
            LogFilter.HEX_ONLY -> entries.filter { it.level == LogLevel.TX || it.level == LogLevel.RX }
            LogFilter.ERRORS_ONLY -> entries.filter { it.level == LogLevel.WARN || it.level == LogLevel.ERROR }
        }.asReversed()

        DiagnosticsUiState(
            hasBluetoothPermission = repository.discovery.hasConnectPermission(),
            isSessionReady = session.phase == SessionPhase.READY,
            activeDeviceMac = session.deviceMac,
            root = root,
            logFilter = filter,
            logs = filtered,
        )
    }

    val uiState: StateFlow<DiagnosticsUiState> = combine(
        envFlow,
        hexInput,
        debugFeedback,
        stackDiagnostics,
        isCollectingStack,
    ) { base, hex, feedback, stack, collecting ->
        base.copy(
            hexInput = hex,
            debugFeedback = feedback,
            stackDiagnostics = stack,
            isCollectingStack = collecting,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = DiagnosticsUiState(
            hasBluetoothPermission = repository.discovery.hasConnectPermission(),
        ),
    )

    /** 切换日志筛选类型。 */
    fun setLogFilter(filter: LogFilter) {
        logFilter.value = filter
    }

    /** 更新手动 Hex 输入框文本。 */
    fun onHexInputChanged(value: String) {
        hexInput.value = value
    }

    /** 发送用户输入的原始十六进制 OPOv1 指令。 */
    fun sendCustomHex() {
        val raw = hexInput.value.trim()
        if (raw.isEmpty()) return
        viewModelScope.launch {
            val result = repository.session.sendDebugHex(raw)
            debugFeedback.value = result.fold(
                onSuccess = { "已发送原始指令 (${raw.uppercase()})" },
                onFailure = { it.message ?: "发送失败" },
            )
        }
    }

    /** 快捷发送 0x0103 查询型号指令。 */
    fun sendQuickQueryPid() {
        viewModelScope.launch {
            val ok = repository.session.sendQueryProductId()
            debugFeedback.value = if (ok) "已发送 0x0103 查询 Product ID" else "发送失败：RFCOMM 未连接"
        }
    }

    /** 快捷发送 0x010D 查询功能状态指令。 */
    fun sendQuickQueryStatus() {
        viewModelScope.launch {
            val ok = repository.session.sendQueryStatus()
            debugFeedback.value = if (ok) "已发送 0x010D 查询功能开关状态" else "发送失败：RFCOMM 未连接"
        }
    }

    /** 快捷发送 0x0106 查询电量指令。 */
    fun sendQuickQueryBattery() {
        viewModelScope.launch {
            val ok = repository.session.sendQueryBattery()
            debugFeedback.value = if (ok) "已发送 0x0106 查询耳机电量" else "发送失败：RFCOMM 未连接"
        }
    }

    /** 清空实时协议与事件日志。 */
    fun clearLogs() {
        AppLogger.clear()
    }

    /** 生成默认脱敏 MAC 地址的纯文本日志用于剪贴板复制或导出。 */
    fun exportMaskedLogs(): String = AppLogger.exportLogs(maskMac = true)

    /** 重新探测 Root 状态并检测 RFCOMM 冲突进程。 */
    fun reprobeRootAndConflicts() {
        viewModelScope.launch {
            repository.reprobeRoot()
            if (repository.rootState.value.isReady) {
                repository.rootClient.detectRfcommConflict()
            }
        }
    }

    /** 采集只读 dumpsys bluetooth_manager A2DP/LE Audio 路由与编解码快照。 */
    fun refreshBluetoothStackSnapshot() {
        viewModelScope.launch {
            isCollectingStack.value = true
            try {
                val mac = repository.sessionState.value.deviceMac.orEmpty()
                stackDiagnostics.value = repository.rootClient.collectBluetoothDiagnostics(mac)
            } finally {
                isCollectingStack.value = false
            }
        }
    }
}
