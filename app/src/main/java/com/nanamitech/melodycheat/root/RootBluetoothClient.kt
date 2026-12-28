// 主进程侧 Root 特权服务客户端，封装 libsu 权限探测、Binder 绑定超时保护与无 Root 优雅降级。
package com.nanamitech.melodycheat.root

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.nanamitech.melodycheat.global.AppConstants
import com.nanamitech.melodycheat.global.RootAudioPolicyMode
import com.nanamitech.melodycheat.postLog.AppLogger
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ipc.RootService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Root 特权服务连接状态枚举。 */
enum class RootAvailability {
    DISABLED,
    PROBING,
    UNAVAILABLE,
    READY,
}

/** 供 UI 与业务层消费的 Root 状态快照。 */
data class RootClientState(
    val availability: RootAvailability = RootAvailability.DISABLED,
    val detailMessage: String = "",
    val conflictingPackages: List<String> = emptyList(),
) {
    val isReady: Boolean get() = availability == RootAvailability.READY
}

/**
 * 隔离所有 Root IPC 细节的客户端。
 * 当设备无 Root、用户关闭 Root 增强或 Root 进程意外退出时，所有方法均安全返回降级结果，绝不崩溃。
 */
class RootBluetoothClient(
    private val context: Context,
) {
    private val appContext = context.applicationContext
    private val bindMutex = Mutex()
    private val _state = MutableStateFlow(RootClientState())
    val state: StateFlow<RootClientState> = _state.asStateFlow()

    @Volatile
    private var service: IBluetoothRootService? = null

    @Volatile
    private var activeConnection: ServiceConnection? = null

    /**
     * 探测 Root 授权并绑定 BluetoothRootService（带超时保护）。
     * @param enabled 是否允许启用 Root 增强
     */
    suspend fun probeAndBind(enabled: Boolean): Boolean = bindMutex.withLock {
        if (!enabled) {
            unbindLocked()
            _state.value = RootClientState(
                availability = RootAvailability.DISABLED,
                detailMessage = "已在设置中关闭 Root 增强",
            )
            return@withLock false
        }
        if (service?.let { runCatching { it.isRootServiceReady }.getOrDefault(false) } == true) {
            _state.update { it.copy(availability = RootAvailability.READY, detailMessage = "RootService 已就绪") }
            return@withLock true
        }

        _state.update { it.copy(availability = RootAvailability.PROBING, detailMessage = "正在检测 Root 权限…") }
        val granted = withContext(Dispatchers.IO) {
            runCatching { Shell.getShell().isRoot }.getOrDefault(false)
        }
        if (!granted) {
            AppLogger.i(TAG, "未检测到 Root 权限，自动降级为纯 RFCOMM 模式")
            _state.value = RootClientState(
                availability = RootAvailability.UNAVAILABLE,
                detailMessage = "未获取 Root 权限（已降级纯 RFCOMM 模式）",
            )
            return@withLock false
        }

        val boundDeferred = CompletableDeferred<IBluetoothRootService?>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val iface = IBluetoothRootService.Stub.asInterface(binder)
                service = iface
                if (!boundDeferred.isCompleted) boundDeferred.complete(iface)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
                AppLogger.w(TAG, "BluetoothRootService Binder 已断开")
                _state.update {
                    it.copy(
                        availability = RootAvailability.UNAVAILABLE,
                        detailMessage = "RootService 已断开",
                    )
                }
            }
        }

        val boundInterface = withTimeoutOrNull(AppConstants.ROOT_BIND_TIMEOUT_MS) {
            withContext(Dispatchers.Main) {
                activeConnection = conn
                RootService.bind(Intent(appContext, BluetoothRootService::class.java), conn)
            }
            boundDeferred.await()
        }

        if (boundInterface == null) {
            AppLogger.w(TAG, "绑定 BluetoothRootService 超时")
            unbindLocked()
            _state.value = RootClientState(
                availability = RootAvailability.UNAVAILABLE,
                detailMessage = "绑定 RootService 超时，已降级纯 RFCOMM 模式",
            )
            return@withLock false
        }

        val conflicts = runCatching { boundInterface.detectRfcommConflict().orEmpty() }.getOrDefault(emptyList())
        _state.value = RootClientState(
            availability = RootAvailability.READY,
            detailMessage = "RootService 已就绪 (UID=0)",
            conflictingPackages = conflicts,
        )
        AppLogger.i(TAG, "BluetoothRootService 绑定成功，冲突检测=${conflicts.ifEmpty { listOf("无") }}")
        true
    }

    /** 主动解绑 RootService 并重置状态。 */
    suspend fun unbind() = bindMutex.withLock {
        unbindLocked()
        _state.value = RootClientState(availability = RootAvailability.DISABLED, detailMessage = "已断开 RootService")
    }

    /** 读取目标设备的实时音频路由与 A2DP/LE Audio Codec 参数。 */
    suspend fun getAudioStreamSnapshot(mac: String): AudioStreamSnapshot = withContext(Dispatchers.IO) {
        val iface = service ?: return@withContext AudioStreamSnapshot(
            mac = mac,
            errorCode = RootErrorCode.SERVICE_NOT_BOUND,
            errorMessage = "RootService 未就绪",
        )
        runCatching { iface.getAudioStreamSnapshot(mac) }.getOrElse { error ->
            AppLogger.w(TAG, "读取音频流快照失败", error)
            AudioStreamSnapshot(
                mac = mac,
                errorCode = RootErrorCode.REMOTE_EXCEPTION,
                errorMessage = "读取音频流失败: ${error.javaClass.simpleName}",
            )
        }
    }

    /** 按用户所选 Root 策略协同手机侧音频流。 */
    suspend fun applyLowLatencyAudioPolicy(
        mac: String,
        mode: RootAudioPolicyMode,
        preferredLowBufferCodec: Int = CodecMetadataFormatter.CODEC_AAC,
    ): PolicyResult = withContext(Dispatchers.IO) {
        if (mode == RootAudioPolicyMode.RFCOMM_ONLY) {
            return@withContext PolicyResult(true, RootErrorCode.OK, "仅耳机 RFCOMM 模式")
        }
        val iface = service ?: return@withContext PolicyResult(
            success = false,
            errorCode = RootErrorCode.SERVICE_NOT_BOUND,
            message = "RootService 未就绪，仅生效耳机侧 RFCOMM 低延迟",
        )
        runCatching {
            iface.applyLowLatencyAudioPolicy(mac, mode.code, preferredLowBufferCodec)
        }.getOrElse { error ->
            AppLogger.e(TAG, "应用 Root 音频流策略异常", error)
            PolicyResult(false, RootErrorCode.REMOTE_EXCEPTION, "Root 策略调用失败: ${error.message}")
        }
    }

    /** 退出低延迟时恢复先前保存的 A2DP / LE Audio 策略。 */
    suspend fun restoreAudioPolicy(mac: String, restoreParam: RestoreConfigParam?): PolicyResult =
        withContext(Dispatchers.IO) {
            val iface = service ?: return@withContext PolicyResult(
                success = false,
                errorCode = RootErrorCode.SERVICE_NOT_BOUND,
                message = "RootService 未就绪",
            )
            runCatching { iface.restoreAudioPolicy(mac, restoreParam) }.getOrElse { error ->
                AppLogger.w(TAG, "还原 Root 音频策略失败", error)
                PolicyResult(false, RootErrorCode.REMOTE_EXCEPTION, "还原失败: ${error.message}")
            }
        }

    /** 采集只读 dumpsys bluetooth_manager A2DP/LE Audio 状态摘要。 */
    suspend fun collectBluetoothDiagnostics(mac: String): String = withContext(Dispatchers.IO) {
        val iface = service ?: return@withContext "RootService 未就绪，无法采集系统蓝牙栈诊断"
        runCatching { iface.collectBluetoothDiagnostics(mac) }.getOrElse { error ->
            AppLogger.w(TAG, "采集蓝牙诊断失败", error)
            "采集失败: ${error.message}"
        }
    }

    /** 检测可能抢占 RFCOMM 0000079A 通道的已知进程包名并刷新状态。 */
    suspend fun detectRfcommConflict(): List<String> = withContext(Dispatchers.IO) {
        val iface = service ?: return@withContext emptyList()
        val conflicts = runCatching { iface.detectRfcommConflict().orEmpty() }.getOrDefault(emptyList())
        _state.update { it.copy(conflictingPackages = conflicts) }
        conflicts
    }

    private suspend fun unbindLocked() {
        val conn = activeConnection
        activeConnection = null
        service = null
        if (conn != null) {
            withContext(Dispatchers.Main) {
                runCatching { RootService.unbind(conn) }
            }
        }
    }

    companion object {
        private const val TAG = "RootClient"
    }
}
