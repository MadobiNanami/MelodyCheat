// 经典蓝牙 RFCOMM (SPP) 传输实现，支持多 UUID 优先级回退与安全/非安全 Socket 降级。
package com.nanamitech.melodycheat.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import com.nanamitech.melodycheat.global.AppConstants
import com.nanamitech.melodycheat.postLog.AppLogger
import com.nanamitech.melodycheat.protocol.OppoPacketFramer
import com.nanamitech.melodycheat.protocol.OppoPackets
import com.nanamitech.melodycheat.protocol.PodTransport
import com.nanamitech.melodycheat.protocol.TransportConnectionInfo
import com.nanamitech.melodycheat.protocol.TransportType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

/**
 * 基于 Android BluetoothSocket 的 OPOv1 RFCOMM 传输通道。
 *
 * UUID 探测顺序（参考 reference/OppoPods/device_models.json）：
 * 1. 上次缓存成功的 UUID
 * 2. 设备 SDP 缓存中命中的欧加系 UUID
 * 3. 全局默认优先级列表（079A -> 1107 -> 1101）
 * 每个 UUID 优先尝试安全连接，失败时降级尝试非安全 RFCOMM 连接。
 */
@SuppressLint("MissingPermission")
class RfcommTransport(
    private val device: BluetoothDevice,
    private val candidateUuids: List<String> = AppConstants.RFCOMM_PROBE_UUIDS,
    private val onConnectionLost: (reason: String, possibleConflict: Boolean) -> Unit = { _, _ -> },
) : PodTransport {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeMutex = Mutex()
    private val _incomingPackets = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)

    @Volatile
    private var socket: BluetoothSocket? = null

    @Volatile
    private var activeInfo: TransportConnectionInfo? = null

    private var readerJob: Job? = null

    override val isConnected: Boolean
        get() = socket?.isConnected == true

    override val connectionInfo: TransportConnectionInfo?
        get() = activeInfo

    override val incomingPackets: Flow<ByteArray> = _incomingPackets.asSharedFlow()

    /**
     * 按优先级逐个探测 UUID 并建立 RFCOMM 连接，成功后启动后台分帧收包循环。
     */
    override suspend fun connect(): TransportConnectionInfo = withContext(Dispatchers.IO) {
        closeInternal(notifyLost = false)
        val probeOrder = buildProbeUuidOrder()
        var lastError: IOException? = null

        for (uuidText in probeOrder) {
            val uuid = runCatching { UUID.fromString(uuidText) }.getOrNull() ?: continue
            val secureAttempt = tryConnectWithUuid(uuid, insecure = false)
            val attemptResult = if (secureAttempt.isSuccess) {
                secureAttempt
            } else {
                (secureAttempt.exceptionOrNull() as? IOException)?.let { lastError = it }
                tryConnectWithUuid(uuid, insecure = true).also { insecureAttempt ->
                    (insecureAttempt.exceptionOrNull() as? IOException)?.let { lastError = it }
                }
            }
            val connectedPair = attemptResult.getOrNull()
            if (connectedPair != null) {
                val (connectedSocket, isInsecure) = connectedPair
                val info = TransportConnectionInfo(
                    uuid = uuidText.uppercase(),
                    isInsecure = isInsecure,
                    transportType = TransportType.RFCOMM_SPP,
                )
                socket = connectedSocket
                activeInfo = info
                AppLogger.i(
                    TAG,
                    "RFCOMM 已连接: ${device.address} uuid=${AppConstants.shortUuidLabel(info.uuid)} insecure=$isInsecure",
                )
                startReaderLoop(connectedSocket)
                return@withContext info
            }
        }

        val uuidSummary = probeOrder.joinToString { AppConstants.shortUuidLabel(it) }
        val detail = lastError?.message?.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
        throw IOException("所有候选 RFCOMM UUID ($uuidSummary) 均连接失败$detail", lastError)
    }

    /** 串行写入 OPOv1 完整报文并记录 TX Hex 日志。 */
    override suspend fun write(packet: ByteArray) = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            val activeSocket = socket ?: throw IOException("RFCOMM 通道未连接")
            try {
                AppLogger.tx(TAG, OppoPackets.toHexString(packet), OppoPackets.describePacket(packet))
                activeSocket.outputStream.write(packet)
                activeSocket.outputStream.flush()
            } catch (error: IOException) {
                AppLogger.e(TAG, "RFCOMM 写入失败", error)
                closeInternal(notifyLost = true, reason = error.message ?: "写入失败", possibleConflict = isLikelyConflict(error))
                throw error
            }
        }
    }

    /** 主动关闭 RFCOMM 通道并释放协程与 Socket 资源。 */
    override suspend fun close() = withContext(Dispatchers.IO) {
        closeInternal(notifyLost = false)
        scope.cancel()
    }

    private fun tryConnectWithUuid(uuid: UUID, insecure: Boolean): Result<Pair<BluetoothSocket, Boolean>> {
        var candidate: BluetoothSocket? = null
        return try {
            candidate = if (insecure) {
                device.createInsecureRfcommSocketToServiceRecord(uuid)
            } else {
                device.createRfcommSocketToServiceRecord(uuid)
            }
            AppLogger.d(
                TAG,
                "尝试 RFCOMM 连接: ${device.address} uuid=${AppConstants.shortUuidLabel(uuid.toString())} insecure=$insecure",
            )
            candidate.connect()
            Result.success(candidate to insecure)
        } catch (error: IOException) {
            AppLogger.w(
                TAG,
                "RFCOMM 连接失败 uuid=${AppConstants.shortUuidLabel(uuid.toString())} insecure=$insecure: ${error.message}",
            )
            runCatching { candidate?.close() }
            Result.failure(error)
        } catch (error: SecurityException) {
            AppLogger.e(TAG, "缺少蓝牙连接权限，无法建立 RFCOMM Socket", error)
            runCatching { candidate?.close() }
            throw IOException("缺少蓝牙连接权限", error)
        }
    }

    private fun startReaderLoop(activeSocket: BluetoothSocket) {
        readerJob?.cancel()
        readerJob = scope.launch {
            val buffer = ByteArray(1024)
            val framer = OppoPacketFramer()
            try {
                val input = activeSocket.inputStream
                while (isActive && socket === activeSocket) {
                    val readCount = input.read(buffer)
                    if (readCount > 0) {
                        val packets = framer.append(buffer, readCount)
                        for (packet in packets) {
                            AppLogger.rx(TAG, OppoPackets.toHexString(packet), OppoPackets.describePacket(packet))
                            _incomingPackets.emit(packet)
                        }
                    } else if (readCount == -1) {
                        AppLogger.w(TAG, "RFCOMM 输入流正常结束 (EOF)")
                        if (socket === activeSocket) {
                            closeInternal(notifyLost = true, reason = "对端关闭 RFCOMM 流", possibleConflict = false)
                        }
                        break
                    }
                }
            } catch (error: IOException) {
                if (socket === activeSocket) {
                    AppLogger.w(TAG, "RFCOMM 读取中断: ${error.message}")
                    closeInternal(
                        notifyLost = true,
                        reason = error.message ?: "RFCOMM 读取中断",
                        possibleConflict = isLikelyConflict(error),
                    )
                }
            }
        }
    }

    private fun closeInternal(
        notifyLost: Boolean,
        reason: String = "",
        possibleConflict: Boolean = false,
    ) {
        readerJob?.cancel()
        readerJob = null
        val oldSocket = socket
        socket = null
        activeInfo = null
        runCatching { oldSocket?.close() }
        if (notifyLost) {
            onConnectionLost(reason, possibleConflict)
        }
    }

    private fun buildProbeUuidOrder(): List<String> {
        val result = LinkedHashSet<String>()
        candidateUuids.forEach { if (it.isNotBlank()) result.add(it.uppercase()) }
        val sdpUuids = runCatching {
            device.uuids?.mapNotNull { it?.uuid?.toString()?.uppercase() }.orEmpty()
        }.getOrDefault(emptyList())
        // 优先尝试 SDP 缓存里同时属于欧加系白名单的 UUID
        for (known in AppConstants.RFCOMM_PROBE_UUIDS) {
            if (sdpUuids.any { it.equals(known, ignoreCase = true) }) {
                result.add(known.uppercase())
            }
        }
        AppConstants.RFCOMM_PROBE_UUIDS.forEach { result.add(it.uppercase()) }
        return result.toList()
    }

    private fun isLikelyConflict(error: IOException): Boolean {
        val msg = error.message?.lowercase().orEmpty()
        return msg.contains("busy") ||
            msg.contains("socket closed") ||
            msg.contains("read failed") ||
            msg.contains("resource temporarily unavailable")
    }

    companion object {
        private const val TAG = "RFCOMM"
    }
}
