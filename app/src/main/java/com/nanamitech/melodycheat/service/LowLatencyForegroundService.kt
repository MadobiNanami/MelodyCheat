// 前台保活服务，维持 RFCOMM 会话、响应连接自动触发并提供通知栏低延迟快捷切换。
package com.nanamitech.melodycheat.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.nanamitech.melodycheat.MainActivity
import com.nanamitech.melodycheat.MelodyCheatApp
import com.nanamitech.melodycheat.R
import com.nanamitech.melodycheat.bluetooth.SessionPhase
import com.nanamitech.melodycheat.bluetooth.SessionState
import com.nanamitech.melodycheat.global.AppConstants
import com.nanamitech.melodycheat.postLog.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * 受管耳机连接期间按需运行的前台服务。
 * 展示低优先级常驻通知（耳机名、低延迟开关、电量摘要与通知栏一键切换按钮），物理断开后自动退出。
 */
class LowLatencyForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var observerJob: Job? = null
    private val pendingConnectJobs = AtomicInteger(0)

    @Volatile
    private var hasEnteredActivePhase = false

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        startStateObserver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val repository = MelodyCheatApp.repositoryOf(this)
        val initialNotification = buildNotification(
            state = repository.sessionState.value,
            showQuickToggle = true,
        )
        startForegroundCompat(initialNotification)

        when (intent?.action) {
            AppConstants.ACTION_SERVICE_TOGGLE_LOW_LATENCY -> {
                scope.launch {
                    val current = repository.sessionState.value.lowLatencyEnabled == true
                    repository.toggleLowLatency(!current)
                }
            }
            AppConstants.ACTION_SERVICE_CONNECT_DEVICE -> {
                val mac = intent.getStringExtra(AppConstants.EXTRA_DEVICE_MAC)
                val autoTrigger = intent.getBooleanExtra(AppConstants.EXTRA_AUTO_TRIGGER, false)
                if (!mac.isNullOrBlank()) {
                    pendingConnectJobs.incrementAndGet()
                    scope.launch {
                        try {
                            val device = repository.discovery.refreshDevices()
                                .firstOrNull { it.mac.equals(mac, ignoreCase = true) }
                            repository.connectDevice(
                                mac = mac,
                                deviceName = device?.name ?: mac,
                                preferredUuid = device?.preferredUuid,
                                autoTriggerLowLatency = autoTrigger,
                                skipIfActive = true,
                            )
                        } finally {
                            if (pendingConnectJobs.decrementAndGet() == 0 &&
                                repository.sessionState.value.phase == SessionPhase.IDLE
                            ) {
                                AppLogger.d(TAG, "连接任务结束且会话仍为空闲，停止前台保活服务")
                                stopForeground(STOP_FOREGROUND_REMOVE)
                                stopSelf()
                            }
                        }
                    }
                }
            }
            AppConstants.ACTION_SERVICE_DISCONNECT -> {
                scope.launch {
                    repository.disconnectAndRestore()
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        observerJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun startStateObserver() {
        val repository = MelodyCheatApp.repositoryOf(this)
        observerJob?.cancel()
        observerJob = scope.launch {
            combine(
                repository.sessionState,
                repository.preferences.globalSettings,
            ) { state, settings -> state to settings }.collect { (state, settings) ->
                if (state.phase != SessionPhase.IDLE) {
                    hasEnteredActivePhase = true
                } else if (hasEnteredActivePhase && pendingConnectJobs.get() == 0) {
                    AppLogger.d(TAG, "会话已回到空闲，停止前台保活服务")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@collect
                }
                val manager = getSystemService(NotificationManager::class.java)
                manager?.notify(
                    AppConstants.NOTIFICATION_ID,
                    buildNotification(state, settings.notificationQuickToggleEnabled),
                )
            }
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                startForeground(
                    AppConstants.NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
            }.onFailure { error ->
                AppLogger.w(TAG, "以 CONNECTED_DEVICE 类型启动前台服务失败，尝试默认启动", error)
                runCatching { startForeground(AppConstants.NOTIFICATION_ID, notification) }
            }
        } else {
            startForeground(AppConstants.NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(AppConstants.NOTIFICATION_CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            AppConstants.NOTIFICATION_CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(state: SessionState, showQuickToggle: Boolean): Notification {
        val deviceTitle = state.matchedModel?.name ?: state.deviceName ?: getString(R.string.app_name)
        val modeText = when (state.lowLatencyEnabled) {
            true -> getString(R.string.status_low_latency_on)
            false -> getString(R.string.status_low_latency_off)
            null -> getString(R.string.status_connecting)
        }
        val batteryParts = buildList {
            state.battery.left?.let { add("L ${it.level}%") }
            state.battery.right?.let { add("R ${it.level}%") }
            state.battery.case?.let { add("C ${it.level}%") }
        }
        val contentText = if (batteryParts.isNotEmpty()) {
            "$modeText · ${batteryParts.joinToString(" ")}"
        } else {
            modeText
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val builder = NotificationCompat.Builder(this, AppConstants.NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_low_latency)
            .setContentTitle(deviceTitle)
            .setContentText(contentText)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)

        if (showQuickToggle && state.phase == SessionPhase.READY) {
            val toggleIntent = PendingIntent.getService(
                this,
                1,
                Intent(this, LowLatencyForegroundService::class.java)
                    .setAction(AppConstants.ACTION_SERVICE_TOGGLE_LOW_LATENCY),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val actionLabel = if (state.lowLatencyEnabled == true) {
                getString(R.string.notification_action_turn_off)
            } else {
                getString(R.string.notification_action_turn_on)
            }
            builder.addAction(R.drawable.ic_tile_low_latency, actionLabel, toggleIntent)
        }
        return builder.build()
    }

    companion object {
        private const val TAG = "FgService"

        /** 启动或刷新前台保活服务。 */
        fun startOrUpdate(context: Context) {
            val intent = Intent(context.applicationContext, LowLatencyForegroundService::class.java)
            runCatching { context.applicationContext.startForegroundService(intent) }
                .onFailure { AppLogger.w(TAG, "启动前台服务失败", it) }
        }

        /** 请求前台服务连接指定耳机并在需要时自动开启低延迟。 */
        fun startForDeviceConnect(context: Context, mac: String, autoTrigger: Boolean) {
            val intent = Intent(context.applicationContext, LowLatencyForegroundService::class.java)
                .setAction(AppConstants.ACTION_SERVICE_CONNECT_DEVICE)
                .putExtra(AppConstants.EXTRA_DEVICE_MAC, mac)
                .putExtra(AppConstants.EXTRA_AUTO_TRIGGER, autoTrigger)
            runCatching { context.applicationContext.startForegroundService(intent) }
                .onFailure { AppLogger.w(TAG, "启动连接自动触发前台服务失败", it) }
        }

        /** 停止前台保活服务。 */
        fun stop(context: Context) {
            context.applicationContext.stopService(
                Intent(context.applicationContext, LowLatencyForegroundService::class.java),
            )
        }
    }
}
