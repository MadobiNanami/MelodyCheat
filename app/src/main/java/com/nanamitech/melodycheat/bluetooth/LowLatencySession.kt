// OPOv1 低延迟 RFCOMM 会话状态机，负责标准握手、写操作闭环验证、异常重连与调试发包。
package com.nanamitech.melodycheat.bluetooth

import com.nanamitech.melodycheat.global.AppConstants
import com.nanamitech.melodycheat.global.FeatureIdStrategy
import com.nanamitech.melodycheat.postLog.AppLogger
import com.nanamitech.melodycheat.protocol.BatterySnapshot
import com.nanamitech.melodycheat.protocol.DeviceModelEntry
import com.nanamitech.melodycheat.protocol.DeviceModelRegistry
import com.nanamitech.melodycheat.protocol.OppoFeatureId
import com.nanamitech.melodycheat.protocol.OppoPackets
import com.nanamitech.melodycheat.protocol.PodTransport
import com.nanamitech.melodycheat.protocol.SwitchSetAck
import com.nanamitech.melodycheat.protocol.SwitchStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** RFCOMM 会话生命周期阶段。 */
enum class SessionPhase {
    IDLE,
    CONNECTING,
    HANDSHAKING,
    READY,
    RECONNECTING,
    ERROR,
}

/** 低延迟开关操作闭环校验结果。 */
data class ToggleOutcome(
    val success: Boolean,
    val actualEnabled: Boolean?,
    val failureReason: String? = null,
)

/** 供 UI 与前台服务订阅的不可变会话状态快照。 */
data class SessionState(
    val phase: SessionPhase = SessionPhase.IDLE,
    val deviceMac: String? = null,
    val deviceName: String? = null,
    val productId: String? = null,
    val matchedModel: DeviceModelEntry? = null,
    val activeUuid: String? = null,
    val isInsecureSocket: Boolean = false,
    val lowLatencyEnabled: Boolean? = null,
    val isToggling: Boolean = false,
    val featureIdStrategy: FeatureIdStrategy = FeatureIdStrategy.AUTO,
    val activeFeatureId: Int = OppoFeatureId.MAIN,
    val observedFeatures: Map<Int, Boolean> = emptyMap(),
    val battery: BatterySnapshot = BatterySnapshot(),
    val errorMessage: String? = null,
    val possibleConflict: Boolean = false,
    val lastStatusUpdateMs: Long = 0L,
)

/**
 * RFCOMM 传输层工厂，便于生产环境注入真实 RfcommTransport 及单测注入虚拟通道。
 */
fun interface PodTransportFactory {
    fun create(
        mac: String,
        candidateUuids: List<String>,
        onConnectionLost: (reason: String, possibleConflict: Boolean) -> Unit,
    ): PodTransport
}

/**
 * 耳机 OPOv1 低延迟控制会话状态机。
 *
 * 完整生命周期：
 * Idle -> Connecting -> Handshaking (0x0100 -> 0x0103 -> 0x0200/0x0205 -> 0x010D -> 0x0106) -> Ready
 * 写入 0x0403 时采用 Seq 闭环等待 0x8403 ACK，成功后延迟 300ms 发送 0x010D 回读确认。
 */
class LowLatencySession(
    private val modelRegistry: DeviceModelRegistry,
    private val transportFactory: PodTransportFactory,
    private val onModelIdentified: suspend (mac: String, productId: String, model: DeviceModelEntry?) -> Unit = { _, _, _ -> },
    private val onUuidConnected: suspend (mac: String, uuid: String) -> Unit = { _, _ -> },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val connectMutex = Mutex()
    private val toggleMutex = Mutex()
    private val seqGenerator = AtomicInteger(1)
    private val pendingAcks = ConcurrentHashMap<Int, CompletableDeferred<SwitchSetAck>>()

    @Volatile
    private var transport: PodTransport? = null

    @Volatile
    private var autoReconnectEnabled: Boolean = true

    @Volatile
    private var currentCandidateUuids: List<String> = AppConstants.RFCOMM_PROBE_UUIDS

    @Volatile
    private var statusReadbackWaiter: CompletableDeferred<SwitchStatus>? = null

    @Volatile
    private var handshakePidWaiter: CompletableDeferred<String>? = null

    @Volatile
    private var handshakeStatusWaiter: CompletableDeferred<SwitchStatus>? = null

    private var readerJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempts = 0

    /** 配置断链后是否允许指数退避自动重连。 */
    fun setAutoReconnectEnabled(enabled: Boolean) {
        autoReconnectEnabled = enabled
        if (!enabled) {
            reconnectJob?.cancel()
            reconnectJob = null
        }
    }

    /** 更新当前设备的 Feature ID 下发策略并同步刷新当前生效的 Feature ID 展示。 */
    fun updateFeatureIdStrategy(strategy: FeatureIdStrategy) {
        _state.update { current ->
            val resolved = modelRegistry.resolveTargetFeatureIds(
                strategy = strategy,
                model = current.matchedModel,
                observedFeatures = current.observedFeatures.keys,
            ).first()
            val refreshedState = current.observedFeatures[resolved] ?: current.lowLatencyEnabled
            current.copy(
                featureIdStrategy = strategy,
                activeFeatureId = resolved,
                lowLatencyEnabled = refreshedState,
            )
        }
    }

    /**
     * 连接到指定蓝牙耳机并执行标准 OPOv1 初始化握手序列。
     * @param mac 蓝牙设备 MAC
     * @param deviceName 蓝牙展示名
     * @param candidateUuids 探测顺序 UUID 列表（优先缓存 UUID）
     * @param strategy 当前设备保存的 Feature ID 策略
     * @param cachedProductId 历史缓存的 Product ID（用于握手前预匹配机型）
     */
    suspend fun connect(
        mac: String,
        deviceName: String,
        candidateUuids: List<String>,
        strategy: FeatureIdStrategy = FeatureIdStrategy.AUTO,
        cachedProductId: String? = null,
    ): Boolean = connectMutex.withLock {
        val normalizedMac = mac.trim().uppercase()
        reconnectJob?.cancel()
        reconnectJob = null
        closeTransportOnly()

        currentCandidateUuids = candidateUuids
        val preMatched = modelRegistry.byProductId(cachedProductId) ?: modelRegistry.byDeviceName(deviceName)
        val initialFeatureId = modelRegistry.resolveTargetFeatureIds(strategy, preMatched).first()

        _state.value = SessionState(
            phase = SessionPhase.CONNECTING,
            deviceMac = normalizedMac,
            deviceName = deviceName,
            productId = cachedProductId,
            matchedModel = preMatched,
            featureIdStrategy = strategy,
            activeFeatureId = initialFeatureId,
        )

        val newTransport = transportFactory.create(normalizedMac, candidateUuids) { reason, conflict ->
            handleTransportLost(normalizedMac, reason, conflict)
        }
        return try {
            val info = newTransport.connect()
            transport = newTransport
            reconnectAttempts = 0
            _state.update {
                it.copy(
                    phase = SessionPhase.HANDSHAKING,
                    activeUuid = info.uuid,
                    isInsecureSocket = info.isInsecure,
                    errorMessage = null,
                    possibleConflict = false,
                )
            }
            onUuidConnected(normalizedMac, info.uuid)
            startCollectingPackets(newTransport, normalizedMac)
            runHandshakeSequence(newTransport)
            if (transport === newTransport && newTransport.isConnected) {
                _state.update { it.copy(phase = SessionPhase.READY) }
                AppLogger.i(TAG, "会话就绪: $normalizedMac (${_state.value.matchedModel?.name ?: deviceName})")
                true
            } else {
                false
            }
        } catch (error: CancellationException) {
            runCatching { newTransport.close() }
            throw error
        } catch (error: Exception) {
            AppLogger.e(TAG, "建立会话失败: $normalizedMac", error)
            runCatching { newTransport.close() }
            val possibleConflict = isLikelyConflictMessage(error.message)
            _state.update {
                it.copy(
                    phase = SessionPhase.ERROR,
                    errorMessage = error.message ?: "RFCOMM 连接失败",
                    possibleConflict = possibleConflict,
                )
            }
            false
        }
    }

    /** 主动断开当前耳机会话并复位为空闲状态。 */
    suspend fun disconnect() = connectMutex.withLock {
        reconnectJob?.cancel()
        reconnectJob = null
        reconnectAttempts = 0
        closeTransportOnly()
        _state.value = SessionState(phase = SessionPhase.IDLE)
        AppLogger.i(TAG, "已主动断开 RFCOMM 会话")
    }

    /**
     * 设置耳机低延迟模式，执行 Seq 匹配 0x8403 ACK 与 300ms 后 0x010D 回读闭环校验。
     * 若当前通道断开但存在目标设备，允许自动触发一次即时重连。
     */
    suspend fun setLowLatency(enabled: Boolean): ToggleOutcome = toggleMutex.withLock {
        val snapshot = _state.value
        if (transport?.isConnected != true) {
            val mac = snapshot.deviceMac
            val name = snapshot.deviceName
            if (mac != null && name != null) {
                AppLogger.i(TAG, "用户触发操作时连接已断开，执行即时重连: $mac")
                val reconnected = connect(
                    mac = mac,
                    deviceName = name,
                    candidateUuids = currentCandidateUuids,
                    strategy = snapshot.featureIdStrategy,
                    cachedProductId = snapshot.productId,
                )
                if (!reconnected) {
                    return@withLock ToggleOutcome(
                        success = false,
                        actualEnabled = _state.value.lowLatencyEnabled,
                        failureReason = _state.value.errorMessage ?: "重新连接耳机失败",
                    )
                }
            } else {
                return@withLock ToggleOutcome(
                    success = false,
                    actualEnabled = null,
                    failureReason = "尚未连接耳机",
                )
            }
        }

        val activeTransport = transport ?: return@withLock ToggleOutcome(false, null, "通道未就绪")
        val current = _state.value
        val previousEnabled = current.lowLatencyEnabled
        val targetFeatureIds = modelRegistry.resolveTargetFeatureIds(
            strategy = current.featureIdStrategy,
            model = current.matchedModel,
            observedFeatures = current.observedFeatures.keys,
        )

        _state.update { it.copy(isToggling = true, errorMessage = null) }
        try {
            var lastAck: SwitchSetAck? = null
            for (featureId in targetFeatureIds) {
                val seq = nextSeq()
                val ackDeferred = CompletableDeferred<SwitchSetAck>()
                pendingAcks[seq] = ackDeferred
                try {
                    val packet = OppoPackets.buildSetFeatureSwitch(featureId, enabled, seq)
                    activeTransport.write(packet)
                    val ack = withTimeoutOrNull(AppConstants.ACK_TIMEOUT_MS) { ackDeferred.await() }
                    lastAck = ack
                    if (ack == null) {
                        AppLogger.w(TAG, "低延迟写入等待 ACK 超时: feature=0x${featureId.toString(16)} seq=0x${seq.toString(16)}")
                        if (targetFeatureIds.size == 1) {
                            _state.update { it.copy(isToggling = false, lowLatencyEnabled = previousEnabled) }
                            return@withLock ToggleOutcome(false, previousEnabled, "耳机响应超时 (ACK 0x8403)")
                        }
                    } else if (!ack.isSuccess) {
                        val reason = buildRejectReason(ack.status, _state.value)
                        AppLogger.w(TAG, "耳机拒绝低延迟写入: feature=0x${featureId.toString(16)} status=${ack.status}")
                        if (targetFeatureIds.size == 1) {
                            _state.update { it.copy(isToggling = false, lowLatencyEnabled = previousEnabled, errorMessage = reason) }
                            return@withLock ToggleOutcome(false, previousEnabled, reason)
                        }
                    }
                } finally {
                    pendingAcks.remove(seq)
                }
                if (targetFeatureIds.size > 1) {
                    delay(AppConstants.HANDSHAKE_STEP_DELAY_MS)
                }
            }

            // 收到成功 ACK 后延迟 300ms 补发 0x010D 回读确认最终固件状态
            delay(AppConstants.VERIFY_READBACK_DELAY_MS)
            val waiter = CompletableDeferred<SwitchStatus>()
            statusReadbackWaiter = waiter
            activeTransport.write(OppoPackets.buildQueryStatus(seq = nextSeq()))
            val readback = withTimeoutOrNull(AppConstants.VERIFY_WAIT_TIMEOUT_MS) { waiter.await() }
            statusReadbackWaiter = null

            val confirmed = readback?.let { status ->
                targetFeatureIds.firstNotNullOfOrNull { fid -> status.features[fid] }
            } ?: lastAck?.takeIf { it.isSuccess && it.value != null }?.let { it.value == 0x01 }

            val finalSuccess = when {
                confirmed != null -> confirmed == enabled
                lastAck?.isSuccess == true -> true
                else -> false
            }

            val finalValue = confirmed ?: if (finalSuccess) enabled else previousEnabled
            val failureReason = if (finalSuccess) {
                null
            } else {
                buildMismatchReason(_state.value)
            }
            _state.update {
                it.copy(
                    isToggling = false,
                    lowLatencyEnabled = finalValue,
                    errorMessage = failureReason,
                    lastStatusUpdateMs = System.currentTimeMillis(),
                )
            }
            ToggleOutcome(
                success = finalSuccess,
                actualEnabled = finalValue,
                failureReason = failureReason,
            )
        } catch (error: IOException) {
            _state.update { it.copy(isToggling = false, lowLatencyEnabled = previousEnabled) }
            ToggleOutcome(false, previousEnabled, "发送失败: ${error.message}")
        } finally {
            statusReadbackWaiter = null
            _state.update { it.copy(isToggling = false) }
        }
    }

    /**
     * 连接自动开启低延迟重试序列（最多尝试 3 次并回读确认）。
     */
    suspend fun enableLowLatencyWithRetries(): ToggleOutcome {
        var lastOutcome = ToggleOutcome(false, _state.value.lowLatencyEnabled, "未执行")
        repeat(AppConstants.AUTO_ENABLE_MAX_ATTEMPTS) { attempt ->
            if (_state.value.phase != SessionPhase.READY) return lastOutcome
            if (_state.value.lowLatencyEnabled == true) {
                return ToggleOutcome(true, true)
            }
            AppLogger.i(TAG, "自动开启低延迟：第 ${attempt + 1} 次尝试")
            lastOutcome = setLowLatency(true)
            if (lastOutcome.success) return lastOutcome
            delay(if (attempt == 0) 600L else 1_200L)
        }
        return lastOutcome
    }

    /** 手动发送 0x010D 与 0x0106 刷新低延迟状态与电量。 */
    suspend fun refreshStatus(): Boolean {
        val activeTransport = transport ?: return false
        return runCatching {
            activeTransport.write(OppoPackets.buildQueryStatus(seq = nextSeq()))
            delay(AppConstants.HANDSHAKE_STEP_DELAY_MS)
            activeTransport.write(OppoPackets.buildQueryBattery(seq = nextSeq()))
            true
        }.getOrDefault(false)
    }

    /** 快捷发送 0x0103 查询耳机 Product ID（供诊断页调试工具调用）。 */
    suspend fun sendQueryProductId(): Boolean = sendSafe(OppoPackets.buildQueryProductId(seq = nextSeq()))

    /** 快捷发送 0x0106 查询耳机电量（供诊断页调试工具调用）。 */
    suspend fun sendQueryBattery(): Boolean = sendSafe(OppoPackets.buildQueryBattery(seq = nextSeq()))

    /** 快捷发送 0x010D 查询耳机功能开关状态（供诊断页调试工具调用）。 */
    suspend fun sendQueryStatus(): Boolean = sendSafe(OppoPackets.buildQueryStatus(seq = nextSeq()))

    /**
     * 诊断页自定义 Hex 调试发送接口。
     * @param hex 用户输入的十六进制指令字符串
     */
    suspend fun sendDebugHex(hex: String): Result<Unit> {
        val bytes = OppoPackets.parseHexString(hex)
            ?: return Result.failure(IllegalArgumentException("十六进制格式无效"))
        val activeTransport = transport
            ?: return Result.failure(IllegalStateException("RFCOMM 未连接"))
        return runCatching {
            activeTransport.write(bytes)
        }
    }

    private suspend fun sendSafe(packet: ByteArray): Boolean {
        val activeTransport = transport ?: return false
        return runCatching {
            activeTransport.write(packet)
            true
        }.getOrDefault(false)
    }

    private suspend fun runHandshakeSequence(activeTransport: PodTransport) {
        val pidWaiter = CompletableDeferred<String>()
        val statusWaiter = CompletableDeferred<SwitchStatus>()
        handshakePidWaiter = pidWaiter
        handshakeStatusWaiter = statusWaiter
        try {
            delay(AppConstants.HANDSHAKE_INITIAL_DELAY_MS)
            if (transport !== activeTransport) return
            activeTransport.write(OppoPackets.buildHandshake(seq = nextSeq()))
            delay(AppConstants.HANDSHAKE_STEP_DELAY_MS)
            if (transport !== activeTransport) return
            activeTransport.write(OppoPackets.buildQueryProductId(seq = nextSeq()))
            delay(AppConstants.HANDSHAKE_STEP_DELAY_MS)
            if (transport !== activeTransport) return
            activeTransport.write(OppoPackets.buildQueryNotificationSupport(seq = nextSeq()))
            delay(AppConstants.HANDSHAKE_STEP_DELAY_MS)
            if (transport !== activeTransport) return
            activeTransport.write(OppoPackets.buildQueryStatus(seq = nextSeq()))
            delay(AppConstants.HANDSHAKE_STEP_DELAY_MS)
            if (transport !== activeTransport) return
            activeTransport.write(OppoPackets.buildQueryBattery(seq = nextSeq()))

            // 带短超时并发等待 0x8103 (Product ID) 与 0x810D (开关状态) 落地后再进入 READY，
            // 避免自动低延迟或磁贴点击在首包未返回前误判 Feature ID 或初始状态。
            withTimeoutOrNull(AppConstants.HANDSHAKE_RESPONSE_TIMEOUT_MS) {
                coroutineScope {
                    launch { pidWaiter.await() }
                    launch { statusWaiter.await() }
                }
            }
        } finally {
            if (handshakePidWaiter === pidWaiter) handshakePidWaiter = null
            if (handshakeStatusWaiter === statusWaiter) handshakeStatusWaiter = null
        }
    }

    private fun startCollectingPackets(activeTransport: PodTransport, mac: String) {
        readerJob?.cancel()
        readerJob = scope.launch {
            activeTransport.incomingPackets.collect { packet ->
                if (transport === activeTransport) {
                    handleIncomingPacket(packet, activeTransport, mac)
                }
            }
        }
    }

    private suspend fun handleIncomingPacket(packet: ByteArray, activeTransport: PodTransport, mac: String) {
        OppoPackets.parseHandshake(packet)?.let { result ->
            AppLogger.i(TAG, "握手完成 status=${result.status}, bitmap=${result.capabilityBitmap.size}B")
            return
        }

        OppoPackets.parseProductId(packet)?.let { productId ->
            val model = modelRegistry.byProductId(productId)
            AppLogger.i(TAG, "识别 Product ID=$productId, model=${model?.name ?: "未知机型"}")
            _state.update { current ->
                val resolvedId = modelRegistry.resolveTargetFeatureIds(
                    strategy = current.featureIdStrategy,
                    model = model ?: current.matchedModel,
                    observedFeatures = current.observedFeatures.keys,
                ).first()
                current.copy(
                    productId = productId,
                    matchedModel = model ?: current.matchedModel,
                    activeFeatureId = resolvedId,
                    lowLatencyEnabled = current.observedFeatures[resolvedId] ?: current.lowLatencyEnabled,
                )
            }
            onModelIdentified(mac, productId, model)
            handshakePidWaiter?.complete(productId)
            return
        }

        OppoPackets.parseNotificationSupport(packet)?.let { ids ->
            val subscribePacket = OppoPackets.buildRegisterMultiNotification(ids, seq = nextSeq())
            runCatching { activeTransport.write(subscribePacket) }
                .onFailure { AppLogger.w(TAG, "订阅主动通知失败", it) }
            return
        }

        OppoPackets.parseBattery(packet)?.let { battery ->
            _state.update { it.copy(battery = it.battery.merge(battery)) }
            return
        }

        OppoPackets.parseSwitchFeatureSetAck(packet)?.let { ack ->
            pendingAcks.remove(ack.seq)?.complete(ack)
            if (ack.isSuccess && ack.featureId != null && ack.value != null) {
                applyFeatureUpdates(mapOf(ack.featureId to (ack.value == 0x01)))
            }
            return
        }

        OppoPackets.parseSwitchStatus(packet)?.let { status ->
            applyFeatureUpdates(status.features)
            handshakeStatusWaiter?.complete(status)
            statusReadbackWaiter?.complete(status)
            return
        }

        OppoPackets.parseSwitchFeatureNotify(packet)?.let { pushed ->
            if (pushed.isNotEmpty()) {
                AppLogger.i(TAG, "耳机主动推送开关变更: $pushed")
                applyFeatureUpdates(pushed)
            }
            return
        }
    }

    private fun applyFeatureUpdates(updates: Map<Int, Boolean>) {
        if (updates.isEmpty()) return
        _state.update { current ->
            val merged = current.observedFeatures.toMutableMap().apply { putAll(updates) }
            val resolvedId = modelRegistry.resolveTargetFeatureIds(
                strategy = current.featureIdStrategy,
                model = current.matchedModel,
                observedFeatures = merged.keys,
            ).first()
            val gameState = merged[resolvedId]
                ?: merged[OppoFeatureId.MAIN]
                ?: merged[OppoFeatureId.LOW_LATENCY]
                ?: current.lowLatencyEnabled
            current.copy(
                observedFeatures = merged,
                activeFeatureId = resolvedId,
                lowLatencyEnabled = gameState,
                lastStatusUpdateMs = System.currentTimeMillis(),
            )
        }
    }

    private fun handleTransportLost(mac: String, reason: String, possibleConflict: Boolean) {
        scope.launch {
            val current = _state.value
            if (current.deviceMac != mac || current.phase == SessionPhase.IDLE) return@launch
            closeTransportOnly()
            AppLogger.w(TAG, "RFCOMM 通道断开: $mac reason=$reason conflict=$possibleConflict")
            if (!autoReconnectEnabled) {
                _state.update {
                    it.copy(
                        phase = SessionPhase.ERROR,
                        errorMessage = reason.ifBlank { "RFCOMM 连接已断开" },
                        possibleConflict = possibleConflict,
                    )
                }
                return@launch
            }
            scheduleBackoffReconnect(mac, current.deviceName ?: mac, current.featureIdStrategy, current.productId, reason, possibleConflict)
        }
    }

    private fun scheduleBackoffReconnect(
        mac: String,
        deviceName: String,
        strategy: FeatureIdStrategy,
        productId: String?,
        reason: String,
        possibleConflict: Boolean,
    ) {
        reconnectJob?.cancel()
        val attempt = reconnectAttempts++
        val delayMs = (AppConstants.RECONNECT_BASE_DELAY_MS shl attempt.coerceAtMost(4))
            .coerceAtMost(AppConstants.RECONNECT_MAX_DELAY_MS)
        _state.update {
            it.copy(
                phase = SessionPhase.RECONNECTING,
                errorMessage = "$reason（${delayMs / 1000}s 后自动重连）",
                possibleConflict = possibleConflict,
            )
        }
        reconnectJob = scope.launch {
            delay(delayMs)
            connect(
                mac = mac,
                deviceName = deviceName,
                candidateUuids = currentCandidateUuids,
                strategy = strategy,
                cachedProductId = productId,
            )
        }
    }

    private suspend fun closeTransportOnly() {
        readerJob?.cancel()
        readerJob = null
        pendingAcks.values.forEach { it.cancel() }
        pendingAcks.clear()
        statusReadbackWaiter?.cancel()
        statusReadbackWaiter = null
        handshakePidWaiter?.cancel()
        handshakePidWaiter = null
        handshakeStatusWaiter?.cancel()
        handshakeStatusWaiter = null
        val old = transport
        transport = null
        runCatching { old?.close() }
    }

    private fun nextSeq(): Int = seqGenerator.getAndUpdate { if (it >= 0xFE) 1 else it + 1 }

    private fun isLikelyConflictMessage(message: String?): Boolean {
        val text = message?.lowercase().orEmpty()
        return text.contains("busy") || text.contains("read failed") || text.contains("socket")
    }

    private fun buildRejectReason(statusCode: Int, state: SessionState): String {
        val hints = buildList {
            if (state.observedFeatures[OppoFeatureId.HI_RES] == true) add("Hi-Res 高解析已开启")
            if (state.observedFeatures[OppoFeatureId.SPATIAL_SOUND] == true) add("空间音频已开启")
        }
        val extra = if (hints.isNotEmpty()) "（可能与 ${hints.joinToString("/")} 互斥）" else ""
        return "固件拒绝指令 (status=0x${statusCode.toString(16).uppercase()})$extra"
    }

    private fun buildMismatchReason(state: SessionState): String {
        val hints = buildList {
            if (state.observedFeatures[OppoFeatureId.HI_RES] == true) add("Hi-Res")
            if (state.observedFeatures[OppoFeatureId.SPATIAL_SOUND] == true) add("空间音频")
        }
        return if (hints.isNotEmpty()) {
            "耳机回读状态未生效，可能与当前开启的 ${hints.joinToString("/")} 互斥"
        } else {
            "耳机回读状态与目标不一致，请尝试切换 Feature ID 策略"
        }
    }

    companion object {
        private const val TAG = "Session"
    }
}
