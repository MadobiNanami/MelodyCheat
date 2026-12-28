// 系统蓝牙连接/断开广播接收器，触发受管耳机自动建链低延迟与物理断开清理。
package com.nanamitech.melodycheat.service

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.nanamitech.melodycheat.MelodyCheatApp
import com.nanamitech.melodycheat.bluetooth.SessionPhase
import com.nanamitech.melodycheat.global.AppConstants
import com.nanamitech.melodycheat.postLog.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * 监听 A2DP / HFP Profile 状态变化及经典蓝牙 ACL 连接/断开事件。
 * 当连接设备位于用户「自动开启低延迟」列表中时，拉起前台服务执行握手并重试开启低延迟。
 */
class BluetoothConnectionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val device = extractBluetoothDevice(intent) ?: return
        val mac = device.address?.uppercase() ?: return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val repository = MelodyCheatApp.repositoryOf(context)
                when (action) {
                    BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
                    BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
                    -> {
                        val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                        if (state == BluetoothProfile.STATE_CONNECTED) {
                            handleConnectedEvent(context, mac)
                        }
                    }
                    BluetoothDevice.ACTION_ACL_CONNECTED -> {
                        handleConnectedEvent(context, mac)
                    }
                    BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                        recentConnectAtMs.remove(mac)
                        repository.handlePhysicalDisconnect(mac)
                    }
                }
            } catch (error: Exception) {
                AppLogger.w(TAG, "处理蓝牙系统广播异常 action=$action", error)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun handleConnectedEvent(context: Context, mac: String) {
        val repository = MelodyCheatApp.repositoryOf(context)
        val currentSession = repository.sessionState.value
        val alreadyActiveForMac = currentSession.deviceMac?.equals(mac, ignoreCase = true) == true &&
            currentSession.phase in setOf(SessionPhase.CONNECTING, SessionPhase.HANDSHAKING, SessionPhase.READY)
        if (alreadyActiveForMac) {
            AppLogger.d(TAG, "跳过重复连接广播（目标设备会话已活跃）: $mac")
            return
        }
        val now = SystemClock.elapsedRealtime()
        val previous = recentConnectAtMs.put(mac, now)
        if (previous != null && now - previous < AppConstants.CONNECT_BROADCAST_DEBOUNCE_MS) {
            AppLogger.d(TAG, "跳过防抖窗口内的重复连接广播: $mac")
            return
        }

        val config = repository.preferences.getDeviceConfig(mac)
        val settings = repository.preferences.getGlobalSettingsSnapshot()
        if (config.autoEnableLowLatency) {
            AppLogger.i(TAG, "检测到配置自动开启低延迟的耳机连接: $mac")
            LowLatencyForegroundService.startForDeviceConnect(context, mac, autoTrigger = true)
        } else if (settings.keepAliveEnabled && config.cachedUuid != null) {
            AppLogger.i(TAG, "检测到受管耳机连接并启用了后台保活: $mac")
            LowLatencyForegroundService.startForDeviceConnect(context, mac, autoTrigger = false)
        } else {
            repository.discovery.refreshDevices()
            LowLatencyTileService.requestTileUpdate(context)
        }
    }

    @Suppress("DEPRECATION")
    private fun extractBluetoothDevice(intent: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

    companion object {
        private const val TAG = "BtReceiver"
        private val recentConnectAtMs = ConcurrentHashMap<String, Long>()
    }
}
