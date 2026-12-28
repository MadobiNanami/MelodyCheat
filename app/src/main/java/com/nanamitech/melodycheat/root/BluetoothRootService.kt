// 运行在独立 UID=0 进程中的 libsu RootService，提供特权 A2DP/LE Audio 反射控制与白名单诊断采集。
package com.nanamitech.melodycheat.root

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import com.nanamitech.melodycheat.global.AppConstants
import com.nanamitech.melodycheat.global.RootAudioPolicyMode
import com.topjohnwu.superuser.ipc.RootService
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.BufferedReader
import java.io.InputStreamReader
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * UID=0 特权蓝牙服务（基于 libsu RootService + HiddenApiBypass）。
 *
 * 反射兼容边界（参考 reference/MelodyCodecTweaker BluetoothCodecReflect 与 BluetoothLeAudioBridge）：
 * - 适配 Android 12–16 的 BluetoothA2dp / BluetoothLeAudio 隐藏方法与 8/9 参数 BluetoothCodecConfig 构造器。
 * - 纯 AOSP 栈不识别 ColorOS 私有 SBC codecSpecific2=2/3，本服务绝不盲写该私有字段。
 * - 所有进程与 dumpsys 探测严格使用硬编码白名单参数，严禁拼接外部 Shell 字符串。
 */
@SuppressLint("MissingPermission")
class BluetoothRootService : RootService() {

    @Volatile
    private var cachedA2dpProxy: BluetoothA2dp? = null

    @Volatile
    private var cachedLeAudioProxy: BluetoothProfile? = null

    private val policyLock = Any()

    override fun onCreate() {
        super.onCreate()
        runCatching { HiddenApiBypass.addHiddenApiExemptions("") }
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onDestroy() {
        val adapter = resolveAdapter()
        cachedA2dpProxy?.let { runCatching { adapter?.closeProfileProxy(BluetoothProfile.A2DP, it) } }
        cachedLeAudioProxy?.let { runCatching { adapter?.closeProfileProxy(PROFILE_LE_AUDIO, it) } }
        cachedA2dpProxy = null
        cachedLeAudioProxy = null
        super.onDestroy()
    }

    private val binder = object : IBluetoothRootService.Stub() {

        override fun isRootServiceReady(): Boolean {
            val adapter = resolveAdapter() ?: return false
            return adapter.isEnabled || acquireA2dpProxy() != null
        }

        override fun getAudioStreamSnapshot(mac: String): AudioStreamSnapshot =
            readSnapshotInternal(mac)

        override fun applyLowLatencyAudioPolicy(
            mac: String,
            mode: Int,
            preferredLowBufferCodec: Int,
        ): PolicyResult = synchronized(policyLock) {
            when (RootAudioPolicyMode.fromCode(mode)) {
                RootAudioPolicyMode.RFCOMM_ONLY -> PolicyResult(
                    success = true,
                    errorCode = RootErrorCode.OK,
                    message = "纯 RFCOMM 模式，未修改手机侧音频流配置",
                    snapshotAfter = readSnapshotInternal(mac),
                )
                RootAudioPolicyMode.LHDC_LL_PREFER -> applyLhdcLowLatency(mac)
                RootAudioPolicyMode.A2DP_LOW_BUFFER -> applyA2dpLowBuffer(mac, preferredLowBufferCodec)
                RootAudioPolicyMode.STANDARD_LEA_SWITCH -> applyStandardLeAudio(mac, enable = true)
            }
        }

        override fun restoreAudioPolicy(mac: String, restoreParam: RestoreConfigParam?): PolicyResult =
            synchronized(policyLock) {
                restoreAudioPolicyInternal(mac, restoreParam)
            }

        override fun collectBluetoothDiagnostics(mac: String): String =
            collectBluetoothDiagnosticsInternal(mac)

        override fun detectRfcommConflict(): MutableList<String> =
            detectRfcommConflictInternal().toMutableList()
    }

    private fun readSnapshotInternal(mac: String): AudioStreamSnapshot {
        val normalizedMac = mac.trim().uppercase()
        val device = resolveRemoteDevice(normalizedMac)
            ?: return AudioStreamSnapshot(
                mac = normalizedMac,
                errorCode = RootErrorCode.DEVICE_NOT_FOUND,
                errorMessage = "未找到蓝牙设备 $normalizedMac",
            )

        val a2dp = acquireA2dpProxy()
        val leAudio = acquireLeAudioProxy()
        val leSupported = checkStandardLeAudioSupport(device, leAudio)
        val leEnabled = leAudio?.let { readProfilePolicyEnabled(it, device) } ?: false
        val leConnected = leAudio?.let { isDeviceConnectedInProfile(it, device) } ?: false

        var routeType = AudioRouteType.NONE
        if (leConnected) {
            routeType = AudioRouteType.LE_AUDIO
        }

        var activeCodecType = -1
        var sampleRateBits = 0
        var bitsPerSample = 0
        var channelMode = 0
        var s1 = 0L
        var s2 = 0L
        var s3 = 0L
        var s4 = 0L
        var selectableTypes = intArrayOf()
        var selectableLabels = emptyArray<String>()
        var errorCode = RootErrorCode.OK
        var errorMessage = ""

        if (a2dp != null && isDeviceConnectedInProfile(a2dp, device)) {
            if (routeType == AudioRouteType.NONE) {
                routeType = AudioRouteType.A2DP
            }
            runCatching {
                val status = invokeNoArgOrDevice(a2dp, "getCodecStatus", device)
                if (status != null) {
                    val active = status.javaClass.getMethod("getCodecConfig").invoke(status)
                    if (active != null) {
                        activeCodecType = readIntGetter(active, "getCodecType", -1)
                        sampleRateBits = readIntGetter(active, "getSampleRate", 0)
                        bitsPerSample = readIntGetter(active, "getBitsPerSample", 0)
                        channelMode = readIntGetter(active, "getChannelMode", 0)
                        s1 = readLongGetter(active, "getCodecSpecific1", 0L)
                        s2 = readLongGetter(active, "getCodecSpecific2", 0L)
                        s3 = readLongGetter(active, "getCodecSpecific3", 0L)
                        s4 = readLongGetter(active, "getCodecSpecific4", 0L)
                    }
                    val selectable = status.javaClass.getMethod("getCodecsSelectableCapabilities").invoke(status)
                    val capList = when (selectable) {
                        is List<*> -> selectable
                        is Array<*> -> selectable.toList()
                        else -> emptyList()
                    }
                    val typeSet = LinkedHashSet<Int>()
                    for (cap in capList) {
                        if (cap == null) continue
                        val t = readIntGetter(cap, "getCodecType", -1)
                        if (t >= 0) typeSet.add(t)
                    }
                    selectableTypes = typeSet.toIntArray()
                    selectableLabels = typeSet.map { CodecMetadataFormatter.codecName(it) }.toTypedArray()
                }
            }.onFailure { error ->
                errorCode = RootErrorCode.REFLECTION_FAILED
                errorMessage = "读取 A2DP Codec 状态失败: ${error.javaClass.simpleName}"
            }
        } else if (a2dp == null && leAudio == null) {
            errorCode = RootErrorCode.PROFILE_UNAVAILABLE
            errorMessage = "A2DP 与 LE Audio 代理均不可用"
        }

        val activeName = if (routeType == AudioRouteType.LE_AUDIO) {
            "LC3"
        } else {
            CodecMetadataFormatter.codecName(activeCodecType)
        }
        val lhdcLlActive = CodecMetadataFormatter.isLhdc(activeCodecType) && ((s3 and LHDC_LOW_LATENCY_BIT) != 0L)

        return AudioStreamSnapshot(
            mac = normalizedMac,
            routeType = routeType,
            activeCodecType = activeCodecType,
            activeCodecName = activeName,
            sampleRateBits = sampleRateBits,
            sampleRateLabel = CodecMetadataFormatter.sampleRateLabel(sampleRateBits),
            bitsPerSample = bitsPerSample,
            bitsPerSampleLabel = CodecMetadataFormatter.bitsPerSampleLabel(bitsPerSample),
            channelMode = channelMode,
            channelModeLabel = CodecMetadataFormatter.channelModeLabel(channelMode),
            codecSpecific1 = s1,
            codecSpecific2 = s2,
            codecSpecific3 = s3,
            codecSpecific4 = s4,
            selectableCodecTypes = selectableTypes,
            selectableCodecLabels = selectableLabels,
            leAudioSupported = leSupported,
            leAudioEnabled = leEnabled,
            leAudioConnected = leConnected,
            lhdcLowLatencyActive = lhdcLlActive,
            errorCode = errorCode,
            errorMessage = errorMessage,
        )
    }

    private fun applyLhdcLowLatency(mac: String): PolicyResult {
        val before = readSnapshotInternal(mac)
        if (before.routeType != AudioRouteType.A2DP || !CodecMetadataFormatter.isLhdc(before.activeCodecType)) {
            return PolicyResult(
                success = false,
                errorCode = RootErrorCode.UNSUPPORTED_CODEC_OR_STACK,
                message = "当前音频编码 (${before.activeCodecName}) 非 LHDC，跳过 LHDC 低延迟位设置",
                snapshotAfter = before,
            )
        }
        val a2dp = acquireA2dpProxy() ?: return PolicyResult(
            success = false,
            errorCode = RootErrorCode.PROFILE_UNAVAILABLE,
            message = "A2DP 代理不可用",
            snapshotAfter = before,
        )
        val device = resolveRemoteDevice(mac) ?: return PolicyResult(
            success = false,
            errorCode = RootErrorCode.DEVICE_NOT_FOUND,
            message = "未找到目标蓝牙设备",
            snapshotAfter = before,
        )
        val newSpecific3 = before.codecSpecific3 or LHDC_LOW_LATENCY_BIT
        val written = setCodecConfigPreference(
            a2dp = a2dp,
            device = device,
            codecType = before.activeCodecType,
            sampleRate = before.sampleRateBits,
            bitsPerSample = before.bitsPerSample,
            channelMode = before.channelMode,
            specific1 = before.codecSpecific1,
            specific2 = before.codecSpecific2,
            specific3 = newSpecific3,
            specific4 = before.codecSpecific4,
        )
        if (!written) {
            return PolicyResult(
                success = false,
                errorCode = RootErrorCode.REFLECTION_FAILED,
                message = "蓝牙栈不支持 setCodecConfigPreference",
                snapshotAfter = before,
            )
        }
        sleepQuietly(400L)
        val after = readSnapshotInternal(mac)
        return if (after.lhdcLowLatencyActive) {
            PolicyResult(true, RootErrorCode.OK, "已开启 LHDC 低延迟位 (codecSpecific3 bit0)", after)
        } else {
            PolicyResult(
                success = false,
                errorCode = RootErrorCode.READBACK_MISMATCH,
                message = "已下发 LHDC-LL，但当前 ROM 蓝牙栈未保留 codecSpecific3 bit0",
                snapshotAfter = after,
            )
        }
    }

    private fun applyA2dpLowBuffer(mac: String, preferredCodec: Int): PolicyResult {
        val before = readSnapshotInternal(mac)
        val a2dp = acquireA2dpProxy() ?: return PolicyResult(
            success = false,
            errorCode = RootErrorCode.PROFILE_UNAVAILABLE,
            message = "A2DP 代理不可用",
            snapshotAfter = before,
        )
        val device = resolveRemoteDevice(mac) ?: return PolicyResult(
            success = false,
            errorCode = RootErrorCode.DEVICE_NOT_FOUND,
            message = "未找到目标蓝牙设备",
            snapshotAfter = before,
        )
        // 严禁写入 ColorOS 私有 SBC codecSpecific2=2/3，仅使用标准 A2DP 低缓冲编解码与 48kHz/16-bit 配置
        val targetCodec = when {
            preferredCodec >= 0 && before.selectableCodecTypes.contains(preferredCodec) -> preferredCodec
            before.selectableCodecTypes.contains(CodecMetadataFormatter.CODEC_AAC) -> CodecMetadataFormatter.CODEC_AAC
            before.selectableCodecTypes.contains(CodecMetadataFormatter.CODEC_SBC) -> CodecMetadataFormatter.CODEC_SBC
            else -> CodecMetadataFormatter.CODEC_SBC
        }
        val written = setCodecConfigPreference(
            a2dp = a2dp,
            device = device,
            codecType = targetCodec,
            sampleRate = CodecMetadataFormatter.SAMPLE_RATE_48000,
            bitsPerSample = CodecMetadataFormatter.BITS_16,
            channelMode = CodecMetadataFormatter.CHANNEL_STEREO,
            specific1 = 0L,
            specific2 = 0L,
            specific3 = 0L,
            specific4 = 0L,
        )
        if (!written) {
            return PolicyResult(
                success = false,
                errorCode = RootErrorCode.REFLECTION_FAILED,
                message = "写入 A2DP 低缓冲 Codec 配置失败",
                snapshotAfter = before,
            )
        }
        sleepQuietly(500L)
        val after = readSnapshotInternal(mac)
        return PolicyResult(
            success = after.activeCodecType == targetCodec,
            errorCode = if (after.activeCodecType == targetCodec) RootErrorCode.OK else RootErrorCode.READBACK_MISMATCH,
            message = "A2DP 低缓冲切换完成，当前: ${after.summaryLine()}",
            snapshotAfter = after,
        )
    }

    private fun applyStandardLeAudio(mac: String, enable: Boolean): PolicyResult {
        val before = readSnapshotInternal(mac)
        val device = resolveRemoteDevice(mac) ?: return PolicyResult(
            success = false,
            errorCode = RootErrorCode.DEVICE_NOT_FOUND,
            message = "未找到目标蓝牙设备",
            snapshotAfter = before,
        )
        val leAudio = acquireLeAudioProxy() ?: return PolicyResult(
            success = false,
            errorCode = RootErrorCode.PROFILE_UNAVAILABLE,
            message = "当前 ROM 未暴露标准 LE Audio 代理",
            snapshotAfter = before,
        )
        if (enable && !before.leAudioSupported) {
            return PolicyResult(
                success = false,
                errorCode = RootErrorCode.UNSUPPORTED_CODEC_OR_STACK,
                message = "未检测到标准 LE Audio (ASCS/HAS) 能力，已安全跳过",
                snapshotAfter = before,
            )
        }
        val targetPolicy = if (enable) CONNECTION_POLICY_ALLOWED else CONNECTION_POLICY_FORBIDDEN
        val policyOk = setProfileConnectionPolicy(leAudio, device, targetPolicy)
        if (!policyOk) {
            return PolicyResult(
                success = false,
                errorCode = RootErrorCode.REFLECTION_FAILED,
                message = "写入 LE Audio 连接策略失败",
                snapshotAfter = before,
            )
        }
        if (enable) {
            invokeBooleanMethod(leAudio, "connect", arrayOf(BluetoothDevice::class.java), arrayOf(device))
        } else {
            sleepQuietly(1_000L)
            acquireA2dpProxy()?.let { a2dp ->
                setProfileConnectionPolicy(a2dp, device, CONNECTION_POLICY_ALLOWED)
                invokeBooleanMethod(a2dp, "connect", arrayOf(BluetoothDevice::class.java), arrayOf(device))
            }
        }
        // 轮询回读确认 LE Audio 实际连接态切换结果，避免盲目返回成功
        var after = readSnapshotInternal(mac)
        repeat(3) {
            val matched = if (enable) after.leAudioConnected else !after.leAudioConnected
            if (matched) return@repeat
            sleepQuietly(500L)
            after = readSnapshotInternal(mac)
        }
        val verified = if (enable) after.leAudioConnected else !after.leAudioConnected
        return PolicyResult(
            success = verified,
            errorCode = if (verified) RootErrorCode.OK else RootErrorCode.READBACK_MISMATCH,
            message = when {
                enable && verified -> "已成功切换至标准 LE Audio (LC3)"
                enable -> "已下发 LE Audio 切换策略，但回读尚未建立 LE Audio 连接"
                verified -> "已关闭 LE Audio 并恢复经典 A2DP"
                else -> "已请求关闭 LE Audio，但回读仍处于连接状态"
            },
            snapshotAfter = after,
        )
    }

    private fun restoreAudioPolicyInternal(mac: String, restoreParam: RestoreConfigParam?): PolicyResult {
        val current = readSnapshotInternal(mac)
        if (restoreParam == null) {
            // 若无快照但当前处于 LHDC-LL，尝试清除 codecSpecific3 bit0
            if (current.lhdcLowLatencyActive) {
                val a2dp = acquireA2dpProxy()
                val device = resolveRemoteDevice(mac)
                if (a2dp != null && device != null) {
                    setCodecConfigPreference(
                        a2dp = a2dp,
                        device = device,
                        codecType = current.activeCodecType,
                        sampleRate = current.sampleRateBits,
                        bitsPerSample = current.bitsPerSample,
                        channelMode = current.channelMode,
                        specific1 = current.codecSpecific1,
                        specific2 = current.codecSpecific2,
                        specific3 = current.codecSpecific3 and LHDC_LOW_LATENCY_BIT.inv(),
                        specific4 = current.codecSpecific4,
                    )
                    sleepQuietly(350L)
                }
            }
            return PolicyResult(true, RootErrorCode.OK, "音频策略已还原", readSnapshotInternal(mac))
        }

        val device = resolveRemoteDevice(mac) ?: return PolicyResult(
            success = false,
            errorCode = RootErrorCode.DEVICE_NOT_FOUND,
            message = "未找到目标蓝牙设备，保留还原快照",
            snapshotAfter = current,
        )

        var restoredAny = true
        if (!restoreParam.wasLeAudioEnabled && (current.leAudioEnabled || current.leAudioConnected)) {
            val leaResult = applyStandardLeAudio(mac, enable = false)
            restoredAny = restoredAny && leaResult.success
        }

        if (restoreParam.codecType >= 0) {
            val a2dp = acquireA2dpProxy()
            if (a2dp == null || !isDeviceConnectedInProfile(a2dp, device)) {
                return PolicyResult(
                    success = false,
                    errorCode = RootErrorCode.PROFILE_UNAVAILABLE,
                    message = "耳机当前未连接 A2DP，保留快照待下次重连自动恢复",
                    snapshotAfter = readSnapshotInternal(mac),
                )
            }
            val written = setCodecConfigPreference(
                a2dp = a2dp,
                device = device,
                codecType = restoreParam.codecType,
                sampleRate = restoreParam.sampleRate,
                bitsPerSample = restoreParam.bitsPerSample,
                channelMode = restoreParam.channelMode,
                specific1 = restoreParam.codecSpecific1,
                specific2 = restoreParam.codecSpecific2,
                specific3 = restoreParam.codecSpecific3,
                specific4 = restoreParam.codecSpecific4,
            )
            if (!written) {
                return PolicyResult(
                    success = false,
                    errorCode = RootErrorCode.REFLECTION_FAILED,
                    message = "恢复原 A2DP Codec 配置失败，保留快照",
                    snapshotAfter = readSnapshotInternal(mac),
                )
            }
            sleepQuietly(450L)
        }
        val after = readSnapshotInternal(mac)
        return PolicyResult(
            success = restoredAny,
            errorCode = if (restoredAny) RootErrorCode.OK else RootErrorCode.READBACK_MISMATCH,
            message = if (restoredAny) {
                "已按历史快照恢复音频配置 (${after.summaryLine()})"
            } else {
                "部分音频策略未能确认还原，保留快照"
            },
            snapshotAfter = after,
        )
    }

    private fun collectBluetoothDiagnosticsInternal(mac: String): String {
        val targetSuffix = mac.trim().uppercase().takeLast(8)
        return runCatching {
            // 仅允许硬编码白名单命令，严禁拼接任何外部输入
            val process = ProcessBuilder("dumpsys", "bluetooth_manager")
                .redirectErrorStream(true)
                .start()
            val lines = ArrayList<String>(120)
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                var line = reader.readLine()
                var capturingSection = false
                var sectionLines = 0
                while (line != null && lines.size < 140) {
                    val trimmed = line.trim()
                    if (trimmed.startsWith("Profile: A2dpService") ||
                        trimmed.startsWith("Profile: LeAudioService") ||
                        trimmed.startsWith("A2dpStateMachine") ||
                        trimmed.startsWith("LeAudioStateMachine")
                    ) {
                        capturingSection = true
                        sectionLines = 0
                        lines.add(trimmed)
                    } else if (capturingSection) {
                        if (trimmed.startsWith("Profile:") && !trimmed.contains("A2dp") && !trimmed.contains("LeAudio")) {
                            capturingSection = false
                        } else if (sectionLines < 45 && isInterestingDiagnosticLine(trimmed, targetSuffix)) {
                            lines.add(trimmed)
                            sectionLines++
                        }
                    } else if (targetSuffix.isNotEmpty() && trimmed.contains(targetSuffix, ignoreCase = true) &&
                        isInterestingDiagnosticLine(trimmed, targetSuffix)
                    ) {
                        lines.add(trimmed)
                    }
                    line = reader.readLine()
                }
            }
            process.waitFor(3, TimeUnit.SECONDS)
            if (lines.isEmpty()) "dumpsys bluetooth_manager 未提取到 A2DP/LE Audio 活跃片段" else lines.joinToString("\n")
        }.getOrElse { error ->
            "采集 bluetooth_manager 诊断失败: ${error.javaClass.simpleName}: ${error.message}"
        }
    }

    private fun isInterestingDiagnosticLine(line: String, macSuffix: String): Boolean {
        if (line.isEmpty()) return false
        return line.contains("ActiveDevice", ignoreCase = true) ||
            line.contains("mCurrentCodecConfig", ignoreCase = true) ||
            line.contains("CodecConfig", ignoreCase = true) ||
            line.contains("ConnectionState", ignoreCase = true) ||
            line.contains("StateMachine", ignoreCase = true) ||
            line.contains("LeAudio", ignoreCase = true) ||
            line.contains("A2dp", ignoreCase = true) ||
            (macSuffix.isNotEmpty() && line.contains(macSuffix, ignoreCase = true))
    }

    private fun detectRfcommConflictInternal(): List<String> {
        val activeConflicts = mutableListOf<String>()
        for (pkg in AppConstants.CONFLICT_PACKAGES) {
            val running = runCatching {
                val process = ProcessBuilder("pidof", pkg)
                    .redirectErrorStream(true)
                    .start()
                val output = process.inputStream.bufferedReader().use { it.readText().trim() }
                process.waitFor(2, TimeUnit.SECONDS)
                output.isNotEmpty() && output.any { it.isDigit() }
            }.getOrDefault(false)
            if (running) {
                activeConflicts += pkg
            }
        }
        return activeConflicts
    }

    private fun resolveAdapter(): BluetoothAdapter? {
        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter
    }

    private fun resolveRemoteDevice(mac: String): BluetoothDevice? =
        runCatching { resolveAdapter()?.getRemoteDevice(mac.trim().uppercase()) }.getOrNull()

    private fun acquireA2dpProxy(): BluetoothA2dp? {
        cachedA2dpProxy?.let { return it }
        val proxy = acquireProfileProxy(BluetoothProfile.A2DP) as? BluetoothA2dp
        cachedA2dpProxy = proxy
        return proxy
    }

    private fun acquireLeAudioProxy(): BluetoothProfile? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        cachedLeAudioProxy?.let { return it }
        val proxy = acquireProfileProxy(PROFILE_LE_AUDIO)
        cachedLeAudioProxy = proxy
        return proxy
    }

    private fun acquireProfileProxy(targetProfile: Int): BluetoothProfile? {
        val adapter = resolveAdapter() ?: return null
        val future = CompletableFuture<BluetoothProfile?>()
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (profile == targetProfile) {
                    future.complete(proxy)
                }
            }

            override fun onServiceDisconnected(profile: Int) {
                if (profile == BluetoothProfile.A2DP) cachedA2dpProxy = null
                if (profile == PROFILE_LE_AUDIO) cachedLeAudioProxy = null
            }
        }
        return runCatching {
            if (!adapter.getProfileProxy(this, listener, targetProfile)) return null
            future.get(1_500L, TimeUnit.MILLISECONDS)
        }.getOrNull()
    }

    private fun isDeviceConnectedInProfile(proxy: BluetoothProfile, device: BluetoothDevice): Boolean {
        val target = device.address ?: return false
        return runCatching {
            proxy.connectedDevices.any { it.address.equals(target, ignoreCase = true) }
        }.getOrDefault(false)
    }

    private fun checkStandardLeAudioSupport(device: BluetoothDevice, leProxy: BluetoothProfile?): Boolean {
        if (leProxy == null) return false
        val type = runCatching { device.type }.getOrDefault(BluetoothDevice.DEVICE_TYPE_UNKNOWN)
        if (type != BluetoothDevice.DEVICE_TYPE_LE && type != BluetoothDevice.DEVICE_TYPE_DUAL) {
            return false
        }
        val uuids = runCatching { device.uuids?.mapNotNull { it?.uuid }.orEmpty() }.getOrDefault(emptyList())
        return uuids.any { it == UUID_LE_AUDIO_ASCS || it == UUID_LE_AUDIO_HAS }
    }

    private fun readProfilePolicyEnabled(proxy: BluetoothProfile, device: BluetoothDevice): Boolean {
        val policy = runCatching {
            findMethod(proxy.javaClass, "getConnectionPolicy", BluetoothDevice::class.java)
                ?.apply { isAccessible = true }
                ?.invoke(proxy, device) as? Int
        }.getOrNull()
        if (policy != null) return policy >= CONNECTION_POLICY_ALLOWED
        return invokeBooleanMethod(proxy, "isEnabled", arrayOf(BluetoothDevice::class.java), arrayOf(device)) ?: false
    }

    private fun setProfileConnectionPolicy(proxy: BluetoothProfile, device: BluetoothDevice, policy: Int): Boolean {
        val byPolicy = runCatching {
            val method = findMethod(proxy.javaClass, "setConnectionPolicy", BluetoothDevice::class.java, Int::class.javaPrimitiveType!!)
                ?: return@runCatching false
            method.isAccessible = true
            val result = method.invoke(proxy, device, policy)
            result !is Boolean || result
        }.getOrDefault(false)
        if (byPolicy) return true
        return invokeBooleanMethod(
            proxy,
            "setEnabled",
            arrayOf(BluetoothDevice::class.java, Boolean::class.javaPrimitiveType!!),
            arrayOf(device, policy >= CONNECTION_POLICY_ALLOWED),
        ) ?: false
    }

    private fun setCodecConfigPreference(
        a2dp: BluetoothA2dp,
        device: BluetoothDevice,
        codecType: Int,
        sampleRate: Int,
        bitsPerSample: Int,
        channelMode: Int,
        specific1: Long,
        specific2: Long,
        specific3: Long,
        specific4: Long,
    ): Boolean {
        val config = buildCodecConfig(
            codecType = codecType,
            sampleRate = sampleRate,
            bitsPerSample = bitsPerSample,
            channelMode = channelMode,
            specific1 = specific1,
            specific2 = specific2,
            specific3 = specific3,
            specific4 = specific4,
        ) ?: return false
        return runCatching {
            val method = findMethod(a2dp.javaClass, "setCodecConfigPreference", BluetoothDevice::class.java, config.javaClass)
                ?: return@runCatching false
            method.isAccessible = true
            method.invoke(a2dp, device, config)
            true
        }.getOrDefault(false)
    }

    /** 兼容 Android 12–16 的 BluetoothCodecConfig 9 参（含优先级）与 8 参构造器及 Builder。 */
    private fun buildCodecConfig(
        codecType: Int,
        sampleRate: Int,
        bitsPerSample: Int,
        channelMode: Int,
        specific1: Long,
        specific2: Long,
        specific3: Long,
        specific4: Long,
    ): Any? = runCatching {
        val cfgCls = Class.forName("android.bluetooth.BluetoothCodecConfig")
        for (ctor: Constructor<*> in cfgCls.constructors) {
            val params = ctor.parameterTypes
            if (params.size == 9 && params[0] == Int::class.javaPrimitiveType) {
                return@runCatching ctor.newInstance(
                    codecType,
                    CODEC_PRIORITY_HIGHEST,
                    sampleRate,
                    bitsPerSample,
                    channelMode,
                    specific1,
                    specific2,
                    specific3,
                    specific4,
                )
            }
            if (params.size == 8 && params[0] == Int::class.javaPrimitiveType) {
                return@runCatching ctor.newInstance(
                    codecType,
                    sampleRate,
                    bitsPerSample,
                    channelMode,
                    specific1,
                    specific2,
                    specific3,
                    specific4,
                )
            }
        }
        // Android 13+ Builder 回退路径
        val builderCls = Class.forName("android.bluetooth.BluetoothCodecConfig\$Builder")
        val builder = builderCls.getDeclaredConstructor().newInstance()
        builderCls.getMethod("setCodecType", Int::class.javaPrimitiveType).invoke(builder, codecType)
        builderCls.getMethod("setCodecPriority", Int::class.javaPrimitiveType).invoke(builder, CODEC_PRIORITY_HIGHEST)
        builderCls.getMethod("setSampleRate", Int::class.javaPrimitiveType).invoke(builder, sampleRate)
        builderCls.getMethod("setBitsPerSample", Int::class.javaPrimitiveType).invoke(builder, bitsPerSample)
        builderCls.getMethod("setChannelMode", Int::class.javaPrimitiveType).invoke(builder, channelMode)
        builderCls.getMethod("setCodecSpecific1", Long::class.javaPrimitiveType).invoke(builder, specific1)
        builderCls.getMethod("setCodecSpecific2", Long::class.javaPrimitiveType).invoke(builder, specific2)
        builderCls.getMethod("setCodecSpecific3", Long::class.javaPrimitiveType).invoke(builder, specific3)
        builderCls.getMethod("setCodecSpecific4", Long::class.javaPrimitiveType).invoke(builder, specific4)
        builderCls.getMethod("build").invoke(builder)
    }.getOrNull()

    private fun invokeNoArgOrDevice(target: Any, name: String, device: BluetoothDevice): Any? {
        findMethod(target.javaClass, name, BluetoothDevice::class.java)?.let {
            it.isAccessible = true
            return it.invoke(target, device)
        }
        findMethod(target.javaClass, name)?.let {
            it.isAccessible = true
            return it.invoke(target)
        }
        return null
    }

    private fun invokeBooleanMethod(
        target: Any,
        name: String,
        paramTypes: Array<Class<*>>,
        args: Array<Any>,
    ): Boolean? = runCatching {
        val method = findMethod(target.javaClass, name, *paramTypes) ?: return@runCatching null
        method.isAccessible = true
        val out = method.invoke(target, *args)
        when (out) {
            is Boolean -> out
            else -> true
        }
    }.getOrNull()

    private fun findMethod(cls: Class<*>, name: String, vararg params: Class<*>): Method? {
        var current: Class<*>? = cls
        while (current != null) {
            runCatching { return current.getDeclaredMethod(name, *params) }
            current = current.superclass
        }
        return null
    }

    private fun readIntGetter(target: Any, methodName: String, fallback: Int): Int =
        runCatching { (target.javaClass.getMethod(methodName).invoke(target) as? Number)?.toInt() ?: fallback }
            .getOrDefault(fallback)

    private fun readLongGetter(target: Any, methodName: String, fallback: Long): Long =
        runCatching { (target.javaClass.getMethod(methodName).invoke(target) as? Number)?.toLong() ?: fallback }
            .getOrDefault(fallback)

    private fun sleepQuietly(durationMs: Long) {
        runCatching { Thread.sleep(durationMs) }
    }

    companion object {
        private const val PROFILE_LE_AUDIO = 22
        private const val CONNECTION_POLICY_FORBIDDEN = 0
        private const val CONNECTION_POLICY_ALLOWED = 100
        private const val CODEC_PRIORITY_HIGHEST = 1_000_000
        private const val LHDC_LOW_LATENCY_BIT = 1L

        // 来源：reference/MelodyCodecTweaker BluetoothLeAudioBridge.java (ASCS / HAS 标准 LE Audio UUID)
        private val UUID_LE_AUDIO_ASCS: UUID = UUID.fromString("0000184e-0000-1000-8000-00805f9b34fb")
        private val UUID_LE_AUDIO_HAS: UUID = UUID.fromString("00001854-0000-1000-8000-00805f9b34fb")
    }
}
