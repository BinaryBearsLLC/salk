package com.binarybears.salk.core.bridge

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.AcceleratorClass
import com.binarybears.salk.core.domain.CustomModelEntry
import com.binarybears.salk.core.domain.CustomModelPrecheckResult
import com.binarybears.salk.core.domain.CustomModelRegistryCodec
import com.binarybears.salk.core.domain.CustomModelValidator
import com.binarybears.salk.core.domain.DeviceBenchmarkResult
import com.binarybears.salk.core.domain.DeviceRecommender
import com.binarybears.salk.core.domain.KnowledgeChunk
import com.binarybears.salk.core.domain.KnowledgeChunker
import com.binarybears.salk.core.domain.KnowledgePack
import com.binarybears.salk.core.domain.SalkPackBundle
import com.binarybears.salk.core.domain.SalkPackCodec
import com.binarybears.salk.core.domain.StarterPrompts
import com.binarybears.salk.core.eval.EvalCase
import com.binarybears.salk.core.eval.EvalTelemetrySample
import com.binarybears.salk.core.eval.EvalThermalEnergySummary
import com.binarybears.salk.core.eval.EvalToolInvocation
import com.binarybears.salk.core.eval.RawThermalSnapshot
import com.binarybears.salk.core.eval.SALK_EVAL_SUITE_VERSION
import com.binarybears.salk.core.eval.SalkEvalExporter
import com.binarybears.salk.core.eval.SalkEvalRunner
import com.binarybears.salk.core.eval.SalkEvalSuite
import com.binarybears.salk.core.eval.SalkEvalThermalCalculator
import com.binarybears.salk.core.memory.KVCacheCompressionMode
import com.binarybears.salk.core.memory.MemoryBudgetGuard
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** Result returned by [SalkSharedBridge.evaluateCaseJson] for Swift eval callers. */
@Serializable
data class SharedCaseEvaluationOutcome(
    val caseId: String,
    val passed: Boolean,
    val failureReasons: List<String>,
)

/** Result returned by [SalkSharedBridge.normalizeCustomModelUrlJson] for Swift callers. */
@Serializable
data class SharedUrlNormalizationOutcome(
    val ok: Boolean,
    val normalizedUrl: String? = null,
    val error: String? = null,
)

/**
 * Swift-6-friendly, non-suspend Kotlin Multiplatform facade exported via `SalkShared.xcframework`.
 *
 * Exposes zero-generics, String/JSON/List helpers so iOS Swift code can consume Salk's single
 * source of truth for Starter Prompts, `.salkpack` import/export, Knowledge Chunking,
 * Salk Eval Suite v1.0.0 cases & deterministic grading, Memory caps, and Phone Check scoring
 * without Swift/Kotlin suspend interop boilerplate.
 */
object SalkSharedBridge {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val stringListSerializer = ListSerializer(String.serializer())
    private val chunkListSerializer = ListSerializer(KnowledgeChunk.serializer())
    private val evalCaseListSerializer = ListSerializer(EvalCase.serializer())
    private val toolInvocationListSerializer = ListSerializer(EvalToolInvocation.serializer())
    private val customModelListSerializer = ListSerializer(CustomModelEntry.serializer())
    private val telemetrySampleListSerializer = ListSerializer(EvalTelemetrySample.serializer())

    /** Returns all curated starter prompts as a JSON array of strings. */
    fun starterPromptsJson(): String =
        json.encodeToString(stringListSerializer, StarterPrompts.all)

    /** Returns all curated starter prompts directly as a Swift `[String]`. */
    fun allStarterPrompts(): List<String> = StarterPrompts.all

    /** Encodes a [KnowledgePack] JSON and its [KnowledgeChunk] list JSON into a `.salkpack` bundle string. */
    fun encodeSalkPackJson(packJson: String, chunksJson: String): String {
        val pack = json.decodeFromString(KnowledgePack.serializer(), packJson)
        val chunks = json.decodeFromString(chunkListSerializer, chunksJson)
        return SalkPackCodec.encode(pack, chunks)
    }

    /** Decodes a `.salkpack` JSON string and returns a normalized [SalkPackBundle] JSON string. */
    fun decodeSalkPackJson(rawJson: String): String {
        val bundle = SalkPackCodec.decode(rawJson)
        return json.encodeToString(SalkPackBundle.serializer(), bundle)
    }

    /** Returns a clean, filesystem-safe `<slug>.salkpack` filename for [title]. */
    fun suggestedSalkPackFilename(title: String): String =
        SalkPackCodec.suggestedFilename(title)

    /** Runs Salk's shared [KnowledgeChunker] and returns serialized [KnowledgeChunk] JSON array. */
    fun chunkTextToJson(
        packId: String,
        rawText: String,
        targetChars: Int = 1400,
        overlapChars: Int = 180,
    ): String {
        val chunks = KnowledgeChunker.chunkDocument(
            packId = packId,
            rawText = rawText,
            targetChars = targetChars,
            overlapChars = overlapChars,
        )
        return json.encodeToString(chunkListSerializer, chunks)
    }

    /** Returns the pinned Salk Eval Suite version string (e.g. `"1.0.0"`). */
    fun evalSuiteVersion(): String = SALK_EVAL_SUITE_VERSION

    /** Returns all 28 canonical [EvalCase] definitions as a JSON array. */
    fun evalCasesJson(): String =
        json.encodeToString(evalCaseListSerializer, SalkEvalSuite.defaultCases)

    /**
     * Deterministically evaluates a single [EvalCase] by [caseId] against [responseText] and a
     * JSON array of [EvalToolInvocation]s, returning [SharedCaseEvaluationOutcome] JSON.
     */
    fun evaluateCaseJson(
        caseId: String,
        responseText: String,
        toolCallsJson: String,
    ): String {
        val evalCase = SalkEvalSuite.defaultCases.firstOrNull { it.id == caseId }
            ?: return json.encodeToString(
                SharedCaseEvaluationOutcome.serializer(),
                SharedCaseEvaluationOutcome(
                    caseId = caseId,
                    passed = false,
                    failureReasons = listOf("Unknown eval case id: $caseId"),
                ),
            )
        val calls = if (toolCallsJson.isBlank()) {
            emptyList()
        } else {
            runCatching { json.decodeFromString(toolInvocationListSerializer, toolCallsJson) }
                .getOrDefault(emptyList())
        }
        val failures = SalkEvalRunner.evaluateChecks(responseText, calls, evalCase.checks)
        return json.encodeToString(
            SharedCaseEvaluationOutcome.serializer(),
            SharedCaseEvaluationOutcome(
                caseId = caseId,
                passed = failures.isEmpty(),
                failureReasons = failures,
            ),
        )
    }

    /** Converts a serialized [EvalRunReport] JSON into publication-ready Markdown. */
    fun exportEvalReportMarkdown(reportJson: String): String {
        val report = SalkEvalExporter.fromJson(reportJson)
        return SalkEvalExporter.toMarkdown(report)
    }

    /** Computes Salk's safe context window token cap for the given hardware & model parameters. */
    fun computeMemoryCapTokens(
        physicalRamBytes: Long,
        availableRamBytes: Long,
        modelActiveRamBytes: Long,
        allowDiskExtension: Boolean,
        freeDiskBytes: Long,
    ): Int {
        val matchedModel = ModelCatalog.chatModels.minByOrNull {
            kotlin.math.abs(it.estimatedActiveRAMBytes - modelActiveRamBytes)
        } ?: ModelCatalog.defaultChatModel
        return MemoryBudgetGuard.optimalContextWindow(
            physicalMemoryBytes = physicalRamBytes,
            availableMemoryBytes = availableRamBytes,
            model = matchedModel,
            kvCacheMode = KVCacheCompressionMode.AUTO,
            modelAlreadyLoaded = false,
            allowDiskExtension = allowDiskExtension,
            freeDiskSpaceBytes = freeDiskBytes,
        ).tokenCount
    }

    /**
     * Evaluates local hardware benchmark timings via [DeviceRecommender] and returns
     * a serialized [DeviceBenchmarkResult] JSON string.
     *
     * [acceleratorRaw] accepts `"AI_CHIP"`, `"FAST_GPU"`, or `"STANDARD_CPU"` (case-insensitive).
     */
    fun deviceBenchmarkTier(
        acceleratorRaw: String,
        computeScoreMs: Long,
        memoryScoreMs: Long,
        physicalRamBytes: Long,
        availableRamBytes: Long,
        freeStorageBytes: Long,
    ): String {
        val accelerator = AcceleratorClass.entries.firstOrNull {
            it.name.equals(acceleratorRaw.trim(), ignoreCase = true)
        } ?: AcceleratorClass.FAST_GPU
        val result = DeviceRecommender.evaluate(
            accelerator = accelerator,
            computeScoreMs = computeScoreMs,
            memoryScoreMs = memoryScoreMs,
            physicalRamBytes = physicalRamBytes,
            availableRamBytes = availableRamBytes,
            freeStorageBytes = freeStorageBytes,
        )
        return json.encodeToString(DeviceBenchmarkResult.serializer(), result)
    }

    /** Validates and normalizes a custom GGUF URL (converting HF `/blob/` -> `/resolve/`), returning [SharedUrlNormalizationOutcome] JSON. */
    fun normalizeCustomModelUrlJson(rawUrl: String): String {
        val result = CustomModelValidator.normalizeDownloadUrl(rawUrl)
        val outcome = result.fold(
            onSuccess = { SharedUrlNormalizationOutcome(ok = true, normalizedUrl = it) },
            onFailure = { SharedUrlNormalizationOutcome(ok = false, error = it.message ?: "Invalid URL.") },
        )
        return json.encodeToString(SharedUrlNormalizationOutcome.serializer(), outcome)
    }

    /** Returns true when the 4 leading bytes equal the ASCII `"GGUF"` magic header. */
    fun isGgufMagicHeaderBytes(b0: Int, b1: Int, b2: Int, b3: Int): Boolean =
        CustomModelValidator.isGgufMagicHeader(b0, b1, b2, b3)

    /** Runs Salk's shared pre-check compatibility evaluator and returns [CustomModelPrecheckResult] JSON. */
    fun evaluateCustomModelPrecheckJson(
        fileName: String,
        fileSizeBytes: Long,
        hasGgufHeader: Boolean,
        physicalRamBytes: Long,
        availableRamBytes: Long,
        freeDiskBytes: Long,
        normalizedUrl: String? = null,
        isLocalImport: Boolean = false,
    ): String {
        val result = CustomModelValidator.evaluateCompatibility(
            fileName = fileName,
            fileSizeBytes = fileSizeBytes,
            hasGgufHeader = hasGgufHeader,
            physicalRamBytes = physicalRamBytes,
            availableRamBytes = availableRamBytes,
            freeDiskBytes = freeDiskBytes,
            normalizedUrl = normalizedUrl,
            isLocalImport = isLocalImport,
        )
        return json.encodeToString(CustomModelPrecheckResult.serializer(), result)
    }

    /** Encodes a JSON array of [CustomModelEntry] records into Salk's versioned `custom_models.json` format. */
    fun encodeCustomModelRegistryJson(entriesJson: String): String {
        val entries = json.decodeFromString(customModelListSerializer, entriesJson)
        return CustomModelRegistryCodec.encode(entries)
    }

    /** Decodes Salk's versioned `custom_models.json` into a JSON array of [CustomModelEntry] records. */
    fun decodeCustomModelRegistryJson(rawJson: String): String {
        val entries = CustomModelRegistryCodec.decode(rawJson)
        return json.encodeToString(customModelListSerializer, entries)
    }

    /** Computes [EvalThermalEnergySummary] JSON identically across Android and iOS from raw start/end/per-case samples. */
    fun summarizeThermalEnergyJson(
        startSnapshotJson: String,
        endSnapshotJson: String,
        samplesJson: String,
        totalDurationMs: Long,
        totalCompletionTokens: Int,
    ): String {
        val start = json.decodeFromString(RawThermalSnapshot.serializer(), startSnapshotJson)
        val end = json.decodeFromString(RawThermalSnapshot.serializer(), endSnapshotJson)
        val samples = if (samplesJson.isBlank()) {
            emptyList()
        } else {
            json.decodeFromString(telemetrySampleListSerializer, samplesJson)
        }
        val summary = SalkEvalThermalCalculator.summarize(
            start = start,
            end = end,
            samples = samples,
            totalDurationMs = totalDurationMs,
            totalCompletionTokens = totalCompletionTokens,
        )
        return json.encodeToString(EvalThermalEnergySummary.serializer(), summary)
    }
}
