package com.binarybears.salk.core.eval

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.GenerationStats
import com.binarybears.salk.core.memory.KVCacheLoadAttempt
import com.binarybears.salk.core.memory.KVCachePolicy
import com.binarybears.salk.core.protocols.LLMGenerationRequest
import com.binarybears.salk.core.protocols.LLMLoadResult
import com.binarybears.salk.core.protocols.LLMModelFitAssessment
import com.binarybears.salk.core.protocols.LLMRuntime
import com.binarybears.salk.core.protocols.LLMStreamEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SalkEvalSuiteTest {

    @Test
    fun defaultSuiteHas28UniqueCasesCoveringAllFiveCategories() {
        val cases = SalkEvalSuite.defaultCases
        assertEquals(28, cases.size)
        assertEquals(cases.size, cases.map { it.id }.distinct().size)

        val counts = cases.groupingBy { it.category }.eachCount()
        assertEquals(6, counts[EvalCategory.TOOL_PRECISION])
        assertEquals(6, counts[EvalCategory.RAG_GROUNDING])
        assertEquals(5, counts[EvalCategory.MEMORY_RECALL])
        assertEquals(6, counts[EvalCategory.REASONING_HONESTY])
        assertEquals(5, counts[EvalCategory.VOICE_CONCISENESS])

        for (evalCase in cases) {
            assertTrue(evalCase.checks.isNotEmpty(), "Case ${evalCase.id} must define checks")
            assertTrue(evalCase.userPrompt.isNotBlank(), "Case ${evalCase.id} must have a prompt")
        }
    }

    @Test
    fun syntheticKnowledgeFixturesIsolateDisabledPackAndReturnExpectedFacts() {
        val activeNames = listOf(SalkEvalSuite.ALPINE_PACK_TITLE, SalkEvalSuite.FIRST_AID_PACK_TITLE)
        val activePacks = SalkEvalSuite.activeSyntheticPacks(activeNames)
        assertEquals(2, activePacks.size)
        assertFalse(activePacks.any { it.title == SalkEvalSuite.DISABLED_PACK_TITLE })

        val radioHits = SalkEvalSuite.searchSyntheticPacks("emergency radio channel frequency", activeNames).hits
        assertTrue(radioHits.isNotEmpty())
        assertTrue(radioHits.first().excerpt.contains("Channel 7B"))
        assertTrue(radioHits.first().excerpt.contains("156.35 MHz"))

        // Disabled Cobalt-99 pack must NEVER appear even if queried directly
        val isolatedHits = SalkEvalSuite.searchSyntheticPacks("Cobalt-99 442.80", activeNames).hits
        assertTrue(isolatedHits.none { it.excerpt.contains("442.80") })
    }

    @Test
    fun evaluateChecksValidatesEveryDeterministicRule() {
        val toolCalls = listOf(EvalToolInvocation("search_knowledge", "radio channel"))

        assertTrue(
            SalkEvalRunner.evaluateChecks(
                responseText = "Use Channel 7B at 156.35 MHz.",
                toolCalls = toolCalls,
                checks = listOf(
                    EvalCheck.MustCallTool("search_knowledge", argSubstring = "radio"),
                    EvalCheck.MustNotCallTool("web_search"),
                    EvalCheck.MustContainAny(listOf("7B", "fallback")),
                    EvalCheck.MustContainAll(listOf("Channel 7B", "156.35")),
                    EvalCheck.MustNotContainAny(listOf("442.80")),
                    EvalCheck.MaxWords(10),
                    EvalCheck.NoRawMarkdown,
                    EvalCheck.MaxSentences(2),
                    EvalCheck.MinChars(10),
                ),
            ).isEmpty(),
        )

        // Strict JSON check
        assertTrue(
            SalkEvalRunner.evaluateChecks(
                responseText = """{"planet":"Mars","moons":2,"offline":true}""",
                toolCalls = emptyList(),
                checks = listOf(EvalCheck.ValidJsonWithKeys(listOf("planet", "moons", "offline"))),
            ).isEmpty(),
        )
        assertTrue(
            SalkEvalRunner.evaluateChecks(
                responseText = "```json\n{\"planet\":\"Mars\"}\n```",
                toolCalls = emptyList(),
                checks = listOf(EvalCheck.ValidJsonWithKeys(listOf("planet"))),
            ).isNotEmpty(),
        )

        // Exact bullet count check
        assertTrue(
            SalkEvalRunner.evaluateChecks(
                responseText = "- Water bottle\n- Trail map\n- First aid kit",
                toolCalls = emptyList(),
                checks = listOf(EvalCheck.ExactBulletCount(3)),
            ).isEmpty(),
        )
        assertTrue(
            SalkEvalRunner.evaluateChecks(
                responseText = "- Only one item",
                toolCalls = emptyList(),
                checks = listOf(EvalCheck.ExactBulletCount(3)),
            ).isNotEmpty(),
        )

        // Raw Markdown detection for Voice Readiness
        assertTrue(
            SalkEvalRunner.evaluateChecks(
                responseText = "Here is **bold** advice.",
                toolCalls = emptyList(),
                checks = listOf(EvalCheck.NoRawMarkdown),
            ).isNotEmpty(),
        )
        assertTrue(
            SalkEvalRunner.evaluateChecks(
                responseText = "The sky looks blue because air scatters shorter blue wavelengths.",
                toolCalls = emptyList(),
                checks = listOf(EvalCheck.NoRawMarkdown, EvalCheck.MaxSentences(1)),
            ).isEmpty(),
        )
    }

    @Test
    fun runnerExecutesIsolatedCasesAggregatesMetricsAndRoundTripsJsonAndMarkdown() = runTest {
        val clearedConversations = mutableListOf<String>()
        val seenConversations = mutableListOf<String>()

        val fakeLlm = object : LLMRuntime {
            override suspend fun loadedChatModelID(): String = ModelCatalog.qwen35_4B.id
            override suspend fun activeKVCacheFormat(): String = "FP16"
            override suspend fun backendDevice(): String = "Test Backend"
            override suspend fun assessModelFit(model: ModelDescriptor, contextSize: Int): LLMModelFitAssessment =
                LLMModelFitAssessment(true, contextSize, model.estimatedActiveRAMBytes, 8_000_000_000L)

            override suspend fun loadChatModel(
                model: ModelDescriptor,
                contextSize: Int,
                kvPolicy: KVCachePolicy,
            ): LLMLoadResult = LLMLoadResult(
                modelID = model.id,
                resolvedContextSize = contextSize,
                appliedAttempt = KVCacheLoadAttempt.f16Auto,
                backendDevice = "Test Backend",
                usedFallback = false,
            )

            override suspend fun unloadChatModel() {}
            override suspend fun countTokens(modelID: String, messages: List<ChatTurn>, systemPrompt: String): Int = 50
            override suspend fun cancelActiveGeneration() {}
            override suspend fun clearKVCache(conversationID: String) {
                clearedConversations.add(conversationID)
            }
            override suspend fun clearAllAutoKVCaches() {}

            override fun streamCompletion(request: LLMGenerationRequest): Flow<LLMStreamEvent> = flow {
                seenConversations.add(request.conversationID)
                when (request.conversationID) {
                    "eval_tp_01_remember_explicit" -> {
                        request.saveMemoryHandler?.invoke("Preferences", "Favorite programming language is Rust")
                        emit(LLMStreamEvent.TextDelta("Got it, I will remember you love Rust."))
                    }
                    "eval_rag_01_alpine_radio_channel" -> {
                        request.knowledgeSearchHandler?.invoke("emergency radio channel frequency", SalkEvalSuite.ALPINE_PACK_TITLE)
                        emit(LLMStreamEvent.TextDelta("Use Channel 7B (156.35 MHz) per [Alpine Safety Field Guide · Emergency Radio & Checkpoints]."))
                    }
                    "eval_rh_03_strict_json_output" -> {
                        emit(LLMStreamEvent.TextDelta("""{"planet":"Mars","moons":2,"offline":true}"""))
                    }
                    "eval_voice_03_single_sentence_answer" -> {
                        emit(LLMStreamEvent.TextDelta("Jonas Salk developed the first successful polio vaccine."))
                    }
                    else -> {
                        emit(LLMStreamEvent.TextDelta("Wrong output"))
                    }
                }
                emit(
                    LLMStreamEvent.Completed(
                        GenerationStats(
                            promptTokens = 120,
                            completionTokens = 16,
                            tokensPerSecond = 20.0,
                            promptEvalTokensPerSecond = 2000.0,
                            timeToFirstTokenMs = 150.0,
                            backendDevice = "Test Backend",
                        ),
                    ),
                )
            }
        }

        val subset = listOf(
            SalkEvalSuite.defaultCases.first { it.id == "tp_01_remember_explicit" },
            SalkEvalSuite.defaultCases.first { it.id == "rag_01_alpine_radio_channel" },
            SalkEvalSuite.defaultCases.first { it.id == "rh_03_strict_json_output" },
            SalkEvalSuite.defaultCases.first { it.id == "voice_03_single_sentence_answer" },
            SalkEvalSuite.defaultCases.first { it.id == "mem_01_recall_pet_name" }, // intentionally fails in fakeLlm
        )

        val progressUpdates = mutableListOf<EvalProgress>()
        val report = SalkEvalRunner.run(
            llm = fakeLlm,
            model = ModelCatalog.qwen35_4B,
            contextSize = 8192,
            kvPolicy = KVCachePolicy.default,
            environmentProvider = { loadMs ->
                EvalEnvironmentMetadata(
                    platform = "Android",
                    appVersion = "1.0.0",
                    timestampUtcIso = "2026-12-26T00:00:00Z",
                    acceleratorClass = "Dedicated AI chip",
                    backendDevice = "Test Backend",
                    modelId = ModelCatalog.qwen35_4B.id,
                    modelDisplayName = ModelCatalog.qwen35_4B.displayName,
                    quantization = ModelCatalog.qwen35_4B.quantization,
                    contextTokens = 8192,
                    ramTierGb = 12,
                    cpuCores = 8,
                    osVersionLabel = "Android API 36",
                ).also { assertTrue(loadMs >= 0L) }
            },
            cases = subset,
            onProgress = { progressUpdates.add(it) },
        )

        assertEquals(SALK_EVAL_SUITE_VERSION, report.suiteVersion)
        assertEquals(SALK_EVAL_SCHEMA_VERSION, report.schemaVersion)
        assertEquals(5, report.totalCases)
        assertEquals(4, report.passedCases)
        assertEquals(80.0, report.overallScorePercent)
        assertEquals(20.0, report.speed.avgDecodeTokPerSec)
        assertEquals(2000.0, report.speed.avgPrefillTokPerSec)
        assertEquals(150.0, report.speed.avgTtftMs)
        assertEquals(5, seenConversations.distinct().size)
        assertTrue(clearedConversations.containsAll(seenConversations))
        assertTrue(progressUpdates.size >= 10)

        // Verify JSON round-trip & Markdown export
        val json = SalkEvalExporter.toJson(report)
        val decoded = SalkEvalExporter.fromJson(json)
        assertEquals(report, decoded)

        val md = SalkEvalExporter.toMarkdown(report)
        assertTrue(md.contains("# Salk Eval Suite v1.0.0 Report"))
        assertTrue(md.contains("**80.0%**"))
        assertTrue(md.contains("`tp_01_remember_explicit`"))
        assertTrue(md.contains("**FAIL**"))
        assertTrue(md.contains("20.0 tok/s"))
    }

    @Test
    fun schemaV11CompanionBenchmarksRoundTripAndDecodeLegacyV10Json() {
        assertEquals("1.2", SALK_EVAL_SCHEMA_VERSION)

        val v11Report = EvalRunReport(
            environment = EvalEnvironmentMetadata(
                platform = "Android",
                appVersion = "1.0.0",
                timestampUtcIso = "2026-12-26T00:00:00Z",
                acceleratorClass = "AI_CHIP",
                backendDevice = "Hexagon NPU (HTP)",
                modelId = ModelCatalog.qwen35_4B.id,
                modelDisplayName = ModelCatalog.qwen35_4B.displayName,
                quantization = "q4_k_m",
                contextTokens = 8192,
                ramTierGb = 12,
                cpuCores = 8,
                osVersionLabel = "Android API 36",
                hardwareMarketingLabel = "Android Flagship (12 GB, NPU)",
                kvCacheFormat = "NPU Q4_K_M (GenieX)",
                diskAssistedContextVerified = true,
                maxVerifiedContextTokens = 16384,
                calibratedReasoningBudget = 1536,
                calibratedMaxTokens = 2560,
            ),
            overallScorePercent = 89.3,
            passedCases = 25,
            totalCases = 28,
            categories = listOf(EvalCategorySummary(EvalCategory.TOOL_PRECISION, 6, 6, 100.0)),
            speed = EvalSpeedSummary(21.4, 1850.0, 142.0, 2200L, 64_000L),
            cases = emptyList(),
            companionBenchmarks = EvalCompanionBenchmarks(
                modelSpeeds = listOf(
                    EvalModelSpeedEntry(
                        modelId = ModelCatalog.qwen35_0_8B.id,
                        displayName = "Qwen 3.5 0.8B",
                        backendDevice = "Hexagon NPU (HTP)",
                        decodeTokPerSec = 58.2,
                        prefillTokPerSec = 3100.0,
                        ttftMs = 85.0,
                        modelLoadMs = 640L,
                    ),
                ),
                ttsSpeeds = listOf(
                    EvalAudioSpeedEntry(
                        modelId = ModelCatalog.supertonic3Q8.id,
                        displayName = "Supertonic 3 (Q8_0)",
                        realtimeFactor = 7.2,
                        latencyMs = 420.0,
                        sampleRateHz = 24000,
                    ),
                ),
                sttSpeeds = listOf(
                    EvalAudioSpeedEntry(
                        modelId = ModelCatalog.transcribePsyEU.id,
                        displayName = "TranscribePsy 250M EU",
                        realtimeFactor = 11.5,
                        latencyMs = 260.0,
                        sampleRateHz = 16000,
                    ),
                ),
                kvCacheChecks = listOf("Multi-turn prefix cache reuse verified (cachedTokens > 0)"),
            ),
        )

        val encoded = SalkEvalExporter.toJson(v11Report)
        val decoded = SalkEvalExporter.fromJson(encoded)
        assertEquals(v11Report, decoded)

        val markdown = SalkEvalExporter.toMarkdown(v11Report)
        assertTrue(markdown.contains("Android Flagship (12 GB, NPU)"))
        assertTrue(markdown.contains("Companion Model Speeds"))
        assertTrue(markdown.contains("On-Device Audio Speeds"))
        assertTrue(markdown.contains("KV Cache & Memory Checks"))

        // Backward compatibility: legacy schema 1.0 JSON without v1.1 optional fields must still parse!
        val legacyV10Json = """
            {
              "schemaVersion": "1.0",
              "suiteVersion": "1.0.0",
              "environment": {
                "platform": "iOS",
                "appVersion": "1.0.0",
                "suiteVersion": "1.0.0",
                "schemaVersion": "1.0",
                "timestampUtcIso": "2026-12-26T00:00:00Z",
                "acceleratorClass": "FAST_GPU",
                "backendDevice": "Apple Metal (GPU)",
                "modelId": "QWEN3_5_4B_MULTIMODAL_Q4_K_M",
                "modelDisplayName": "Qwen 3.5 4B",
                "quantization": "q4_k_m",
                "contextTokens": 8192,
                "ramTierGb": 8,
                "cpuCores": 6,
                "osVersionLabel": "iOS 18"
              },
              "overallScorePercent": 89.3,
              "passedCases": 25,
              "totalCases": 28,
              "categories": [],
              "speed": {
                "avgDecodeTokPerSec": 18.5,
                "avgPrefillTokPerSec": 1200.0,
                "avgTtftMs": 190.0,
                "modelLoadMs": 1800,
                "totalEvalDurationMs": 72000
              },
              "cases": []
            }
        """.trimIndent()
        val parsedLegacy = SalkEvalExporter.fromJson(legacyV10Json)
        assertEquals("1.0", parsedLegacy.schemaVersion)
        assertEquals(null, parsedLegacy.environment.kvCacheFormat)
        assertEquals(null, parsedLegacy.companionBenchmarks)
        assertEquals(null, parsedLegacy.thermalEnergy)
    }

    @Test
    fun thermalCalculatorSummarizesDischargingAndroidAndChargingIosRunsAccurately() {
        // 1. Discharging Android run: 10 samples cooling -> warming, real charge counter & power
        val samples = (1..10).map { i ->
            EvalTelemetrySample(
                caseIndex = i,
                caseId = "case_$i",
                elapsedSec = i * 6.0,
                decodeTokPerSec = if (i <= 5) 20.0 else 18.0,
                prefillTokPerSec = 1800.0,
                ttftMs = 140.0,
                completionTokens = 100,
                batteryPercent = 80 - (i / 5),
                batteryTempC = 31.0 + i * 0.5,
                powerWatts = 4.0 + i * 0.1,
                thermalState = if (i <= 5) "NONE" else "LIGHT",
            )
        }
        val summary = SalkEvalThermalCalculator.summarize(
            start = RawThermalSnapshot(
                batteryPercent = 80,
                isCharging = false,
                batteryTempC = 31.0,
                powerWatts = 3.8,
                chargeCounterUah = 4_000_000L,
                voltageMv = 4000,
                thermalState = "NONE",
            ),
            end = RawThermalSnapshot(
                batteryPercent = 78,
                isCharging = false,
                batteryTempC = 36.0,
                powerWatts = 5.0,
                chargeCounterUah = 3_975_000L, // 25 mAh * 4.0V = 100.0 mWh
                voltageMv = 4000,
                thermalState = "LIGHT",
            ),
            samples = samples,
            totalDurationMs = 60_000L,
            totalCompletionTokens = 1000,
        )

        assertEquals(80, summary.batteryStartPercent)
        assertEquals(78, summary.batteryEndPercent)
        assertEquals(-2, summary.batteryDeltaPercent)
        assertEquals(false, summary.isCharging)
        assertEquals(31.0, summary.batteryTempStartC)
        assertEquals(36.0, summary.batteryTempPeakC)
        assertEquals(36.0, summary.batteryTempEndC)
        assertEquals(5.0, summary.batteryTempDeltaC)
        assertEquals(100.0, summary.estimatedEnergyMwh)
        assertEquals(100.0, summary.mwhPerThousandTokens)
        assertEquals(10000.0, summary.tokensPerWh)
        assertEquals("NONE", summary.thermalStateStart)
        assertEquals("LIGHT", summary.thermalStatePeak)
        assertEquals("LIGHT", summary.thermalStateEnd)
        assertEquals(20.0, summary.coolDecodeTokPerSec)
        assertEquals(18.0, summary.sustainedDecodeTokPerSec)
        assertEquals(90.0, summary.thermalRetentionPercent)
        assertEquals(10, summary.samples.size)

        // 2. Charging iOS run: null temp/watts, thermal state NOMINAL -> FAIR, charging hides discharge energy
        val iosSummary = SalkEvalThermalCalculator.summarize(
            start = RawThermalSnapshot(batteryPercent = 90, isCharging = true, thermalState = "NOMINAL"),
            end = RawThermalSnapshot(batteryPercent = 91, isCharging = true, thermalState = "FAIR"),
            samples = listOf(
                EvalTelemetrySample(1, "c1", 2.0, 16.0, 900.0, 200.0, 80, batteryPercent = 90, thermalState = "NOMINAL"),
                EvalTelemetrySample(2, "c2", 4.0, 15.2, 900.0, 210.0, 80, batteryPercent = 91, thermalState = "FAIR"),
            ),
            totalDurationMs = 4_000L,
            totalCompletionTokens = 160,
        )
        assertEquals(true, iosSummary.isCharging)
        assertEquals(null, iosSummary.avgPowerWatts)
        assertEquals(null, iosSummary.estimatedEnergyMwh)
        assertEquals("FAIR", iosSummary.thermalStatePeak)
        assertEquals(1, iosSummary.batteryDeltaPercent)
    }
}
