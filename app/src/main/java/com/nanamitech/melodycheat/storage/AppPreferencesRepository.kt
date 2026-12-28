// 基于 Jetpack DataStore 的全局配置与按 MAC 隔离的设备记忆持久化仓库。
package com.nanamitech.melodycheat.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.nanamitech.melodycheat.global.FeatureIdStrategy
import com.nanamitech.melodycheat.global.RootAudioPolicyMode
import com.nanamitech.melodycheat.postLog.AppLogger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.IOException

private val Context.melodyCheatDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "melody_cheat_preferences",
)

/** 应用全局设置项模型。 */
data class GlobalSettings(
    val rootEnabled: Boolean = true,
    val autoBindRootOnStart: Boolean = true,
    val keepAliveEnabled: Boolean = false,
    val autoReconnectEnabled: Boolean = true,
    val notificationQuickToggleEnabled: Boolean = true,
    val lastSelectedDeviceMac: String? = null,
)

/** 按蓝牙 MAC 地址隔离保存的单设备记忆配置。 */
@Serializable
data class DeviceMemoryConfig(
    val mac: String,
    val displayName: String = "",
    val cachedUuid: String? = null,
    val cachedProductId: String? = null,
    val cachedModelName: String? = null,
    val autoEnableLowLatency: Boolean = false,
    val featureIdStrategy: FeatureIdStrategy = FeatureIdStrategy.AUTO,
    val rootPolicyMode: RootAudioPolicyMode = RootAudioPolicyMode.RFCOMM_ONLY,
    val preferredLowBufferCodecType: Int = 1,
)

/** 开启 Root 音频流策略前保存的 A2DP / LE Audio 原始快照，用于退出低延迟后精确还原。 */
@Serializable
data class AudioRestoreSnapshot(
    val mac: String,
    val codecType: Int,
    val sampleRate: Int,
    val bitsPerSample: Int,
    val channelMode: Int,
    val codecSpecific1: Long,
    val codecSpecific2: Long,
    val codecSpecific3: Long,
    val codecSpecific4: Long,
    val wasLeAudioEnabled: Boolean = false,
    val savedAtMs: Long = 0L,
)

/**
 * 本地持久化唯一入口（DataStore）。
 * 除本仓库外，工程其他位置禁止直接读写偏好文件。
 */
class AppPreferencesRepository(
    private val dataStore: DataStore<Preferences>,
) {
    constructor(context: Context) : this(context.applicationContext.melodyCheatDataStore)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val deviceMapSerializer = MapSerializer(String.serializer(), DeviceMemoryConfig.serializer())
    private val snapshotMapSerializer = MapSerializer(String.serializer(), AudioRestoreSnapshot.serializer())

    private val safePrefs: Flow<Preferences> = dataStore.data.catch { error ->
        if (error is IOException) {
            AppLogger.e(TAG, "读取 DataStore 失败，回退默认值", error)
            emit(emptyPreferences())
        } else {
            throw error
        }
    }

    /** 实时监听全局配置变化。 */
    val globalSettings: Flow<GlobalSettings> = safePrefs.map { prefs ->
        GlobalSettings(
            rootEnabled = prefs[KEY_ROOT_ENABLED] ?: true,
            autoBindRootOnStart = prefs[KEY_AUTO_BIND_ROOT] ?: true,
            keepAliveEnabled = prefs[KEY_KEEP_ALIVE] ?: false,
            autoReconnectEnabled = prefs[KEY_AUTO_RECONNECT] ?: true,
            notificationQuickToggleEnabled = prefs[KEY_NOTIFICATION_QUICK_TOGGLE] ?: true,
            lastSelectedDeviceMac = prefs[KEY_LAST_DEVICE_MAC],
        )
    }

    /** 实时监听全部按 MAC 隔离的设备记忆配置。 */
    val deviceConfigs: Flow<Map<String, DeviceMemoryConfig>> = safePrefs.map { prefs ->
        decodeMap(prefs[KEY_DEVICE_CONFIGS_JSON], deviceMapSerializer)
    }

    /** 实时监听全部待还原的 A2DP / LE Audio 音频快照。 */
    val restoreSnapshots: Flow<Map<String, AudioRestoreSnapshot>> = safePrefs.map { prefs ->
        decodeMap(prefs[KEY_RESTORE_SNAPSHOTS_JSON], snapshotMapSerializer)
    }

    /** 读取当前全局配置一次性快照。 */
    suspend fun getGlobalSettingsSnapshot(): GlobalSettings = globalSettings.first()

    /** 更新全局配置，通过 transform 返回修改后的配置对象。 */
    suspend fun updateGlobalSettings(transform: (GlobalSettings) -> GlobalSettings) {
        dataStore.edit { prefs ->
            val current = GlobalSettings(
                rootEnabled = prefs[KEY_ROOT_ENABLED] ?: true,
                autoBindRootOnStart = prefs[KEY_AUTO_BIND_ROOT] ?: true,
                keepAliveEnabled = prefs[KEY_KEEP_ALIVE] ?: false,
                autoReconnectEnabled = prefs[KEY_AUTO_RECONNECT] ?: true,
                notificationQuickToggleEnabled = prefs[KEY_NOTIFICATION_QUICK_TOGGLE] ?: true,
                lastSelectedDeviceMac = prefs[KEY_LAST_DEVICE_MAC],
            )
            val updated = transform(current)
            prefs[KEY_ROOT_ENABLED] = updated.rootEnabled
            prefs[KEY_AUTO_BIND_ROOT] = updated.autoBindRootOnStart
            prefs[KEY_KEEP_ALIVE] = updated.keepAliveEnabled
            prefs[KEY_AUTO_RECONNECT] = updated.autoReconnectEnabled
            prefs[KEY_NOTIFICATION_QUICK_TOGGLE] = updated.notificationQuickToggleEnabled
            if (updated.lastSelectedDeviceMac != null) {
                prefs[KEY_LAST_DEVICE_MAC] = normalizeMac(updated.lastSelectedDeviceMac)
            } else {
                prefs.remove(KEY_LAST_DEVICE_MAC)
            }
        }
    }

    /** 获取指定 MAC 的设备记忆配置，不存在时返回默认配置。 */
    suspend fun getDeviceConfig(mac: String): DeviceMemoryConfig {
        val key = normalizeMac(mac)
        return deviceConfigs.first()[key] ?: DeviceMemoryConfig(mac = key)
    }

    /** 新增或更新指定 MAC 的设备记忆配置。 */
    suspend fun updateDeviceConfig(mac: String, transform: (DeviceMemoryConfig) -> DeviceMemoryConfig) {
        val key = normalizeMac(mac)
        dataStore.edit { prefs ->
            val map = decodeMap(prefs[KEY_DEVICE_CONFIGS_JSON], deviceMapSerializer).toMutableMap()
            val current = map[key] ?: DeviceMemoryConfig(mac = key)
            map[key] = transform(current).copy(mac = key)
            prefs[KEY_DEVICE_CONFIGS_JSON] = json.encodeToString(deviceMapSerializer, map)
        }
    }

    /** 删除指定 MAC 的设备记忆配置与关联还原快照。 */
    suspend fun removeDeviceMemory(mac: String) {
        val key = normalizeMac(mac)
        dataStore.edit { prefs ->
            val configs = decodeMap(prefs[KEY_DEVICE_CONFIGS_JSON], deviceMapSerializer).toMutableMap()
            configs.remove(key)
            prefs[KEY_DEVICE_CONFIGS_JSON] = json.encodeToString(deviceMapSerializer, configs)

            val snapshots = decodeMap(prefs[KEY_RESTORE_SNAPSHOTS_JSON], snapshotMapSerializer).toMutableMap()
            snapshots.remove(key)
            prefs[KEY_RESTORE_SNAPSHOTS_JSON] = json.encodeToString(snapshotMapSerializer, snapshots)

            if (prefs[KEY_LAST_DEVICE_MAC]?.equals(key, ignoreCase = true) == true) {
                prefs.remove(KEY_LAST_DEVICE_MAC)
            }
        }
    }

    /** 清除全部已保存的设备记忆与 A2DP 还原快照。 */
    suspend fun clearAllDeviceMemories() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_DEVICE_CONFIGS_JSON)
            prefs.remove(KEY_RESTORE_SNAPSHOTS_JSON)
            prefs.remove(KEY_LAST_DEVICE_MAC)
        }
    }

    /** 保存某设备的 A2DP / LE Audio 原始策略快照，仅在尚未存在快照时写入以免覆盖原始值。 */
    suspend fun saveRestoreSnapshotIfAbsent(snapshot: AudioRestoreSnapshot) {
        val key = normalizeMac(snapshot.mac)
        dataStore.edit { prefs ->
            val map = decodeMap(prefs[KEY_RESTORE_SNAPSHOTS_JSON], snapshotMapSerializer).toMutableMap()
            if (!map.containsKey(key)) {
                map[key] = snapshot.copy(mac = key)
                prefs[KEY_RESTORE_SNAPSHOTS_JSON] = json.encodeToString(snapshotMapSerializer, map)
            }
        }
    }

    /** 读取某设备保存的 A2DP / LE Audio 还原快照。 */
    suspend fun getRestoreSnapshot(mac: String): AudioRestoreSnapshot? {
        val key = normalizeMac(mac)
        return restoreSnapshots.first()[key]
    }

    /** 移除某设备已消费的还原快照。 */
    suspend fun clearRestoreSnapshot(mac: String) {
        val key = normalizeMac(mac)
        dataStore.edit { prefs ->
            val map = decodeMap(prefs[KEY_RESTORE_SNAPSHOTS_JSON], snapshotMapSerializer).toMutableMap()
            if (map.remove(key) != null) {
                prefs[KEY_RESTORE_SNAPSHOTS_JSON] = json.encodeToString(snapshotMapSerializer, map)
            }
        }
    }

    private fun <T> decodeMap(
        raw: String?,
        serializer: kotlinx.serialization.KSerializer<Map<String, T>>,
    ): Map<String, T> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching { json.decodeFromString(serializer, raw) }
            .onFailure { AppLogger.w(TAG, "解析持久化 JSON 失败，已忽略损坏项", it) }
            .getOrDefault(emptyMap())
    }

    companion object {
        private const val TAG = "Storage"
        private val KEY_ROOT_ENABLED = booleanPreferencesKey("root_enabled")
        private val KEY_AUTO_BIND_ROOT = booleanPreferencesKey("auto_bind_root")
        private val KEY_KEEP_ALIVE = booleanPreferencesKey("keep_alive")
        private val KEY_AUTO_RECONNECT = booleanPreferencesKey("auto_reconnect")
        private val KEY_NOTIFICATION_QUICK_TOGGLE = booleanPreferencesKey("notification_quick_toggle")
        private val KEY_LAST_DEVICE_MAC = stringPreferencesKey("last_device_mac")
        private val KEY_DEVICE_CONFIGS_JSON = stringPreferencesKey("device_configs_json")
        private val KEY_RESTORE_SNAPSHOTS_JSON = stringPreferencesKey("restore_snapshots_json")

        /** 统一蓝牙 MAC 键格式为大写。 */
        fun normalizeMac(mac: String): String = mac.trim().uppercase()
    }
}
