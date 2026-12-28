// CodecMetadataFormatter 编码名称、采样率与 LHDC 识别逻辑单元测试。
package com.nanamitech.melodycheat.root

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CodecMetadataFormatterTest {

    @Test
    fun `codecName and isLhdc recognize standard and vendor LHDC codec ids`() {
        assertEquals("SBC", CodecMetadataFormatter.codecName(CodecMetadataFormatter.CODEC_SBC))
        assertEquals("AAC", CodecMetadataFormatter.codecName(CodecMetadataFormatter.CODEC_AAC))
        assertEquals("LDAC", CodecMetadataFormatter.codecName(CodecMetadataFormatter.CODEC_LDAC))
        assertEquals("LHDC", CodecMetadataFormatter.codecName(CodecMetadataFormatter.CODEC_LHDC))
        assertEquals("LHDC", CodecMetadataFormatter.codecName(0x13))

        assertTrue(CodecMetadataFormatter.isLhdc(CodecMetadataFormatter.CODEC_LHDC))
        assertTrue(CodecMetadataFormatter.isLhdc(0x13))
        assertFalse(CodecMetadataFormatter.isLhdc(CodecMetadataFormatter.CODEC_SBC))
    }

    @Test
    fun `sampleRate, bitsPerSample, and channelMode format masks cleanly`() {
        assertEquals("96 kHz", CodecMetadataFormatter.sampleRateLabel(CodecMetadataFormatter.SAMPLE_RATE_96000))
        assertEquals("48 kHz", CodecMetadataFormatter.sampleRateLabel(CodecMetadataFormatter.SAMPLE_RATE_48000))
        assertEquals("24-bit", CodecMetadataFormatter.bitsPerSampleLabel(CodecMetadataFormatter.BITS_24))
        assertEquals("Stereo", CodecMetadataFormatter.channelModeLabel(CodecMetadataFormatter.CHANNEL_STEREO))
    }
}
