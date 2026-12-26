package com.binarybears.salk.core

import com.binarybears.salk.core.bridge.SalkSharedBridge
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.AcceleratorClass
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.DeviceBenchmarkResult
import com.binarybears.salk.core.domain.DeviceRecommender
import com.binarybears.salk.core.domain.DeviceSpeedTier
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeviceRecommenderTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun dedicatedAiChipOn12GbAnd8GbRecommendsFullFastSetup() {
        for (ramBytes in listOf(12_000_000_000L, 8_000_000_000L)) {
            val result = DeviceRecommender.evaluate(
                accelerator = AcceleratorClass.AI_CHIP,
                computeScoreMs = 95L,
                memoryScoreMs = 55L,
                physicalRamBytes = ramBytes,
                availableRamBytes = 5_000_000_000L,
                freeStorageBytes = 32_000_000_000L,
            )

            assertEquals(AcceleratorClass.AI_CHIP, result.accelerator)
            assertEquals(DeviceSpeedTier.FAST, result.speedTier)
            assertEquals(ModelCatalog.qwen35_4B.id, result.recommendedChatModelID)
            assertEquals("Full Salk", result.recommendedModelName)
            assertTrue(result.recommendedFastMode)
            assertTrue(result.recommendedPreloadVoice)
            assertTrue(result.recommendedPreloadChat)
            assertTrue(result.headline.isNotBlank())
            assertTrue(result.summary.contains("Dedicated AI chip"))
        }
    }

    @Test
    fun dedicatedAiChipOn6GbSkipsChatPreloadWhileKeepingFastTier() {
        val result = DeviceRecommender.evaluate(
            accelerator = AcceleratorClass.AI_CHIP,
            computeScoreMs = 110L,
            memoryScoreMs = 70L,
            physicalRamBytes = 6_000_000_000L,
            availableRamBytes = 3_000_000_000L,
            freeStorageBytes = 16_000_000_000L,
        )

        assertEquals(DeviceSpeedTier.FAST, result.speedTier)
        assertEquals(ModelCatalog.qwen35_4B.id, result.recommendedChatModelID)
        assertTrue(result.recommendedFastMode)
        assertTrue(result.recommendedPreloadVoice)
        assertFalse(result.recommendedPreloadChat)
    }

    @Test
    fun fastGpuOn8GbWithFastComputeRecommendsFullFastSetup() {
        val result = DeviceRecommender.evaluate(
            accelerator = AcceleratorClass.FAST_GPU,
            computeScoreMs = 180L,
            memoryScoreMs = 110L,
            physicalRamBytes = 8_500_000_000L,
            availableRamBytes = 4_500_000_000L,
            freeStorageBytes = 20_000_000_000L,
        )

        assertEquals(DeviceSpeedTier.FAST, result.speedTier)
        assertEquals(ModelCatalog.qwen35_4B.id, result.recommendedChatModelID)
        assertTrue(result.recommendedFastMode)
        assertTrue(result.recommendedPreloadVoice)
        assertTrue(result.recommendedPreloadChat)
    }

    @Test
    fun slowerGpuOn8GbRecommendsBalancedWithoutChatPreload() {
        val result = DeviceRecommender.evaluate(
            accelerator = AcceleratorClass.FAST_GPU,
            computeScoreMs = 720L,
            memoryScoreMs = 340L,
            physicalRamBytes = 8_000_000_000L,
            availableRamBytes = 4_000_000_000L,
            freeStorageBytes = 16_000_000_000L,
        )

        assertEquals(DeviceSpeedTier.BALANCED, result.speedTier)
        assertEquals(ModelCatalog.qwen35_4B.id, result.recommendedChatModelID)
        assertTrue(result.recommendedFastMode)
        assertTrue(result.recommendedPreloadVoice)
        assertFalse(result.recommendedPreloadChat)
    }

    @Test
    fun standardCpuOn8GbAnd6GbRecommendsBalanced2B() {
        for (ramBytes in listOf(8_000_000_000L, 6_000_000_000L)) {
            val result = DeviceRecommender.evaluate(
                accelerator = AcceleratorClass.STANDARD_CPU,
                computeScoreMs = 300L,
                memoryScoreMs = 150L,
                physicalRamBytes = ramBytes,
                availableRamBytes = 3_000_000_000L,
                freeStorageBytes = 12_000_000_000L,
            )

            assertEquals(DeviceSpeedTier.BALANCED, result.speedTier)
            assertEquals(ModelCatalog.qwen35_2B.id, result.recommendedChatModelID)
            assertEquals("Smaller Salk", result.recommendedModelName)
            assertTrue(result.recommendedPreloadVoice)
            assertFalse(result.recommendedPreloadChat)
        }
    }

    @Test
    fun fourGbPhoneRecommendsLightCompactSetupAcrossAllAccelerators() {
        for (accel in AcceleratorClass.entries) {
            val result = DeviceRecommender.evaluate(
                accelerator = accel,
                computeScoreMs = 120L,
                memoryScoreMs = 90L,
                physicalRamBytes = 4_000_000_000L,
                availableRamBytes = 1_800_000_000L,
                freeStorageBytes = 10_000_000_000L,
            )

            assertEquals(DeviceSpeedTier.LIGHT, result.speedTier)
            assertEquals(ModelCatalog.qwen35_0_8B.id, result.recommendedChatModelID)
            assertEquals("Tiny Salk", result.recommendedModelName)
            assertTrue(result.recommendedFastMode)
            assertFalse(result.recommendedPreloadVoice)
            assertFalse(result.recommendedPreloadChat)
        }
    }

    @Test
    fun friendlyLabelsAndPreferencesDefaultsAvoidTechnicalJargon() {
        assertEquals("Dedicated AI chip", AcceleratorClass.AI_CHIP.displayName)
        assertEquals("Fast graphics processor", AcceleratorClass.FAST_GPU.displayName)
        assertEquals("Standard processor", AcceleratorClass.STANDARD_CPU.displayName)
        assertEquals("Very fast", DeviceSpeedTier.FAST.displayName)
        assertEquals("Smooth", DeviceSpeedTier.BALANCED.displayName)
        assertEquals("Compact", DeviceSpeedTier.LIGHT.displayName)

        val prefs = AppPreferences()
        assertFalse(prefs.showsSpeed)
        assertFalse(prefs.hasRunDeviceCheck)
        assertFalse(prefs.diskAssistedContext)
        assertFalse(prefs.hasUserCustomizedBudgets)
    }

    @Test
    fun calibratesReasoningAndResponseBudgetsAcrossAllHardwareTiers() {
        // 1. Entry / 6 GB or Standard CPU -> 512 / 1024
        val entry6Gb = DeviceRecommender.evaluate(
            accelerator = AcceleratorClass.FAST_GPU,
            computeScoreMs = 150L,
            memoryScoreMs = 80L,
            physicalRamBytes = 6_000_000_000L,
            availableRamBytes = 3_000_000_000L,
            freeStorageBytes = 16_000_000_000L,
        )
        assertEquals(512, entry6Gb.recommendedReasoningBudget)
        assertEquals(1024, entry6Gb.recommendedMaxResponseTokens)
        assertTrue(entry6Gb.budgetCalibrationReason.isNotBlank())

        val cpu12Gb = DeviceRecommender.evaluate(
            accelerator = AcceleratorClass.STANDARD_CPU,
            computeScoreMs = 200L,
            memoryScoreMs = 100L,
            physicalRamBytes = 12_000_000_000L,
            availableRamBytes = 6_000_000_000L,
            freeStorageBytes = 32_000_000_000L,
        )
        assertEquals(512, cpu12Gb.recommendedReasoningBudget)
        assertEquals(1024, cpu12Gb.recommendedMaxResponseTokens)

        // 2. Mid / 8 GB Fast GPU -> 1024 / 2048
        val mid8Gb = DeviceRecommender.evaluate(
            accelerator = AcceleratorClass.FAST_GPU,
            computeScoreMs = 120L,
            memoryScoreMs = 70L,
            physicalRamBytes = 8_589_934_592L,
            availableRamBytes = 4_500_000_000L,
            freeStorageBytes = 32_000_000_000L,
        )
        assertEquals(1024, mid8Gb.recommendedReasoningBudget)
        assertEquals(2048, mid8Gb.recommendedMaxResponseTokens)

        // 3. Flagship 12 GB AI Chip -> 1536 / 2560
        val flagship12Gb = DeviceRecommender.evaluate(
            accelerator = AcceleratorClass.AI_CHIP,
            computeScoreMs = 80L,
            memoryScoreMs = 50L,
            physicalRamBytes = 12_000_000_000L,
            availableRamBytes = 6_000_000_000L,
            freeStorageBytes = 40_000_000_000L,
        )
        assertEquals(1536, flagship12Gb.recommendedReasoningBudget)
        assertEquals(2560, flagship12Gb.recommendedMaxResponseTokens)

        // 4. Flagship 16 GB+ AI Chip -> 2048 / 3072
        val flagship16Gb = DeviceRecommender.evaluate(
            accelerator = AcceleratorClass.AI_CHIP,
            computeScoreMs = 75L,
            memoryScoreMs = 45L,
            physicalRamBytes = 16_000_000_000L,
            availableRamBytes = 9_000_000_000L,
            freeStorageBytes = 64_000_000_000L,
        )
        assertEquals(2048, flagship16Gb.recommendedReasoningBudget)
        assertEquals(3072, flagship16Gb.recommendedMaxResponseTokens)

        // 5. KMP Bridge JSON exposes calibrated budgets to iOS
        val jsonStr = SalkSharedBridge.deviceBenchmarkTier(
            acceleratorRaw = "AI_CHIP",
            computeScoreMs = 80L,
            memoryScoreMs = 50L,
            physicalRamBytes = 12_000_000_000L,
            availableRamBytes = 6_000_000_000L,
            freeStorageBytes = 40_000_000_000L,
        )
        val decoded = json.decodeFromString(DeviceBenchmarkResult.serializer(), jsonStr)
        assertEquals(1536, decoded.recommendedReasoningBudget)
        assertEquals(2560, decoded.recommendedMaxResponseTokens)
        assertTrue(decoded.recommendedPreloadVoiceOnLaunch)
        assertTrue(decoded.budgetCalibrationReason.contains("12 GB"))

        // 6. Anti-crash 8 GB guard: disable voice preload on <= 8 GB phones, enable on 10 GB+
        assertFalse(entry6Gb.recommendedPreloadVoiceOnLaunch)
        assertFalse(mid8Gb.recommendedPreloadVoiceOnLaunch)
        assertTrue(flagship12Gb.recommendedPreloadVoiceOnLaunch)
        assertTrue(flagship16Gb.recommendedPreloadVoiceOnLaunch)

        val bridge8GbJson = SalkSharedBridge.deviceBenchmarkTier(
            acceleratorRaw = "FAST_GPU",
            computeScoreMs = 26L,
            memoryScoreMs = 263L,
            physicalRamBytes = 7_788_982_272L, // ~7.25 GiB (8 GB class)
            availableRamBytes = 4_200_000_000L,
            freeStorageBytes = 90_000_000_000L,
        )
        val decoded8Gb = json.decodeFromString(DeviceBenchmarkResult.serializer(), bridge8GbJson)
        assertFalse(decoded8Gb.recommendedPreloadVoiceOnLaunch)
        assertEquals(1024, decoded8Gb.recommendedReasoningBudget)
        assertEquals(2048, decoded8Gb.recommendedMaxResponseTokens)
    }
}
