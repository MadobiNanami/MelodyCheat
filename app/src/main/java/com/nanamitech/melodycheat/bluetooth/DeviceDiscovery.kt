// 蓝牙音频设备发现器，枚举当前已连接音频设备与系统已配对设备并关联机型能力表。
package com.nanamitech.melodycheat.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.nanamitech.melodycheat.global.AppConstants
import com.nanamitech.melodycheat.postLog.AppLogger
import com.nanamitech.melodycheat.protocol.DeviceModelRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** 发现到的候选蓝牙设备摘要，用于控制页自动识别与设备选择弹窗展示。 */
data class DiscoveredBluetoothDevice(
    val mac: String,
    val name: String,
    val isConnected: Boolean,
    val isAudioDevice: Boolean,
    val matchedModelName: String? = null,
    val preferredUuid: String? = null,
    val hasOppoSdpUuid: Boolean = false,
) {
    /** 是否高度疑似欧加系（OPPO / OnePlus / realme）受控耳机。 */
    val isLikelyOppoPod: Boolean
        get() = matchedModelName != null || hasOppoSdpUuid ||
            name.contains("oppo", ignoreCase = true) ||
            name.contains("enco", ignoreCase = true) ||
            name.contains("oneplus", ignoreCase = true) ||
            name.contains("buds", ignoreCase = true) ||
            name.contains("realme", ignoreCase = true)
}

/**
 * 封装系统蓝牙已连接音频设备与已配对设备的枚举逻辑。
 */
class DeviceDiscovery(
    private val context: Context,
    private val modelRegistry: DeviceModelRegistry,
) {
    private val appContext = context.applicationContext
    private val _devices = MutableStateFlow<List<DiscoveredBluetoothDevice>>(emptyList())

    /** 已发现的蓝牙设备列表（已连接欧加系设备排在最前）。 */
    val devices: StateFlow<List<DiscoveredBluetoothDevice>> = _devices.asStateFlow()

    /** 检查是否已授予 BLUETOOTH_CONNECT 运行时权限。 */
    fun hasConnectPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    /** 检查本地蓝牙适配器是否已开启。 */
    fun isBluetoothEnabled(): Boolean = resolveAdapter()?.isEnabled == true

    /** 根据 MAC 地址获取系统 BluetoothDevice 引用。 */
    @SuppressLint("MissingPermission")
    fun findRemoteDevice(mac: String): BluetoothDevice? {
        if (!hasConnectPermission()) return null
        val adapter = resolveAdapter() ?: return null
        return runCatching { adapter.getRemoteDevice(mac.trim().uppercase()) }.getOrNull()
    }

    /**
     * 刷新已连接音频设备与已配对设备列表。
     * 同时查询 A2DP、HEADSET 以及（API 33+）LE_AUDIO Profile，并补充 ACL 连接状态检测。
     */
    @SuppressLint("MissingPermission")
    suspend fun refreshDevices(): List<DiscoveredBluetoothDevice> = withContext(Dispatchers.IO) {
        if (!hasConnectPermission()) {
            AppLogger.w(TAG, "缺少 BLUETOOTH_CONNECT 权限，跳过设备枚举")
            _devices.value = emptyList()
            return@withContext emptyList()
        }
        val adapter = resolveAdapter()
        if (adapter == null || !adapter.isEnabled) {
            AppLogger.w(TAG, "蓝牙未开启或适配器不可用")
            _devices.value = emptyList()
            return@withContext emptyList()
        }

        val connectedMacs = LinkedHashSet<String>()
        val profilesToQuery = buildList {
            add(BluetoothProfile.A2DP)
            add(BluetoothProfile.HEADSET)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(BluetoothProfile.LE_AUDIO)
            }
        }
        for (profile in profilesToQuery) {
            queryConnectedMacsForProfile(adapter, profile).forEach(connectedMacs::add)
        }

        val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrDefault(emptySet())
        val mapped = bonded.mapNotNull { device ->
            val mac = device.address?.uppercase() ?: return@mapNotNull null
            val displayName = resolveDeviceName(device)
            val isConnected = mac in connectedMacs || isAclConnectedReflect(device)
            val isAudio = isAudioBluetoothDevice(device) || mac in connectedMacs
            val sdpUuids = runCatching {
                device.uuids?.mapNotNull { it?.uuid?.toString()?.uppercase() }.orEmpty()
            }.getOrDefault(emptyList())
            val hasOppoSdp = sdpUuids.any { sdp ->
                sdp == AppConstants.UUID_OPPO_MODERN || sdp == AppConstants.UUID_OPPO_LEGACY
            }
            val model = modelRegistry.byDeviceName(displayName)
            val preferredUuid = model?.uuid
                ?: sdpUuids.firstOrNull { it in AppConstants.RFCOMM_PROBE_UUIDS }
            DiscoveredBluetoothDevice(
                mac = mac,
                name = displayName,
                isConnected = isConnected,
                isAudioDevice = isAudio,
                matchedModelName = model?.name,
                preferredUuid = preferredUuid,
                hasOppoSdpUuid = hasOppoSdp,
            )
        }.sortedWith(
            compareByDescending<DiscoveredBluetoothDevice> { it.isConnected }
                .thenByDescending { it.isLikelyOppoPod }
                .thenByDescending { it.isAudioDevice }
                .thenBy { it.name.lowercase() },
        )

        _devices.value = mapped
        AppLogger.d(TAG, "刷新设备完成：共 ${mapped.size} 台已配对，${mapped.count { it.isConnected }} 台已连接")
        mapped
    }

    /** 从当前已连接设备中挑选最适合自动连接的目标耳机。 */
    fun pickBestConnectedDevice(
        candidates: List<DiscoveredBluetoothDevice>,
        lastSelectedMac: String?,
    ): DiscoveredBluetoothDevice? {
        val connected = candidates.filter { it.isConnected }
        if (connected.isEmpty()) return null
        if (!lastSelectedMac.isNullOrBlank()) {
            connected.firstOrNull { it.mac.equals(lastSelectedMac, ignoreCase = true) }?.let { return it }
        }
        return connected.firstOrNull { it.isLikelyOppoPod }
            ?: connected.firstOrNull { it.isAudioDevice }
            ?: connected.firstOrNull()
    }

    private fun resolveAdapter(): BluetoothAdapter? {
        val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter
    }

    @SuppressLint("MissingPermission")
    private suspend fun queryConnectedMacsForProfile(
        adapter: BluetoothAdapter,
        profile: Int,
    ): Set<String> = withTimeoutOrNull(800L) {
        suspendCancellableCoroutine { continuation ->
            var resumed = false
            val listener = object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(p: Int, proxy: BluetoothProfile) {
                    val macs = runCatching {
                        proxy.connectedDevices.mapNotNull { it.address?.uppercase() }.toSet()
                    }.getOrDefault(emptySet())
                    runCatching { adapter.closeProfileProxy(p, proxy) }
                    if (!resumed && continuation.isActive) {
                        resumed = true
                        continuation.resume(macs)
                    }
                }

                override fun onServiceDisconnected(p: Int) = Unit
            }
            val requested = runCatching { adapter.getProfileProxy(appContext, listener, profile) }.getOrDefault(false)
            if (!requested && !resumed && continuation.isActive) {
                resumed = true
                continuation.resume(emptySet())
            }
        }
    }.orEmpty()

    @SuppressLint("MissingPermission")
    private fun resolveDeviceName(device: BluetoothDevice): String {
        val alias = runCatching { device.alias }.getOrNull()?.takeIf { it.isNotBlank() }
        val name = runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() }
        return alias ?: name ?: device.address
    }

    @SuppressLint("MissingPermission")
    private fun isAudioBluetoothDevice(device: BluetoothDevice): Boolean {
        val major = runCatching { device.bluetoothClass?.majorDeviceClass }.getOrNull()
        return major == BluetoothClass.Device.Major.AUDIO_VIDEO
    }

    private fun isAclConnectedReflect(device: BluetoothDevice): Boolean =
        runCatching {
            val method = device.javaClass.getMethod("isConnected")
            method.invoke(device) as? Boolean ?: false
        }.getOrDefault(false)

    companion object {
        private const val TAG = "Discovery"
    }
}
