// OppoPackets 组包格式、Product ID、电量、通知订阅、状态查询与 0x0503 主动推送单元测试。
package com.nanamitech.melodycheat.protocol

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OppoPacketsTest {

    @Test
    fun `low latency switch packets match OPOv1 specification bytes`() {
        val mainOn = OppoPackets.buildSetFeatureSwitch(OppoFeatureId.MAIN, enabled = true, seq = 0x05)
        assertEquals("AA 09 00 00 03 04 05 02 00 28 01", OppoPackets.toHexString(mainOn))

        val mainOff = OppoPackets.buildSetFeatureSwitch(OppoFeatureId.MAIN, enabled = false, seq = 0x06)
        assertEquals("AA 09 00 00 03 04 06 02 00 28 00", OppoPackets.toHexString(mainOff))

        val legacyOn = OppoPackets.buildSetFeatureSwitch(OppoFeatureId.LOW_LATENCY, enabled = true, seq = 0x07)
        assertEquals("AA 09 00 00 03 04 07 02 00 06 01", OppoPackets.toHexString(legacyOn))

        val legacyOff = OppoPackets.buildSetFeatureSwitch(OppoFeatureId.LOW_LATENCY, enabled = false, seq = 0x08)
        assertEquals("AA 09 00 00 03 04 08 02 00 06 00", OppoPackets.toHexString(legacyOff))
    }

    @Test
    fun `query status packet carries exact wake payload`() {
        val packet = OppoPackets.buildQueryStatus(seq = 0x00)
        assertEquals(
            "AA 13 00 00 0D 01 00 0C 00 0B 05 04 0B 11 13 18 06 1B 1C 27 28",
            OppoPackets.toHexString(packet),
        )
    }

    @Test
    fun `parseProductId decodes 3-byte little-endian id into 6 uppercase hex chars`() {
        // Enco X3 Product ID = 067410 -> LE bytes 10 74 06
        val rsp = OppoPackets.buildPacket(
            cmd = OppoCmd.PRODUCT_ID_RESPONSE,
            seq = 0x01,
            payload = byteArrayOf(0x00, 0x10, 0x74, 0x06),
        )
        assertEquals("067410", OppoPackets.parseProductId(rsp))

        val failedRsp = OppoPackets.buildPacket(
            cmd = OppoCmd.PRODUCT_ID_RESPONSE,
            seq = 0x01,
            payload = byteArrayOf(0x01, 0x10, 0x74, 0x06),
        )
        assertNull(OppoPackets.parseProductId(failedRsp))
    }

    @Test
    fun `parseBattery decodes 0x8106 response and 0x0204 active report`() {
        val queryRsp = OppoPackets.buildPacket(
            cmd = OppoCmd.BATTERY_RESPONSE,
            seq = 0x02,
            payload = byteArrayOf(
                0x00, 0x03,
                0x01, (90 or 0x80).toByte(), // 左耳 90% 充电中
                0x02, 85.toByte(),           // 右耳 85% 未充电
                0x03, 60.toByte(),           // 充电盒 60% 未充电
            ),
        )
        val parsed = OppoPackets.parseBattery(queryRsp)
        assertNotNull(parsed)
        assertEquals(BatteryItem(90, true), parsed!!.left)
        assertEquals(BatteryItem(85, false), parsed.right)
        assertEquals(BatteryItem(60, false), parsed.case)

        val activeNotify = OppoPackets.buildPacket(
            cmd = OppoCmd.ACTIVE_EVENT_NOTIFY,
            seq = 0x03,
            payload = byteArrayOf(0x01, 0x01, 0x02, (42 or 0x80).toByte()),
        )
        val activeParsed = OppoPackets.parseBattery(activeNotify)
        assertNotNull(activeParsed)
        assertNull(activeParsed!!.left)
        assertEquals(BatteryItem(42, true), activeParsed.right)
    }

    @Test
    fun `registerMultiNotification filters out high-frequency debug channels 0xF0 and above`() {
        val advertised = byteArrayOf(0x01, 0x03, 0x04, 0xF1.toByte(), 0xF2.toByte(), 0x08)
        val supportRsp = OppoPackets.buildPacket(
            cmd = OppoCmd.NOTIFICATION_SUPPORT_RESPONSE,
            seq = 0x01,
            payload = byteArrayOf(0x00, advertised.size.toByte()) + advertised,
        )
        val ids = OppoPackets.parseNotificationSupport(supportRsp)
        assertNotNull(ids)
        assertArrayEquals(advertised, ids)

        val regPacket = OppoPackets.buildRegisterMultiNotification(ids!!, seq = 0x0A)
        val regPayload = OppoPackets.payloadOf(regPacket)
        assertArrayEquals(byteArrayOf(0x04, 0x01, 0x03, 0x04, 0x08), regPayload)
    }

    @Test
    fun `parseSwitchStatus decodes structured 0x810D response`() {
        val rsp = OppoPackets.buildPacket(
            cmd = OppoCmd.QUERY_STATUS_RESPONSE,
            seq = 0x04,
            payload = byteArrayOf(
                0x00, 0x03,
                OppoFeatureId.MAIN.toByte(), 0x01,
                OppoFeatureId.HI_RES.toByte(), 0x00,
                OppoFeatureId.DUAL_DEVICE.toByte(), 0x01,
            ),
        )
        val status = OppoPackets.parseSwitchStatus(rsp)
        assertNotNull(status)
        assertEquals(true, status!!.mainEnabled)
        assertEquals(false, status.hiResEnabled)
        assertEquals(true, status.dualDeviceEnabled)
        assertNull(status.lowLatencyEnabled)
    }

    @Test
    fun `parseSwitchFeatureSetAck preserves echoed seq and status`() {
        val bareAck = OppoPackets.buildPacket(
            cmd = OppoCmd.SET_FEATURE_SWITCH_RESPONSE,
            seq = 0x2A,
            payload = byteArrayOf(0x00),
        )
        val parsedBare = OppoPackets.parseSwitchFeatureSetAck(bareAck)
        assertNotNull(parsedBare)
        assertEquals(0x2A, parsedBare!!.seq)
        assertTrue(parsedBare.isSuccess)
        assertNull(parsedBare.featureId)

        val rejectAck = OppoPackets.buildPacket(
            cmd = OppoCmd.SET_FEATURE_SWITCH_RESPONSE,
            seq = 0x2B,
            payload = byteArrayOf(0x02, OppoFeatureId.MAIN.toByte(), 0x00),
        )
        val parsedReject = OppoPackets.parseSwitchFeatureSetAck(rejectAck)
        assertNotNull(parsedReject)
        assertFalse(parsedReject!!.isSuccess)
        assertEquals(0x02, parsedReject.status)
        assertEquals(OppoFeatureId.MAIN, parsedReject.featureId)
        assertEquals(0x00, parsedReject.value)
    }

    @Test
    fun `parseSwitchFeatureNotify supports all 4 firmware envelope layouts`() {
        // 1. [00, count, (id, state)*]
        val layout1 = OppoPackets.buildPacket(
            OppoCmd.FEATURE_SWITCH_NOTIFY,
            seq = 0x01,
            payload = byteArrayOf(0x00, 0x02, 0x28, 0x01, 0x18, 0x00),
        )
        assertEquals(mapOf(0x28 to true, 0x18 to false), OppoPackets.parseSwitchFeatureNotify(layout1))

        // 2. [count, (id, state)*]
        val layout2 = OppoPackets.buildPacket(
            OppoCmd.FEATURE_SWITCH_NOTIFY_RESPONSE,
            seq = 0x02,
            payload = byteArrayOf(0x01, 0x06, 0x01),
        )
        assertEquals(mapOf(0x06 to true), OppoPackets.parseSwitchFeatureNotify(layout2))

        // 3. [(id, state)*]
        val layout3 = OppoPackets.buildPacket(
            OppoCmd.FEATURE_SWITCH_NOTIFY,
            seq = 0x03,
            payload = byteArrayOf(0x28, 0x00),
        )
        assertEquals(mapOf(0x28 to false), OppoPackets.parseSwitchFeatureNotify(layout3))

        // 4. TLV [(id, len=01, state)*]
        val layout4 = OppoPackets.buildPacket(
            OppoCmd.FEATURE_SWITCH_NOTIFY,
            seq = 0x04,
            payload = byteArrayOf(0x28, 0x01, 0x01, 0x18, 0x01, 0x00),
        )
        assertEquals(mapOf(0x28 to true, 0x18 to false), OppoPackets.parseSwitchFeatureNotify(layout4))
    }

    @Test
    fun `parseHexString validates and decodes user input`() {
        val parsed = OppoPackets.parseHexString("aa 09:00-00 03 04 01 02 00 28 01")
        assertNotNull(parsed)
        assertEquals("AA 09 00 00 03 04 01 02 00 28 01", OppoPackets.toHexString(parsed!!))
        assertNull(OppoPackets.parseHexString("AA 0"))
        assertNull(OppoPackets.parseHexString("ZZ 00"))
        assertNull(OppoPackets.parseHexString("   "))
    }
}
