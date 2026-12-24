package com.binarybears.salk.core

import com.binarybears.salk.core.catalog.ByteFormatting
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelCategory
import com.binarybears.salk.core.downloads.Sha256Verifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ModelCatalogTest {
    @Test
    fun shippedModelsKeepTheirFiles() {
        assertEquals(7, ModelCatalog.all.size)
        assertEquals(3, ModelCatalog.chatModels.size)
        assertEquals(2, ModelCatalog.sttModels.size)
        assertEquals(2, ModelCatalog.ttsModels.size)

        // Pin exact QVAC 0.28.0 IDs, srcs, sizes, and SHA-256 checksums.
        assertEquals("QWEN3_5_4B_MULTIMODAL_Q4_K_M", ModelCatalog.qwen35_4B.id)
        assertEquals(2_740_937_888L, ModelCatalog.qwen35_4B.expectedSize)
        assertEquals(
            "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4",
            ModelCatalog.qwen35_4B.sha256Checksum,
        )

        assertEquals("QWEN3_5_2B_MULTIMODAL_Q4_K_M", ModelCatalog.qwen35_2B.id)
        assertEquals(1_280_835_840L, ModelCatalog.qwen35_2B.expectedSize)
        assertEquals("QWEN3_5_0_8B_MULTIMODAL_Q4_K_M", ModelCatalog.qwen35_0_8B.id)
        assertEquals(532_517_120L, ModelCatalog.qwen35_0_8B.expectedSize)

        assertEquals("PARAKEET_TRANSCRIBEPSY_250M_EU_Q8_0", ModelCatalog.transcribePsyEU.id)
        assertEquals(307_402_624L, ModelCatalog.transcribePsyEU.expectedSize)
        assertEquals(0L, ModelCatalog.transcribePsyEU.companionSize)

        assertEquals("PARAKEET_TRANSCRIBEPSY2_250M_Q8_0", ModelCatalog.transcribePsy2.id)
        assertEquals(304_893_824L, ModelCatalog.transcribePsy2.expectedSize)
        assertEquals(0L, ModelCatalog.transcribePsy2.companionSize)

        assertEquals("TTS_MULTILINGUAL_SUPERTONIC3_Q8_0", ModelCatalog.supertonic3Q8.id)
        assertEquals(126_745_792L, ModelCatalog.supertonic3Q8.expectedSize)
        assertEquals("TTS_MULTILINGUAL_SUPERTONIC3_Q4_0", ModelCatalog.supertonic3Q4.id)
        assertEquals(84_658_368L, ModelCatalog.supertonic3Q4.expectedSize)

        for (model in ModelCatalog.all) {
            assertTrue(Sha256Verifier.isValidSha256Hex(model.sha256Checksum), "Invalid SHA-256 for ${model.id}")
            assertTrue(model.src.startsWith("registry://"), "Expected registry URI for ${model.id}")
            assertNotNull(ModelCatalog.model(model.id))
            assertNotNull(ModelCatalog.modelForModelId(model.modelId))
            assertNotNull(ModelCatalog.modelForSource(model.src))
        }
    }

    @Test
    fun ramRecommendationsSelectAppropriately() {
        assertEquals(ModelCatalog.qwen35_4B, ModelCatalog.recommendedChatModel(8_589_934_592L))
        assertEquals(ModelCatalog.qwen35_2B, ModelCatalog.recommendedChatModel(6_000_000_000L))
        assertEquals(ModelCatalog.qwen35_0_8B, ModelCatalog.recommendedChatModel(4_000_000_000L))
    }

    @Test
    fun byteFormattingMatchesExpectedOutputs() {
        assertEquals("2.74 GB", ByteFormatting.formatBytes(2_740_937_888L))
        assertEquals("307.4 MB", ByteFormatting.formatBytes(307_402_624L))
        assertEquals("1.5 KB", ByteFormatting.formatBytes(1_500L))
        assertEquals("512 B", ByteFormatting.formatBytes(512L))
        assertEquals("2.7 GB", ByteFormatting.formatShort(2_740_937_888L))
        assertEquals("307 MB", ByteFormatting.formatShort(307_402_624L))
        assertEquals("25.0 MB/s", ByteFormatting.formatRate(25_000_000.0))
        assertEquals("500 KB/s", ByteFormatting.formatRate(500_000.0))
        assertEquals("0 KB/s", ByteFormatting.formatRate(0.0))
    }

    @Test
    fun categoriesAndDefaultsAreConsistent() {
        assertEquals(ModelCatalog.qwen35_4B, ModelCatalog.defaultModel(ModelCategory.CHAT))
        assertEquals(ModelCatalog.transcribePsyEU, ModelCatalog.defaultModel(ModelCategory.STT))
        assertEquals(ModelCatalog.supertonic3Q8, ModelCatalog.defaultModel(ModelCategory.TTS))
    }
}
