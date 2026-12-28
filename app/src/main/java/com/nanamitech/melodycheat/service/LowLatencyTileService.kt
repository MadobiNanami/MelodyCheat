// 系统下拉快捷设置磁贴（Quick Settings Tile），支持无需打开 App 一键切换低延迟模式。
package com.nanamitech.melodycheat.service

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.nanamitech.melodycheat.MelodyCheatApp
import com.nanamitech.melodycheat.R
import com.nanamitech.melodycheat.bluetooth.SessionPhase
import com.nanamitech.melodycheat.postLog.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 下拉控制中心快捷磁贴服务。
 * 实时显示已连接耳机名及低延迟状态（已开启 / 已关闭 / 未连接），点击即可切换。
 */
class LowLatencyTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartListening() {
        super.onStartListening()
        refreshTileState()
    }

    override fun onClick() {
        super.onClick()
        val repository = MelodyCheatApp.repositoryOf(this)
        scope.launch {
            val state = repository.sessionState.value
            if (state.phase == SessionPhase.READY) {
                val target = state.lowLatencyEnabled != true
                AppLogger.i(TAG, "磁贴点击切换低延迟 -> $target")
                repository.toggleLowLatency(target)
            } else {
                AppLogger.i(TAG, "磁贴点击时未建链，尝试自动探测并连接已连接耳机")
                repository.refreshDevicesAndAutoConnect(forceAutoConnect = true)
                if (repository.sessionState.value.phase == SessionPhase.READY) {
                    val target = repository.sessionState.value.lowLatencyEnabled != true
                    repository.toggleLowLatency(target)
                }
            }
            refreshTileState()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun refreshTileState() {
        val tile = qsTile ?: return
        val repository = MelodyCheatApp.repositoryOf(this)
        val state = repository.sessionState.value
        val deviceTitle = state.matchedModel?.name ?: state.deviceName

        tile.label = getString(R.string.tile_label_low_latency)
        when {
            state.phase == SessionPhase.READY -> {
                val enabled = state.lowLatencyEnabled == true
                tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                val statusWord = if (enabled) {
                    getString(R.string.tile_state_on)
                } else {
                    getString(R.string.tile_state_off)
                }
                tile.subtitle = if (!deviceTitle.isNullOrBlank()) "$deviceTitle · $statusWord" else statusWord
            }
            state.phase == SessionPhase.CONNECTING || state.phase == SessionPhase.HANDSHAKING -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.status_connecting)
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.tile_state_disconnected)
            }
        }
        tile.updateTile()
    }

    companion object {
        private const val TAG = "QsTile"

        /** 主动通知系统刷新快捷磁贴状态。 */
        fun requestTileUpdate(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, LowLatencyTileService::class.java),
                )
            }
        }
    }
}
