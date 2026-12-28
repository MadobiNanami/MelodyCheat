// 控制页 ViewModel，聚合 RFCOMM 会话、Root 音频快照、设备列表与单设备记忆状态流。
package com.nanamitech.melodycheat.ui.control

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nanamitech.melodycheat.MelodyCheatApp
import com.nanamitech.melodycheat.bluetooth.DiscoveredBluetoothDevice
import com.nanamitech.melodycheat.bluetooth.SessionState
import com.nanamitech.melodycheat.global.FeatureIdStrategy
import com.nanamitech.melodycheat.global.RootAudioPolicyMode
import com.nanamitech.melodycheat.root.AudioStreamSnapshot
import com.nanamitech.melodycheat.root.RootClientState
import com.nanamitech.melodycheat.storage.DeviceMemoryConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 控制页单向数据流 UI 状态模型。 */
data class ControlUiState(
    val hasBluetoothPermission: Boolean = false,
    val session: SessionState = SessionState(),
    val root: RootClientState = RootClientState(),
    val audioSnapshot: AudioStreamSnapshot = AudioStreamSnapshot(),
    val discoveredDevices: List<DiscoveredBluetoothDevice> = emptyList(),
    val currentDeviceMemory: DeviceMemoryConfig? = null,
    val bannerMessage: String? = null,
    val isRefreshingDevices: Boolean = false,
)

/** 控制页 MVVM ViewModel，向上暴露不可变 StateFlow，向下派发用户意图至仓库层。 */
class ControlViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = MelodyCheatApp.repositoryOf(application)
    private val hasBtPermission = MutableStateFlow(repository.discovery.hasConnectPermission())
    private val isRefreshing = MutableStateFlow(false)

    private val coreFlow = combine(
        hasBtPermission,
        repository.sessionState,
        repository.rootState,
        repository.audioSnapshot,
        repository.discoveredDevices,
    ) { perm, session, root, audio, devices ->
        ControlUiState(
            hasBluetoothPermission = perm,
            session = session,
            root = root,
            audioSnapshot = audio,
            discoveredDevices = devices,
        )
    }

    val uiState: StateFlow<ControlUiState> = combine(
        coreFlow,
        repository.preferences.deviceConfigs,
        repository.policyBanner,
        isRefreshing,
    ) { base, configs, banner, refreshing ->
        val activeMac = base.session.deviceMac?.uppercase()
        val memory = activeMac?.let { configs[it] ?: DeviceMemoryConfig(mac = it) }
        base.copy(
            currentDeviceMemory = memory,
            bannerMessage = banner ?: base.session.errorMessage,
            isRefreshingDevices = refreshing,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = ControlUiState(hasBluetoothPermission = repository.discovery.hasConnectPermission()),
    )

    /** 刷新蓝牙权限状态并在已授权时自动枚举与探测已连接耳机。 */
    fun onPermissionUpdated() {
        val granted = repository.discovery.hasConnectPermission()
        hasBtPermission.value = granted
        if (granted) {
            refreshDevices(autoConnect = true)
        }
    }

    /** 刷新候选蓝牙设备列表，可选在空闲时自动连接最佳已连接耳机。 */
    fun refreshDevices(autoConnect: Boolean = false) {
        viewModelScope.launch {
            isRefreshing.value = true
            try {
                if (autoConnect) {
                    repository.refreshDevicesAndAutoConnect(forceAutoConnect = false)
                } else {
                    repository.discovery.refreshDevices()
                    repository.refreshAudioStreamSnapshot()
                }
            } finally {
                isRefreshing.value = false
            }
        }
    }

    /** 手动选定目标蓝牙设备并建立 RFCOMM 会话。 */
    fun selectAndConnectDevice(device: DiscoveredBluetoothDevice) {
        viewModelScope.launch {
            repository.connectDevice(
                mac = device.mac,
                deviceName = device.name,
                preferredUuid = device.preferredUuid,
            )
        }
    }

    /** 切换低延迟模式开关。 */
    fun toggleLowLatency(enabled: Boolean) {
        viewModelScope.launch {
            repository.toggleLowLatency(enabled)
        }
    }

    /** 手动刷新耳机状态（0x010D + 0x0106）及 Root 音频流快照。 */
    fun refreshActiveStatus() {
        viewModelScope.launch {
            repository.session.refreshStatus()
            repository.refreshAudioStreamSnapshot()
        }
    }

    /** 主动断开当前耳机会话。 */
    fun disconnectCurrent() {
        viewModelScope.launch {
            repository.disconnectAndRestore()
        }
    }

    /** 更新当前设备的连接自动开启低延迟开关。 */
    fun setAutoEnableOnConnect(enabled: Boolean) {
        val mac = uiState.value.session.deviceMac ?: return
        viewModelScope.launch {
            repository.setDeviceAutoEnable(mac, enabled)
        }
    }

    /** 更新当前设备的 Feature ID 策略。 */
    fun setFeatureIdStrategy(strategy: FeatureIdStrategy) {
        val mac = uiState.value.session.deviceMac ?: return
        viewModelScope.launch {
            repository.setDeviceFeatureStrategy(mac, strategy)
        }
    }

    /** 更新当前设备的 Root 音频流协同策略。 */
    fun setRootAudioPolicy(mode: RootAudioPolicyMode) {
        val mac = uiState.value.session.deviceMac ?: return
        viewModelScope.launch {
            repository.setDeviceRootPolicy(mac, mode)
        }
    }

    /** 关闭当前错误或策略提示横幅。 */
    fun dismissBanner() {
        repository.clearPolicyBanner()
    }
}
