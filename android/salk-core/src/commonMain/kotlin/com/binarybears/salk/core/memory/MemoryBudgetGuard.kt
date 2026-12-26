package com.binarybears.salk.core.memory

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.DeviceMemoryProfile
import com.binarybears.salk.core.domain.MessageRole
import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Coarse hardware memory tier used to tailor default models and context limits. */
@Serializable
enum class MemoryTier(val displayName: String) {
    CONSTRAINED_UNDER_8GB("Under 8 GB"),
    STANDARD_8GB("8 GB Class"),
    HIGH_12GB_PLUS("12 GB+ Class");
}

/** Device memory pressure classification mapped from Android onTrimMemory / ActivityManager. */
@Serializable
enum class MemoryPressureLevel(val severity: Int, val displayName: String) : Comparable<MemoryPressureLevel> {
    NOMINAL(0, "Normal"),
    WARNING(1, "Moderate"),
    CRITICAL(2, "High");
}

/** Ordered recovery actions executed by the runtime under memory pressure. */
@Serializable
enum class MemoryRecoveryAction {
    UNLOAD_IDLE_VOICE,
    CLEAR_AUTO_CACHES,
    UNLOAD_LLM,
}

/** Classification of current conversation token usage relative to the active context window. */
@Serializable
enum class ContextUsageLevel {
    NORMAL,
    WARNING,
    CRITICAL,
    OVERFLOW,
}

/** Snapshot of prompt/context budget utilization for the composer meter and trim guard. */
@Serializable
data class ContextBudgetStatus(
    val usedTokens: Int,
    val maxTokens: Int,
    val reservedResponseTokens: Int,
    val effectivePromptLimit: Int,
    val fractionUsed: Double,
    val percentUsed: Int,
    val level: ContextUsageLevel,
    val shouldOfferTrim: Boolean,
)

/** Result of pre-download free-storage verification. */
@Serializable
data class DiskSpaceAssessment(
    val expectedModelBytes: Long,
    val requiredFreeBytes: Long,
    val availableFreeBytes: Long,
    val hasSufficientSpace: Boolean,
    val shortfallBytes: Long,
)

/** Output of sliding-window history trimming when approaching context limits. */
data class HistoryTrimResult(
    val keptTurns: List<ChatTurn>,
    val droppedTurnCount: Int,
    val estimatedTokensBefore: Int,
    val estimatedTokensAfter: Int,
) {
    val didTrim: Boolean get() = droppedTurnCount > 0
}

/** Pure, deterministic memory, disk, and context-window guardrails for offline Android inference. */
object MemoryBudgetGuard {
    /** Physical RAM floor for optimal 4B + Voice operation (~7.5 GB accommodates 8 GB phones). */
    const val recommendedMinimumPhysicalRAMBytes: Long = 7_500_000_000L

    /** Physical RAM threshold for 12 GB+ flagship phones. */
    const val highMemoryTierThresholdBytes: Long = 11_000_000_000L

    /** Multiplier applied to expected model size for download staging and extraction headroom. */
    const val diskHeadroomMultiplier: Double = 1.25

    /** Fixed minimum free-space buffer kept on disk in bytes (500 MB). */
    const val diskSafetyFloorBytes: Long = 500_000_000L

    /** Minimum free SSD/flash storage required to unlock SSD-assisted extended contexts (4 GB). */
    const val diskExtendedContextMinFreeBytes: Long = 4_000_000_000L

    /** Minimum free SSD/flash storage required to unlock 64K ultra-extended context on 12 GB+ devices (8 GB). */
    const val diskUltraContextMinFreeBytes: Long = 8_000_000_000L

    /** Fraction of effective context budget at which a warning badge appears. */
    const val contextWarningThreshold: Double = 0.80

    /** Fraction of effective context budget at which proactive trimming is recommended. */
    const val contextCriticalThreshold: Double = 0.90

    /** Available memory threshold below which tight-memory KV fallback is preferred (2.0 GB). */
    const val tightAvailableRAMThresholdBytes: Long = 2_000_000_000L

    /** Available memory threshold below which idle voice models should be proactively unloaded (1.2 GB). */
    const val lowAvailableRAMUnloadThresholdBytes: Long = 1_200_000_000L

    /** Available memory threshold below which loading clamps immediately to the RAM-safe context ceiling (1.6 GB). */
    const val criticalAvailableRAMThresholdBytes: Long = 1_600_000_000L

    /** Reserved OS memory headroom kept free to avoid Android LMKD kills and ZRAM swap thrashing (900 MB). */
    const val osSafetyHeadroomBytes: Long = 900_000_000L

    fun isBelowRecommendedRAM(physicalMemoryBytes: Long): Boolean =
        physicalMemoryBytes < recommendedMinimumPhysicalRAMBytes

    fun memoryTier(physicalMemoryBytes: Long): MemoryTier = when {
        physicalMemoryBytes >= highMemoryTierThresholdBytes -> MemoryTier.HIGH_12GB_PLUS
        physicalMemoryBytes >= recommendedMinimumPhysicalRAMBytes -> MemoryTier.STANDARD_8GB
        else -> MemoryTier.CONSTRAINED_UNDER_8GB
    }

    fun isTightMemory(availableMemoryBytes: Long): Boolean =
        availableMemoryBytes > 0L && availableMemoryBytes < tightAvailableRAMThresholdBytes

    fun isCriticalAvailableMemory(availableMemoryBytes: Long): Boolean =
        availableMemoryBytes > 0L && availableMemoryBytes < criticalAvailableRAMThresholdBytes

    /**
     * Returns true when the phone has constrained physical RAM or tight live available RAM
     * relative to [model], signaling the runtime to enable disk-assisted lazy tensor streaming
     * (`mmap` + `tensorReadLazy = on` + `prefetchWeights = false` + disk checkpoints) so chats
     * continue reliably at a slight speed trade-off instead of hitting Android LMKD kills.
     */
    fun shouldUseDiskAssistedMemory(
        physicalMemoryBytes: Long,
        availableMemoryBytes: Long,
        model: ModelDescriptor,
    ): Boolean {
        if (isBelowRecommendedRAM(physicalMemoryBytes)) return true
        if (availableMemoryBytes <= 0L) return false
        if (isTightMemory(availableMemoryBytes)) return true
        return availableMemoryBytes < model.estimatedActiveRAMBytes
    }

    /**
     * Estimates the working-set RAM required for [model] at [preset] context and [kvCacheMode],
     * calibrated against on-device Android RSS/PSS measurements so auto-sizing avoids ZRAM swap
     * thrashing and Android LMKD kills.
     */
    fun estimatedContextMemoryBytes(
        model: ModelDescriptor,
        preset: ContextWindowPreset,
        kvCacheMode: KVCacheCompressionMode = KVCacheCompressionMode.AUTO,
    ): Long {
        val modelWorkingSet = (model.estimatedActiveRAMBytes * 0.65).toLong()
        val scaleFactor = when {
            model.estimatedActiveRAMBytes >= 3_000_000_000L -> 1.0
            model.estimatedActiveRAMBytes >= 1_500_000_000L -> 0.55
            else -> 0.30
        }
        // Conservative KV-per-4K estimate: AUTO assumes FP16 fallback possibility on OpenCL devices.
        val kvPer4K = when (kvCacheMode) {
            KVCacheCompressionMode.F16 -> 360_000_000L
            KVCacheCompressionMode.AUTO -> 300_000_000L
            else -> 200_000_000L
        }
        val chunksOf4K = maxOf(1.0, preset.tokenCount.toDouble() / 4096.0)
        val kvBytes = (kvPer4K.toDouble() * scaleFactor * chunksOf4K).toLong()
        return modelWorkingSet + kvBytes + osSafetyHeadroomBytes
    }

    /**
     * Selects the largest safe [ContextWindowPreset] that fits BOTH the device's physical RAM
     * ceiling AND its live available RAM for [model] and [kvCacheMode].
     *
     * When [modelAlreadyLoaded] is true, credits back half of [model]'s active RAM estimate so
     * an already-loaded model is not double-counted against the OS's reduced `availMem`.
     */
    fun optimalContextWindow(
        physicalMemoryBytes: Long,
        availableMemoryBytes: Long,
        model: ModelDescriptor = ModelCatalog.recommendedChatModel(physicalMemoryBytes),
        kvCacheMode: KVCacheCompressionMode = KVCacheCompressionMode.AUTO,
        modelAlreadyLoaded: Boolean = false,
        allowDiskExtension: Boolean = false,
        freeDiskSpaceBytes: Long = 0L,
    ): ContextWindowPreset {
        val physicalCeiling = ContextWindowPreset.maximumSafe(
            physicalMemoryBytes = physicalMemoryBytes,
            allowDiskExtension = allowDiskExtension,
            freeDiskSpaceBytes = freeDiskSpaceBytes,
        )
        // In Auto Fast (RAM) mode, cap 4B-class models at 8K so active GPU KV buffers stay fast
        // without triggering FP16 step-down or SSD-assisted slowdown; Auto Extended (SSD) unlocks 16K–64K.
        val fastRamCapTokens = if (!allowDiskExtension && model.estimatedActiveRAMBytes >= 3_000_000_000L) {
            ContextWindowPreset.STANDARD_8K.tokenCount
        } else {
            Int.MAX_VALUE
        }
        val effectiveCeilingTokens = minOf(physicalCeiling.tokenCount, fastRamCapTokens)

        if (availableMemoryBytes <= 0L) {
            val recommended = ContextWindowPreset.recommended(physicalMemoryBytes)
                .clamped(physicalMemoryBytes, allowDiskExtension, freeDiskSpaceBytes)
            return if (recommended.tokenCount <= effectiveCeilingTokens) {
                recommended
            } else {
                ContextWindowPreset.STANDARD_8K
            }
        }

        val hasDiskBoost = allowDiskExtension && freeDiskSpaceBytes >= diskExtendedContextMinFreeBytes
        // Disk-backed checkpoints keep historical turn state off host RAM, freeing modest
        // working headroom (~22% of model RAM) without overcommitting active GPU KV buffers.
        val diskHeadroomCredit = if (hasDiskBoost) (model.estimatedActiveRAMBytes * 0.22).toLong() else 0L
        val effectiveAvailable = availableMemoryBytes +
            (if (modelAlreadyLoaded) model.estimatedActiveRAMBytes / 2L else 0L) +
            diskHeadroomCredit

        val candidates = ContextWindowPreset.safePresets(
            physicalMemoryBytes = physicalMemoryBytes,
            allowDiskExtension = allowDiskExtension,
            freeDiskSpaceBytes = freeDiskSpaceBytes,
        )
            .filter { it.tokenCount <= effectiveCeilingTokens }
            .sortedByDescending { it.tokenCount }

        for (preset in candidates) {
            if (estimatedContextMemoryBytes(model, preset, kvCacheMode) <= effectiveAvailable) {
                return preset
            }
        }
        return ContextWindowPreset.COMPACT_4K
    }

    /**
     * Produces an ordered descending list of context token counts to attempt when loading [model].
     *
     * Respects [requestedTokens] up to the RAM/SSD ceiling, clamps immediately under critical
     * available RAM to prevent LMKD kills, and always provides step-down fallbacks down to 4K / 2K.
     */
    fun contextFallbackLadder(
        requestedTokens: Int,
        physicalMemoryBytes: Long,
        availableMemoryBytes: Long,
        model: ModelDescriptor,
        kvCacheMode: KVCacheCompressionMode = KVCacheCompressionMode.AUTO,
        allowDiskExtension: Boolean = false,
        freeDiskSpaceBytes: Long = 0L,
    ): List<Int> {
        val maxSafe = ContextWindowPreset.maximumSafe(
            physicalMemoryBytes = physicalMemoryBytes,
            allowDiskExtension = allowDiskExtension,
            freeDiskSpaceBytes = freeDiskSpaceBytes,
        ).tokenCount
        var startTokens = maxOf(2048, minOf(requestedTokens, maxSafe))
        if (isCriticalAvailableMemory(availableMemoryBytes)) {
            val safeLive = optimalContextWindow(
                physicalMemoryBytes = physicalMemoryBytes,
                availableMemoryBytes = availableMemoryBytes,
                model = model,
                kvCacheMode = kvCacheMode,
                modelAlreadyLoaded = false,
                allowDiskExtension = allowDiskExtension,
                freeDiskSpaceBytes = freeDiskSpaceBytes,
            ).tokenCount
            startTokens = minOf(startTokens, safeLive)
        }

        val ladder = LinkedHashSet<Int>()
        ladder.add(startTokens)
        for (preset in ContextWindowPreset.entries.sortedByDescending { it.tokenCount }) {
            if (preset.tokenCount < startTokens) {
                ladder.add(preset.tokenCount)
            }
        }
        if (startTokens > 2048) {
            ladder.add(2048)
        }
        return ladder.toList()
    }

    fun evaluateDeviceMemory(
        physicalMemoryBytes: Long,
        availableMemoryBytes: Long,
        freeDiskSpaceBytes: Long,
    ): DeviceMemoryProfile {
        val tier = memoryTier(physicalMemoryBytes)
        val belowMin = isBelowRecommendedRAM(physicalMemoryBytes)
        val recommendedModel = ModelCatalog.recommendedChatModel(physicalMemoryBytes)
        val maxCtx = optimalContextWindow(
            physicalMemoryBytes = physicalMemoryBytes,
            availableMemoryBytes = availableMemoryBytes,
            model = recommendedModel,
        )
        return DeviceMemoryProfile(
            physicalMemoryBytes = maxOf(0L, physicalMemoryBytes),
            availableMemoryBytes = maxOf(0L, availableMemoryBytes),
            freeDiskSpaceBytes = maxOf(0L, freeDiskSpaceBytes),
            memoryTier = tier,
            isBelowRecommendedRAM = belowMin,
            recommendedMaxContext = maxCtx,
            recommendedChatModelID = recommendedModel.id,
        )
    }

    /** Computes required free disk space: `ceil(expectedSize * 1.25) + 500 MB`. */
    fun requiredDiskSpaceBytes(expectedModelSize: Long): Long {
        val clamped = maxOf(0L, expectedModelSize)
        val scaled = ceil(clamped.toDouble() * diskHeadroomMultiplier).toLong()
        return scaled + diskSafetyFloorBytes
    }

    fun assessDiskSpace(model: ModelDescriptor, availableFreeBytes: Long): DiskSpaceAssessment =
        assessDiskSpace(model.downloadSize, availableFreeBytes)

    fun assessDiskSpace(expectedBytes: Long, availableFreeBytes: Long): DiskSpaceAssessment {
        val clampedAvailable = maxOf(0L, availableFreeBytes)
        val required = requiredDiskSpaceBytes(expectedBytes)
        val sufficient = clampedAvailable >= required
        val shortfall = if (sufficient) 0L else required - clampedAvailable
        return DiskSpaceAssessment(
            expectedModelBytes = maxOf(0L, expectedBytes),
            requiredFreeBytes = required,
            availableFreeBytes = clampedAvailable,
            hasSufficientSpace = sufficient,
            shortfallBytes = shortfall,
        )
    }

    fun evaluateContextBudget(
        usedTokens: Int,
        maxContextTokens: Int,
        reservedResponseTokens: Int = 512,
    ): ContextBudgetStatus {
        val safeMax = maxOf(1, maxContextTokens)
        val safeReserve = minOf(maxOf(0, reservedResponseTokens), maxOf(0, safeMax - 256))
        val effectiveLimit = maxOf(1, safeMax - safeReserve)
        val clampedUsed = maxOf(0, usedTokens)
        val rawFraction = clampedUsed.toDouble() / effectiveLimit.toDouble()
        val displayPercent = minOf(999, (rawFraction * 100.0).roundToInt())

        val level = when {
            clampedUsed > effectiveLimit -> ContextUsageLevel.OVERFLOW
            rawFraction >= contextCriticalThreshold -> ContextUsageLevel.CRITICAL
            rawFraction >= contextWarningThreshold -> ContextUsageLevel.WARNING
            else -> ContextUsageLevel.NORMAL
        }

        return ContextBudgetStatus(
            usedTokens = clampedUsed,
            maxTokens = safeMax,
            reservedResponseTokens = safeReserve,
            effectivePromptLimit = effectiveLimit,
            fractionUsed = rawFraction,
            percentUsed = displayPercent,
            level = level,
            shouldOfferTrim = level == ContextUsageLevel.WARNING ||
                level == ContextUsageLevel.CRITICAL ||
                level == ContextUsageLevel.OVERFLOW,
        )
    }

    /** Lightweight character-based token estimator used when exact tokenizer counts are unavailable. */
    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        return maxOf(1, ceil(text.length.toDouble() / 3.8).toInt())
    }

    /** Estimates prompt tokens for a message history plus system prompt, including chat template framing. */
    fun estimateTokens(
        turns: List<ChatTurn>,
        systemPrompt: String,
        tokenCounter: ((String) -> Int)? = null,
    ): Int {
        val counter = tokenCounter ?: ::estimateTokens
        val perTurnOverhead = 6
        var total = if (systemPrompt.isEmpty()) 0 else counter(systemPrompt) + perTurnOverhead
        for (turn in turns) {
            total += counter(turn.content) + perTurnOverhead
        }
        return total
    }

    /**
     * Sliding-window history trimmer that preserves any system messages and the most recent turns
     * while dropping the oldest conversational turns until the prompt fits [maxPromptTokens].
     */
    fun trimHistory(
        turns: List<ChatTurn>,
        systemPrompt: String,
        maxPromptTokens: Int,
        minimumRecentTurns: Int = 2,
        tokenCounter: ((String) -> Int)? = null,
    ): HistoryTrimResult {
        val counter = tokenCounter ?: ::estimateTokens
        val perTurnOverhead = 6
        val budget = maxOf(1, maxPromptTokens)
        val systemTokens = if (systemPrompt.isEmpty()) 0 else counter(systemPrompt) + perTurnOverhead

        val estimatedBefore = estimateTokens(turns, systemPrompt, counter)
        if (estimatedBefore <= budget) {
            return HistoryTrimResult(
                keptTurns = turns,
                droppedTurnCount = 0,
                estimatedTokensBefore = estimatedBefore,
                estimatedTokensAfter = estimatedBefore,
            )
        }

        val embeddedSystemTurns = turns.filter { it.role == MessageRole.SYSTEM }
        val conversationalTurns = turns.filter { it.role != MessageRole.SYSTEM }

        val embeddedSystemTokens = embeddedSystemTurns.sumOf { counter(it.content) + perTurnOverhead }
        var runningTokens = systemTokens + embeddedSystemTokens

        val requiredTailCount = minOf(maxOf(1, minimumRecentTurns), conversationalTurns.size)
        val keptConversational = ArrayList<ChatTurn>(conversationalTurns.size)

        for ((reverseOffset, turn) in conversationalTurns.asReversed().withIndex()) {
            val turnCost = counter(turn.content) + perTurnOverhead
            val isMandatoryRecent = reverseOffset < requiredTailCount
            if (isMandatoryRecent || runningTokens + turnCost <= budget) {
                keptConversational.add(turn)
                runningTokens += turnCost
            } else {
                break
            }
        }

        keptConversational.reverse()

        while (keptConversational.size > 1 &&
            keptConversational.firstOrNull()?.role == MessageRole.ASSISTANT &&
            keptConversational.any { it.role == MessageRole.USER }
        ) {
            val removed = keptConversational.removeAt(0)
            runningTokens -= counter(removed.content) + perTurnOverhead
        }

        val kept = embeddedSystemTurns + keptConversational
        val dropped = maxOf(0, turns.size - kept.size)

        return HistoryTrimResult(
            keptTurns = kept,
            droppedTurnCount = dropped,
            estimatedTokensBefore = estimatedBefore,
            estimatedTokensAfter = maxOf(0, runningTokens),
        )
    }

    /** Full canonical recovery ladder for a given memory pressure severity. */
    fun recoveryLadder(pressure: MemoryPressureLevel): List<MemoryRecoveryAction> = when (pressure) {
        MemoryPressureLevel.NOMINAL -> emptyList()
        MemoryPressureLevel.WARNING -> listOf(
            MemoryRecoveryAction.UNLOAD_IDLE_VOICE,
            MemoryRecoveryAction.CLEAR_AUTO_CACHES,
        )
        MemoryPressureLevel.CRITICAL -> listOf(
            MemoryRecoveryAction.UNLOAD_IDLE_VOICE,
            MemoryRecoveryAction.CLEAR_AUTO_CACHES,
            MemoryRecoveryAction.UNLOAD_LLM,
        )
    }

    /** Context-aware recovery actions filtered to currently loaded components and available RAM. */
    fun recoveryActions(
        pressure: MemoryPressureLevel,
        hasLoadedVoiceModels: Boolean,
        hasLoadedLLM: Boolean,
        availableMemoryBytes: Long? = null,
    ): List<MemoryRecoveryAction> {
        var effectivePressure = pressure
        if (availableMemoryBytes != null &&
            availableMemoryBytes > 0L &&
            availableMemoryBytes < lowAvailableRAMUnloadThresholdBytes &&
            effectivePressure.severity < MemoryPressureLevel.WARNING.severity
        ) {
            effectivePressure = MemoryPressureLevel.WARNING
        }

        return recoveryLadder(effectivePressure).filter { action ->
            when (action) {
                MemoryRecoveryAction.UNLOAD_IDLE_VOICE -> hasLoadedVoiceModels
                MemoryRecoveryAction.CLEAR_AUTO_CACHES -> true
                MemoryRecoveryAction.UNLOAD_LLM -> hasLoadedLLM
            }
        }
    }
}
