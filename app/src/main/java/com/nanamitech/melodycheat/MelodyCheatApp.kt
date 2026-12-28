// 应用入口 Application 与全局核心仓库容器，统一编排 RFCOMM 会话、Root 音频策略与 DataStore 记忆。
package com.nanamitech.melodycheat

import android.app.Application
import android.content.Context
import com.nanamitech.melodycheat.bluetooth.DeviceDiscovery
import com.nanamitech.melodycheat.bluetooth.DiscoveredBluetoothDevice
import com.nanamitech.melodycheat.bluetooth.LowLatencySession
import com.nanamitech.melodycheat.bluetooth.RfcommTransport
import com.nanamitech.melodycheat.bluetooth.SessionPhase
import com.nanamitech.melodycheat.bluetooth.SessionState
import com.nanamitech.melodycheat.bluetooth.ToggleOutcome
import com.nanamitech.melodycheat.global.AppConstants
import com.nanamitech.melodycheat.global.FeatureIdStrategy
import com.nanamitech.melodycheat.global.RootAudioPolicyMode
import com.nanamitech.melodycheat.postLog.AppLogger
import com.nanamitech.melodycheat.protocol.DeviceModelRegistry
import com.nanamitech.melodycheat.root.AudioRouteType
import com.nanamitech.melodycheat.root.AudioStreamSnapshot
import com.nanamitech.melodycheat.root.RestoreConfigParam
import com.nanamitech.melodycheat.root.RootBluetoothClient
import com.nanamitech.melodycheat.root.RootClientState
import com.nanamitech.melodycheat.service.LowLatencyForegroundService
import com.nanamitech.melodycheat.service.LowLatencyTileService
import com.nanamitech.melodycheat.storage.AppPreferencesRepository
import com.nanamitech.melodycheat.storage.AudioRestoreSnapshot
import com.nanamitech.melodycheat.storage.DeviceMemoryConfig
import com.nanamitech.melodycheat.storage.GlobalSettings
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 协调蓝牙发现、RFCOMM 协议会话、Root 音频流策略与 DataStore 持久化的应用级 Repository。
 */
class MelodyCheatRepository(
    private val context: Context,
    val preferences: AppPreferencesRepository,
    val modelRegistry: DeviceModelRegistry,
    val discovery: DeviceDiscovery,
    val rootClient: RootBluetoothClient,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _audioSnapshot = MutableStateFlow(AudioStreamSnapshot())
    val audioSnapshot: StateFlow<AudioStreamSnapshot> = _audioSnapshot.asStateFlow()

    private val _policyBanner = MutableStateFlow<String?>(null)
    val policyBanner: StateFlow<String?> = _policyBanner.asStateFlow()

    val session: LowLatencySession = LowLatencySession(
        modelRegistry = modelRegistry,
        transportFactory = { mac, candidateUuids, onLost ->
            val remote = discovery.findRemoteDevice(mac)
                ?: throw IllegalStateException("找不到蓝牙设备 $mac，请确认已配对并授予蓝牙权限")
            RfcommTransport(remote, candidateUuids, onLost)
        },
        onModelIdentified = { mac, productId, model ->
            preferences.updateDeviceConfig(mac) { config ->
                config.copy(
                    cachedProductId = productId,
                    cachedModelName = model?.name ?: config.cachedModelName,
                )
            }
        },
        onUuidConnected = { mac, uuid ->
            preferences.updateDeviceConfig(mac) { it.copy(cachedUuid = uuid) }
        },
        scope = scope,
    )

    val sessionState: StateFlow<SessionState> = session.state
    val rootState: StateFlow<RootClientState> = rootClient.state
    val discoveredDevices: StateFlow<List<DiscoveredBluetoothDevice>> = discovery.devices

    init {
        scope.launch {
            preferences.globalSettings.collect { settings ->
                session.setAutoReconnectEnabled(settings.autoReconnectEnabled)
            }
        }
        scope.launch {
            session.state.collect { state ->
                LowLatencyTileService.requestTileUpdate(appContext)
                if (state.phase == SessionPhase.READY && state.deviceMac != null) {
                    refreshAudioStreamSnapshot(state.deviceMac)
                } else if (state.phase == SessionPhase.IDLE) {
                    _audioSnapshot.value = AudioStreamSnapshot()
                }
            }
        }
        scope.launch {
            val settings = preferences.getGlobalSettingsSnapshot()
            if (settings.rootEnabled && settings.autoBindRootOnStart) {
                rootClient.probeAndBind(enabled = true)
            } else if (!settings.rootEnabled) {
                rootClient.probeAndBind(enabled = false)
            }
        }
    }

    /** 刷新已连接与已配对蓝牙设备，并在空闲时自动连接最佳已连接耳机。 */
    suspend fun refreshDevicesAndAutoConnect(forceAutoConnect: Boolean = false) {
        val list = discovery.refreshDevices()
        val settings = preferences.getGlobalSettingsSnapshot()
        if (!forceAutoConnect && sessionState.value.phase != SessionPhase.IDLE) return
        val best = discovery.pickBestConnectedDevice(list, settings.lastSelectedDeviceMac) ?: return
        connectDevice(best.mac, best.name, best.preferredUuid)
    }

    /**
     * 连接到指定蓝牙设备，优先使用已记忆的 UUID 与 Feature ID 策略。
     * @param mac 设备 MAC 地址
     * @param deviceName 设备显示名称
     * @param preferredUuid 发现阶段探测到的优先 UUID（可空）
     * @param autoTriggerLowLatency 是否在握手就绪后执行自动开启低延迟流程
     * @param skipIfActive 若目标设备当前已在连接/握手/就绪态，是否直接复用避免重复拆建链
     */
    suspend fun connectDevice(
        mac: String,
        deviceName: String,
        preferredUuid: String? = null,
        autoTriggerLowLatency: Boolean = false,
        skipIfActive: Boolean = false,
    ): Boolean {
        val normalizedMac = AppPreferencesRepository.normalizeMac(mac)
        val current = sessionState.value
        if (skipIfActive &&
            current.deviceMac?.equals(normalizedMac, ignoreCase = true) == true &&
            current.phase in setOf(SessionPhase.CONNECTING, SessionPhase.HANDSHAKING, SessionPhase.READY)
        ) {
            AppLogger.d(TAG, "目标设备会话已活跃，跳过重复建链: $normalizedMac")
            return current.phase == SessionPhase.READY
        }

        val memory = preferences.getDeviceConfig(normalizedMac)
        preferences.updateDeviceConfig(normalizedMac) {
            it.copy(displayName = deviceName.ifBlank { it.displayName })
        }
        preferences.updateGlobalSettings { it.copy(lastSelectedDeviceMac = normalizedMac) }

        val uuids = buildList {
            memory.cachedUuid?.let(::add)
            preferredUuid?.let(::add)
            addAll(AppConstants.RFCOMM_PROBE_UUIDS)
        }.distinct()

        val connected = session.connect(
            mac = normalizedMac,
            deviceName = deviceName.ifBlank { memory.displayName.ifBlank { normalizedMac } },
            candidateUuids = uuids,
            strategy = memory.featureIdStrategy,
            cachedProductId = memory.cachedProductId,
        )
        if (connected) {
            val settings = preferences.getGlobalSettingsSnapshot()
            if (settings.keepAliveEnabled || memory.autoEnableLowLatency) {
                LowLatencyForegroundService.startOrUpdate(appContext)
            }
            if (autoTriggerLowLatency && memory.autoEnableLowLatency) {
                val outcome = session.enableLowLatencyWithRetries()
                if (outcome.success) {
                    applyRootPolicyForTarget(normalizedMac, enabled = true, memory = memory)
                }
            } else if (sessionState.value.lowLatencyEnabled != true &&
                preferences.getRestoreSnapshot(normalizedMac) != null
            ) {
                // 若上次因物理断链保留了 A2DP/LE Audio 还原快照，在重连后自动恢复原配置
                AppLogger.i(TAG, "检测到历史音频还原快照，重连后自动恢复: $normalizedMac")
                restoreRootSnapshotIfPresent(normalizedMac)
            }
            refreshAudioStreamSnapshot(normalizedMac)
        }
        LowLatencyTileService.requestTileUpdate(appContext)
        return connected
    }

    /** 切换低延迟模式：先完成耳机侧 OPOv1 RFCOMM 闭环确认，再按策略协同 Root 音频流。 */
    suspend fun toggleLowLatency(enabled: Boolean): ToggleOutcome {
        _policyBanner.value = null
        val mac = sessionState.value.deviceMac
        val outcome = session.setLowLatency(enabled)
        if (outcome.success && mac != null) {
            val memory = preferences.getDeviceConfig(mac)
            applyRootPolicyForTarget(mac, enabled, memory)
            refreshAudioStreamSnapshot(mac)
        } else if (!outcome.success && !outcome.failureReason.isNullOrBlank()) {
            _policyBanner.value = outcome.failureReason
        }
        LowLatencyTileService.requestTileUpdate(appContext)
        return outcome
    }

    /** 主动断开会话并尝试恢复先前保存的 Root 音频流快照。 */
    suspend fun disconnectAndRestore() {
        val mac = sessionState.value.deviceMac
        if (mac != null) {
            restoreRootSnapshotIfPresent(mac)
        }
        session.disconnect()
        LowLatencyForegroundService.stop(appContext)
        LowLatencyTileService.requestTileUpdate(appContext)
    }

    /**
     * 耳机物理 ACL 断开时调用：清理会话并停止前台保活服务。
     * 此时耳机已断链无法立即生效 A2DP Codec 写入，故保留已持久化的 RestoreSnapshot 待下次重连自动恢复。
     */
    suspend fun handlePhysicalDisconnect(mac: String) {
        val normalized = AppPreferencesRepository.normalizeMac(mac)
        if (sessionState.value.deviceMac?.equals(normalized, ignoreCase = true) == true) {
            AppLogger.i(TAG, "检测到受管耳机物理断开: $normalized")
            if (preferences.getRestoreSnapshot(normalized) != null) {
                AppLogger.i(TAG, "保留音频还原快照，待下次重连耳机后自动恢复原配置: $normalized")
            }
            session.disconnect()
            LowLatencyForegroundService.stop(appContext)
        }
        discovery.refreshDevices()
        LowLatencyTileService.requestTileUpdate(appContext)
    }

    /** 更新单设备的自动开启低延迟开关。 */
    suspend fun setDeviceAutoEnable(mac: String, enabled: Boolean) {
        preferences.updateDeviceConfig(mac) { it.copy(autoEnableLowLatency = enabled) }
        if (enabled && sessionState.value.phase == SessionPhase.READY) {
            LowLatencyForegroundService.startOrUpdate(appContext)
        }
    }

    /** 更新单设备的 Feature ID 策略并即时同步到活跃会话。 */
    suspend fun setDeviceFeatureStrategy(mac: String, strategy: FeatureIdStrategy) {
        preferences.updateDeviceConfig(mac) { it.copy(featureIdStrategy = strategy) }
        if (sessionState.value.deviceMac?.equals(mac, ignoreCase = true) == true) {
            session.updateFeatureIdStrategy(strategy)
        }
    }

    /** 更新单设备的 Root 音频流协同策略。 */
    suspend fun setDeviceRootPolicy(mac: String, mode: RootAudioPolicyMode) {
        preferences.updateDeviceConfig(mac) { it.copy(rootPolicyMode = mode) }
    }

    /** 刷新当前设备的手机侧 A2DP/LE Audio 音频流快照（Root 不可用时安全跳过）。 */
    suspend fun refreshAudioStreamSnapshot(mac: String? = sessionState.value.deviceMac) {
        val targetMac = mac ?: return
        if (!rootClient.state.value.isReady) {
            _audioSnapshot.value = AudioStreamSnapshot(mac = targetMac)
            return
        }
        _audioSnapshot.value = rootClient.getAudioStreamSnapshot(targetMac)
    }

    /** 切换全局 Root 增强开关并立即绑定或解绑 RootService。 */
    suspend fun setRootEnabled(enabled: Boolean) {
        preferences.updateGlobalSettings { it.copy(rootEnabled = enabled) }
        if (enabled) {
            rootClient.probeAndBind(enabled = true)
            refreshAudioStreamSnapshot()
        } else {
            rootClient.unbind()
            _audioSnapshot.value = AudioStreamSnapshot()
        }
    }

    /** 手动重新探测 Root 权限与 RFCOMM 冲突包状态。 */
    suspend fun reprobeRoot() {
        val settings = preferences.getGlobalSettingsSnapshot()
        if (settings.rootEnabled) {
            rootClient.probeAndBind(enabled = true)
            refreshAudioStreamSnapshot()
        }
    }

    /** 更新全局设置并在必要时启停前台服务。 */
    suspend fun updateGlobalSettings(transform: (GlobalSettings) -> GlobalSettings) {
        preferences.updateGlobalSettings(transform)
        val updated = preferences.globalSettings.first()
        if (updated.keepAliveEnabled && sessionState.value.phase == SessionPhase.READY) {
            LowLatencyForegroundService.startOrUpdate(appContext)
        } else if (!updated.keepAliveEnabled) {
            val activeMac = sessionState.value.deviceMac
            val autoOn = activeMac?.let { preferences.getDeviceConfig(it).autoEnableLowLatency } ?: false
            if (!autoOn) {
                LowLatencyForegroundService.stop(appContext)
            }
        }
    }

    /** 清除横幅提示文本。 */
    fun clearPolicyBanner() {
        _policyBanner.value = null
    }

    private suspend fun applyRootPolicyForTarget(
        mac: String,
        enabled: Boolean,
        memory: DeviceMemoryConfig,
    ) {
        if (memory.rootPolicyMode == RootAudioPolicyMode.RFCOMM_ONLY) return
        if (!rootClient.state.value.isReady) return

        if (enabled) {
            // 仅在切换 A2DP 低缓冲或 LE Audio 前持久化原始配置快照（如尚无快照）
            if (memory.rootPolicyMode == RootAudioPolicyMode.A2DP_LOW_BUFFER ||
                memory.rootPolicyMode == RootAudioPolicyMode.STANDARD_LEA_SWITCH
            ) {
                val before = rootClient.getAudioStreamSnapshot(mac)
                if (before.routeType != AudioRouteType.NONE) {
                    preferences.saveRestoreSnapshotIfAbsent(
                        AudioRestoreSnapshot(
                            mac = mac,
                            codecType = before.activeCodecType,
                            sampleRate = before.sampleRateBits,
                            bitsPerSample = before.bitsPerSample,
                            channelMode = before.channelMode,
                            codecSpecific1 = before.codecSpecific1,
                            codecSpecific2 = before.codecSpecific2,
                            codecSpecific3 = before.codecSpecific3,
                            codecSpecific4 = before.codecSpecific4,
                            wasLeAudioEnabled = before.leAudioEnabled || before.leAudioConnected,
                            savedAtMs = System.currentTimeMillis(),
                        ),
                    )
                }
            }
            val result = rootClient.applyLowLatencyAudioPolicy(
                mac = mac,
                mode = memory.rootPolicyMode,
                preferredLowBufferCodec = memory.preferredLowBufferCodecType,
            )
            AppLogger.i(TAG, "Root 策略开启结果: success=${result.success} msg=${result.message}")
            if (!result.success && result.message.isNotBlank()) {
                _policyBanner.value = result.message
            }
            result.snapshotAfter?.let { _audioSnapshot.value = it }
        } else {
            restoreRootSnapshotIfPresent(mac)
        }
    }

    private suspend fun restoreRootSnapshotIfPresent(mac: String) {
        if (!rootClient.state.value.isReady) return
        val saved = preferences.getRestoreSnapshot(mac)
        val param = saved?.let {
            RestoreConfigParam(
                codecType = it.codecType,
                sampleRate = it.sampleRate,
                bitsPerSample = it.bitsPerSample,
                channelMode = it.channelMode,
                codecSpecific1 = it.codecSpecific1,
                codecSpecific2 = it.codecSpecific2,
                codecSpecific3 = it.codecSpecific3,
                codecSpecific4 = it.codecSpecific4,
                wasLeAudioEnabled = it.wasLeAudioEnabled,
            )
        }
        val result = rootClient.restoreAudioPolicy(mac, param)
        AppLogger.i(TAG, "Root 策略还原结果: success=${result.success} msg=${result.message}")
        if (saved != null && result.success) {
            preferences.clearRestoreSnapshot(mac)
        }
        result.snapshotAfter?.let { _audioSnapshot.value = it }
    }

    companion object {
        private const val TAG = "Repository"
    }
}

/**
 * MelodyCheat Application 入口，负责初始化 libsu、加载精简机型表并构建全局单例仓库。
 */
class MelodyCheatApp : Application() {

    lateinit var repository: MelodyCheatRepository
        private set

    override fun onCreate() {
        super.onCreate()
        Shell.enableVerboseLogging = false
        Shell.setDefaultBuilder(
            Shell.Builder.create()
                .setFlags(Shell.FLAG_MOUNT_MASTER)
                .setTimeout(5L),
        )

        val rawCatalog = runCatching {
            assets.open(AppConstants.ASSET_DEVICE_MODELS).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.onFailure {
            AppLogger.e(TAG, "加载 ${AppConstants.ASSET_DEVICE_MODELS} 失败", it)
        }.getOrDefault("""{"version":1,"models":[]}""")

        val registry = DeviceModelRegistry.fromJson(rawCatalog)
        val prefs = AppPreferencesRepository(this)
        val discovery = DeviceDiscovery(this, registry)
        val rootClient = RootBluetoothClient(this)

        repository = MelodyCheatRepository(
            context = this,
            preferences = prefs,
            modelRegistry = registry,
            discovery = discovery,
            rootClient = rootClient,
        )
        AppLogger.i(
            TAG,
            "${AppConstants.APP_NAME} v${AppConstants.VERSION_NAME} 启动完成，已载入 ${registry.size} 款机型能力表",
        )
    }

    companion object {
        private const val TAG = "App"

        /** 从任意 Context 便捷获取全局唯一仓库实例。 */
        fun repositoryOf(context: Context): MelodyCheatRepository =
            (context.applicationContext as MelodyCheatApp).repository
    }
}
