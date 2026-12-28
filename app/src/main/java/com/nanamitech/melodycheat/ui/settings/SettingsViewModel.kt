// 设置页 ViewModel，管理 Root 增强选项、后台保活设置与按 MAC 隔离的设备记忆清理。
package com.nanamitech.melodycheat.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nanamitech.melodycheat.MelodyCheatApp
import com.nanamitech.melodycheat.root.RootClientState
import com.nanamitech.melodycheat.storage.DeviceMemoryConfig
import com.nanamitech.melodycheat.storage.GlobalSettings
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 设置页 UI 状态模型。 */
data class SettingsUiState(
    val settings: GlobalSettings = GlobalSettings(),
    val root: RootClientState = RootClientState(),
    val savedDevices: List<DeviceMemoryConfig> = emptyList(),
    val restoreSnapshotCount: Int = 0,
)

/** 设置页 ViewModel，所有持久化写入均经由仓库委托至 storage 模块的 DataStore。 */
class SettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = MelodyCheatApp.repositoryOf(application)

    val uiState: StateFlow<SettingsUiState> = combine(
        repository.preferences.globalSettings,
        repository.rootState,
        repository.preferences.deviceConfigs,
        repository.preferences.restoreSnapshots,
    ) { settings, root, devices, snapshots ->
        SettingsUiState(
            settings = settings,
            root = root,
            savedDevices = devices.values.sortedBy { it.displayName.ifBlank { it.mac } },
            restoreSnapshotCount = snapshots.size,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SettingsUiState(),
    )

    /** 切换 Root 特权服务总开关。 */
    fun setRootEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setRootEnabled(enabled) }
    }

    /** 切换应用启动时自动绑定 RootService 开关。 */
    fun setAutoBindRoot(enabled: Boolean) {
        viewModelScope.launch {
            repository.updateGlobalSettings { it.copy(autoBindRootOnStart = enabled) }
        }
    }

    /** 重新探测 Root 权限与 RFCOMM 冲突状态。 */
    fun reprobeRoot() {
        viewModelScope.launch { repository.reprobeRoot() }
    }

    /** 切换前台服务后台保活开关。 */
    fun setKeepAliveEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.updateGlobalSettings { it.copy(keepAliveEnabled = enabled) }
        }
    }

    /** 切换 RFCOMM 异常断链自动重连开关。 */
    fun setAutoReconnectEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.updateGlobalSettings { it.copy(autoReconnectEnabled = enabled) }
        }
    }

    /** 切换常驻通知快捷控制按钮开关。 */
    fun setNotificationQuickToggle(enabled: Boolean) {
        viewModelScope.launch {
            repository.updateGlobalSettings { it.copy(notificationQuickToggleEnabled = enabled) }
        }
    }

    /** 删除单台耳机的持久化记忆配置与关联还原快照。 */
    fun removeDeviceMemory(mac: String) {
        viewModelScope.launch {
            repository.preferences.removeDeviceMemory(mac)
        }
    }

    /** 清空全部设备记忆及已保存的 A2DP 还原快照。 */
    fun clearAllDeviceMemories() {
        viewModelScope.launch {
            repository.preferences.clearAllDeviceMemories()
        }
    }
}
