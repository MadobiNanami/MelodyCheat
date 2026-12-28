// AppLogger 环形日志缓冲与蓝牙 MAC 地址脱敏导出单元测试。
package com.nanamitech.melodycheat.postLog

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class AppLoggerTest {

    @BeforeEach
    fun setUp() {
        AppLogger.clear()
    }

    @Test
    fun `maskMacAddresses masks middle two octets while preserving prefix and suffix`() {
        val masked = AppLogger.maskMacAddresses("Connected AA:BB:CC:DD:EE:FF and 11:22:33:44:55:66")
        assertEquals("Connected AA:BB:**:**:EE:FF and 11:22:**:**:55:66", masked)
    }

    @Test
    fun `exportLogs masks MAC by default and records TX RX hex payloads`() {
        AppLogger.i("Session", "Target device A1:B2:C3:D4:E5:F6")
        AppLogger.tx("RFCOMM", "AA 09 00 00 03 04 01 02 00 28 01", "SET_SWITCH (0x0403, seq=0x01)")

        val exportedMasked = AppLogger.exportLogs(maskMac = true)
        assertTrue(exportedMasked.contains("A1:B2:**:**:E5:F6"))
        assertFalse(exportedMasked.contains("A1:B2:C3:D4:E5:F6"))
        assertTrue(exportedMasked.contains("AA 09 00 00 03 04 01 02 00 28 01"))

        val exportedRaw = AppLogger.exportLogs(maskMac = false)
        assertTrue(exportedRaw.contains("A1:B2:C3:D4:E5:F6"))
    }
}
