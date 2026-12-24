package com.binarybears.salk.core.memory

import kotlinx.serialization.Serializable

/** User-selectable KV-cache quantization strategy for local LLM loading. */
@Serializable
enum class KVCacheCompressionMode(
    val displayName: String,
    val shortName: String,
    val summary: String,
) {
    AUTO(
        displayName = "Auto (TurboQuant → Q8/Q4)",
        shortName = "Auto",
        summary = "Tries TurboQuant when supported by the runtime and gracefully falls back to Flash Attention Q8_0 / Q4_0.",
    ),
    TURBO_QUANT(
        displayName = "TurboQuant (TBQ4 / PQ4)",
        shortName = "TurboQuant",
        summary = "Requests TBQ4_0 / PQ4_0 quantized KV cache with automatic fallback to Q8_0 if unavailable on the backend.",
    ),
    Q8_0(
        displayName = "Q8_0 (Flash Attention)",
        shortName = "Q8_0",
        summary = "8-bit quantized KV cache with Flash Attention. High quality with ~50% lower KV RAM than FP16.",
    ),
    Q4_0(
        displayName = "Q4_0 (Compact FA)",
        shortName = "Q4_0",
        summary = "4-bit quantized KV cache with Flash Attention. Best fit for longer contexts on 8 GB phones.",
    ),
    F16(
        displayName = "FP16 (Uncompressed)",
        shortName = "FP16",
        summary = "Full 16-bit floating-point KV cache. Highest memory footprint; recommended only for 12 GB+ devices or short contexts.",
    );
}

/** Safe context window presets scaled for 6 GB, 8 GB, and 12 GB+ Android devices. */
@Serializable
enum class ContextWindowPreset(
    val tokenCount: Int,
    val displayName: String,
    val subtitle: String,
    val recommendedMinimumRAMGB: Int,
) {
    COMPACT_4K(4096, "4K", "Lowest RAM · Snappy & light", 6),
    STANDARD_8K(8192, "8K", "Balanced default for 8 GB phones", 8),
    EXTENDED_16K(16384, "16K", "Longer chats · Uses RAM or SSD assist", 8),
    LARGE_32K(32768, "32K", "Extended context · 12 GB+ RAM or SSD assist", 12),
    ULTRA_64K(65536, "64K", "Maximum SSD-assisted context · Slower prefill", 12);

    /** Clamps this preset so it does not exceed the safe ceiling for the device's RAM (+ optional SSD assist). */
    fun clamped(
        physicalMemoryBytes: Long,
        allowDiskExtension: Boolean = false,
        freeDiskSpaceBytes: Long = 0L,
    ): ContextWindowPreset {
        val ceiling = maximumSafe(physicalMemoryBytes, allowDiskExtension, freeDiskSpaceBytes)
        return if (this.tokenCount <= ceiling.tokenCount) this else ceiling
    }

    companion object {
        /** Recommended default context window for the given physical RAM. */
        fun recommended(physicalMemoryBytes: Long): ContextWindowPreset = when {
            physicalMemoryBytes >= MemoryBudgetGuard.highMemoryTierThresholdBytes -> EXTENDED_16K
            physicalMemoryBytes >= MemoryBudgetGuard.recommendedMinimumPhysicalRAMBytes -> STANDARD_8K
            else -> COMPACT_4K
        }

        /** Maximum safe context window preset for the given physical RAM and optional SSD storage assist. */
        fun maximumSafe(
            physicalMemoryBytes: Long,
            allowDiskExtension: Boolean = false,
            freeDiskSpaceBytes: Long = 0L,
        ): ContextWindowPreset {
            val hasDiskHeadroom = allowDiskExtension &&
                freeDiskSpaceBytes >= MemoryBudgetGuard.diskExtendedContextMinFreeBytes
            if (hasDiskHeadroom) {
                return when {
                    physicalMemoryBytes >= MemoryBudgetGuard.highMemoryTierThresholdBytes &&
                        freeDiskSpaceBytes >= MemoryBudgetGuard.diskUltraContextMinFreeBytes -> ULTRA_64K
                    physicalMemoryBytes >= MemoryBudgetGuard.recommendedMinimumPhysicalRAMBytes -> LARGE_32K
                    else -> EXTENDED_16K
                }
            }
            return when {
                physicalMemoryBytes >= MemoryBudgetGuard.highMemoryTierThresholdBytes -> LARGE_32K
                physicalMemoryBytes >= MemoryBudgetGuard.recommendedMinimumPhysicalRAMBytes -> EXTENDED_16K
                else -> STANDARD_8K
            }
        }

        /** Returns all context presets safe to expose for the device's memory (+ optional SSD assist). */
        fun safePresets(
            physicalMemoryBytes: Long,
            allowDiskExtension: Boolean = false,
            freeDiskSpaceBytes: Long = 0L,
        ): List<ContextWindowPreset> {
            val ceiling = maximumSafe(physicalMemoryBytes, allowDiskExtension, freeDiskSpaceBytes)
            return entries.filter { it.tokenCount <= ceiling.tokenCount }
        }
    }
}

/** One concrete KV-cache and Flash Attention configuration attempted when loading an LLM. */
@Serializable
data class KVCacheLoadAttempt(
    val cacheTypeK: String,
    val cacheTypeV: String,
    val flashAttention: String,
    val displayLabel: String,
) {
    val isTurboQuant: Boolean
        get() = cacheTypeK == "tbq4_0" || cacheTypeV == "pq4_0"

    companion object {
        val turboQuant = KVCacheLoadAttempt(
            cacheTypeK = "tbq4_0",
            cacheTypeV = "pq4_0",
            flashAttention = "on",
            displayLabel = "TurboQuant TBQ4/PQ4 (FA)",
        )
        val q8FA = KVCacheLoadAttempt(
            cacheTypeK = "q8_0",
            cacheTypeV = "q8_0",
            flashAttention = "on",
            displayLabel = "Q8_0 (Flash Attention)",
        )
        val q4FA = KVCacheLoadAttempt(
            cacheTypeK = "q4_0",
            cacheTypeV = "q4_0",
            flashAttention = "on",
            displayLabel = "Q4_0 (Flash Attention)",
        )
        val f16FA = KVCacheLoadAttempt(
            cacheTypeK = "f16",
            cacheTypeV = "f16",
            flashAttention = "on",
            displayLabel = "FP16 (Flash Attention)",
        )
        val f16Auto = KVCacheLoadAttempt(
            cacheTypeK = "f16",
            cacheTypeV = "f16",
            flashAttention = "auto",
            displayLabel = "FP16 (Auto)",
        )
    }
}

/**
 * Disk-backed checkpoint settings required for Qwen3.5's 3:1 hybrid Gated DeltaNet architecture
 * so checkpoint buffers stay off host RAM on mobile devices.
 */
@Serializable
data class HybridCheckpointConfig(
    val cacheCheckpointStorage: String = "disk",
    val cacheCheckpoints: Int = 1,
    val cacheRamMib: Int = 0,
    val cacheCheckpointsMaxBytes: Int = 536_870_912,
    val fit: Boolean = true,
    val fitCtx: Int = 4096,
) {
    companion object {
        val diskBackedDefault = HybridCheckpointConfig()
        val diskExtended = HybridCheckpointConfig(
            cacheCheckpointStorage = "disk",
            cacheCheckpoints = 16,
            cacheRamMib = 0,
            cacheCheckpointsMaxBytes = 1_073_741_824, // 1 GB SSD checkpoint budget
            fit = true,
            fitCtx = 4096,
        )
    }
}

/** Resilient KV-cache loading policy producing an ordered fallback ladder and Qwen3.5 checkpoint config. */
@Serializable
data class KVCachePolicy(
    val mode: KVCacheCompressionMode = KVCacheCompressionMode.AUTO,
    val checkpointConfig: HybridCheckpointConfig = HybridCheckpointConfig.diskBackedDefault,
) {
    /**
     * Produces the ordered list of KV-cache configurations to attempt until model loading succeeds.
     * When [tightMemory] is true, prioritizes `q4_0` ahead of `q8_0` in [KVCacheCompressionMode.AUTO]
     * mode to minimize Android LMK pressure.
     */
    fun loadAttempts(tightMemory: Boolean = false): List<KVCacheLoadAttempt> = when (mode) {
        KVCacheCompressionMode.AUTO -> if (tightMemory) {
            listOf(KVCacheLoadAttempt.turboQuant, KVCacheLoadAttempt.q4FA, KVCacheLoadAttempt.q8FA, KVCacheLoadAttempt.f16Auto)
        } else {
            listOf(KVCacheLoadAttempt.turboQuant, KVCacheLoadAttempt.q8FA, KVCacheLoadAttempt.q4FA, KVCacheLoadAttempt.f16Auto)
        }
        KVCacheCompressionMode.TURBO_QUANT ->
            listOf(KVCacheLoadAttempt.turboQuant, KVCacheLoadAttempt.q8FA, KVCacheLoadAttempt.q4FA)
        KVCacheCompressionMode.Q8_0 ->
            listOf(KVCacheLoadAttempt.q8FA, KVCacheLoadAttempt.q4FA, KVCacheLoadAttempt.f16Auto)
        KVCacheCompressionMode.Q4_0 ->
            listOf(KVCacheLoadAttempt.q4FA, KVCacheLoadAttempt.q8FA, KVCacheLoadAttempt.f16Auto)
        KVCacheCompressionMode.F16 ->
            listOf(KVCacheLoadAttempt.f16FA, KVCacheLoadAttempt.f16Auto)
    }

    /** Resolves a requested context window safely against the device's physical memory ceiling. */
    fun resolvedContextWindow(
        requested: ContextWindowPreset,
        physicalMemoryBytes: Long,
    ): ContextWindowPreset = requested.clamped(physicalMemoryBytes)

    companion object {
        val default = KVCachePolicy()
    }
}
