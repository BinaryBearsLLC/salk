package com.binarybears.salk.core

import com.binarybears.salk.core.bridge.SalkSharedBridge
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelCategory
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.CustomModelCompatibility
import com.binarybears.salk.core.domain.CustomModelEntry
import com.binarybears.salk.core.domain.CustomModelPrecheckResult
import com.binarybears.salk.core.domain.CustomModelRegistryCodec
import com.binarybears.salk.core.domain.CustomModelValidator
import com.binarybears.salk.core.domain.VoicePacePreset
import com.binarybears.salk.core.domain.VoicePauseTolerance
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CustomModelValidatorTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun normalizeDownloadUrlConvertsHfBlobAndRejectsNonHttps() {
        val hfBlob = "https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/blob/main/Qwen3.5-0.8B-Q4_K_M.gguf"
        val normalized = CustomModelValidator.normalizeDownloadUrl(hfBlob).getOrThrow()
        assertEquals(
            "https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/main/Qwen3.5-0.8B-Q4_K_M.gguf",
            normalized,
        )

        assertTrue(CustomModelValidator.normalizeDownloadUrl("http://example.com/model.gguf").isFailure)
        assertTrue(CustomModelValidator.normalizeDownloadUrl("file:///tmp/model.gguf").isFailure)
        assertTrue(CustomModelValidator.normalizeDownloadUrl("   ").isFailure)
        assertTrue(CustomModelValidator.normalizeDownloadUrl("https://localhost/a.gguf").isFailure)
    }

    @Test
    fun ggufMagicHeaderDetectionMatchesExactBytes() {
        val valid = byteArrayOf(0x47, 0x47, 0x55, 0x46, 0x03, 0x00, 0x00, 0x00)
        val html = "<!DO".encodeToByteArray()
        val short = byteArrayOf(0x47, 0x47, 0x55)

        assertTrue(CustomModelValidator.isGgufMagicHeader(valid))
        assertTrue(CustomModelValidator.isGgufMagicHeader(0x47, 0x47, 0x55, 0x46))
        assertTrue(SalkSharedBridge.isGgufMagicHeaderBytes(0x47, 0x47, 0x55, 0x46))
        assertFalse(CustomModelValidator.isGgufMagicHeader(html))
        assertFalse(CustomModelValidator.isGgufMagicHeader(short))
    }

    @Test
    fun infersQuantizationParametersAndDisplayName() {
        val file = "Llama-3.2-3B-Instruct-Q4_K_M.gguf"
        assertEquals("Q4_K_M", CustomModelValidator.inferQuantization(file))
        assertEquals("3B", CustomModelValidator.inferParameterCount(file))
        assertEquals("Llama 3.2 3B Instruct", CustomModelValidator.suggestDisplayName(file))

        val iqFile = "gemma-2-2b-it.IQ4_XS.gguf"
        assertEquals("IQ4_XS", CustomModelValidator.inferQuantization(iqFile))
        assertEquals("2B", CustomModelValidator.inferParameterCount(iqFile))
    }

    @Test
    fun evaluatesCompatibleTightAndIncompatibleVerdicts() {
        val deviceRam12Gb = 12_000_000_000L
        val availRam6Gb = 6_000_000_000L
        val freeDisk30Gb = 30_000_000_000L

        val compatible = CustomModelValidator.evaluateCompatibility(
            fileName = "SmolLM2-1.7B-Instruct-Q4_K_M.gguf",
            fileSizeBytes = 1_100_000_000L,
            hasGgufHeader = true,
            physicalRamBytes = deviceRam12Gb,
            availableRamBytes = availRam6Gb,
            freeDiskBytes = freeDisk30Gb,
        )
        assertEquals(CustomModelCompatibility.COMPATIBLE, compatible.compatibility)
        assertTrue(compatible.isAllowedToInstall)
        assertTrue(compatible.blockingReasons.isEmpty())

        val tight = CustomModelValidator.evaluateCompatibility(
            fileName = "Mistral-7B-Instruct-Q6_K.gguf",
            fileSizeBytes = 5_800_000_000L,
            hasGgufHeader = true,
            physicalRamBytes = deviceRam12Gb,
            availableRamBytes = availRam6Gb,
            freeDiskBytes = freeDisk30Gb,
        )
        assertEquals(CustomModelCompatibility.TIGHT_WARNING, tight.compatibility)
        assertTrue(tight.isAllowedToInstall)
        assertTrue(tight.warnings.isNotEmpty())

        val tooLargeRam = CustomModelValidator.evaluateCompatibility(
            fileName = "Llama-3.3-70B-Q4_K_M.gguf",
            fileSizeBytes = 42_000_000_000L,
            hasGgufHeader = true,
            physicalRamBytes = deviceRam12Gb,
            availableRamBytes = availRam6Gb,
            freeDiskBytes = 100_000_000_000L,
        )
        assertEquals(CustomModelCompatibility.INCOMPATIBLE, tooLargeRam.compatibility)
        assertFalse(tooLargeRam.isAllowedToInstall)

        val badHeader = CustomModelValidator.evaluateCompatibility(
            fileName = "not-a-model.html",
            fileSizeBytes = 50_000_000L,
            hasGgufHeader = false,
            physicalRamBytes = deviceRam12Gb,
            availableRamBytes = availRam6Gb,
            freeDiskBytes = freeDisk30Gb,
        )
        assertEquals(CustomModelCompatibility.INCOMPATIBLE, badHeader.compatibility)
        assertFalse(badHeader.hasGgufHeader)

        val lowDisk = CustomModelValidator.evaluateCompatibility(
            fileName = "Qwen3.5-2B-Q4_K_M.gguf",
            fileSizeBytes = 1_500_000_000L,
            hasGgufHeader = true,
            physicalRamBytes = deviceRam12Gb,
            availableRamBytes = availRam6Gb,
            freeDiskBytes = 500_000_000L,
        )
        assertEquals(CustomModelCompatibility.INCOMPATIBLE, lowDisk.compatibility)
        assertFalse(lowDisk.freeDiskOk)
    }

    @Test
    fun registryCodecAndBridgeRoundTripCleanly() {
        val entry = CustomModelEntry(
            id = "CUSTOM_TEST_12345678",
            displayName = "Tiny Test Model",
            localFileName = "custom-test-12345678.gguf",
            sourceUrl = "https://huggingface.co/example/repo/resolve/main/tiny-Q4_K_M.gguf",
            fileSizeBytes = 600_000_000L,
            quantization = "Q4_K_M",
            parameterEstimate = "0.8B",
            addedAtEpochMs = 1_735_000_000_000L,
        )
        val encoded = CustomModelRegistryCodec.encode(listOf(entry))
        val decoded = CustomModelRegistryCodec.decode(encoded)
        assertEquals(listOf(entry), decoded)

        val descriptor = entry.toModelDescriptor("/sandbox/models/custom/${entry.localFileName}")
        assertTrue(descriptor.isCustom)
        assertEquals("/sandbox/models/custom/${entry.localFileName}", descriptor.customLocalPath)
        assertEquals(ModelCategory.CHAT, descriptor.category)

        val prefs = AppPreferences(selectedChatModelID = entry.id)
        assertEquals(entry.id, prefs.resolvedChatModel(listOf(descriptor)).id)

        val bridgeJson = SalkSharedBridge.evaluateCustomModelPrecheckJson(
            fileName = "Qwen3.5-0.8B-Q4_K_M.gguf",
            fileSizeBytes = 532_517_120L,
            hasGgufHeader = true,
            physicalRamBytes = 8_589_934_592L,
            availableRamBytes = 4_500_000_000L,
            freeDiskBytes = 20_000_000_000L,
        )
        val parsed = json.decodeFromString(CustomModelPrecheckResult.serializer(), bridgeJson)
        assertEquals(CustomModelCompatibility.COMPATIBLE, parsed.compatibility)
    }

    @Test
    fun allBuiltInCatalogModelsAndVoicePresetsRemainIntact() {
        // Every single built-in chat LLM (0.8B, 2B, 4B), Parakeet STT, and Supertonic 3 TTS must be present & valid.
        val expectedChatIds = setOf(
            ModelCatalog.qwen35_0_8B.id,
            ModelCatalog.qwen35_2B.id,
            ModelCatalog.qwen35_4B.id,
        )
        assertEquals(expectedChatIds, ModelCatalog.chatModels.map { it.id }.toSet())
        assertTrue(ModelCatalog.sttModels.any { it.id == ModelCatalog.transcribePsyEU.id })
        assertTrue(ModelCatalog.sttModels.any { it.id == ModelCatalog.transcribePsy2.id })
        assertTrue(ModelCatalog.ttsModels.any { it.id == ModelCatalog.supertonic3Q8.id })
        assertTrue(ModelCatalog.ttsModels.any { it.id == ModelCatalog.supertonic3Q4.id })

        for (model in ModelCatalog.all) {
            assertFalse(model.isCustom, "Built-in model ${model.id} must not be marked custom")
            assertEquals(64, model.sha256Checksum.length, "Built-in model ${model.id} must have pinned SHA-256")
            assertTrue(model.expectedSize > 0L)
            assertNotNull(ModelCatalog.model(model.id))
        }

        // Verify Voice Pace & Pause Tolerance presets
        assertEquals(0.88, VoicePacePreset.RELAXED.speedMultiplier)
        assertEquals(1.0, VoicePacePreset.NORMAL.speedMultiplier)
        assertEquals(1.15, VoicePacePreset.BRISK.speedMultiplier)
        assertEquals(750L, VoicePauseTolerance.QUICK.silenceMs)
        assertEquals(1150L, VoicePauseTolerance.BALANCED.silenceMs)
        assertEquals(1750L, VoicePauseTolerance.PATIENT.silenceMs)
    }
}
