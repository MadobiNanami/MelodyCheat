// DeviceModelRegistry 机型表解析、Product ID/名称匹配与 Feature ID 策略解析单元测试。
package com.nanamitech.melodycheat.protocol

import com.nanamitech.melodycheat.global.FeatureIdStrategy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class DeviceModelRegistryTest {

    private fun loadBundledRegistry(): DeviceModelRegistry {
        val assetFile = listOf(
            File("src/main/assets/device_models_min.json"),
            File("app/src/main/assets/device_models_min.json"),
        ).first { it.exists() }
        return DeviceModelRegistry.fromJson(assetFile.readText(Charsets.UTF_8))
    }

    @Test
    fun `bundled device_models_min json loads all 141 models and resolves Enco X3`() {
        val registry = loadBundledRegistry()
        assertEquals(141, registry.size)

        val encoX3 = registry.byProductId("067410")
        assertNotNull(encoX3)
        assertEquals("OPPO Enco X3", encoX3!!.name)
        assertEquals(OppoFeatureId.MAIN, encoX3.gameModeFeatureId)
        assertTrue(encoX3.gameModeSupported)
    }

    @Test
    fun `device name lookup matches exact normalized name and aliases without loose substring`() {
        val registry = loadBundledRegistry()

        val byPrimary = registry.byDeviceName("oppo enco air5 pro")
        assertNotNull(byPrimary)
        assertEquals("06C410", byPrimary!!.id)

        val byAlias = registry.byDeviceName("OPPO Enco Einstein 1")
        assertNotNull(byAlias)
        assertEquals("06C410", byAlias!!.id)

        // 不应做模糊子串匹配
        assertNull(registry.byDeviceName("OPPO Enco"))
    }

    @Test
    fun `resolveTargetFeatureIds respects strategy, model capability, and 0x810D observation`() {
        val registry = loadBundledRegistry()
        val encoX3 = registry.byProductId("067410")
        val encoX3i = registry.byProductId("066810")

        assertEquals(listOf(OppoFeatureId.MAIN), registry.resolveTargetFeatureIds(FeatureIdStrategy.AUTO, encoX3))
        assertEquals(listOf(OppoFeatureId.LOW_LATENCY), registry.resolveTargetFeatureIds(FeatureIdStrategy.AUTO, encoX3i))
        assertEquals(listOf(OppoFeatureId.MAIN), registry.resolveTargetFeatureIds(FeatureIdStrategy.FORCE_MAIN_28, encoX3i))
        assertEquals(listOf(OppoFeatureId.LOW_LATENCY), registry.resolveTargetFeatureIds(FeatureIdStrategy.FORCE_LOW_LATENCY_06, encoX3))
        assertEquals(
            listOf(OppoFeatureId.MAIN, OppoFeatureId.LOW_LATENCY),
            registry.resolveTargetFeatureIds(FeatureIdStrategy.DUAL_SEND, encoX3),
        )

        // 未知机型根据 0x810D 实际存在键值自动推断
        assertEquals(
            listOf(OppoFeatureId.LOW_LATENCY),
            registry.resolveTargetFeatureIds(FeatureIdStrategy.AUTO, model = null, observedFeatures = setOf(OppoFeatureId.LOW_LATENCY)),
        )
        assertEquals(
            listOf(OppoFeatureId.MAIN),
            registry.resolveTargetFeatureIds(FeatureIdStrategy.AUTO, model = null, observedFeatures = setOf(OppoFeatureId.MAIN)),
        )
    }
}
