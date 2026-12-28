// 纯 Kotlin OPOv1 协议组包与响应解析工具，覆盖握手、型号、电量、通知订阅与低延迟开关闭环。
package com.nanamitech.melodycheat.protocol

/**
 * OPOv1 核心指令码常量。
 * 来源：reference/OppoPods/pods/Packets.kt，适用于所有支持 OPOv1 SPP 的欧加系耳机。
 */
object OppoCmd {
    const val HANDSHAKE = 0x0100
    const val HANDSHAKE_RESPONSE = 0x8100

    const val QUERY_PRODUCT_ID = 0x0103
    const val PRODUCT_ID_RESPONSE = 0x8103

    const val QUERY_BATTERY = 0x0106
    const val BATTERY_RESPONSE = 0x8106

    const val QUERY_STATUS = 0x010D
    const val QUERY_STATUS_RESPONSE = 0x810D

    const val QUERY_NOTIFICATION_SUPPORT = 0x0200
    const val NOTIFICATION_SUPPORT_RESPONSE = 0x8200
    const val ACTIVE_EVENT_NOTIFY = 0x0204
    const val REGISTER_MULTI_NOTIFICATION = 0x0205

    const val SET_FEATURE_SWITCH = 0x0403
    const val SET_FEATURE_SWITCH_RESPONSE = 0x8403

    const val FEATURE_SWITCH_NOTIFY = 0x0503
    const val FEATURE_SWITCH_NOTIFY_RESPONSE = 0x8503
}

/**
 * 0x0403 / 0x010D 使用的功能开关 Feature ID 常量。
 * 来源：reference/OppoPods/pods/Packets.kt GameModeFeature。
 */
object OppoFeatureId {
    /** 经典游戏低延迟模式（无 gameSoundList 的机型）。 */
    const val LOW_LATENCY = 0x06
    /** 双设备连接开关。 */
    const val DUAL_DEVICE = 0x11
    /** Hi-Res 高解析音频开关（部分机型与游戏模式互斥）。 */
    const val HI_RES = 0x18
    /** 空间音频开关。 */
    const val SPATIAL_SOUND = 0x1B
    /** 新一代游戏模式主开关（含非 0 gameSoundList 的 Enco X3/Air5/OnePlus Buds 3 等机型）。 */
    const val MAIN = 0x28
}

/** 电池部件索引。 */
object BatteryComponent {
    const val LEFT = 1
    const val RIGHT = 2
    const val CASE = 3
}

/** 单个部件的电量信息。 */
data class BatteryItem(
    val level: Int,
    val isCharging: Boolean,
)

/** 左耳、右耳与充电盒的电量快照。 */
data class BatterySnapshot(
    val left: BatteryItem? = null,
    val right: BatteryItem? = null,
    val case: BatteryItem? = null,
) {
    /** 将已有的非空电量项合并到当前快照中。 */
    fun merge(other: BatterySnapshot): BatterySnapshot = BatterySnapshot(
        left = other.left ?: left,
        right = other.right ?: right,
        case = other.case ?: case,
    )
}

/** 握手响应（0x8100）解析结果。 */
data class HandshakeResult(
    val status: Int,
    val capabilityBitmap: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HandshakeResult) return false
        return status == other.status && capabilityBitmap.contentEquals(other.capabilityBitmap)
    }

    override fun hashCode(): Int = 31 * status + capabilityBitmap.contentHashCode()
}

/** 0x810D 批量功能开关查询解析结果。 */
data class SwitchStatus(
    val features: Map<Int, Boolean>,
) {
    val mainEnabled: Boolean? get() = features[OppoFeatureId.MAIN]
    val lowLatencyEnabled: Boolean? get() = features[OppoFeatureId.LOW_LATENCY]
    val hiResEnabled: Boolean? get() = features[OppoFeatureId.HI_RES]
    val spatialSoundEnabled: Boolean? get() = features[OppoFeatureId.SPATIAL_SOUND]
    val dualDeviceEnabled: Boolean? get() = features[OppoFeatureId.DUAL_DEVICE]
}

/** 0x8403 设置功能开关的 ACK 响应解析结果。 */
data class SwitchSetAck(
    val seq: Int,
    val status: Int,
    val featureId: Int? = null,
    val value: Int? = null,
) {
    val isSuccess: Boolean get() = status == 0
}

/**
 * OPOv1 协议组包与全量解析工具（纯 Kotlin，支持 1~2 字节 LEB128 帧长偏移计算）。
 */
object OppoPackets {
    /**
     * 0x010D 固定唤醒查询负载。
     * 来源：reference/OppoPods/pods/Packets.kt Enums.QUERY_STATUS。
     */
    private val WAKE_QUERY_STATUS_PAYLOAD = byteArrayOf(
        0x0B, 0x05, 0x04, 0x0B, 0x11, 0x13, 0x18, 0x06, 0x1B, 0x1C, 0x27, 0x28,
    )

    private val KNOWN_SWITCH_FEATURES = setOf(
        OppoFeatureId.MAIN,
        OppoFeatureId.LOW_LATENCY,
        OppoFeatureId.DUAL_DEVICE,
        OppoFeatureId.HI_RES,
        OppoFeatureId.SPATIAL_SOUND,
    )

    /**
     * 组装完整 OPOv1 单包协议帧（小端序）。
     * @param cmd 2 字节指令码
     * @param seq 1 字节包序号（默认 0xF0）
     * @param payload 负载字节数组
     */
    fun buildPacket(cmd: Int, seq: Int = 0xF0, payload: ByteArray = byteArrayOf()): ByteArray {
        val totalLen = 7 + payload.size
        val lengthBytes = if (totalLen < 0x80) 1 else 2
        val packet = ByteArray(1 + lengthBytes + totalLen)
        packet[0] = OppoPacketFramer.HEADER
        packet[1] = (if (lengthBytes == 1) totalLen else (totalLen and 0x7F) or 0x80).toByte()
        if (lengthBytes == 2) {
            packet[2] = (totalLen shr 7).toByte()
        }
        val cmdOffset = 3 + lengthBytes
        packet[cmdOffset] = (cmd and 0xFF).toByte()
        packet[cmdOffset + 1] = ((cmd shr 8) and 0xFF).toByte()
        packet[cmdOffset + 2] = (seq and 0xFF).toByte()
        packet[cmdOffset + 3] = (payload.size and 0xFF).toByte()
        packet[cmdOffset + 4] = ((payload.size shr 8) and 0xFF).toByte()
        payload.copyInto(packet, cmdOffset + 5)
        return packet
    }

    /** 构造 0x0100 协议握手请求。 */
    fun buildHandshake(seq: Int = 0xF0): ByteArray = buildPacket(OppoCmd.HANDSHAKE, seq)

    /** 构造 0x0103 Product ID 查询请求。 */
    fun buildQueryProductId(seq: Int = 0xF0): ByteArray = buildPacket(OppoCmd.QUERY_PRODUCT_ID, seq)

    /** 构造 0x0106 电量查询请求。 */
    fun buildQueryBattery(seq: Int = 0xF0): ByteArray = buildPacket(OppoCmd.QUERY_BATTERY, seq)

    /** 构造 0x0200 主动通知能力查询请求。 */
    fun buildQueryNotificationSupport(seq: Int = 0xF0): ByteArray =
        buildPacket(OppoCmd.QUERY_NOTIFICATION_SUPPORT, seq)

    /**
     * 构造 0x0205 多通知订阅请求，自动过滤 >= 0xF0 的高频调试通道。
     * @param advertisedIds 耳机在 0x8200 中广播的通知 ID 列表
     */
    fun buildRegisterMultiNotification(advertisedIds: ByteArray, seq: Int = 0xF0): ByteArray {
        val filtered = advertisedIds.filter { (it.toInt() and 0xFF) < 0xF0 }.toByteArray()
        val payload = ByteArray(1 + filtered.size)
        payload[0] = filtered.size.toByte()
        filtered.copyInto(payload, destinationOffset = 1)
        return buildPacket(OppoCmd.REGISTER_MULTI_NOTIFICATION, seq, payload)
    }

    /** 构造 0x010D 批量功能开关查询请求（自带唤醒权重）。 */
    fun buildQueryStatus(seq: Int = 0x00): ByteArray =
        buildPacket(OppoCmd.QUERY_STATUS, seq, WAKE_QUERY_STATUS_PAYLOAD)

    /**
     * 构造 0x0403 功能开关设置请求（用于低延迟模式开/关）。
     * @param featureId 目标功能 ID（如 0x28 或 0x06）
     * @param enabled 目标开关状态
     * @param seq 请求序号，用于与 0x8403 ACK 闭环匹配
     */
    fun buildSetFeatureSwitch(featureId: Int, enabled: Boolean, seq: Int): ByteArray =
        buildPacket(
            cmd = OppoCmd.SET_FEATURE_SWITCH,
            seq = seq,
            payload = byteArrayOf((featureId and 0xFF).toByte(), if (enabled) 0x01 else 0x00),
        )

    /** 计算 OPOv1 帧内 cmd 字段起始偏移，兼容 1~2 字节 LEB128 长度头。 */
    private fun cmdOffsetOf(packet: ByteArray): Int {
        if (packet.size < 2 || packet[0] != OppoPacketFramer.HEADER) return -1
        var lengthBytes = 0
        while (lengthBytes < 2) {
            if (1 + lengthBytes >= packet.size) return -1
            val value = packet[1 + lengthBytes].toInt() and 0xFF
            lengthBytes++
            if ((value and 0x80) == 0) break
        }
        return 3 + lengthBytes
    }

    /** 提取报文的 16 位小端指令码，无效报文返回 -1。 */
    fun commandOf(packet: ByteArray): Int {
        val offset = cmdOffsetOf(packet)
        if (offset < 0 || offset + 2 > packet.size) return -1
        return (packet[offset].toInt() and 0xFF) or ((packet[offset + 1].toInt() and 0xFF) shl 8)
    }

    /** 提取报文的 8 位 Seq 序号，无效报文返回 -1。 */
    fun seqOf(packet: ByteArray): Int {
        val offset = cmdOffsetOf(packet)
        if (offset < 0 || offset + 3 > packet.size) return -1
        return packet[offset + 2].toInt() and 0xFF
    }

    /** 提取报文的 Payload 副本，长度校验失败时返回 null。 */
    fun payloadOf(packet: ByteArray): ByteArray? {
        val offset = cmdOffsetOf(packet)
        if (offset < 0 || offset + 5 > packet.size) return null
        val payLen = (packet[offset + 3].toInt() and 0xFF) or ((packet[offset + 4].toInt() and 0xFF) shl 8)
        val payloadStart = offset + 5
        if (packet.size < payloadStart + payLen) return null
        return packet.copyOfRange(payloadStart, payloadStart + payLen)
    }

    /** 解析 0x8100 握手响应。 */
    fun parseHandshake(packet: ByteArray): HandshakeResult? {
        if (commandOf(packet) != OppoCmd.HANDSHAKE_RESPONSE) return null
        val payload = payloadOf(packet) ?: return null
        if (payload.isEmpty()) return null
        val status = payload[0].toInt() and 0xFF
        val bitmap = if (payload.size > 1) payload.copyOfRange(1, payload.size) else ByteArray(0)
        return HandshakeResult(status = status, capabilityBitmap = bitmap)
    }

    /** 解析 0x8103 响应，返回 6 位大写十六进制 Product ID（如 "067410"）。 */
    fun parseProductId(packet: ByteArray): String? {
        if (commandOf(packet) != OppoCmd.PRODUCT_ID_RESPONSE) return null
        val payload = payloadOf(packet) ?: return null
        if (payload.size < 4 || payload[0].toInt() != 0) return null
        val id = (payload[1].toInt() and 0xFF) or
            ((payload[2].toInt() and 0xFF) shl 8) or
            ((payload[3].toInt() and 0xFF) shl 16)
        return id.toString(16).uppercase().padStart(6, '0')
    }

    /** 解析 0x8106 电量响应或 0x0204(type=0x01) 主动电量上报。 */
    fun parseBattery(packet: ByteArray): BatterySnapshot? {
        val cmd = commandOf(packet)
        val payload = payloadOf(packet) ?: return null
        if (payload.size < 2) return null
        when (cmd) {
            OppoCmd.BATTERY_RESPONSE -> {
                if ((payload[0].toInt() and 0xFF) != 0x00) return null
            }
            OppoCmd.ACTIVE_EVENT_NOTIFY -> {
                if ((payload[0].toInt() and 0xFF) != 0x01) return null
            }
            else -> return null
        }
        val count = payload[1].toInt() and 0xFF
        if (payload.size < 2 + count * 2) return null
        var left: BatteryItem? = null
        var right: BatteryItem? = null
        var case: BatteryItem? = null
        for (i in 0 until count) {
            val offset = 2 + i * 2
            val index = payload[offset].toInt() and 0xFF
            val raw = payload[offset + 1].toInt() and 0xFF
            val item = BatteryItem(
                level = raw and 0x7F,
                isCharging = (raw and 0x80) != 0,
            )
            when (index) {
                BatteryComponent.LEFT -> left = item
                BatteryComponent.RIGHT -> right = item
                BatteryComponent.CASE -> case = item
            }
        }
        return BatterySnapshot(left, right, case)
    }

    /** 解析 0x8200 支持的主动通知列表。 */
    fun parseNotificationSupport(packet: ByteArray): ByteArray? {
        if (commandOf(packet) != OppoCmd.NOTIFICATION_SUPPORT_RESPONSE) return null
        val payload = payloadOf(packet) ?: return null
        if (payload.size < 2 || (payload[0].toInt() and 0xFF) != 0x00) return null
        val count = payload[1].toInt() and 0xFF
        val end = minOf(2 + count, payload.size)
        if (end <= 2) return ByteArray(0)
        return payload.copyOfRange(2, end)
    }

    /** 解析 0x810D 批量功能开关状态响应。 */
    fun parseSwitchStatus(packet: ByteArray): SwitchStatus? {
        if (commandOf(packet) != OppoCmd.QUERY_STATUS_RESPONSE) return null
        val payload = payloadOf(packet) ?: return null
        if (payload.size < 2) return null

        val statusByte = payload[0].toInt() and 0xFF
        val count = payload[1].toInt() and 0xFF
        if (statusByte == 0x00 && count > 0 && payload.size >= 2 + count * 2) {
            val structured = LinkedHashMap<Int, Boolean>(count)
            var validStructured = true
            for (i in 0 until count) {
                val id = payload[2 + i * 2].toInt() and 0xFF
                val state = payload[3 + i * 2].toInt() and 0xFF
                if (state == 0x00 || state == 0x01) {
                    structured[id] = state == 0x01
                } else {
                    validStructured = false
                }
            }
            if (structured.isNotEmpty() && (validStructured || structured.keys.any { it in KNOWN_SWITCH_FEATURES })) {
                return SwitchStatus(structured)
            }
        }

        // 宽松回退扫描，兼容部分未按 [00, count, ...] 封装的固件
        val fallback = LinkedHashMap<Int, Boolean>()
        for (i in 0 until payload.size - 1) {
            val id = payload[i].toInt() and 0xFF
            val state = payload[i + 1].toInt() and 0xFF
            if (id in KNOWN_SWITCH_FEATURES && (state == 0x00 || state == 0x01)) {
                fallback[id] = state == 0x01
            }
        }
        return fallback.takeIf { it.isNotEmpty() }?.let(::SwitchStatus)
    }

    /** 解析 0x8403 功能开关设置 ACK，保留回显 Seq 供闭环验证。 */
    fun parseSwitchFeatureSetAck(packet: ByteArray): SwitchSetAck? {
        if (commandOf(packet) != OppoCmd.SET_FEATURE_SWITCH_RESPONSE) return null
        val payload = payloadOf(packet) ?: return null
        if (payload.isEmpty()) return null
        val status = payload[0].toInt() and 0xFF
        var featureId: Int? = null
        var value: Int? = null
        for (i in 0 until payload.size - 1) {
            val id = payload[i].toInt() and 0xFF
            val v = payload[i + 1].toInt() and 0xFF
            if (id in KNOWN_SWITCH_FEATURES && (v == 0x00 || v == 0x01)) {
                featureId = id
                value = v
                break
            }
        }
        if (value == null && payload.size > 1) {
            value = payload[1].toInt() and 0xFF
        }
        return SwitchSetAck(
            seq = seqOf(packet),
            status = status,
            featureId = featureId,
            value = value,
        )
    }

    /**
     * 解析 0x0503 / 0x8503 耳机主动推送的功能开关变更。
     * 来源：reference/OppoPods SwitchFeatureNotifyParser，兼容 4 种固件封装格式。
     * @return 非 0x0503/0x8503 报文返回 null；格式无法识别时返回空 Map
     */
    fun parseSwitchFeatureNotify(packet: ByteArray): Map<Int, Boolean>? {
        val cmd = commandOf(packet)
        if (cmd != OppoCmd.FEATURE_SWITCH_NOTIFY && cmd != OppoCmd.FEATURE_SWITCH_NOTIFY_RESPONSE) {
            return null
        }
        val payload = payloadOf(packet) ?: return emptyMap()
        if (payload.size < 2) return emptyMap()

        val u8 = { index: Int -> payload[index].toInt() and 0xFF }
        val candidates = listOfNotNull(
            if (u8(0) == 0) readNotifyPairs(payload, start = 2, count = u8(1), stride = 2) else null,
            readNotifyPairs(payload, start = 1, count = u8(0), stride = 2),
            if (payload.size % 2 == 0) readNotifyPairs(payload, start = 0, count = payload.size / 2, stride = 2) else null,
            if (payload.size % 3 == 0) readNotifyPairs(payload, start = 0, count = payload.size / 3, stride = 3) else null,
        )
        return candidates.firstOrNull()?.toMap() ?: emptyMap()
    }

    private fun readNotifyPairs(
        payload: ByteArray,
        start: Int,
        count: Int,
        stride: Int,
    ): List<Pair<Int, Boolean>>? {
        if (count <= 0 || payload.size != start + count * stride) return null
        val result = ArrayList<Pair<Int, Boolean>>(count)
        for (i in 0 until count) {
            val offset = start + i * stride
            val featureId = payload[offset].toInt() and 0xFF
            if (stride == 3 && (payload[offset + 1].toInt() and 0xFF) != 1) return null
            val state = payload[offset + stride - 1].toInt() and 0xFF
            if (state != 0 && state != 1) return null
            result += featureId to (state == 1)
        }
        return result
    }

    /** 为协议报文生成诊断日志可读摘要（指令码 + 名称 + Seq）。 */
    fun describePacket(packet: ByteArray): String {
        val cmd = commandOf(packet)
        if (cmd < 0) return "RAW(${packet.size}B)"
        val seq = seqOf(packet)
        val name = when (cmd) {
            OppoCmd.HANDSHAKE -> "HANDSHAKE"
            OppoCmd.HANDSHAKE_RESPONSE -> "HANDSHAKE_ACK"
            OppoCmd.QUERY_PRODUCT_ID -> "QUERY_PID"
            OppoCmd.PRODUCT_ID_RESPONSE -> "PID_RSP"
            OppoCmd.QUERY_BATTERY -> "QUERY_BATTERY"
            OppoCmd.BATTERY_RESPONSE -> "BATTERY_RSP"
            OppoCmd.QUERY_STATUS -> "QUERY_STATUS"
            OppoCmd.QUERY_STATUS_RESPONSE -> "STATUS_RSP"
            OppoCmd.QUERY_NOTIFICATION_SUPPORT -> "QUERY_NOTIFY"
            OppoCmd.NOTIFICATION_SUPPORT_RESPONSE -> "NOTIFY_LIST"
            OppoCmd.ACTIVE_EVENT_NOTIFY -> "EVENT_NOTIFY"
            OppoCmd.REGISTER_MULTI_NOTIFICATION -> "REG_NOTIFY"
            OppoCmd.SET_FEATURE_SWITCH -> "SET_SWITCH"
            OppoCmd.SET_FEATURE_SWITCH_RESPONSE -> "SET_SWITCH_ACK"
            OppoCmd.FEATURE_SWITCH_NOTIFY, OppoCmd.FEATURE_SWITCH_NOTIFY_RESPONSE -> "SWITCH_PUSH"
            else -> "CMD"
        }
        val cmdHex = cmd.toString(16).uppercase().padStart(4, '0')
        val seqHex = seq.toString(16).uppercase().padStart(2, '0')
        return "$name (0x$cmdHex, seq=0x$seqHex)"
    }

    /** 将字节数组格式化为空格分隔的大写十六进制字符串。 */
    fun toHexString(bytes: ByteArray): String =
        bytes.joinToString(" ") { b -> (b.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0') }

    /** 解析用户输入的十六进制文本（自动忽略空格、冒号、短横线），非法输入返回 null。 */
    fun parseHexString(hex: String): ByteArray? {
        val cleaned = hex.filterNot { it.isWhitespace() || it == ':' || it == '-' }
        if (cleaned.isEmpty() || cleaned.length % 2 != 0) return null
        val out = ByteArray(cleaned.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(cleaned[i * 2], 16)
            val lo = Character.digit(cleaned[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}
