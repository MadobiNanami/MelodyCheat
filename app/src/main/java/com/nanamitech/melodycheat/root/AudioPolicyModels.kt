// Root 特权服务与主进程共享的 Parcelable 音频快照、策略结果及编解码标签格式化模型。
package com.nanamitech.melodycheat.root

import android.os.Parcel
import android.os.Parcelable

/** 当前音频路由类型常量。 */
object AudioRouteType {
    const val NONE = 0
    const val A2DP = 1
    const val LE_AUDIO = 2
}

/** Root 服务结构化错误码常量。 */
object RootErrorCode {
    const val OK = 0
    const val ROOT_UNAVAILABLE = 1
    const val SERVICE_NOT_BOUND = 2
    const val ADAPTER_UNAVAILABLE = 3
    const val DEVICE_NOT_FOUND = 4
    const val PROFILE_UNAVAILABLE = 5
    const val REFLECTION_FAILED = 6
    const val UNSUPPORTED_CODEC_OR_STACK = 7
    const val READBACK_MISMATCH = 8
    const val REMOTE_EXCEPTION = 9
}

/**
 * 手机侧当前蓝牙音频流实时快照（跨进程 Parcelable）。
 */
data class AudioStreamSnapshot(
    val mac: String = "",
    val routeType: Int = AudioRouteType.NONE,
    val activeCodecType: Int = -1,
    val activeCodecName: String = "N/A",
    val sampleRateBits: Int = 0,
    val sampleRateLabel: String = "--",
    val bitsPerSample: Int = 0,
    val bitsPerSampleLabel: String = "--",
    val channelMode: Int = 0,
    val channelModeLabel: String = "--",
    val codecSpecific1: Long = 0L,
    val codecSpecific2: Long = 0L,
    val codecSpecific3: Long = 0L,
    val codecSpecific4: Long = 0L,
    val selectableCodecTypes: IntArray = intArrayOf(),
    val selectableCodecLabels: Array<String> = emptyArray(),
    val leAudioSupported: Boolean = false,
    val leAudioEnabled: Boolean = false,
    val leAudioConnected: Boolean = false,
    val lhdcLowLatencyActive: Boolean = false,
    val errorCode: Int = RootErrorCode.OK,
    val errorMessage: String = "",
) : Parcelable {

    /** 路由可读短标签。 */
    fun routeLabel(): String = when (routeType) {
        AudioRouteType.LE_AUDIO -> "LE Audio (LC3)"
        AudioRouteType.A2DP -> "A2DP"
        else -> "NONE"
    }

    /** 面向主页卡片的单行摘要，如 "LHDC · 96 kHz · 24-bit · A2DP"。 */
    fun summaryLine(): String = when (routeType) {
        AudioRouteType.LE_AUDIO -> "LC3 · LE Audio"
        AudioRouteType.A2DP -> buildList {
            add(activeCodecName)
            if (sampleRateLabel != "--") add(sampleRateLabel)
            if (bitsPerSampleLabel != "--") add(bitsPerSampleLabel)
            if (lhdcLowLatencyActive) add("LHDC-LL")
            add("A2DP")
        }.joinToString(" · ")
        else -> if (errorCode == RootErrorCode.OK) "No Active Route" else errorMessage.ifBlank { "Unavailable" }
    }

    override fun describeContents(): Int = 0

    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeString(mac)
        dest.writeInt(routeType)
        dest.writeInt(activeCodecType)
        dest.writeString(activeCodecName)
        dest.writeInt(sampleRateBits)
        dest.writeString(sampleRateLabel)
        dest.writeInt(bitsPerSample)
        dest.writeString(bitsPerSampleLabel)
        dest.writeInt(channelMode)
        dest.writeString(channelModeLabel)
        dest.writeLong(codecSpecific1)
        dest.writeLong(codecSpecific2)
        dest.writeLong(codecSpecific3)
        dest.writeLong(codecSpecific4)
        dest.writeIntArray(selectableCodecTypes)
        dest.writeStringArray(selectableCodecLabels)
        dest.writeInt(if (leAudioSupported) 1 else 0)
        dest.writeInt(if (leAudioEnabled) 1 else 0)
        dest.writeInt(if (leAudioConnected) 1 else 0)
        dest.writeInt(if (lhdcLowLatencyActive) 1 else 0)
        dest.writeInt(errorCode)
        dest.writeString(errorMessage)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioStreamSnapshot) return false
        return mac == other.mac &&
            routeType == other.routeType &&
            activeCodecType == other.activeCodecType &&
            activeCodecName == other.activeCodecName &&
            sampleRateBits == other.sampleRateBits &&
            bitsPerSample == other.bitsPerSample &&
            channelMode == other.channelMode &&
            codecSpecific1 == other.codecSpecific1 &&
            codecSpecific2 == other.codecSpecific2 &&
            codecSpecific3 == other.codecSpecific3 &&
            codecSpecific4 == other.codecSpecific4 &&
            selectableCodecTypes.contentEquals(other.selectableCodecTypes) &&
            selectableCodecLabels.contentEquals(other.selectableCodecLabels) &&
            leAudioSupported == other.leAudioSupported &&
            leAudioEnabled == other.leAudioEnabled &&
            leAudioConnected == other.leAudioConnected &&
            lhdcLowLatencyActive == other.lhdcLowLatencyActive &&
            errorCode == other.errorCode &&
            errorMessage == other.errorMessage
    }

    override fun hashCode(): Int {
        var result = mac.hashCode()
        result = 31 * result + routeType
        result = 31 * result + activeCodecType
        result = 31 * result + sampleRateBits
        result = 31 * result + codecSpecific3.hashCode()
        result = 31 * result + selectableCodecTypes.contentHashCode()
        result = 31 * result + errorCode
        return result
    }

    companion object CREATOR : Parcelable.Creator<AudioStreamSnapshot> {
        override fun createFromParcel(source: Parcel): AudioStreamSnapshot = AudioStreamSnapshot(
            mac = source.readString().orEmpty(),
            routeType = source.readInt(),
            activeCodecType = source.readInt(),
            activeCodecName = source.readString().orEmpty(),
            sampleRateBits = source.readInt(),
            sampleRateLabel = source.readString().orEmpty(),
            bitsPerSample = source.readInt(),
            bitsPerSampleLabel = source.readString().orEmpty(),
            channelMode = source.readInt(),
            channelModeLabel = source.readString().orEmpty(),
            codecSpecific1 = source.readLong(),
            codecSpecific2 = source.readLong(),
            codecSpecific3 = source.readLong(),
            codecSpecific4 = source.readLong(),
            selectableCodecTypes = source.createIntArray() ?: intArrayOf(),
            selectableCodecLabels = source.createStringArray() ?: emptyArray(),
            leAudioSupported = source.readInt() != 0,
            leAudioEnabled = source.readInt() != 0,
            leAudioConnected = source.readInt() != 0,
            lhdcLowLatencyActive = source.readInt() != 0,
            errorCode = source.readInt(),
            errorMessage = source.readString().orEmpty(),
        )

        override fun newArray(size: Int): Array<AudioStreamSnapshot?> = arrayOfNulls(size)
    }
}

/** Root 音频策略应用/还原结果（跨进程 Parcelable）。 */
data class PolicyResult(
    val success: Boolean,
    val errorCode: Int = RootErrorCode.OK,
    val message: String = "",
    val snapshotAfter: AudioStreamSnapshot? = null,
) : Parcelable {
    override fun describeContents(): Int = 0

    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeInt(if (success) 1 else 0)
        dest.writeInt(errorCode)
        dest.writeString(message)
        dest.writeParcelable(snapshotAfter, flags)
    }

    companion object CREATOR : Parcelable.Creator<PolicyResult> {
        @Suppress("DEPRECATION")
        override fun createFromParcel(source: Parcel): PolicyResult = PolicyResult(
            success = source.readInt() != 0,
            errorCode = source.readInt(),
            message = source.readString().orEmpty(),
            snapshotAfter = source.readParcelable(AudioStreamSnapshot::class.java.classLoader),
        )

        override fun newArray(size: Int): Array<PolicyResult?> = arrayOfNulls(size)
    }
}

/** 退出低延迟时传递给 RootService 的历史配置还原参数（跨进程 Parcelable）。 */
data class RestoreConfigParam(
    val codecType: Int = -1,
    val sampleRate: Int = 0,
    val bitsPerSample: Int = 0,
    val channelMode: Int = 0,
    val codecSpecific1: Long = 0L,
    val codecSpecific2: Long = 0L,
    val codecSpecific3: Long = 0L,
    val codecSpecific4: Long = 0L,
    val wasLeAudioEnabled: Boolean = false,
) : Parcelable {
    override fun describeContents(): Int = 0

    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeInt(codecType)
        dest.writeInt(sampleRate)
        dest.writeInt(bitsPerSample)
        dest.writeInt(channelMode)
        dest.writeLong(codecSpecific1)
        dest.writeLong(codecSpecific2)
        dest.writeLong(codecSpecific3)
        dest.writeLong(codecSpecific4)
        dest.writeInt(if (wasLeAudioEnabled) 1 else 0)
    }

    companion object CREATOR : Parcelable.Creator<RestoreConfigParam> {
        override fun createFromParcel(source: Parcel): RestoreConfigParam = RestoreConfigParam(
            codecType = source.readInt(),
            sampleRate = source.readInt(),
            bitsPerSample = source.readInt(),
            channelMode = source.readInt(),
            codecSpecific1 = source.readLong(),
            codecSpecific2 = source.readLong(),
            codecSpecific3 = source.readLong(),
            codecSpecific4 = source.readLong(),
            wasLeAudioEnabled = source.readInt() != 0,
        )

        override fun newArray(size: Int): Array<RestoreConfigParam?> = arrayOfNulls(size)
    }
}

/**
 * A2DP Codec 常量与可读标签转换工具。
 * 来源：reference/MelodyCodecTweaker/label/CodecLabelTable.java 与 bridge/CodecSnapshot.java。
 * 适用于 Android 12–16 标准 AOSP 及常见 Custom ROM 蓝牙栈。
 */
object CodecMetadataFormatter {
    const val CODEC_SBC = 0
    const val CODEC_AAC = 1
    const val CODEC_APTX = 2
    const val CODEC_APTX_HD = 3
    const val CODEC_LDAC = 4
    const val CODEC_LC3 = 5
    const val CODEC_OPUS = 6
    const val CODEC_APTX_ADAPTIVE = 7
    const val CODEC_LHDC = 8
    const val CODEC_LHDC_V3_LEGACY = 9
    const val OPLUS_VENDOR_LHDC_LOW = 0x10
    const val OPLUS_VENDOR_LHDC_HIGH = 0x3F

    const val SAMPLE_RATE_44100 = 0x1 shl 0
    const val SAMPLE_RATE_48000 = 0x1 shl 1
    const val SAMPLE_RATE_88200 = 0x1 shl 2
    const val SAMPLE_RATE_96000 = 0x1 shl 3
    const val SAMPLE_RATE_176400 = 0x1 shl 4
    const val SAMPLE_RATE_192000 = 0x1 shl 5

    const val BITS_16 = 0x1 shl 0
    const val BITS_24 = 0x1 shl 1
    const val BITS_32 = 0x1 shl 2

    const val CHANNEL_MONO = 0x1 shl 0
    const val CHANNEL_STEREO = 0x1 shl 1

    /** 判断指定 Codec ID 是否属于 LHDC 族（含 AOSP 标准值及欧加 vendor 扩展段）。 */
    fun isLhdc(codecType: Int): Boolean =
        codecType == CODEC_LHDC ||
            codecType == CODEC_LHDC_V3_LEGACY ||
            codecType in OPLUS_VENDOR_LHDC_LOW..OPLUS_VENDOR_LHDC_HIGH

    /** 将 BluetoothCodecConfig.getCodecType() 转为人类可读编码名。 */
    fun codecName(codecType: Int): String = when (codecType) {
        CODEC_SBC -> "SBC"
        CODEC_AAC -> "AAC"
        CODEC_APTX -> "aptX"
        CODEC_APTX_HD -> "aptX HD"
        CODEC_LDAC -> "LDAC"
        CODEC_LC3 -> "LC3"
        CODEC_OPUS -> "Opus"
        CODEC_APTX_ADAPTIVE -> "aptX Adaptive"
        CODEC_LHDC, CODEC_LHDC_V3_LEGACY -> "LHDC"
        else -> if (codecType in OPLUS_VENDOR_LHDC_LOW..OPLUS_VENDOR_LHDC_HIGH) {
            "LHDC"
        } else if (codecType < 0) {
            "N/A"
        } else {
            "Codec(0x${codecType.toString(16).uppercase()})"
        }
    }

    /** 将采样率位掩码转为 kHz 展示文本。 */
    fun sampleRateLabel(mask: Int): String = when {
        (mask and SAMPLE_RATE_192000) != 0 -> "192 kHz"
        (mask and SAMPLE_RATE_176400) != 0 -> "176.4 kHz"
        (mask and SAMPLE_RATE_96000) != 0 -> "96 kHz"
        (mask and SAMPLE_RATE_88200) != 0 -> "88.2 kHz"
        (mask and SAMPLE_RATE_48000) != 0 -> "48 kHz"
        (mask and SAMPLE_RATE_44100) != 0 -> "44.1 kHz"
        mask == 0 -> "--"
        else -> "0x${mask.toString(16).uppercase()}"
    }

    /** 将位深位掩码转为 bit 展示文本。 */
    fun bitsPerSampleLabel(mask: Int): String = when {
        (mask and BITS_32) != 0 -> "32-bit"
        (mask and BITS_24) != 0 -> "24-bit"
        (mask and BITS_16) != 0 -> "16-bit"
        else -> "--"
    }

    /** 将声道模式位掩码转为展示文本。 */
    fun channelModeLabel(mask: Int): String = when {
        (mask and CHANNEL_STEREO) != 0 -> "Stereo"
        (mask and CHANNEL_MONO) != 0 -> "Mono"
        else -> "--"
    }
}
