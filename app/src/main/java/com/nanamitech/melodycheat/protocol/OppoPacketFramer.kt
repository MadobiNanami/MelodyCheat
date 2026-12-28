// 纯 Kotlin OPOv1 协议分帧解析与分片重组器，不依赖任何 Android 类。
package com.nanamitech.melodycheat.protocol

/**
 * 从 RFCOMM 字节流中提取 OPOv1 协议帧并完成多片重组。
 *
 * 协议帧格式（参考 reference/OppoPods/pods/OppoPacketFramer.kt）：
 * [0xAA][TotalLen: 1~2B LEB128][Control: 1B][Reserved: 1B][Body...]
 * - control & 0x03 == 0：单包完整帧
 * - control & 0x03 == 1：分片首片（携带 1B 分片序号 0）
 * - control & 0x03 == 2：分片续片
 * - control & 0x03 == 3：分片尾片，重组完成后输出标准单包帧
 */
class OppoPacketFramer {
    private var pending = ByteArray(0)
    private var message = ByteArray(0)
    private var nextFragment: Int? = null

    /**
     * 追加新读取的原始字节，返回本次解析得到的全部完整 OPOv1 报文。
     * @param bytes 原始输入缓冲区
     * @param length 有效字节数
     */
    fun append(bytes: ByteArray, length: Int = bytes.size): List<ByteArray> {
        if (length <= 0) return emptyList()
        val safeLength = length.coerceAtMost(bytes.size)
        pending += bytes.copyOf(safeLength)
        val packets = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < pending.size) {
            if (pending[offset] != HEADER) {
                offset++
                continue
            }
            if (pending.size - offset < 2) break
            val first = pending[offset + 1].toInt() and 0xFF
            val lengthBytes = if (first < 0x80) 1 else 2
            if (pending.size - offset < 1 + lengthBytes) break
            val second = if (lengthBytes == 2) pending[offset + 2].toInt() and 0xFF else 0
            val bodyLength = (first and 0x7F) or (second shl 7)
            val body = offset + 1 + lengthBytes
            val end = body + bodyLength
            if (second >= 0x80 || bodyLength < 3 || end - offset > MAX_FRAME_SIZE) {
                offset++
                continue
            }
            if (end > pending.size) break
            decodeFrame(body, end)?.let(packets::add)
            offset = end
        }
        pending = pending.copyOfRange(offset, pending.size)
        return packets
    }

    /** 重置内部未完成缓存与分片重组状态。 */
    fun reset() {
        pending = ByteArray(0)
        clearFragments()
    }

    private fun decodeFrame(body: Int, end: Int): ByteArray? {
        val control = pending[body].toInt() and 0x03
        if (control == 0) {
            clearFragments()
            return completePacket(pending.copyOfRange(body + 2, end))
        }
        val fragment = pending[body + 2].toInt() and 0xFF
        if (control == 1) clearFragments()
        val expected = if (control == 1) 0 else nextFragment
        if (fragment != expected || message.size + (end - (body + 3)) > MAX_MESSAGE_SIZE) {
            clearFragments()
            return null
        }
        message += pending.copyOfRange(body + 3, end)
        nextFragment = (fragment + 1) and 0xFF
        if (control != 3) return null
        val packet = completePacket(message)
        clearFragments()
        return packet
    }

    private fun clearFragments() {
        nextFragment = null
        message = ByteArray(0)
    }

    private fun completePacket(inner: ByteArray): ByteArray? {
        if (inner.size < 5) return null
        val payloadLength = (inner[3].toInt() and 0xFF) or ((inner[4].toInt() and 0xFF) shl 8)
        if (inner.size != 5 + payloadLength) return null
        val command = (inner[0].toInt() and 0xFF) or ((inner[1].toInt() and 0xFF) shl 8)
        val seq = inner[2].toInt() and 0xFF
        return OppoPackets.buildPacket(command, seq, inner.copyOfRange(5, inner.size))
    }

    companion object {
        const val HEADER: Byte = 0xAA.toByte()
        const val MAX_FRAME_SIZE = 12_388
        const val MAX_MESSAGE_SIZE = 16_381
    }
}
