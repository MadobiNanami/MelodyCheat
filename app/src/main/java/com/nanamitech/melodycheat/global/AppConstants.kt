// 全局配置常量、RFCOMM UUID 优先级、策略枚举与构建信息管理。
package com.nanamitech.melodycheat.global

import com.nanamitech.melodycheat.BuildConfig
import kotlinx.serialization.Serializable

/**
 * 低延迟 Feature ID 下发策略。
 * 参考 reference/OppoPods DeviceModelRegistry：新款带 gameSoundList 机型使用 0x28，其余机型使用 0x06。
 */
@Serializable
enum class FeatureIdStrategy {
    AUTO,
    FORCE_MAIN_28,
    FORCE_LOW_LATENCY_06,
    DUAL_SEND,
}

/**
 * Root 特权蓝牙音频流协同策略。
 * 参考 reference/MelodyCodecTweaker：仅在 ROM 蓝牙栈支持时生效，纯 AOSP 栈不盲写私有 SBC 字段。
 */
@Serializable
enum class RootAudioPolicyMode(val code: Int) {
    RFCOMM_ONLY(0),
    LHDC_LL_PREFER(1),
    A2DP_LOW_BUFFER(2),
    STANDARD_LEA_SWITCH(3);

    companion object {
        /** 根据整型策略码查找对应枚举，未匹配时回退至纯 RFCOMM 模式。 */
        fun fromCode(code: Int): RootAudioPolicyMode =
            entries.firstOrNull { it.code == code } ?: RFCOMM_ONLY
    }
}

/** 应用级全局常量集合，避免散落在 Activity 或 Application 中。 */
object AppConstants {
    const val APP_NAME = "MelodyCheat"
    const val LICENSE_NAME = "GPL-3.0"
    const val ASSET_DEVICE_MODELS = "device_models_min.json"

    val VERSION_NAME: String get() = BuildConfig.VERSION_NAME
    val VERSION_CODE: Int get() = BuildConfig.VERSION_CODE
    val BUILD_TYPE: String get() = BuildConfig.BUILD_TYPE

    /**
     * 欧加系耳机 RFCOMM SPP UUID 探测优先级。
     * 来源：reference/OppoPods/app/src/main/assets/device_models.json（141 款机型统计）。
     */
    const val UUID_OPPO_MODERN = "0000079A-D102-11E1-9B23-00025B00A5A5"
    const val UUID_OPPO_LEGACY = "00001107-D102-11E1-9B23-00025B00A5A5"
    const val UUID_STANDARD_SPP = "00001101-0000-1000-8000-00805F9B34FB"

    val RFCOMM_PROBE_UUIDS: List<String> = listOf(
        UUID_OPPO_MODERN,
        UUID_OPPO_LEGACY,
        UUID_STANDARD_SPP,
    )

    /** 已知会抢占 0000079A RFCOMM 通道的系统或官方包名白名单。 */
    val CONFLICT_PACKAGES: List<String> = listOf(
        "com.heytap.headset",
        "com.oplus.melody",
    )

    // 会话协议时序与重连参数
    const val HANDSHAKE_INITIAL_DELAY_MS = 250L
    const val HANDSHAKE_STEP_DELAY_MS = 50L
    const val HANDSHAKE_RESPONSE_TIMEOUT_MS = 1_200L
    const val ACK_TIMEOUT_MS = 1_500L
    const val VERIFY_READBACK_DELAY_MS = 300L
    const val VERIFY_WAIT_TIMEOUT_MS = 1_200L
    const val AUTO_ENABLE_MAX_ATTEMPTS = 3
    const val CONNECT_BROADCAST_DEBOUNCE_MS = 4_000L
    const val RECONNECT_BASE_DELAY_MS = 3_000L
    const val RECONNECT_MAX_DELAY_MS = 60_000L
    const val ROOT_BIND_TIMEOUT_MS = 4_000L

    // 前台服务通知通道与广播 Action
    const val NOTIFICATION_CHANNEL_ID = "melodycheat_session"
    const val NOTIFICATION_ID = 1001
    const val ACTION_SERVICE_TOGGLE_LOW_LATENCY = "com.nanamitech.melodycheat.action.TOGGLE_LOW_LATENCY"
    const val ACTION_SERVICE_CONNECT_DEVICE = "com.nanamitech.melodycheat.action.CONNECT_DEVICE"
    const val ACTION_SERVICE_DISCONNECT = "com.nanamitech.melodycheat.action.DISCONNECT"
    const val EXTRA_DEVICE_MAC = "extra_device_mac"
    const val EXTRA_AUTO_TRIGGER = "extra_auto_trigger"

    /** 将完整蓝牙 UUID 格式化为 4 位简码，便于状态卡片紧凑展示。 */
    fun shortUuidLabel(uuid: String?): String {
        if (uuid.isNullOrBlank()) return "--"
        val normalized = uuid.uppercase()
        return if (normalized.length >= 8 && normalized.startsWith("0000")) {
            normalized.substring(4, 8)
        } else {
            normalized.take(8)
        }
    }
}
