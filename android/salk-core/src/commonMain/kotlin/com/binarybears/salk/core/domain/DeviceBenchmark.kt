package com.binarybears.salk.core.domain

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.memory.MemoryBudgetGuard
import kotlinx.serialization.Serializable

/** Plain-language hardware acceleration class detected on this phone. */
@Serializable
enum class AcceleratorClass(val displayName: String) {
    AI_CHIP("Dedicated AI chip"),
    FAST_GPU("Fast graphics processor"),
    STANDARD_CPU("Standard processor"),
}

/** Friendly overall speed classification shown during Phone Check. */
@Serializable
enum class DeviceSpeedTier(val displayName: String) {
    FAST("Very fast"),
    BALANCED("Smooth"),
    LIGHT("Compact"),
}

/** Result of Salk's quick local phone check and tailored setup recommendations. */
@Serializable
data class DeviceBenchmarkResult(
    val accelerator: AcceleratorClass,
    val speedTier: DeviceSpeedTier,
    val computeScoreMs: Long,
    val memoryScoreMs: Long,
    val physicalRamBytes: Long,
    val availableRamBytes: Long,
    val freeStorageBytes: Long,
    val recommendedChatModelID: String,
    val recommendedFastMode: Boolean,
    val recommendedPreloadVoice: Boolean,
    val recommendedPreloadChat: Boolean,
    val headline: String,
    val summary: String,
    val recommendedReasoningBudget: Int = 1024,
    val recommendedMaxResponseTokens: Int = 2048,
    val budgetCalibrationReason: String = "Balanced for smooth on-device replies",
    /**
     * Whether it is safe to preload TTS + STT (~450-500 MB) into the inference worker alongside
     * the Chat LLM at app launch. Enabled only on 10 GB+ (`>= 9.5 GB`) devices so 6-8 GB phones
     * never trigger OS `lmkd`/Jetsam kills while loading 4B chat models.
     */
    val recommendedPreloadVoiceOnLaunch: Boolean = true,
) {
    val recommendedModelName: String
        get() = ModelCatalog.model(recommendedChatModelID)?.friendlyName ?: ModelCatalog.defaultChatModel.friendlyName
}

/**
 * Pure, deterministic device recommendation engine mapping local hardware capabilities
 * and micro-benchmark timings to everyday, jargon-free Salk defaults.
 */
object DeviceRecommender {
    private const val RAM_16GB_FLOOR_BYTES = 14_500_000_000L
    private const val RAM_12GB_FLOOR_BYTES = 10_500_000_000L
    private const val RAM_VOICE_PRELOAD_FLOOR_BYTES = 9_500_000_000L
    private const val RAM_8GB_FLOOR_BYTES = MemoryBudgetGuard.recommendedMinimumPhysicalRAMBytes // 7.5 GB
    private const val RAM_6GB_FLOOR_BYTES = 5_500_000_000L
    private const val FAST_COMPUTE_MAX_MS = 450L
    private const val FAST_MEMORY_MAX_MS = 250L

    private data class BudgetCalibration(
        val reasoningBudget: Int,
        val maxResponseTokens: Int,
        val reason: String,
    )

    private fun calibrateBudgets(
        accelerator: AcceleratorClass,
        physicalRamBytes: Long,
        isFastCompute: Boolean,
    ): BudgetCalibration {
        val has16GBClass = physicalRamBytes >= RAM_16GB_FLOOR_BYTES
        val has12GBClass = physicalRamBytes >= RAM_12GB_FLOOR_BYTES
        val has8GBClass = physicalRamBytes >= RAM_8GB_FLOOR_BYTES
        val has6GBClass = physicalRamBytes >= RAM_6GB_FLOOR_BYTES
        val hasFastAccelerator = accelerator == AcceleratorClass.AI_CHIP ||
            (accelerator == AcceleratorClass.FAST_GPU && isFastCompute)

        return when {
            !has8GBClass || accelerator == AcceleratorClass.STANDARD_CPU -> {
                val reason = when {
                    !has6GBClass -> "Compact budgets for lightweight RAM and fast replies"
                    accelerator == AcceleratorClass.STANDARD_CPU ->
                        "Compact budgets to keep processor-only replies responsive"
                    else -> "Compact budgets for 6 GB RAM and reliable 4K context"
                }
                BudgetCalibration(
                    reasoningBudget = 512,
                    maxResponseTokens = 1024,
                    reason = reason,
                )
            }
            has16GBClass && hasFastAccelerator -> {
                val reason = if (accelerator == AcceleratorClass.AI_CHIP) {
                    "Expanded budgets for flagship AI chip and 16 GB+ RAM"
                } else {
                    "Expanded budgets for flagship graphics and 16 GB+ RAM"
                }
                BudgetCalibration(
                    reasoningBudget = 2048,
                    maxResponseTokens = 3072,
                    reason = reason,
                )
            }
            has12GBClass && hasFastAccelerator -> {
                val reason = if (accelerator == AcceleratorClass.AI_CHIP) {
                    "Balanced for fast AI chip and 12 GB RAM"
                } else {
                    "Balanced for fast graphics and 12 GB RAM"
                }
                BudgetCalibration(
                    reasoningBudget = 1536,
                    maxResponseTokens = 2560,
                    reason = reason,
                )
            }
            else -> {
                val reason = if (accelerator == AcceleratorClass.AI_CHIP) {
                    "Balanced for AI chip and 8 GB RAM"
                } else {
                    "Balanced for fast graphics and 8 GB RAM"
                }
                BudgetCalibration(
                    reasoningBudget = 1024,
                    maxResponseTokens = 2048,
                    reason = reason,
                )
            }
        }
    }

    fun evaluate(
        accelerator: AcceleratorClass,
        computeScoreMs: Long,
        memoryScoreMs: Long,
        physicalRamBytes: Long,
        availableRamBytes: Long,
        freeStorageBytes: Long,
    ): DeviceBenchmarkResult {
        val safeCompute = maxOf(0L, computeScoreMs)
        val safeMemory = maxOf(0L, memoryScoreMs)
        val safePhysicalRam = maxOf(0L, physicalRamBytes)
        val safeAvailableRam = maxOf(0L, availableRamBytes)
        val safeFreeStorage = maxOf(0L, freeStorageBytes)

        val has8GBClass = safePhysicalRam >= RAM_8GB_FLOOR_BYTES
        val has6GBClass = safePhysicalRam >= RAM_6GB_FLOOR_BYTES
        val safeVoicePreloadOnLaunch = safePhysicalRam >= RAM_VOICE_PRELOAD_FLOOR_BYTES
        val isFastCompute = safeCompute <= FAST_COMPUTE_MAX_MS && safeMemory <= FAST_MEMORY_MAX_MS
        val budgets = calibrateBudgets(
            accelerator = accelerator,
            physicalRamBytes = safePhysicalRam,
            isFastCompute = isFastCompute,
        )

        // Phones with under 6 GB RAM need the compact model so the OS stays responsive.
        if (!has6GBClass) {
            return DeviceBenchmarkResult(
                accelerator = accelerator,
                speedTier = DeviceSpeedTier.LIGHT,
                computeScoreMs = safeCompute,
                memoryScoreMs = safeMemory,
                physicalRamBytes = safePhysicalRam,
                availableRamBytes = safeAvailableRam,
                freeStorageBytes = safeFreeStorage,
                recommendedChatModelID = ModelCatalog.qwen35_0_8B.id,
                recommendedFastMode = true,
                recommendedPreloadVoice = false,
                recommendedPreloadChat = false,
                headline = "Tiny Salk is the best fit for your phone",
                summary = "This lighter setup keeps chats quick and leaves plenty of room for your other apps.",
                recommendedReasoningBudget = budgets.reasoningBudget,
                recommendedMaxResponseTokens = budgets.maxResponseTokens,
                budgetCalibrationReason = budgets.reason,
                recommendedPreloadVoiceOnLaunch = false,
            )
        }

        // Dedicated AI chip (on 6 GB+ phones) or fast graphics processor on 8 GB+ phones.
        val qualifiesForFast = accelerator == AcceleratorClass.AI_CHIP ||
            (accelerator == AcceleratorClass.FAST_GPU && has8GBClass && isFastCompute)

        if (qualifiesForFast) {
            val summary = when (accelerator) {
                AcceleratorClass.AI_CHIP ->
                    "Dedicated AI chip detected — chats and voice will feel quick and natural."
                AcceleratorClass.FAST_GPU ->
                    "Fast graphics processor detected — chats and voice will run smoothly on this phone."
                AcceleratorClass.STANDARD_CPU ->
                    "Your phone has plenty of room for quick chats and voice."
            }
            return DeviceBenchmarkResult(
                accelerator = accelerator,
                speedTier = DeviceSpeedTier.FAST,
                computeScoreMs = safeCompute,
                memoryScoreMs = safeMemory,
                physicalRamBytes = safePhysicalRam,
                availableRamBytes = safeAvailableRam,
                freeStorageBytes = safeFreeStorage,
                recommendedChatModelID = ModelCatalog.qwen35_4B.id,
                recommendedFastMode = true,
                recommendedPreloadVoice = true,
                recommendedPreloadChat = has8GBClass,
                headline = "Your phone is great for Full Salk",
                summary = summary,
                recommendedReasoningBudget = budgets.reasoningBudget,
                recommendedMaxResponseTokens = budgets.maxResponseTokens,
                budgetCalibrationReason = budgets.reason,
                recommendedPreloadVoiceOnLaunch = safeVoicePreloadOnLaunch,
            )
        }

        // Balanced tier: 8 GB with slower graphics/standard processor, or 6 GB phones.
        val useFullModelOn8GB = has8GBClass && accelerator == AcceleratorClass.FAST_GPU
        val recommendedModelId = if (useFullModelOn8GB) {
            ModelCatalog.qwen35_4B.id
        } else {
            ModelCatalog.qwen35_2B.id
        }
        val headline = if (useFullModelOn8GB) {
            "Full Salk fits smoothly on your phone"
        } else {
            "Smaller Salk is a smooth fit for your phone"
        }
        val summary = if (useFullModelOn8GB) {
            "Fast mode keeps replies responsive while keeping voice ready whenever you tap the mic."
        } else {
            "Balances thoughtful answers with quick replies and ready-to-go voice chat."
        }

        return DeviceBenchmarkResult(
            accelerator = accelerator,
            speedTier = DeviceSpeedTier.BALANCED,
            computeScoreMs = safeCompute,
            memoryScoreMs = safeMemory,
            physicalRamBytes = safePhysicalRam,
            availableRamBytes = safeAvailableRam,
            freeStorageBytes = safeFreeStorage,
            recommendedChatModelID = recommendedModelId,
            recommendedFastMode = true,
            recommendedPreloadVoice = true,
            recommendedPreloadChat = false,
            headline = headline,
            summary = summary,
            recommendedReasoningBudget = budgets.reasoningBudget,
            recommendedMaxResponseTokens = budgets.maxResponseTokens,
            budgetCalibrationReason = budgets.reason,
            recommendedPreloadVoiceOnLaunch = safeVoicePreloadOnLaunch,
        )
    }
}
