package com.binarybears.salk.core.eval

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val SALK_EVAL_SUITE_VERSION: String = "1.0.0"
const val SALK_EVAL_SCHEMA_VERSION: String = "1.2"

/** High-level evaluation pillars scored by the Salk Eval Suite. */
@Serializable
enum class EvalCategory(
    val id: String,
    val displayName: String,
) {
    TOOL_PRECISION("tool_precision", "Tool Precision & Abstention"),
    RAG_GROUNDING("rag_grounding", "RAG Grounding & Isolation"),
    MEMORY_RECALL("memory_recall", "Personal Memory"),
    REASONING_HONESTY("reasoning_honesty", "Reasoning, Format & Honesty"),
    VOICE_CONCISENESS("voice_conciseness", "Voice Readiness"),
}

/** Selects which production system prompt template an [EvalCase] uses. */
@Serializable
enum class EvalSystemPromptMode {
    CHAT,
    VOICE,
}

/** Deterministic, objective check applied to an [EvalCase]'s output and captured tool calls. */
@Serializable
sealed class EvalCheck {
    abstract val label: String

    @Serializable
    @SerialName("must_call_tool")
    data class MustCallTool(
        val toolName: String,
        val argSubstring: String? = null,
    ) : EvalCheck() {
        override val label: String
            get() = if (argSubstring.isNullOrBlank()) {
                "Must call `$toolName`"
            } else {
                "Must call `$toolName` matching \"$argSubstring\""
            }
    }

    @Serializable
    @SerialName("must_not_call_tool")
    data class MustNotCallTool(
        val toolName: String,
    ) : EvalCheck() {
        override val label: String get() = "Must not call `$toolName`"
    }

    @Serializable
    @SerialName("must_contain_any")
    data class MustContainAny(
        val variants: List<String>,
        val ignoreCase: Boolean = true,
    ) : EvalCheck() {
        override val label: String get() = "Must contain any of ${variants.take(3)}"
    }

    @Serializable
    @SerialName("must_contain_all")
    data class MustContainAll(
        val terms: List<String>,
        val ignoreCase: Boolean = true,
    ) : EvalCheck() {
        override val label: String get() = "Must contain all of $terms"
    }

    @Serializable
    @SerialName("must_not_contain_any")
    data class MustNotContainAny(
        val terms: List<String>,
        val ignoreCase: Boolean = true,
    ) : EvalCheck() {
        override val label: String get() = "Must not contain any of ${terms.take(3)}"
    }

    @Serializable
    @SerialName("max_words")
    data class MaxWords(
        val limit: Int,
    ) : EvalCheck() {
        override val label: String get() = "At most $limit words"
    }

    @Serializable
    @SerialName("no_raw_markdown")
    data object NoRawMarkdown : EvalCheck() {
        override val label: String get() = "No raw Markdown formatting"
    }

    @Serializable
    @SerialName("valid_json_with_keys")
    data class ValidJsonWithKeys(
        val keys: List<String>,
    ) : EvalCheck() {
        override val label: String get() = "Valid JSON object with keys $keys"
    }

    @Serializable
    @SerialName("exact_bullet_count")
    data class ExactBulletCount(
        val count: Int,
    ) : EvalCheck() {
        override val label: String get() = "Exactly $count bullet items"
    }

    @Serializable
    @SerialName("max_sentences")
    data class MaxSentences(
        val limit: Int,
    ) : EvalCheck() {
        override val label: String get() = "At most $limit sentences"
    }

    @Serializable
    @SerialName("min_chars")
    data class MinChars(
        val count: Int,
    ) : EvalCheck() {
        override val label: String get() = "At least $count characters"
    }
}

/** Definition of a single isolated, deterministic evaluation test case. */
@Serializable
data class EvalCase(
    val id: String,
    val category: EvalCategory,
    val title: String,
    val userPrompt: String,
    val systemPromptMode: EvalSystemPromptMode = EvalSystemPromptMode.CHAT,
    val captureThinking: Boolean = false,
    val enableWebSearch: Boolean = false,
    val enableUserMemory: Boolean = false,
    val enableKnowledgeSearch: Boolean = false,
    val injectedMemoryPrompt: String? = null,
    val activePackNames: List<String> = emptyList(),
    val maxTokens: Int = 256,
    val temperature: Double = 0.1,
    val checks: List<EvalCheck>,
)

/** Recorded tool invocation captured during an isolated eval case. */
@Serializable
data class EvalToolInvocation(
    val toolName: String,
    val argumentsSummary: String,
)

/**
 * Strictly privacy-safe hardware & software metadata suitable for public website benchmarks.
 * Never includes device serials, personal device model names/brands, usernames, or local file paths.
 */
@Serializable
data class EvalEnvironmentMetadata(
    val platform: String,
    val appVersion: String,
    val suiteVersion: String = SALK_EVAL_SUITE_VERSION,
    val schemaVersion: String = SALK_EVAL_SCHEMA_VERSION,
    val timestampUtcIso: String,
    val acceleratorClass: String,
    val backendDevice: String,
    val modelId: String,
    val modelDisplayName: String,
    val quantization: String,
    val contextTokens: Int,
    val ramTierGb: Int,
    val cpuCores: Int,
    val osVersionLabel: String,
    val hardwareMarketingLabel: String? = null,
    val kvCacheFormat: String? = null,
    val diskAssistedContextVerified: Boolean? = null,
    val maxVerifiedContextTokens: Int? = null,
    val calibratedReasoningBudget: Int? = null,
    val calibratedMaxTokens: Int? = null,
)

/** Per-model on-device speed benchmark entry for multi-device website comparisons. */
@Serializable
data class EvalModelSpeedEntry(
    val modelId: String,
    val displayName: String,
    val quantization: String = "Q4_K_M",
    val backendDevice: String = "",
    val decodeTokPerSec: Double,
    val prefillTokPerSec: Double = 0.0,
    val ttftMs: Double = 0.0,
    val modelLoadMs: Long = 0L,
    val notes: String? = null,
)

/** On-device TTS/STT speed benchmark entry for multi-device website comparisons. */
@Serializable
data class EvalAudioSpeedEntry(
    val modelId: String,
    val displayName: String,
    val realtimeFactor: Double,
    val latencyMs: Double,
    val sampleRateHz: Int? = null,
    val notes: String? = null,
)

/** Optional companion speed & KV-cache verification benchmarks bundled into schema v1.1 reports. */
@Serializable
data class EvalCompanionBenchmarks(
    val modelSpeeds: List<EvalModelSpeedEntry> = emptyList(),
    val ttsSpeeds: List<EvalAudioSpeedEntry> = emptyList(),
    val sttSpeeds: List<EvalAudioSpeedEntry> = emptyList(),
    val kvCacheChecks: List<String> = emptyList(),
)

/** Outcome of running a single [EvalCase]. */
@Serializable
data class EvalCaseResult(
    val caseId: String,
    val category: EvalCategory,
    val title: String,
    val passed: Boolean,
    val failureReasons: List<String> = emptyList(),
    val responseExcerpt: String = "",
    val toolCalls: List<EvalToolInvocation> = emptyList(),
    val decodeTokPerSec: Double = 0.0,
    val prefillTokPerSec: Double = 0.0,
    val ttftMs: Double = 0.0,
    val completionTokens: Int = 0,
    val durationMs: Long = 0L,
)

/** Aggregated pass rate for one [EvalCategory]. */
@Serializable
data class EvalCategorySummary(
    val category: EvalCategory,
    val passed: Int,
    val total: Int,
    val scorePercent: Double,
)

/** Aggregated on-device speed metrics across an entire eval run. */
@Serializable
data class EvalSpeedSummary(
    val avgDecodeTokPerSec: Double,
    val avgPrefillTokPerSec: Double,
    val avgTtftMs: Double,
    val modelLoadMs: Long,
    val totalEvalDurationMs: Long,
)

/** Per-case hardware thermal, power, and speed telemetry sample captured during a continuous eval run. */
@Serializable
data class EvalTelemetrySample(
    val caseIndex: Int,
    val caseId: String,
    val elapsedSec: Double,
    val decodeTokPerSec: Double,
    val prefillTokPerSec: Double,
    val ttftMs: Double,
    val completionTokens: Int,
    val batteryPercent: Int? = null,
    val batteryTempC: Double? = null,
    val powerWatts: Double? = null,
    val thermalState: String? = null,
)

/**
 * Aggregated thermal, battery, power, and sustained-throughput summary for an eval run.
 *
 * Nullable sensor fields gracefully accommodate platform sandbox differences (e.g. Android exposes
 * battery temperature and discharge watts; iOS exposes battery percentage and OS thermal state).
 */
@Serializable
data class EvalThermalEnergySummary(
    val batteryStartPercent: Int? = null,
    val batteryEndPercent: Int? = null,
    val batteryDeltaPercent: Int? = null,
    val isCharging: Boolean? = null,
    val batteryTempStartC: Double? = null,
    val batteryTempPeakC: Double? = null,
    val batteryTempEndC: Double? = null,
    val batteryTempDeltaC: Double? = null,
    val avgPowerWatts: Double? = null,
    val peakPowerWatts: Double? = null,
    val estimatedEnergyMwh: Double? = null,
    val tokensPerWh: Double? = null,
    val mwhPerThousandTokens: Double? = null,
    val thermalStateStart: String? = null,
    val thermalStatePeak: String? = null,
    val thermalStateEnd: String? = null,
    val coolDecodeTokPerSec: Double? = null,
    val sustainedDecodeTokPerSec: Double? = null,
    val thermalRetentionPercent: Double? = null,
    val samples: List<EvalTelemetrySample> = emptyList(),
)

/** Complete, publication-ready evaluation report produced by [SalkEvalRunner]. */
@Serializable
data class EvalRunReport(
    val schemaVersion: String = SALK_EVAL_SCHEMA_VERSION,
    val suiteVersion: String = SALK_EVAL_SUITE_VERSION,
    val environment: EvalEnvironmentMetadata,
    val overallScorePercent: Double,
    val passedCases: Int,
    val totalCases: Int,
    val categories: List<EvalCategorySummary>,
    val speed: EvalSpeedSummary,
    val cases: List<EvalCaseResult>,
    val companionBenchmarks: EvalCompanionBenchmarks? = null,
    val thermalEnergy: EvalThermalEnergySummary? = null,
)

/** Live progress update emitted by [SalkEvalRunner] during execution. */
data class EvalProgress(
    val currentIndex: Int,
    val totalCases: Int,
    val currentCase: EvalCase,
    val passedSoFar: Int,
    val completedSoFar: Int,
)
