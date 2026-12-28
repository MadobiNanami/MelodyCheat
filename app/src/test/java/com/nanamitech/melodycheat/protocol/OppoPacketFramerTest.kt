// OppoPacketFramer 分帧解析、LEB128 大包与多片重组单元测试。
package com.nanamitech.melodycheat.protocol

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OppoPacketFramerTest {

    @Test
    fun `single frame across partial reads is reassembled`() {
        val framer = OppoPacketFramer()
        val expected = OppoPackets.buildSetFeatureSwitch(OppoFeatureId.MAIN, enabled = true, seq = 0x12)

        assertTrue(framer.append(expected.copyOfRange(0, 4)).isEmpty())
        val out = framer.append(expected.copyOfRange(4, expected.size))

        assertEquals(1, out.size)
        assertArrayEquals(expected, out.first())
    }

    @Test
    fun `leading garbage bytes and multiple back-to-back frames are parsed cleanly`() {
        val framer = OppoPacketFramer()
        val p1 = OppoPackets.buildQueryProductId(seq = 0x01)
        val p2 = OppoPackets.buildQueryBattery(seq = 0x02)
        val stream = byteArrayOf(0x00, 0xFF.toByte(), 0x12) + p1 + p2

        val out = framer.append(stream)
        assertEquals(2, out.size)
        assertArrayEquals(p1, out[0])
        assertArrayEquals(p2, out[1])
    }

    @Test
    fun `large payload uses 2-byte LEB128 length and parses correctly`() {
        val framer = OppoPacketFramer()
        val payload = ByteArray(200) { (it and 0xFF).toByte() }
        val packet = OppoPackets.buildPacket(OppoCmd.HANDSHAKE_RESPONSE, seq = 0x33, payload = payload)

        // TotalLen = 7 + 200 = 207 >= 0x80，应使用 2 字节 LEB128 编码
        assertEquals(((207 and 0x7F) or 0x80).toByte(), packet[1])
        assertEquals((207 shr 7).toByte(), packet[2])

        val out = framer.append(packet)
        assertEquals(1, out.size)
        assertArrayEquals(packet, out.first())
        assertEquals(OppoCmd.HANDSHAKE_RESPONSE, OppoPackets.commandOf(out.first()))
        assertEquals(0x33, OppoPackets.seqOf(out.first()))
        assertArrayEquals(payload, OppoPackets.payloadOf(out.first()))
    }

    @Test
    fun `multi-fragment message (first, continuation, last) reassembles into valid packet`() {
        val framer = OppoPacketFramer()
        val payload = ByteArray(18) { (it + 1).toByte() }
        // inner = cmd(2) + seq(1) + payLen(2) + payload(18) = 23 bytes
        val inner = ByteArray(5 + payload.size)
        inner[0] = (OppoCmd.QUERY_STATUS_RESPONSE and 0xFF).toByte()
        inner[1] = ((OppoCmd.QUERY_STATUS_RESPONSE shr 8) and 0xFF).toByte()
        inner[2] = 0x44
        inner[3] = payload.size.toByte()
        inner[4] = 0x00
        payload.copyInto(inner, 5)

        val frag0 = buildFragmentFrame(control = 1, fragIndex = 0, chunk = inner.copyOfRange(0, 8))
        val frag1 = buildFragmentFrame(control = 2, fragIndex = 1, chunk = inner.copyOfRange(8, 16))
        val frag2 = buildFragmentFrame(control = 3, fragIndex = 2, chunk = inner.copyOfRange(16, inner.size))

        assertTrue(framer.append(frag0).isEmpty())
        assertTrue(framer.append(frag1).isEmpty())
        val out = framer.append(frag2)

        assertEquals(1, out.size)
        val expected = OppoPackets.buildPacket(OppoCmd.QUERY_STATUS_RESPONSE, seq = 0x44, payload = payload)
        assertArrayEquals(expected, out.first())
    }

    @Test
    fun `out-of-order fragment sequence resets state without crashing`() {
        val framer = OppoPacketFramer()
        val frag0 = buildFragmentFrame(control = 1, fragIndex = 0, chunk = byteArrayOf(1, 2, 3))
        val badFrag = buildFragmentFrame(control = 3, fragIndex = 5, chunk = byteArrayOf(4, 5, 6))
        val normal = OppoPackets.buildHandshake(seq = 0x09)

        assertTrue(framer.append(frag0 + badFrag).isEmpty())
        val out = framer.append(normal)
        assertEquals(1, out.size)
        assertArrayEquals(normal, out.first())
    }

    private fun buildFragmentFrame(control: Int, fragIndex: Int, chunk: ByteArray): ByteArray {
        val bodyLen = 3 + chunk.size
        val frame = ByteArray(2 + bodyLen)
        frame[0] = OppoPacketFramer.HEADER
        frame[1] = bodyLen.toByte()
        frame[2] = control.toByte()
        frame[3] = 0x00
        frame[4] = fragIndex.toByte()
        chunk.copyInto(frame, 5)
        return frame
    }
}
