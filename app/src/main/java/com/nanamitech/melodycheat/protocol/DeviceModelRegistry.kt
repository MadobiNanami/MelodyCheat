// 纯 Kotlin 欧加系耳机机型能力表解析与低延迟 Feature ID 策略解析器。
package com.nanamitech.melodycheat.protocol

import com.nanamitech.melodycheat.global.FeatureIdStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** device_models_min.json 根节点结构。 */
@Serializable
data class DeviceModelCatalog(
    val version: Int = 1,
    val models: List<DeviceModelEntry> = emptyList(),
)

/**
 * 精简后的单机型能力条目。
 * 来源：从 reference/OppoPods/app/src/main/assets/device_models.json 提炼的 141 款欧加系耳机。
 */
@Serializable
data class DeviceModelEntry(
    val id: String,
    val name: String,
    val brand: String = "",
    val uuid: String? = null,
    val supportSpp: Boolean = true,
    val gameModeSupported: Boolean = true,
    val gameModeFeatureId: Int = OppoFeatureId.LOW_LATENCY,
    val hiResSupported: Boolean = false,
    val hasGameMutex: Boolean = false,
    val aliases: List<String> = emptyList(),
    val aliasIds: List<String> = emptyList(),
)

/**
 * 纯 Kotlin 机型能力索引表，支持按 6 位 Product ID 或规范化设备名精确检索。
 */
class DeviceModelRegistry(
    models: List<DeviceModelEntry>,
) {
    private val entries: List<DeviceModelEntry> = models
    private val byId: Map<String, DeviceModelEntry> = buildMap {
        for (entry in models) {
            val primary = entry.id.trim().uppercase()
            if (primary.isNotEmpty() && !containsKey(primary)) {
                put(primary, entry)
            }
            for (aliasId in entry.aliasIds) {
                val normalized = aliasId.trim().uppercase()
                if (normalized.isNotEmpty() && !containsKey(normalized)) {
                    put(normalized, entry)
                }
            }
        }
    }

    /** 机型表已加载的条目总数。 */
    val size: Int get() = entries.size

    /** 根据 0x8103 返回的 6 位大写 Product ID 查找机型能力。 */
    fun byProductId(productId: String?): DeviceModelEntry? {
        val key = productId?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return null
        return byId[key]
    }

    /** 根据蓝牙设备名称精确匹配机型能力（含别名，不做宽泛子串匹配）。 */
    fun byDeviceName(deviceName: String?): DeviceModelEntry? {
        val target = normalizeName(deviceName.orEmpty())
        if (target.isEmpty()) return null
        var aliasMatch: DeviceModelEntry? = null
        for (entry in entries) {
            if (normalizeName(entry.name) == target) {
                return entry
            }
            if (aliasMatch == null && entry.aliases.any { normalizeName(it) == target }) {
                aliasMatch = entry
            }
        }
        return aliasMatch
    }

    /**
     * 按策略、机型能力表及 0x810D 实测回读键值，决定下发低延迟指令的目标 Feature ID 序列。
     * @param strategy 用户选定的 Feature ID 策略
     * @param model 识别出的机型能力（未知机型为 null）
     * @param observedFeatures 0x810D 实际返回的功能键值集合
     */
    fun resolveTargetFeatureIds(
        strategy: FeatureIdStrategy,
        model: DeviceModelEntry?,
        observedFeatures: Set<Int> = emptySet(),
    ): List<Int> = when (strategy) {
        FeatureIdStrategy.FORCE_MAIN_28 -> listOf(OppoFeatureId.MAIN)
        FeatureIdStrategy.FORCE_LOW_LATENCY_06 -> listOf(OppoFeatureId.LOW_LATENCY)
        FeatureIdStrategy.DUAL_SEND -> listOf(OppoFeatureId.MAIN, OppoFeatureId.LOW_LATENCY)
        FeatureIdStrategy.AUTO -> {
            val resolved = when {
                model != null -> model.gameModeFeatureId
                OppoFeatureId.MAIN in observedFeatures && OppoFeatureId.LOW_LATENCY !in observedFeatures ->
                    OppoFeatureId.MAIN
                OppoFeatureId.LOW_LATENCY in observedFeatures && OppoFeatureId.MAIN !in observedFeatures ->
                    OppoFeatureId.LOW_LATENCY
                OppoFeatureId.MAIN in observedFeatures -> OppoFeatureId.MAIN
                else -> OppoFeatureId.MAIN
            }
            listOf(resolved)
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** 从 JSON 文本构造机型能力索引表。 */
        fun fromJson(rawJson: String): DeviceModelRegistry {
            val catalog = json.decodeFromString(DeviceModelCatalog.serializer(), rawJson)
            return DeviceModelRegistry(catalog.models)
        }

        private fun normalizeName(name: String): String =
            name.lowercase().filter { it.isLetterOrDigit() }
    }
}
