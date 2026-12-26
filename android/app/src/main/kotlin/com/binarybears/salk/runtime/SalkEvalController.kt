package com.binarybears.salk.runtime

import android.content.Context
import android.os.Build
import android.util.Log
import com.binarybears.salk.BuildConfig
import com.binarybears.salk.SalkApplication
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.HardwareBackendMode
import com.binarybears.salk.core.eval.EvalCase
import com.binarybears.salk.core.eval.EvalCategory
import com.binarybears.salk.core.eval.EvalEnvironmentMetadata
import com.binarybears.salk.core.eval.EvalRunReport
import com.binarybears.salk.core.eval.SALK_EVAL_SCHEMA_VERSION
import com.binarybears.salk.core.eval.SALK_EVAL_SUITE_VERSION
import com.binarybears.salk.core.eval.SalkEvalExporter
import com.binarybears.salk.core.eval.SalkEvalRunner
import com.binarybears.salk.core.eval.SalkEvalSuite
import com.binarybears.salk.core.memory.HybridCheckpointConfig
import com.binarybears.salk.core.memory.KVCachePolicy
import com.binarybears.salk.core.protocols.LLMGenerationRequest
import com.binarybears.salk.core.protocols.LLMLoadResult
import com.binarybears.salk.core.protocols.LLMModelFitAssessment
import com.binarybears.salk.core.protocols.LLMRuntime
import com.binarybears.salk.core.protocols.LLMStreamEvent
import com.binarybears.salk.core.protocols.ModelDownloadRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Live UI & automation state for an on-device [SalkEvalSuite] benchmark run. */
sealed class EvalRunUiState {
    data object Idle : EvalRunUiState()

    data class Running(
        val currentIndex: Int,
        val totalCases: Int,
        val currentTitle: String,
        val currentCategory: EvalCategory,
        val partialPassed: Int,
        val completedCases: Int = 0,
        val engineOverride: HardwareBackendMode? = null,
    ) : EvalRunUiState()

    data class Completed(
        val report: EvalRunReport,
        val jsonPath: String,
        val markdownPath: String,
    ) : EvalRunUiState()

    data class Failed(
        val message: String,
    ) : EvalRunUiState()
}

/**
 * Android runtime controller orchestrating the deterministic [SalkEvalSuite] benchmark.
 *
 * - Runs [SalkEvalRunner] safely off the main thread (`Dispatchers.Default`) without reading or
 *   modifying user chats, personal memory, or imported manuals.
 * - Supports temporary [HardwareBackendMode] overrides (`AUTO` / `NPU` / `GPU` / `CPU`) and
 *   always restores the user's saved compute routing & clean KV-cache state in `finally`.
 * - Produces strictly privacy-safe [EvalEnvironmentMetadata] (never emits device brand/model,
 *   serial numbers, usernames, or local paths) and writes `latest.json`, `latest.md`, and
 *   timestamped copies under `context.filesDir/evals/`.
 * - Emits concise `SalkEval` logcat markers consumed by `evals/run-android-eval.sh`.
 */
class SalkEvalController(
    private val scope: CoroutineScope,
    private val llmRuntime: LLMRuntime,
    private val downloadRuntime: ModelDownloadRuntime,
    private val evalsDir: File,
    private val preferencesProvider: () -> AppPreferences,
    private val resolvedContextTokensProvider: () -> Int,
    private val backendDeviceProvider: suspend () -> String,
    private val onRoutingOverride: (HardwareBackendMode, Boolean) -> Unit,
    private val onBeforeEval: suspend () -> Unit = {},
    private val onAfterEval: suspend () -> Unit = {},
    private val physicalMemoryBytesProvider: () -> Long,
    private val acceleratorClassProvider: () -> String = { NpuBackendFactory.detectAcceleratorClass().name },
    private val cpuCoresProvider: () -> Int = { Runtime.getRuntime().availableProcessors().coerceAtLeast(1) },
    private val appVersion: String = BuildConfig.VERSION_NAME,
    private val osVersionLabelProvider: () -> String = { defaultOsVersionLabel() },
    private val cases: List<EvalCase> = SalkEvalSuite.defaultCases,
    private val workerDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val _uiState = MutableStateFlow<EvalRunUiState>(EvalRunUiState.Idle)
    val uiState: StateFlow<EvalRunUiState> = _uiState.asStateFlow()

    @Volatile
    private var evalJob: Job? = null

    init {
        hydrateSavedReportIfPresent()
    }

    /**
     * Launches the full [SalkEvalSuite] run. Duplicate calls while a run is already active are
     * ignored cleanly so two evaluations never contend for the local LLM runtime.
     */
    fun startEval(engineOverride: HardwareBackendMode? = null) {
        if (evalJob?.isActive == true) return
        if (cases.isEmpty()) {
            val msg = "Eval suite has no test cases configured."
            logSafe("FAILED reason=$msg")
            _uiState.value = EvalRunUiState.Failed(msg)
            return
        }

        val firstCase = cases.first()
        _uiState.value = EvalRunUiState.Running(
            currentIndex = 1,
            totalCases = cases.size,
            currentTitle = firstCase.title,
            currentCategory = firstCase.category,
            partialPassed = 0,
            completedCases = 0,
            engineOverride = engineOverride,
        )

        evalJob = scope.launch(workerDispatcher) {
            executeEval(engineOverride)
        }
    }

    /** Cancels any active eval run cleanly and restores prior UI state. */
    fun cancelEval() {
        val active = evalJob
        if (active != null && active.isActive) {
            active.cancel()
            scope.launch(workerDispatcher) {
                runCatching { llmRuntime.cancelActiveGeneration() }
            }
        }
    }

    /** Returns the latest sanitized website-ready JSON report, or `null` if none exists yet. */
    fun latestReportJson(): String? {
        val current = _uiState.value
        if (current is EvalRunUiState.Completed) {
            return runCatching {
                val file = File(current.jsonPath)
                if (file.isFile) file.readText(Charsets.UTF_8) else SalkEvalExporter.toJson(current.report)
            }.getOrElse { SalkEvalExporter.toJson(current.report) }
        }
        val latest = File(evalsDir, LATEST_JSON_NAME)
        return if (latest.isFile) runCatching { latest.readText(Charsets.UTF_8) }.getOrNull() else null
    }

    /** Returns the latest publication-ready Markdown report, or `null` if none exists yet. */
    fun latestReportMarkdown(): String? {
        val current = _uiState.value
        if (current is EvalRunUiState.Completed) {
            return runCatching {
                val file = File(current.markdownPath)
                if (file.isFile) file.readText(Charsets.UTF_8) else SalkEvalExporter.toMarkdown(current.report)
            }.getOrElse { SalkEvalExporter.toMarkdown(current.report) }
        }
        val latest = File(evalsDir, LATEST_MD_NAME)
        return if (latest.isFile) runCatching { latest.readText(Charsets.UTF_8) }.getOrNull() else null
    }

    private suspend fun executeEval(engineOverride: HardwareBackendMode?) {
        val prefs = preferencesProvider()
        val savedMode = prefs.hardwareBackendMode
        val savedExtendedSsd = prefs.diskAssistedContext
        val effectiveMode = engineOverride ?: savedMode
        val effectiveExtendedSsd = if (engineOverride != null) false else savedExtendedSsd
        val engineLogLabel = engineOverride?.name?.lowercase(Locale.US) ?: "current(${savedMode.name.lowercase(Locale.US)})"

        var appliedRoutingOverride = false

        try {
            onBeforeEval()

            val targetModel = resolveInstalledChatModel(prefs)
            if (targetModel == null) {
                val msg = "No chat model installed. Download a chat model in Models before running the Eval Suite."
                logSafe("FAILED reason=$msg")
                _uiState.value = EvalRunUiState.Failed(msg)
                return
            }

            if (engineOverride != null) {
                onRoutingOverride(effectiveMode, effectiveExtendedSsd)
                appliedRoutingOverride = true
            }

            // Unload any previously loaded model so modelLoadMs and KV state start cleanly.
            runCatching { llmRuntime.cancelActiveGeneration() }
            runCatching { llmRuntime.unloadChatModel() }

            val targetContext = if (effectiveExtendedSsd) {
                resolvedContextTokensProvider()
            } else {
                minOf(resolvedContextTokensProvider(), 8192)
            }
            val evalKvPolicy = if (effectiveExtendedSsd) {
                prefs.kvCachePolicy
            } else {
                KVCachePolicy(
                    mode = prefs.kvCacheMode,
                    checkpointConfig = HybridCheckpointConfig.diskBackedDefault,
                )
            }

            logSafe("STARTED engine=$engineLogLabel model=${targetModel.id} cases=${cases.size}")

            val statsTapLlm = StatsCapturingLLMRuntime(llmRuntime)
            var lastLoggedCompleted = 0
            var lastLoggedPassed = 0

            val report = SalkEvalRunner.run(
                llm = statsTapLlm,
                model = targetModel,
                contextSize = targetContext,
                kvPolicy = evalKvPolicy,
                baseChatSystemPrompt = AppPreferences.DEFAULT_SYSTEM_PROMPT,
                baseVoiceSystemPrompt = AppPreferences.DEFAULT_VOICE_SYSTEM_PROMPT,
                environmentProvider = { _ ->
                    val rawBackend = runCatching { backendDeviceProvider() }.getOrDefault("")
                    val activeCtx = runCatching { llmRuntime.activeContextSize() }.getOrNull() ?: targetContext
                    EvalEnvironmentMetadata(
                        platform = "android",
                        appVersion = appVersion,
                        suiteVersion = SALK_EVAL_SUITE_VERSION,
                        schemaVersion = SALK_EVAL_SCHEMA_VERSION,
                        timestampUtcIso = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString(),
                        acceleratorClass = acceleratorClassProvider(),
                        backendDevice = sanitizeBackendDevice(rawBackend),
                        modelId = targetModel.id,
                        modelDisplayName = targetModel.displayName,
                        quantization = targetModel.quantization,
                        contextTokens = activeCtx,
                        ramTierGb = roundToRamTierGb(physicalMemoryBytesProvider()),
                        cpuCores = cpuCoresProvider(),
                        osVersionLabel = osVersionLabelProvider(),
                    )
                },
                cases = cases,
                onProgress = { progress ->
                    val displayIndex = if (progress.completedSoFar < progress.totalCases) {
                        (progress.completedSoFar + 1).coerceAtMost(progress.totalCases)
                    } else {
                        progress.totalCases
                    }
                    _uiState.value = EvalRunUiState.Running(
                        currentIndex = displayIndex,
                        totalCases = progress.totalCases,
                        currentTitle = progress.currentCase.title,
                        currentCategory = progress.currentCase.category,
                        partialPassed = progress.passedSoFar,
                        completedCases = progress.completedSoFar,
                        engineOverride = engineOverride,
                    )

                    if (progress.completedSoFar > lastLoggedCompleted) {
                        val passedThisCase = progress.passedSoFar > lastLoggedPassed
                        val tokPerSec = statsTapLlm.lastDecodeTokPerSec
                        logSafe(
                            "CASE ${progress.completedSoFar}/${progress.totalCases} " +
                                "id=${progress.currentCase.id} pass=$passedThisCase " +
                                "tok/s=${String.format(Locale.US, "%.1f", tokPerSec)}",
                        )
                        lastLoggedCompleted = progress.completedSoFar
                        lastLoggedPassed = progress.passedSoFar
                    }
                },
            )

            val (jsonFile, mdFile) = writeReportArtifacts(report)

            logSafe(
                "COMPLETED score=${String.format(Locale.US, "%.1f", report.overallScorePercent)}% " +
                    "passed=${report.passedCases}/${report.totalCases} " +
                    "json=${jsonFile.name} md=${mdFile.name}",
            )

            _uiState.value = EvalRunUiState.Completed(
                report = report,
                jsonPath = jsonFile.absolutePath,
                markdownPath = mdFile.absolutePath,
            )
        } catch (cancel: CancellationException) {
            logSafe("CANCELLED")
            if (!hydrateSavedReportIfPresent()) {
                _uiState.value = EvalRunUiState.Idle
            }
            throw cancel
        } catch (error: Throwable) {
            val msg = (error.message ?: error::class.simpleName ?: "Evaluation failed")
                .replace('\n', ' ')
                .take(240)
            logSafe("FAILED reason=$msg")
            _uiState.value = EvalRunUiState.Failed(msg)
        } finally {
            runCatching { llmRuntime.clearAllAutoKVCaches() }
            // Always restore the user's saved HardwareBackendMode & Extended SSD routing config.
            onRoutingOverride(savedMode, savedExtendedSsd)
            if (appliedRoutingOverride && (effectiveMode != savedMode || effectiveExtendedSsd != savedExtendedSsd)) {
                runCatching { llmRuntime.unloadChatModel() }
            }
            runCatching { onAfterEval() }
        }
    }

    private suspend fun resolveInstalledChatModel(prefs: AppPreferences): ModelDescriptor? {
        val preferred = prefs.resolvedChatModel
        if (downloadRuntime.isInstalled(preferred.id)) return preferred
        return ModelCatalog.chatModels.firstOrNull { downloadRuntime.isInstalled(it.id) }
    }

    private fun writeReportArtifacts(report: EvalRunReport): Pair<File, File> {
        if (!evalsDir.exists()) {
            evalsDir.mkdirs()
        }
        val jsonContent = SalkEvalExporter.toJson(report)
        val mdContent = SalkEvalExporter.toMarkdown(report)

        val latestJson = File(evalsDir, LATEST_JSON_NAME)
        val latestMd = File(evalsDir, LATEST_MD_NAME)
        latestJson.writeText(jsonContent, Charsets.UTF_8)
        latestMd.writeText(mdContent, Charsets.UTF_8)

        val stamp = TIMESTAMP_FORMAT.format(Instant.now())
        runCatching {
            File(evalsDir, "eval-$stamp.json").writeText(jsonContent, Charsets.UTF_8)
            File(evalsDir, "eval-$stamp.md").writeText(mdContent, Charsets.UTF_8)
        }

        return latestJson to latestMd
    }

    private fun hydrateSavedReportIfPresent(): Boolean {
        val latestJson = File(evalsDir, LATEST_JSON_NAME)
        val latestMd = File(evalsDir, LATEST_MD_NAME)
        if (!latestJson.isFile) return false
        return runCatching {
            val parsed = SalkEvalExporter.fromJson(latestJson.readText(Charsets.UTF_8))
            _uiState.value = EvalRunUiState.Completed(
                report = parsed,
                jsonPath = latestJson.absolutePath,
                markdownPath = latestMd.absolutePath,
            )
            true
        }.getOrDefault(false)
    }

    private class StatsCapturingLLMRuntime(
        private val delegate: LLMRuntime,
    ) : LLMRuntime by delegate {
        @Volatile
        var lastDecodeTokPerSec: Double = 0.0
            private set

        override fun streamCompletion(request: LLMGenerationRequest): Flow<LLMStreamEvent> {
            lastDecodeTokPerSec = 0.0
            return delegate.streamCompletion(request).onEach { event ->
                if (event is LLMStreamEvent.Completed) {
                    lastDecodeTokPerSec = event.stats.tokensPerSecond
                }
            }
        }
    }

    companion object {
        const val TAG: String = "SalkEval"
        const val EXTRA_RUN_EVAL: String = "salk_run_eval"

        private const val LATEST_JSON_NAME = "latest.json"
        private const val LATEST_MD_NAME = "latest.md"

        private val TIMESTAMP_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.US).withZone(ZoneOffset.UTC)

        /** Retrieves the app's singleton [SalkEvalController] from any Android [Context], or `null` in unit tests. */
        fun fromContextOrNull(context: Context): SalkEvalController? =
            (context.applicationContext as? SalkApplication)?.evalControllerOrNull()

        /** Parses `--es salk_run_eval "<mode>"` ADB extras cleanly (`auto`, `npu`, `gpu`, `cpu`). */
        fun parseEngineExtra(raw: String?): HardwareBackendMode? = when (raw?.trim()?.lowercase(Locale.US)) {
            "auto" -> HardwareBackendMode.AUTO
            "npu" -> HardwareBackendMode.NPU
            "gpu" -> HardwareBackendMode.GPU
            "cpu" -> HardwareBackendMode.CPU
            else -> null
        }

        /** Maps runtime backend strings strictly to generic privacy-safe public labels. */
        internal fun sanitizeBackendDevice(raw: String): String {
            val lower = raw.trim().lowercase(Locale.US)
            return when {
                lower.contains("hexagon") || lower.contains("htp") || lower.contains("npu") -> "Hexagon NPU (HTP)"
                lower.contains("opencl") -> "OpenCL (GPU)"
                lower.contains("vulkan") -> "Vulkan (GPU)"
                lower.contains("gpu") -> "GPU"
                lower.contains("cpu") -> "CPU"
                else -> "On-Device Accelerator"
            }
        }

        /** Rounds raw physical memory bytes into standard consumer RAM tiers (GB) for public charts. */
        internal fun roundToRamTierGb(physicalMemoryBytes: Long): Int {
            val gb = physicalMemoryBytes.toDouble() / 1_073_741_824.0
            return when {
                gb <= 4.5 -> 4
                gb <= 6.5 -> 6
                gb <= 9.0 -> 8
                gb <= 13.0 -> 12
                gb <= 17.5 -> 16
                gb <= 26.0 -> 24
                else -> 32
            }
        }

        private fun defaultOsVersionLabel(): String {
            val release = Build.VERSION.RELEASE?.takeIf { it.isNotBlank() } ?: Build.VERSION.SDK_INT.toString()
            return "Android $release (API ${Build.VERSION.SDK_INT})"
        }

        private fun logSafe(message: String) {
            runCatching { Log.i(TAG, message) }
        }
    }
}
