package com.binarybears.salk.core

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.AcceleratorClass
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.DeviceRecommender
import com.binarybears.salk.core.domain.DeviceSpeedTier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeviceRecommenderTest {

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
    }
}
