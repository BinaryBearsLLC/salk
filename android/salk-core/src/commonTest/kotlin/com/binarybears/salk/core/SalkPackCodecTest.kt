package com.binarybears.salk.core

import com.binarybears.salk.core.bridge.SalkSharedBridge
import com.binarybears.salk.core.bridge.SharedCaseEvaluationOutcome
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.DeviceBenchmarkResult
import com.binarybears.salk.core.domain.DeviceSpeedTier
import com.binarybears.salk.core.domain.KnowledgeChunk
import com.binarybears.salk.core.domain.KnowledgePack
import com.binarybears.salk.core.domain.SalkPackCodec
import com.binarybears.salk.core.domain.VoicePacePreset
import com.binarybears.salk.core.domain.VoicePauseTolerance
import com.binarybears.salk.core.eval.SALK_EVAL_SUITE_VERSION
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SalkPackCodecTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun roundTripsKnowledgePackPreservingSectionsPagesAndImageRefs() {
        val pack = KnowledgePack(
            id = "pack-1",
            title = "Alpine Safety Field Guide",
            description = "Offline mountain safety handbook",
            sourceType = "pdf",
            chunkCount = 2,
            sizeBytes = 2048L,
            sectionTitles = listOf("Radio", "Water"),
        )
        val chunks = listOf(
            KnowledgeChunk(
                id = "c-2",
                packId = "pack-1",
                sectionHeading = "Water",
                pageNumber = 2,
                content = "Boil water for 30 minutes at high altitude.",
                imageRefs = listOf("fig_boil.png"),
                orderIndex = 1,
            ),
            KnowledgeChunk(
                id = "c-1",
                packId = "pack-1",
                sectionHeading = "Radio",
                pageNumber = 1,
                content = "Use Channel 7B (156.35 MHz).",
                orderIndex = 0,
            ),
        )

        val encoded = SalkPackCodec.encode(pack, chunks)
        val decoded = SalkPackCodec.decode(encoded)
        assertEquals(SalkPackCodec.CURRENT_FORMAT_VERSION, decoded.formatVersion)
        assertEquals("Alpine Safety Field Guide", decoded.title)
        assertEquals("Offline mountain safety handbook", decoded.description)
        assertEquals(2, decoded.sections.size)
        assertEquals("Radio", decoded.sections[0].heading)
        assertEquals(1, decoded.sections[0].pageNumber)
        assertEquals("Water", decoded.sections[1].heading)
        assertEquals(2, decoded.sections[1].pageNumber)
        assertEquals(listOf("fig_boil.png"), decoded.sections[1].imageRefs)

        val restored = SalkPackCodec.toChunks("new-pack", decoded)
        assertEquals(2, restored.size)
        assertEquals("new-pack", restored[0].packId)
        assertEquals(0, restored[0].orderIndex)
        assertEquals(1, restored[1].orderIndex)
        assertEquals(listOf("fig_boil.png"), restored[1].imageRefs)
    }

    @Test
    fun decodesLegacyMinimalSalkPackJsonAndBuildsCleanFilenames() {
        val legacyJson = """
            {
              "title": "Trail Notes",
              "description": "Quick guide",
              "sections": [
                { "heading": "Shelter", "content": "Pitch above flood lines." }
              ]
            }
        """.trimIndent()
        val decoded = SalkPackCodec.decode(legacyJson)
        assertEquals("Trail Notes", decoded.title)
        assertEquals(1, decoded.sections.size)
        assertEquals("Shelter", decoded.sections[0].heading)

        assertEquals("alpine-safety-field-guide.salkpack", SalkPackCodec.suggestedFilename("Alpine Safety Field Guide!"))
        assertEquals("knowledge-pack.salkpack", SalkPackCodec.suggestedFilename("   "))
    }

    @Test
    fun salkSharedBridgeExposesSwiftFriendlyHelpersAcrossAllDomains() {
        val prompts = SalkSharedBridge.allStarterPrompts()
        assertTrue(prompts.size >= 100)
        assertEquals(com.binarybears.salk.core.domain.StarterPrompts.all.size, prompts.size)
        assertTrue(SalkSharedBridge.starterPromptsJson().startsWith("["))
        assertEquals(SALK_EVAL_SUITE_VERSION, SalkSharedBridge.evalSuiteVersion())
        assertTrue(SalkSharedBridge.evalCasesJson().contains("tp_01_remember_explicit"))

        val chunkedJson = SalkSharedBridge.chunkTextToJson("p1", "# Intro\n\nHello offline world.")
        val chunks = json.decodeFromString(ListSerializer(KnowledgeChunk.serializer()), chunkedJson)
        assertEquals(1, chunks.size)
        assertEquals("Intro", chunks[0].sectionHeading)

        val evalJson = SalkSharedBridge.evaluateCaseJson(
            caseId = "rh_03_strict_json_output",
            responseText = """{"planet":"Mars","moons":2,"offline":true}""",
            toolCallsJson = "[]",
        )
        val outcome = json.decodeFromString(SharedCaseEvaluationOutcome.serializer(), evalJson)
        assertTrue(outcome.passed)

        val memCap = SalkSharedBridge.computeMemoryCapTokens(
            physicalRamBytes = 12_000_000_000L,
            availableRamBytes = 6_000_000_000L,
            modelActiveRamBytes = ModelCatalog.qwen35_4B.estimatedActiveRAMBytes,
            allowDiskExtension = false,
            freeDiskBytes = 20_000_000_000L,
        )
        assertEquals(8192, memCap)

        val benchJson = SalkSharedBridge.deviceBenchmarkTier(
            acceleratorRaw = "AI_CHIP",
            computeScoreMs = 80L,
            memoryScoreMs = 60L,
            physicalRamBytes = 12_000_000_000L,
            availableRamBytes = 5_000_000_000L,
            freeStorageBytes = 32_000_000_000L,
        )
        val bench = json.decodeFromString(DeviceBenchmarkResult.serializer(), benchJson)
        assertEquals(DeviceSpeedTier.FAST, bench.speedTier)

        assertEquals(VoicePacePreset.RELAXED, VoicePacePreset.fromSpeed(0.88))
        assertEquals(VoicePacePreset.NORMAL, VoicePacePreset.fromSpeed(1.0))
        assertEquals(VoicePacePreset.BRISK, VoicePacePreset.fromSpeed(1.15))
        assertEquals(750L, VoicePauseTolerance.QUICK.silenceMs)
        assertEquals(1150L, VoicePauseTolerance.BALANCED.silenceMs)
        assertEquals(1750L, VoicePauseTolerance.PATIENT.silenceMs)
        assertFalse(SalkSharedBridge.suggestedSalkPackFilename("First Aid").contains(" "))
    }
}
