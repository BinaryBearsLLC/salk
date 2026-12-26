package com.binarybears.salk.runtime

import android.os.Build
import android.util.Log
import com.binarybears.salk.BuildConfig
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.GenerationStats
import com.binarybears.salk.core.domain.KnowledgeToolOutcome
import com.binarybears.salk.core.domain.MessageRole
import com.binarybears.salk.core.memory.ContextWindowPreset
import com.binarybears.salk.core.memory.KVCachePolicy
import com.binarybears.salk.core.memory.MemoryBudgetGuard
import com.binarybears.salk.core.protocols.LLMGenerationRequest
import com.binarybears.salk.core.protocols.LLMLoadResult
import com.binarybears.salk.core.protocols.LLMModelFitAssessment
import com.binarybears.salk.core.protocols.LLMRuntime
import com.binarybears.salk.core.protocols.LLMStreamEvent
import com.binarybears.salk.core.protocols.SalkRuntimeError
import com.binarybears.salk.core.protocols.SaveMemoryToolOutcome
import com.binarybears.salk.core.protocols.WebSearchToolOutcome
import io.tether.qvac.sdk.QvacCompletionCancelledException
import io.tether.qvac.sdk.QvacCompletionEvent
import io.tether.qvac.sdk.QvacCompletionOptions
import io.tether.qvac.sdk.QvacCompletionRun
import io.tether.qvac.sdk.QvacCompletionStats
import io.tether.qvac.sdk.QvacGenerationOptions
import io.tether.qvac.sdk.QvacKvCache
import io.tether.qvac.sdk.QvacMessage
import io.tether.qvac.sdk.QvacTool
import io.tether.qvac.sdk.QvacToolParameter
import io.tether.qvac.sdk.QvacToolParameterType
import io.tether.qvac.sdk.calcTokens
import io.tether.qvac.sdk.completion
import io.tether.qvac.sdk.orchestrate
import io.tether.qvac.sdk.generated.schema.AssessModelFitRequest
import io.tether.qvac.sdk.generated.schema.AssessModelFitRequestModelsItem
import io.tether.qvac.sdk.generated.schema.AssessModelFitRequestModelsItemModelSrc
import io.tether.qvac.sdk.generated.schema.AssessModelFitRequestModelsItemModelType
import io.tether.qvac.sdk.generated.schema.AssessModelFitResponseVerdict
import io.tether.qvac.sdk.generated.schema.CalcTokensHistoryMessage
import io.tether.qvac.sdk.generated.schema.CalcTokensHistoryMessageContent
import io.tether.qvac.sdk.generated.schema.CalcTokensRequest
import io.tether.qvac.sdk.generated.schema.LoadModelRequest
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequest
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestLlamacppCompletion
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestLlamacppCompletionModelConfig
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestLlamacppCompletionModelConfigBackendItem
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestLlamacppCompletionModelConfigCacheCheckpointStorage
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestLlamacppCompletionModelConfigFitTarget
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestLlamacppCompletionModelConfigFlashAttention
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestLlamacppCompletionModelConfigLoadMode
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestLlamacppCompletionModelConfigPrefetchWeights
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestLlamacppCompletionModelFitPolicy
import io.tether.qvac.sdk.generated.schema.ModelFitModelResultStats
import io.tether.qvac.sdk.models
import io.tether.qvac.sdk.qvacRequestId
import io.tether.qvac.sdk.run
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.util.Locale
import java.util.Properties
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Compute backend preference used by [QvacLLMService]. */
enum class QvacComputePreference {
    AUTO_GPU,
    GPU,
    CPU,
}

/**
 * On-device chat LLM service backed by QVAC `llamacpp-completion` on Android arm64-v8a.
 *
 * Lets `@qvac/inference` select the optimal Android accelerator (OpenCL / Vulkan / CPU per SoC),
 * applies Salk's resilient `KVCachePolicy` fallback ladder (`tbq4_0/pq4_0 -> q8_0 -> q4_0 -> f16`),
 * disk-backed checkpoints for Qwen3.5's 3:1 hybrid Gated DeltaNet architecture, `calcTokens`
 * preflight counting, and caller-managed per-conversation KV caching.
 */
class QvacLLMService(
    private val runtimeManager: QvacRuntimeManager,
    private val modelStore: QvacModelStore,
    private val memoryObserver: DeviceMemoryObserver,
    private val customModelResolver: (String) -> ModelDescriptor? = { null },
) : LLMTelemetryRuntime {

    private val mutex = Mutex()

    private var loadedCatalogModelID: String? = null
    private var loadedRuntimeModelID: String? = null
    private var currentKVFormat: String = "Not Loaded"
    private var currentBackendDevice: String = "Not Loaded"
    private var currentContextSize: Int = ContextWindowPreset.STANDARD_8K.tokenCount
    private var requestedContextSize: Int = ContextWindowPreset.STANDARD_8K.tokenCount
    private var currentDiskAssisted: Boolean = false
    private var currentKVPolicy: KVCachePolicy = KVCachePolicy.default
    private var loadedComputePreference: QvacComputePreference = QvacComputePreference.AUTO_GPU
    private var lastLoadResult: LLMLoadResult? = null
    private var activeRun: QvacCompletionRun? = null
    private var lastStats: GenerationStats? = null

    @Volatile
    private var computePreference: QvacComputePreference = QvacComputePreference.AUTO_GPU

    fun setComputePreference(preference: QvacComputePreference) {
        computePreference = preference
    }

    fun computePreference(): QvacComputePreference = computePreference

    /**
     * Persistent local hardware capability profile avoiding repeat ~7s failed backend probes
     * on cold launch (e.g. TurboQuant on OpenCL Adreno). Auto-invalidates on OS/SDK change.
     */
    private val backendProfileFile: File
        get() = File(runtimeManager.openclCacheDirectory, BACKEND_PROFILE_FILENAME)

    @Volatile
    private var backendProfileLoaded: Boolean = false
    @Volatile
    private var openclRejectsTurboQuant: Boolean = false
    @Volatile
    private var openclRejectsQuantizedKV: Boolean = false
    @Volatile
    private var vulkanRejectsQuantizedFA: Boolean = false
    @Volatile
    private var lastWorkingKvKey: String? = null
    @Volatile
    private var lastWorkingBackend: String? = null

    override suspend fun lastGenerationStats(): GenerationStats? = mutex.withLock { lastStats }
    override suspend fun didContextFallback(): Boolean = mutex.withLock {
        loadedRuntimeModelID != null && currentContextSize < requestedContextSize
    }

    suspend fun resetLoadedState() = mutex.withLock {
        loadedCatalogModelID = null
        loadedRuntimeModelID = null
        currentKVFormat = "Not Loaded"
        currentBackendDevice = "Not Loaded"
        currentDiskAssisted = false
        lastLoadResult = null
        activeRun = null
    }

    override suspend fun loadedChatModelID(): String? = mutex.withLock { loadedCatalogModelID }
    override suspend fun activeKVCacheFormat(): String = mutex.withLock { currentKVFormat }
    override suspend fun activeContextSize(): Int? = mutex.withLock {
        if (loadedRuntimeModelID != null) currentContextSize else null
    }
    override suspend fun isDiskAssistedMemory(): Boolean = mutex.withLock {
        loadedRuntimeModelID != null && currentDiskAssisted
    }
    override suspend fun backendDevice(): String = mutex.withLock {
        if (loadedCatalogModelID == null) "Not Loaded" else currentBackendDevice
    }

    override suspend fun assessModelFit(model: ModelDescriptor, contextSize: Int): LLMModelFitAssessment {
        val physicalMemory = memoryObserver.currentPhysicalMemoryBytes()
        val availableMemory = memoryObserver.currentAvailableMemoryBytes()
        val clampedContext = ContextWindowPreset.maximumSafe(physicalMemory).tokenCount
        val targetContext = maxOf(2048, minOf(contextSize, clampedContext))

        return try {
            val client = runtimeManager.ensureClient()
            val fitItem = AssessModelFitRequestModelsItem(
                modelSrc = AssessModelFitRequestModelsItemModelSrc.Variant1(
                    if (model.isCustom) model.customLocalPath ?: model.src else model.src,
                ),
                modelType = AssessModelFitRequestModelsItemModelType.LLAMACPPCOMPLETION,
                modelConfig = mapOf(
                    "ctxSize" to JsonPrimitive(targetContext),
                    "flashAttention" to JsonPrimitive("on"),
                    "fit" to JsonPrimitive(true),
                    "fitCtx" to JsonPrimitive(minOf(4096, targetContext)),
                    "cacheCheckpointStorage" to JsonPrimitive("disk"),
                    "cacheCheckpoints" to JsonPrimitive(1),
                    "cacheRamMib" to JsonPrimitive(0),
                ),
            )
            val response = client.models.assessFit(AssessModelFitRequest(models = listOf(fitItem)))
            val pool = response.pools.firstOrNull()
            val estimatedBytes = pool?.usedBytes?.takeIf { it > 0.0 }?.roundToLong()
                ?: model.estimatedActiveRAMBytes
            val reportedAvailable = pool?.freeBytes?.takeIf { it > 0.0 }?.roundToLong()
                ?: availableMemory

            var recommendedCtx = targetContext
            val firstStats = response.models.firstOrNull()?.stats
            if (firstStats is ModelFitModelResultStats.LlamaFitStats && firstStats.value.ctxSize > 0L) {
                recommendedCtx = minOf(targetContext, firstStats.value.ctxSize.toInt())
            }

            val (fits, warning) = when (response.verdict) {
                AssessModelFitResponseVerdict.FITS -> true to null
                AssessModelFitResponseVerdict.DOESNOTFIT -> false to (
                    response.models.firstOrNull()?.reason
                        ?: "Model exceeds available memory at $targetContext context. Try a smaller context or Qwen 3.5 2B."
                    )
                AssessModelFitResponseVerdict.UNKNOWN -> {
                    val ok = model.estimatedActiveRAMBytes <= maxOf(availableMemory, physicalMemory / 2L)
                    ok to if (ok) null else "Unable to confirm memory fit; consider lowering context window."
                }
            }

            LLMModelFitAssessment(
                fits = fits,
                recommendedContextSize = recommendedCtx,
                estimatedMemoryBytes = estimatedBytes,
                availableMemoryBytes = reportedAvailable,
                warningMessage = warning,
            )
        } catch (_: Throwable) {
            val fits = model.estimatedActiveRAMBytes <= availableMemory
            LLMModelFitAssessment(
                fits = fits,
                recommendedContextSize = targetContext,
                estimatedMemoryBytes = model.estimatedActiveRAMBytes,
                availableMemoryBytes = availableMemory,
                warningMessage = if (fits) null else "Available RAM is tight. Consider using 4K context or Qwen 3.5 2B.",
            )
        }
    }

    override suspend fun loadChatModel(
        model: ModelDescriptor,
        contextSize: Int,
        kvPolicy: KVCachePolicy,
    ): LLMLoadResult {
        if (!modelStore.isInstalled(model.id)) {
            throw SalkRuntimeError.ModelNotInstalled(model.id)
        }

        val physicalMemory = memoryObserver.currentPhysicalMemoryBytes()
        val availableMemory = memoryObserver.currentAvailableMemoryBytes()
        val freeDiskSpace = memoryObserver.currentFreeDiskBytes()
        val allowDiskExtension = kvPolicy.checkpointConfig.cacheCheckpoints > 1
        val contextLadder = MemoryBudgetGuard.contextFallbackLadder(
            requestedTokens = contextSize,
            physicalMemoryBytes = physicalMemory,
            availableMemoryBytes = availableMemory,
            model = model,
            kvCacheMode = kvPolicy.mode,
            allowDiskExtension = allowDiskExtension,
            freeDiskSpaceBytes = freeDiskSpace,
        )
        val initialContext = contextLadder.first()

        val requestedComputePref = computePreference

        mutex.withLock {
            if (loadedCatalogModelID == model.id &&
                loadedRuntimeModelID != null &&
                requestedContextSize == contextSize &&
                currentContextSize <= initialContext &&
                currentKVPolicy == kvPolicy &&
                loadedComputePreference == requestedComputePref &&
                lastLoadResult != null
            ) {
                return lastLoadResult!!
            }
        }

        if (mutex.withLock { loadedRuntimeModelID != null }) {
            unloadChatModel()
        }

        runtimeManager.checkpointDirectory.mkdirs()
        runtimeManager.openclCacheDirectory.mkdirs()
        runtimeManager.vulkanCacheDirectory.mkdirs()
        loadBackendProfileIfNeeded()

        val tightMemory = MemoryBudgetGuard.isTightMemory(availableMemory)
        val initialDiskAssisted = MemoryBudgetGuard.shouldUseDiskAssistedMemory(
            physicalMemoryBytes = physicalMemory,
            availableMemoryBytes = availableMemory,
            model = model,
        )
        val constrainedDevice = MemoryBudgetGuard.isBelowRecommendedRAM(physicalMemory)
        val criticalMemory = MemoryBudgetGuard.isCriticalAvailableMemory(availableMemory)
        val rawAttempts = kvPolicy.loadAttempts(tightMemory = tightMemory)
        val orderedAttempts = prioritizeKnownGoodAttempt(rawAttempts, lastWorkingKvKey)
        val checkpointStorage = if (kvPolicy.checkpointConfig.cacheCheckpointStorage == "memory") {
            LoadModelSrcRequestLlamacppCompletionModelConfigCacheCheckpointStorage.MEMORY
        } else {
            LoadModelSrcRequestLlamacppCompletionModelConfigCacheCheckpointStorage.DISK
        }

        var lastFailure: Throwable? = null

        data class BackendLoadCandidate(
            val attempt: com.binarybears.salk.core.memory.KVCacheLoadAttempt,
            val backendOverride: LoadModelSrcRequestLlamacppCompletionModelConfigBackendItem?,
            val forcedDevice: String?,
            val fullGpuOffload: Boolean,
        )

        val preferFullGpu = !constrainedDevice && !criticalMemory
        val qualcommSoC = isQualcommSoC()
        val skipQuantizedOnOpenCL = openclRejectsQuantizedKV ||
            (kvPolicy.mode == com.binarybears.salk.core.memory.KVCacheCompressionMode.AUTO && qualcommSoC)
        val skipTurboQuantOnOpenCL = openclRejectsTurboQuant || skipQuantizedOnOpenCL
        val openclAutoCandidates = buildList {
            for (attempt in orderedAttempts) {
                if (attempt.isTurboQuant && skipTurboQuantOnOpenCL) continue
                val isNonTqQuantized = !attempt.isTurboQuant && (attempt.cacheTypeK != "f16" || attempt.cacheTypeV != "f16")
                if (isNonTqQuantized && skipQuantizedOnOpenCL) continue
                add(
                    BackendLoadCandidate(
                        attempt = attempt,
                        backendOverride = null,
                        forcedDevice = null,
                        fullGpuOffload = preferFullGpu,
                    ),
                )
            }
            if (isEmpty()) {
                add(
                    BackendLoadCandidate(
                        attempt = com.binarybears.salk.core.memory.KVCacheLoadAttempt.f16Auto,
                        backendOverride = null,
                        forcedDevice = null,
                        fullGpuOffload = preferFullGpu,
                    ),
                )
            }
        }
        val vulkanCandidates = buildList {
            // Adreno 800+ Vulkan rejects quantized KV with Flash Attention; go straight to FP16 on Qualcomm.
            val vulkanFallbackAttempt = if (vulkanRejectsQuantizedFA || qualcommSoC) {
                com.binarybears.salk.core.memory.KVCacheLoadAttempt.f16Auto
            } else {
                orderedAttempts.firstOrNull { !it.isTurboQuant }
                    ?: com.binarybears.salk.core.memory.KVCacheLoadAttempt.f16Auto
            }
            add(
                BackendLoadCandidate(
                    attempt = vulkanFallbackAttempt,
                    backendOverride = LoadModelSrcRequestLlamacppCompletionModelConfigBackendItem.VULKAN,
                    forcedDevice = null,
                    fullGpuOffload = preferFullGpu,
                ),
            )
            if (vulkanFallbackAttempt != com.binarybears.salk.core.memory.KVCacheLoadAttempt.f16Auto) {
                add(
                    BackendLoadCandidate(
                        attempt = com.binarybears.salk.core.memory.KVCacheLoadAttempt.f16Auto,
                        backendOverride = LoadModelSrcRequestLlamacppCompletionModelConfigBackendItem.VULKAN,
                        forcedDevice = null,
                        fullGpuOffload = preferFullGpu,
                    ),
                )
            }
        }
        val fullGpuCandidates = if (lastWorkingBackend == "vulkan") {
            vulkanCandidates + openclAutoCandidates
        } else {
            openclAutoCandidates + vulkanCandidates
        }

        // Last-resort fallbacks (only if every full-GPU context step fails):
        // 1) Auto-fit GPU with tighter 384 MiB margin so constrained phones can still offload most layers.
        // 2) Pure CPU + FP16.
        val lastResortCandidates = listOf(
            BackendLoadCandidate(
                attempt = com.binarybears.salk.core.memory.KVCacheLoadAttempt.f16Auto,
                backendOverride = null,
                forcedDevice = null,
                fullGpuOffload = false,
            ),
            BackendLoadCandidate(
                attempt = com.binarybears.salk.core.memory.KVCacheLoadAttempt.f16Auto,
                backendOverride = null,
                forcedDevice = "cpu",
                fullGpuOffload = false,
            ),
        )

        var totalAttempts = 0

        suspend fun tryCandidate(
            candidateContext: Int,
            candidate: BackendLoadCandidate,
            candidateIndex: Int,
        ): LLMLoadResult? {
            val attempt = candidate.attempt
            val forcedDevice = candidate.forcedDevice
            val backendOverride = candidate.backendOverride
            val isQuantizedKV = attempt.cacheTypeK != "f16" || attempt.cacheTypeV != "f16"

            if (forcedDevice == null && backendOverride == null) {
                if (attempt.isTurboQuant && openclRejectsTurboQuant) return null
                if (!attempt.isTurboQuant && isQuantizedKV && openclRejectsQuantizedKV) return null
            }
            if (backendOverride == LoadModelSrcRequestLlamacppCompletionModelConfigBackendItem.VULKAN &&
                isQuantizedKV &&
                attempt.flashAttention.equals("on", ignoreCase = true) &&
                vulkanRejectsQuantizedFA
            ) {
                return null
            }

            // When falling back to uncompressed FP16 KV cache, clamp against live RAM/SSD headroom
            // (preserving allowDiskExtension when the user explicitly opted into Extended SSD mode).
            val effectiveCtx = if (!isQuantizedKV && candidateContext > 8192 && availableMemory > 0L) {
                val f16Safe = MemoryBudgetGuard.optimalContextWindow(
                    physicalMemoryBytes = physicalMemory,
                    availableMemoryBytes = availableMemory,
                    model = model,
                    kvCacheMode = com.binarybears.salk.core.memory.KVCacheCompressionMode.F16,
                    modelAlreadyLoaded = false,
                    allowDiskExtension = allowDiskExtension,
                    freeDiskSpaceBytes = freeDiskSpace,
                ).tokenCount
                minOf(candidateContext, f16Safe)
            } else {
                candidateContext
            }

            totalAttempts += 1
            val flashAttn = when (attempt.flashAttention.lowercase()) {
                "on" -> LoadModelSrcRequestLlamacppCompletionModelConfigFlashAttention.ON
                "off" -> LoadModelSrcRequestLlamacppCompletionModelConfigFlashAttention.OFF
                else -> LoadModelSrcRequestLlamacppCompletionModelConfigFlashAttention.AUTO
            }

            val useDiskAssisted = allowDiskExtension ||
                initialDiskAssisted ||
                effectiveCtx < initialContext ||
                (forcedDevice == "cpu" && requestedComputePref != QvacComputePreference.CPU)
            val effectiveCheckpointStorage = if (useDiskAssisted) {
                LoadModelSrcRequestLlamacppCompletionModelConfigCacheCheckpointStorage.DISK
            } else {
                checkpointStorage
            }
            val effectiveFitCtx = if (useDiskAssisted || criticalMemory) {
                minOf(2048, effectiveCtx).toLong()
            } else {
                minOf(kvPolicy.checkpointConfig.fitCtx, effectiveCtx).toLong()
            }

            // Pin all layers + KV cache strictly on GPU during full-GPU attempts so llama.cpp's
            // auto-fit (1024 MiB default margin) never silently dumps layers to CPU (~1.4 tok/s).
            val pinFullGpu = forcedDevice != "cpu" && candidate.fullGpuOffload
            val effectiveGpuLayers = when {
                forcedDevice == "cpu" -> 0.0
                pinFullGpu -> FULL_GPU_OFFLOAD_LAYERS
                else -> null
            }
            val effectiveFit = if (forcedDevice == "cpu" || pinFullGpu) {
                false
            } else {
                kvPolicy.checkpointConfig.fit
            }
            val effectiveFitTarget = if (effectiveFit) {
                LoadModelSrcRequestLlamacppCompletionModelConfigFitTarget.Variant1(FIT_TARGET_MIB)
            } else {
                null
            }
            val effectiveKvOffload = forcedDevice != "cpu"
            val effectivePrefetch = if (pinFullGpu) {
                LoadModelSrcRequestLlamacppCompletionModelConfigPrefetchWeights.Variant1(true)
            } else {
                null
            }
            // Benchmark-verified optimal thread counts for CPU fallback (4 decode / 6 batch on 8-core ARM big.LITTLE).
            val cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            val cpuDecodeThreads = if (forcedDevice == "cpu") minOf(4, cpuCores).toLong() else null
            val cpuBatchThreads = if (forcedDevice == "cpu") minOf(6, cpuCores).toLong() else null

            val config = LoadModelSrcRequestLlamacppCompletionModelConfig(
                backend = backendOverride?.let { listOf(it) },
                ctxSize = effectiveCtx.toDouble(),
                device = forcedDevice,
                gpuLayers = effectiveGpuLayers,
                loadMode = LoadModelSrcRequestLlamacppCompletionModelConfigLoadMode.MMAP,
                verbosity = if (BuildConfig.DEBUG) 2.0 else 0.0,
                tools = true,
                cacheCheckpoints = kvPolicy.checkpointConfig.cacheCheckpoints.toLong(),
                cacheCheckpointsMaxBytes = kvPolicy.checkpointConfig.cacheCheckpointsMaxBytes.toLong(),
                cacheCheckpointStorage = effectiveCheckpointStorage,
                cacheCheckpointDir = runtimeManager.checkpointDirectory.absolutePath,
                cacheRamMib = if (useDiskAssisted) 0L else kvPolicy.checkpointConfig.cacheRamMib.toLong(),
                cacheTypeK = attempt.cacheTypeK,
                cacheTypeV = attempt.cacheTypeV,
                flashAttention = flashAttn,
                kvOffload = effectiveKvOffload,
                threads = cpuDecodeThreads,
                threadsBatch = cpuBatchThreads,
                prefetchWeights = effectivePrefetch,
                fit = effectiveFit,
                fitTarget = effectiveFitTarget,
                fitCtx = effectiveFitCtx,
                openclCacheDir = runtimeManager.openclCacheDirectory.absolutePath,
            )

            val resolvedModelSrc = if (model.isCustom) {
                model.customLocalPath ?: model.src
            } else {
                model.src
            }
            val loadRequest = LoadModelRequest.LoadModelSrcRequest(
                LoadModelSrcRequest.LlamacppCompletion(
                    LoadModelSrcRequestLlamacppCompletion(
                        modelSrc = resolvedModelSrc,
                        modelName = if (model.isCustom) null else model.qvacConstantName,
                        sha256Checksum = if (model.isCustom) null else model.sha256Checksum.ifEmpty { null },
                        requireHttpChecksum = if (model.isCustom) false else null,
                        requireSecureTransport = !model.isCustom,
                        modelFitPolicy = LoadModelSrcRequestLlamacppCompletionModelFitPolicy.LOG,
                        modelConfig = config,
                    ),
                ),
            )

            val backendLog = backendOverride?.name?.lowercase() ?: (forcedDevice ?: "auto")
            val loadStartNano = System.nanoTime()
            return try {
                Log.i(
                    TAG,
                    "Loading LLM model=${model.id} attempt=$totalAttempts " +
                        "kv=${attempt.cacheTypeK}/${attempt.cacheTypeV} fa=${attempt.flashAttention} " +
                        "ctx=$effectiveCtx (requested=$contextSize) backend=$backendLog " +
                        "gpuLayers=${effectiveGpuLayers?.toInt()?.toString() ?: "fit"} kvOffload=$effectiveKvOffload",
                )
                val attemptClient = runtimeManager.ensureClient()
                val response = attemptClient.models.load(loadRequest)
                if (!response.success || response.modelId.isNullOrEmpty()) {
                    throw SalkRuntimeError.ModelLoadFailed(
                        modelID = model.id,
                        reason = response.error ?: "Worker returned empty modelId",
                    )
                }
                val loadDurationMs = ((System.nanoTime() - loadStartNano) / 1_000_000.0).roundToLong()
                val runtimeModelID = response.modelId!!
                val backendLabel = when {
                    forcedDevice == "cpu" -> "CPU"
                    backendOverride == LoadModelSrcRequestLlamacppCompletionModelConfigBackendItem.VULKAN -> "Vulkan (GPU)"
                    backendOverride == LoadModelSrcRequestLlamacppCompletionModelConfigBackendItem.OPENCL -> "OpenCL (GPU)"
                    else -> "Auto (GPU)"
                }
                val didFallback = candidateIndex > 0 ||
                    effectiveCtx < contextSize ||
                    (forcedDevice == "cpu" && requestedComputePref != QvacComputePreference.CPU)
                Log.i(
                    TAG,
                    "Loaded LLM model=${model.id} ctx=$effectiveCtx (requested=$contextSize) " +
                        "kv=${attempt.displayLabel} backend=$backendLabel computePref=$requestedComputePref " +
                        "fullGpu=$pinFullGpu diskAssisted=$useDiskAssisted usedFallback=$didFallback loadMs=$loadDurationMs",
                )
                if (forcedDevice != "cpu") {
                    lastWorkingKvKey = kvAttemptKey(attempt)
                    lastWorkingBackend = backendOverride?.name?.lowercase()
                    persistBackendProfile()
                }
                val result = LLMLoadResult(
                    modelID = model.id,
                    resolvedContextSize = effectiveCtx,
                    appliedAttempt = attempt,
                    backendDevice = backendLabel,
                    usedFallback = didFallback,
                    isDiskAssistedMemory = useDiskAssisted,
                )
                mutex.withLock {
                    loadedCatalogModelID = model.id
                    loadedRuntimeModelID = runtimeModelID
                    currentKVFormat = attempt.displayLabel
                    currentBackendDevice = backendLabel
                    requestedContextSize = contextSize
                    currentContextSize = effectiveCtx
                    currentDiskAssisted = useDiskAssisted
                    currentKVPolicy = kvPolicy
                    loadedComputePreference = requestedComputePref
                    lastLoadResult = result
                }
                runtimeManager.recordError(null)
                result
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                val msg = error.message.orEmpty()
                Log.w(
                    TAG,
                    "LLM load attempt $totalAttempts (ctx=$effectiveCtx, ${attempt.displayLabel}, " +
                        "backend=$backendLog, fullGpu=$pinFullGpu) failed: $msg",
                )
                if (isWorkerDisconnectedError(error)) {
                    Log.w(TAG, "Worker lost during load attempt $totalAttempts; resetting worker client before next fallback")
                    runCatching { runtimeManager.close() }
                }
                var profileChanged = false
                if (forcedDevice == null && backendOverride == null && isQuantizedKV) {
                    if (msg.contains("not supported on the OpenCL", ignoreCase = true)) {
                        if (!openclRejectsTurboQuant) {
                            openclRejectsTurboQuant = true
                            profileChanged = true
                        }
                        if (!openclRejectsQuantizedKV) {
                            openclRejectsQuantizedKV = true
                            profileChanged = true
                        }
                    } else if (attempt.isTurboQuant &&
                        (msg.contains("TurboQuant", ignoreCase = true) ||
                            msg.contains("PolarQuant", ignoreCase = true))
                    ) {
                        if (!openclRejectsTurboQuant) {
                            openclRejectsTurboQuant = true
                            profileChanged = true
                        }
                    } else if (!attempt.isTurboQuant && msg.contains("cache-type", ignoreCase = true)) {
                        if (!openclRejectsQuantizedKV) {
                            openclRejectsQuantizedKV = true
                            profileChanged = true
                        }
                    }
                }
                if (backendOverride == LoadModelSrcRequestLlamacppCompletionModelConfigBackendItem.VULKAN &&
                    isQuantizedKV &&
                    msg.contains("quantized KV-cache with Flash Attention is not supported", ignoreCase = true)
                ) {
                    if (!vulkanRejectsQuantizedFA) {
                        vulkanRejectsQuantizedFA = true
                        profileChanged = true
                    }
                }
                if (profileChanged) {
                    persistBackendProfile()
                }
                lastFailure = error
                null
            }
        }

        if (requestedComputePref == QvacComputePreference.CPU) {
            // Forced CPU mode: skip OpenCL/Vulkan GPU attempts completely and load cleanly on CPU.
            val cpuCandidate = BackendLoadCandidate(
                attempt = com.binarybears.salk.core.memory.KVCacheLoadAttempt.f16Auto,
                backendOverride = null,
                forcedDevice = "cpu",
                fullGpuOffload = false,
            )
            for (candidateContext in contextLadder) {
                val loaded = tryCandidate(candidateContext, cpuCandidate, 0)
                if (loaded != null) return loaded
            }
        } else {
            // Phase 1: Try full GPU offload across the context ladder before ever allowing CPU spill.
            for (candidateContext in contextLadder) {
                for ((index, candidate) in fullGpuCandidates.withIndex()) {
                    val loaded = tryCandidate(candidateContext, candidate, index)
                    if (loaded != null) return loaded
                }
            }

            // Phase 2: Last-resort fallback (fitted partial GPU offload, then CPU) at compact contexts.
            val compactContexts = contextLadder.filter { it <= 4096 }.ifEmpty { listOf(4096, 2048) }
            for (candidateContext in compactContexts) {
                for ((index, candidate) in lastResortCandidates.withIndex()) {
                    val loaded = tryCandidate(candidateContext, candidate, index + 1)
                    if (loaded != null) return loaded
                }
            }
        }

        val mapped = lastFailure?.let {
            QvacErrorMapper.map(it, QvacOperationContext.ModelLoad(model.id))
        } ?: SalkRuntimeError.ModelLoadFailed(model.id, "All KV-cache configurations failed.")
        runtimeManager.recordError(mapped.message)
        throw mapped
    }

    override suspend fun unloadChatModel() {
        cancelActiveGeneration()
        val runtimeModelID = mutex.withLock {
            val id = loadedRuntimeModelID
            loadedCatalogModelID = null
            loadedRuntimeModelID = null
            currentKVFormat = "Not Loaded"
            currentBackendDevice = "Not Loaded"
            currentDiskAssisted = false
            lastLoadResult = null
            id
        } ?: return

        val client = runtimeManager.currentClientIfRunning()
        if (client != null) {
            runCatching { client.models.unload(runtimeModelID) }
        }
    }

    override suspend fun countTokens(
        modelID: String,
        messages: List<ChatTurn>,
        systemPrompt: String,
    ): Int {
        val runtimeModelID = mutex.withLock { loadedRuntimeModelID }
            ?: return MemoryBudgetGuard.estimateTokens(messages, systemPrompt)
        val client = runtimeManager.currentClientIfRunning()
            ?: return MemoryBudgetGuard.estimateTokens(messages, systemPrompt)

        val history = buildCalcTokensHistory(messages, systemPrompt)
        return try {
            val response = client.calcTokens(CalcTokensRequest(modelId = runtimeModelID, history = history))
            maxOf(0, response.tokens.toInt())
        } catch (_: Throwable) {
            MemoryBudgetGuard.estimateTokens(messages, systemPrompt)
        }
    }

    override fun streamCompletion(request: LLMGenerationRequest): Flow<LLMStreamEvent> = channelFlow {
        cancelActiveGeneration()

        try {
            val needsLoad = mutex.withLock {
                loadedRuntimeModelID == null || loadedCatalogModelID != request.modelID
            }
            if (needsLoad) {
                val descriptor = ModelCatalog.model(request.modelID)
                    ?: customModelResolver(request.modelID)
                    ?: throw SalkRuntimeError.ModelNotInstalled(request.modelID)
                val policy = mutex.withLock { currentKVPolicy }
                loadChatModel(descriptor, request.contextSize, policy)
            }

            val runtimeModelID = mutex.withLock { loadedRuntimeModelID }
                ?: throw SalkRuntimeError.ModelNotInstalled(request.modelID)

            val client = runtimeManager.ensureClient()
            val history = buildQvacHistory(request.messages, request.systemPrompt)

            val generationOptions = QvacGenerationOptions(
                temperature = request.temperature,
                topP = request.topP,
                predict = if (request.maxTokens > 0) request.maxTokens.toLong() else -1L,
                reasoningBudget = if (request.captureThinking) request.reasoningBudget?.toLong() else 0L,
            )

            val useWebSearchTool = request.enableWebSearch && request.webSearchHandler != null
            val useMemoryTool = request.enableUserMemory && request.saveMemoryHandler != null
            val useKnowledgeTool = request.enableKnowledgeSearch && request.knowledgeSearchHandler != null
            val useAnyTool = useWebSearchTool || useMemoryTool || useKnowledgeTool
            val toolDialect = if (useAnyTool && request.modelID.startsWith("QWEN3_5", ignoreCase = true)) {
                "qwen35"
            } else {
                null
            }

            var receivedWebSearchResults = false
            val tools = if (useAnyTool) {
                buildList {
                    if (useWebSearchTool) {
                        val handler = request.webSearchHandler!!
                        add(
                            QvacTool(
                                name = WEB_SEARCH_TOOL_NAME,
                                description = "Search the public internet for real-time or up-to-date information " +
                                    "(such as current weather, news, live prices, recent events, or facts after your knowledge cutoff). " +
                                    "Only call this when live information is genuinely required; never call it for general knowledge.",
                                parameters = mapOf(
                                    "query" to QvacToolParameter(
                                        type = QvacToolParameterType.STRING,
                                        description = "Concise web search query",
                                    ),
                                ),
                                required = setOf("query"),
                                handler = { args ->
                                    val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                                    if (query.isEmpty()) {
                                        buildJsonObject {
                                            put("status", "error")
                                            put("error", "Search query must not be empty.")
                                        }
                                    } else {
                                        Log.i(TAG, "Model requested web_search tool call")
                                        val outcome = handler(query)
                                        if (outcome is WebSearchToolOutcome.Results) {
                                            receivedWebSearchResults = true
                                        }
                                        send(LLMStreamEvent.ToolStatus(null))
                                        encodeWebSearchOutcome(query, outcome)
                                    }
                                },
                            ),
                        )
                    }
                    if (useMemoryTool) {
                        val memoryHandler = request.saveMemoryHandler!!
                        add(
                            QvacTool(
                                name = REMEMBER_FACT_TOOL_NAME,
                                description = "Save a durable personal fact, preference, or ongoing project about the user " +
                                    "to strictly local on-device memory organized into a short section title. " +
                                    "Call this when the user asks you to remember something or shares lasting personal context useful across chats. " +
                                    "Never save temporary one-off questions.",
                                parameters = mapOf(
                                    "section" to QvacToolParameter(
                                        type = QvacToolParameterType.STRING,
                                        description = "Short section title grouping related facts (e.g. Profile, Preferences, Work, Projects, Interests, Goals)",
                                    ),
                                    "fact" to QvacToolParameter(
                                        type = QvacToolParameterType.STRING,
                                        description = "Concise durable fact about the user to remember locally",
                                    ),
                                ),
                                required = setOf("section", "fact"),
                                handler = { args ->
                                    val section = args["section"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                                    val fact = args["fact"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                                    if (fact.isEmpty()) {
                                        buildJsonObject {
                                            put("status", "error")
                                            put("error", "Fact must not be empty.")
                                        }
                                    } else {
                                        Log.i(TAG, "Model requested remember_fact tool call")
                                        val outcome = memoryHandler(section.ifEmpty { "General" }, fact)
                                        send(LLMStreamEvent.ToolStatus(null))
                                        encodeSaveMemoryOutcome(outcome)
                                    }
                                },
                            ),
                        )
                    }
                    if (useKnowledgeTool) {
                        val knowledgeHandler = request.knowledgeSearchHandler!!
                        add(
                            QvacTool(
                                name = SEARCH_KNOWLEDGE_TOOL_NAME,
                                description = "Search the user's strictly local offline Knowledge Packs (imported PDF, Markdown, and text manuals) " +
                                    "for relevant passages. Works 100% offline with zero network calls. " +
                                    "Call this whenever the user asks about topics covered in their active Knowledge Packs. " +
                                    "Write the query keywords in the same language as the active Knowledge Pack's title/sections " +
                                    "(e.g. English if the manual is in English), then answer in the user's language.",
                                parameters = mapOf(
                                    "query" to QvacToolParameter(
                                        type = QvacToolParameterType.STRING,
                                        description = "Concise search query describing the topic, procedure, plant, or fact to look up",
                                    ),
                                    "pack" to QvacToolParameter(
                                        type = QvacToolParameterType.STRING,
                                        description = "Optional Knowledge Pack title to narrow the search to a specific manual",
                                    ),
                                ),
                                required = setOf("query"),
                                handler = { args ->
                                    val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                                    val pack = args["pack"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                                    if (query.isEmpty()) {
                                        send(LLMStreamEvent.ToolStatus(null))
                                        buildJsonObject {
                                            put("status", "error")
                                            put("error", "Search query must not be empty.")
                                        }
                                    } else {
                                        Log.i(TAG, "Model requested search_knowledge tool call")
                                        val outcome = knowledgeHandler(query, pack)
                                        send(LLMStreamEvent.ToolStatus(null))
                                        encodeKnowledgeSearchOutcome(query, outcome)
                                    }
                                },
                            ),
                        )
                    }
                }
            } else {
                emptyList()
            }

            // When "Think longer" is OFF but web_search is enabled, run a client-managed tool loop
            // so we can seamlessly flip captureThinking + reasoningBudget ON if live web results arrive,
            // while keeping everyday offline chats fast (zero thinking overhead).
            val useAdaptiveWebReasoningLoop = useAnyTool && !request.captureThinking && useWebSearchTool

            val startNano = System.nanoTime()
            var firstTokenNano: Long? = null
            var latestQvacStats: QvacCompletionStats? = null
            var finalResult: io.tether.qvac.sdk.QvacCompletionFinal? = null

            suspend fun executeSingleRun(run: QvacCompletionRun): io.tether.qvac.sdk.QvacCompletionFinal? {
                mutex.withLock { activeRun = run }
                var emittedThinking = false
                var emittedContent = false
                try {
                    run.events.collect { event ->
                        when (event) {
                            is QvacCompletionEvent.ThinkingDelta -> {
                                if (event.text.isNotEmpty()) {
                                    if (firstTokenNano == null) firstTokenNano = System.nanoTime()
                                    emittedThinking = true
                                    send(LLMStreamEvent.ToolStatus(null))
                                    send(LLMStreamEvent.ThinkingDelta(event.text))
                                }
                            }
                            is QvacCompletionEvent.ContentDelta -> {
                                if (event.text.isNotEmpty()) {
                                    if (firstTokenNano == null) firstTokenNano = System.nanoTime()
                                    emittedContent = true
                                    send(LLMStreamEvent.ToolStatus(null))
                                    send(LLMStreamEvent.TextDelta(event.text))
                                }
                            }
                            is QvacCompletionEvent.ToolCallEvent -> {
                                when (event.call.name) {
                                    WEB_SEARCH_TOOL_NAME -> send(LLMStreamEvent.ToolStatus("Requesting web search…"))
                                    REMEMBER_FACT_TOOL_NAME -> send(LLMStreamEvent.ToolStatus("Saving to memory…"))
                                    SEARCH_KNOWLEDGE_TOOL_NAME -> send(LLMStreamEvent.ToolStatus("Searching knowledge packs…"))
                                }
                            }
                            is QvacCompletionEvent.Stats -> {
                                latestQvacStats = event.value
                            }
                            is QvacCompletionEvent.Done -> {
                                if (event.error != null) {
                                    throw SalkRuntimeError.InferenceFailed(event.error!!)
                                }
                                if (event.stopReason == "cancelled") {
                                    return@collect
                                }
                            }
                            else -> Unit
                        }
                    }

                    val completed = try {
                        run.final.await()
                    } catch (_: QvacCompletionCancelledException) {
                        return null
                    }

                    if (!emittedThinking && !completed.thinking.isNullOrEmpty()) {
                        send(LLMStreamEvent.ToolStatus(null))
                        send(LLMStreamEvent.ThinkingDelta(completed.thinking!!))
                    }
                    if (!emittedContent && completed.text.isNotEmpty() && completed.toolCalls.isEmpty()) {
                        send(LLMStreamEvent.ToolStatus(null))
                        send(LLMStreamEvent.TextDelta(completed.text))
                    }
                    return completed
                } finally {
                    withContext(NonCancellable) {
                        mutex.withLock {
                            if (activeRun?.requestId == run.requestId) {
                                activeRun = null
                            }
                        }
                    }
                }
            }

            if (useAdaptiveWebReasoningLoop) {
                val workingHistory = history.toMutableList()
                var activeCaptureThinking = false
                var activeReasoningBudget = 0L

                for (turnIndex in 0..MAX_TOOL_TURNS) {
                    val allowToolsThisTurn = turnIndex < MAX_TOOL_TURNS
                    val turnGenOptions = QvacGenerationOptions(
                        temperature = request.temperature,
                        topP = request.topP,
                        predict = if (request.maxTokens > 0) request.maxTokens.toLong() else -1L,
                        reasoningBudget = activeReasoningBudget,
                    )
                    val turnOptions = QvacCompletionOptions(
                        generation = turnGenOptions,
                        stream = true,
                        kvCache = QvacKvCache.Key(request.conversationID),
                        captureThinking = activeCaptureThinking,
                        toolDialect = if (allowToolsThisTurn) toolDialect else null,
                        requestId = qvacRequestId(),
                    )
                    val turnRun = client.completion.run(
                        modelId = runtimeModelID,
                        history = workingHistory,
                        tools = if (allowToolsThisTurn) tools else emptyList(),
                        options = turnOptions,
                    )
                    val turnFinal = executeSingleRun(turnRun) ?: return@channelFlow
                    finalResult = turnFinal

                    val calls = turnFinal.toolCalls
                    if (calls.isEmpty() || !allowToolsThisTurn) {
                        break
                    }

                    val hadWebResultsBefore = receivedWebSearchResults
                    workingHistory.add(
                        QvacMessage.assistant(
                            content = turnFinal.cacheableAssistantContent ?: turnFinal.text,
                            toolCalls = calls,
                            reasoning = turnFinal.reasoning,
                        ),
                    )
                    for (call in calls) {
                        val toolResult = call.invoke()
                        workingHistory.add(
                            QvacMessage.tool(
                                content = toolResult.toString(),
                                toolCallId = call.id,
                                toolName = call.name,
                            ),
                        )
                    }

                    val (nextThinking, nextBudget) = resolvePostToolReasoning(
                        initialCaptureThinking = activeCaptureThinking,
                        initialReasoningBudget = request.reasoningBudget,
                        receivedWebSearchResults = receivedWebSearchResults,
                    )
                    if (!hadWebResultsBefore && receivedWebSearchResults && nextThinking && !activeCaptureThinking) {
                        Log.i(TAG, "Auto-enabling reasoning for web_search synthesis budget=$nextBudget")
                        send(LLMStreamEvent.ToolStatus("Analyzing web results…"))
                    }
                    activeCaptureThinking = nextThinking
                    activeReasoningBudget = nextBudget
                }
            } else {
                val options = QvacCompletionOptions(
                    generation = generationOptions,
                    stream = true,
                    kvCache = QvacKvCache.Key(request.conversationID),
                    captureThinking = request.captureThinking,
                    toolDialect = toolDialect,
                    requestId = qvacRequestId(),
                )
                val run = if (useAnyTool) {
                    client.completion.orchestrate(
                        modelId = runtimeModelID,
                        history = history,
                        tools = tools,
                        maxToolTurns = MAX_TOOL_TURNS,
                        options = options,
                    )
                } else {
                    client.completion.run(
                        modelId = runtimeModelID,
                        history = history,
                        options = options,
                    )
                }
                finalResult = executeSingleRun(run) ?: return@channelFlow
            }

            val resolvedFinal = finalResult ?: return@channelFlow
            val endNano = System.nanoTime()
            val totalDurationMs = maxOf(1.0, (endNano - startNano) / 1_000_000.0)
            val measuredTTFTMs = firstTokenNano?.let { (it - startNano) / 1_000_000.0 } ?: totalDurationMs

            val statsSource = resolvedFinal.stats ?: latestQvacStats
            val deviceLabel = normalizeBackendDevice(statsSource?.backendDevice)
                ?: mutex.withLock { currentBackendDevice }

            val promptTokens = (statsSource?.promptTokens ?: 0.0).roundToInt()
            val completionTokens = (statsSource?.generatedTokens ?: statsSource?.emittedTokens ?: 0.0).roundToInt()
            val cachedTokens = (statsSource?.cacheTokens ?: 0.0).roundToInt()
            val tokensPerSecond = when {
                (statsSource?.tokensPerSecond ?: 0.0) > 0.0 -> statsSource!!.tokensPerSecond!!
                completionTokens > 0 -> completionTokens.toDouble() / maxOf(0.001, totalDurationMs / 1000.0)
                else -> 0.0
            }

            val reportedTTFT = statsSource?.timeToFirstToken
            val ttftMs = if (reportedTTFT != null && reportedTTFT > 0.0) {
                if (reportedTTFT < 30.0 && measuredTTFTMs > 50.0) reportedTTFT * 1000.0 else reportedTTFT
            } else {
                measuredTTFTMs
            }

            // QVAC's `promptTokens` reports the newly evaluated (uncached) prompt tokens directly.
            val promptEvalTps = if (promptTokens > 0 && ttftMs > 0.0) {
                promptTokens.toDouble() / (ttftMs / 1000.0)
            } else {
                0.0
            }

            val kvFormat = mutex.withLock {
                currentBackendDevice = deviceLabel
                currentKVFormat
            }
            val generationStats = GenerationStats(
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                cachedTokens = cachedTokens,
                tokensPerSecond = tokensPerSecond,
                promptEvalTokensPerSecond = promptEvalTps,
                timeToFirstTokenMs = ttftMs,
                totalDurationMs = totalDurationMs,
                backendDevice = deviceLabel,
                activeKVFormat = kvFormat,
            )
            mutex.withLock { lastStats = generationStats }
            Log.i(
                TAG,
                "Completion finished backend=${statsSource?.backendDevice ?: deviceLabel} " +
                    "kv=$kvFormat tok/s=${String.format(Locale.US, "%.1f", tokensPerSecond)} " +
                    "promptTps=${String.format(Locale.US, "%.1f", promptEvalTps)} " +
                    "prompt=$promptTokens cached=$cachedTokens gen=$completionTokens ttftMs=${ttftMs.roundToInt()}",
            )
            runtimeManager.recordError(null)
            send(LLMStreamEvent.Completed(generationStats))
        } catch (_: CancellationException) {
            // Normal user stop
        } catch (_: QvacCompletionCancelledException) {
            // Normal user stop
        } catch (error: Throwable) {
            var mapped = QvacErrorMapper.map(error, QvacOperationContext.Inference)
            if (mapped is SalkRuntimeError.ContextOverflow && mapped.maxTokens == 0) {
                val estimatedUsed = if (mapped.usedTokens > 0) {
                    mapped.usedTokens
                } else {
                    MemoryBudgetGuard.estimateTokens(request.messages, request.systemPrompt)
                }
                mapped = SalkRuntimeError.ContextOverflow(
                    usedTokens = estimatedUsed,
                    maxTokens = mutex.withLock { currentContextSize },
                )
            }
            if (mapped !is SalkRuntimeError.Cancelled) {
                runtimeManager.recordError(mapped.message)
                throw mapped
            }
        }
    }

    override suspend fun cancelActiveGeneration() {
        val runToCancel = mutex.withLock {
            val r = activeRun
            activeRun = null
            r
        }
        if (runToCancel != null) {
            runCatching { runToCancel.cancel(clearCache = false) }
        }
    }

    override suspend fun clearKVCache(conversationID: String) {
        val runtimeModelID = mutex.withLock { loadedRuntimeModelID }
        runtimeManager.deleteKvEntry(conversationID, runtimeModelID)
    }

    override suspend fun clearAllAutoKVCaches() {
        runCatching { runtimeManager.clearConversationCaches() }
    }

    private fun currentHardwareSignature(): String {
        val fpHash = runCatching { Build.FINGERPRINT.orEmpty().hashCode() }.getOrDefault(0)
        val sdkInt = runCatching { Build.VERSION.SDK_INT }.getOrDefault(0)
        return "$BACKEND_PROFILE_VERSION:$sdkInt:$fpHash"
    }

    private fun loadBackendProfileIfNeeded() {
        if (backendProfileLoaded) return
        backendProfileLoaded = true
        runCatching {
            val file = backendProfileFile
            if (!file.isFile) return
            val props = Properties()
            file.inputStream().use { props.load(it) }
            if (props.getProperty("sig") != currentHardwareSignature()) {
                return
            }
            openclRejectsTurboQuant = props.getProperty("openclRejectsTurboQuant") == "true"
            openclRejectsQuantizedKV = props.getProperty("openclRejectsQuantizedKV") == "true"
            vulkanRejectsQuantizedFA = props.getProperty("vulkanRejectsQuantizedFA") == "true"
            lastWorkingKvKey = props.getProperty("lastWorkingKvKey")?.takeIf { it.isNotBlank() }
            lastWorkingBackend = props.getProperty("lastWorkingBackend")?.takeIf { it.isNotBlank() }
            Log.i(
                TAG,
                "Loaded cached backend profile openclNoTQ=$openclRejectsTurboQuant " +
                    "openclNoQKV=$openclRejectsQuantizedKV lastKv=${lastWorkingKvKey ?: "none"}",
            )
        }
    }

    private fun persistBackendProfile() {
        runCatching {
            val file = backendProfileFile
            file.parentFile?.mkdirs()
            val props = Properties().apply {
                setProperty("sig", currentHardwareSignature())
                setProperty("openclRejectsTurboQuant", openclRejectsTurboQuant.toString())
                setProperty("openclRejectsQuantizedKV", openclRejectsQuantizedKV.toString())
                setProperty("vulkanRejectsQuantizedFA", vulkanRejectsQuantizedFA.toString())
                lastWorkingKvKey?.let { setProperty("lastWorkingKvKey", it) }
                lastWorkingBackend?.let { setProperty("lastWorkingBackend", it) }
            }
            file.outputStream().use { props.store(it, null) }
        }
    }

    companion object {
        private const val TAG = "SalkLLM"
        private const val BACKEND_PROFILE_FILENAME = "salk-llm-backend-profile.properties"
        private const val BACKEND_PROFILE_VERSION = "qvac-0.28.0-v2"
        private const val FULL_GPU_OFFLOAD_LAYERS = 999.0
        private const val FIT_TARGET_MIB = 384L
        private const val MAX_TOOL_TURNS = 4
        internal const val AUTO_WEB_REASONING_BUDGET = 1024L
        internal const val WEB_SEARCH_TOOL_NAME = "web_search"
        internal const val REMEMBER_FACT_TOOL_NAME = "remember_fact"
        internal const val SEARCH_KNOWLEDGE_TOOL_NAME = "search_knowledge"

        /**
         * Determines `(captureThinking, reasoningBudget)` for the synthesis turn after tool calls.
         * Automatically enables reasoning (`>= 1024` tokens) when live `web_search` results were
         * fetched even if the user left "Think longer" off, while leaving offline chats untouched.
         */
        internal fun resolvePostToolReasoning(
            initialCaptureThinking: Boolean,
            initialReasoningBudget: Int?,
            receivedWebSearchResults: Boolean,
        ): Pair<Boolean, Long> {
            if (initialCaptureThinking) {
                return true to (initialReasoningBudget?.toLong() ?: AUTO_WEB_REASONING_BUDGET)
            }
            if (receivedWebSearchResults) {
                val budget = maxOf(AUTO_WEB_REASONING_BUDGET, initialReasoningBudget?.toLong() ?: AUTO_WEB_REASONING_BUDGET)
                return true to budget
            }
            return false to 0L
        }

        /** Detects IPC/worker-process death errors (e.g. Android `lmkd` kill) requiring a fresh client reconnect. */
        internal fun isWorkerDisconnectedError(error: Throwable): Boolean {
            if (error is io.tether.qvac.sdk.barekit.QvacWorkerRemoteException) return true
            val msg = error.message.orEmpty()
            return msg.contains("worker stopped", ignoreCase = true) ||
                msg.contains("worker crashed", ignoreCase = true) ||
                msg.contains("transport", ignoreCase = true) ||
                msg.contains("binder died", ignoreCase = true) ||
                msg.contains("connection closed", ignoreCase = true)
        }

        internal fun isQualcommSoC(): Boolean = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val soc = Build.SOC_MANUFACTURER.orEmpty()
                if (soc.equals("QTI", ignoreCase = true) || soc.contains("Qualcomm", ignoreCase = true)) {
                    return@runCatching true
                }
            }
            val hardware = Build.HARDWARE.orEmpty()
            hardware.startsWith("qcom", ignoreCase = true)
        }.getOrDefault(false)

        internal fun kvAttemptKey(attempt: com.binarybears.salk.core.memory.KVCacheLoadAttempt): String =
            "${attempt.cacheTypeK}/${attempt.cacheTypeV}/${attempt.flashAttention}"

        internal fun prioritizeKnownGoodAttempt(
            attempts: List<com.binarybears.salk.core.memory.KVCacheLoadAttempt>,
            knownGoodKey: String?,
        ): List<com.binarybears.salk.core.memory.KVCacheLoadAttempt> {
            if (knownGoodKey.isNullOrBlank()) return attempts
            val match = attempts.firstOrNull { kvAttemptKey(it) == knownGoodKey } ?: return attempts
            return listOf(match) + attempts.filterNot { it == match }
        }

        internal fun encodeKnowledgeSearchOutcome(
            query: String,
            outcome: KnowledgeToolOutcome,
        ) = when (outcome) {
            is KnowledgeToolOutcome.Results -> buildJsonObject {
                val hits = outcome.response.hits
                put("status", if (hits.isNotEmpty()) "ok" else "no_matches")
                put("query", outcome.response.query.ifEmpty { query })
                put(
                    "instruction",
                    if (hits.isNotEmpty()) {
                        "Ground your answer in these local manual excerpts and cite [Pack · Section]. " +
                            "For medical, first-aid, or plant foraging topics, include a brief safety caution and note this is reference material only."
                    } else {
                        "No matching passages were found in the active Knowledge Packs. State this clearly without inventing details from the manual."
                    },
                )
                putJsonArray("results") {
                    for (hit in hits) {
                        add(
                            buildJsonObject {
                                put("pack", hit.packTitle)
                                put("section", hit.sectionHeading.ifEmpty { "General" })
                                if (hit.pageNumber != null) {
                                    put("page", hit.pageNumber)
                                }
                                put("excerpt", hit.excerpt)
                            },
                        )
                    }
                }
            }
            is KnowledgeToolOutcome.NoPacksEnabled -> buildJsonObject {
                put("status", "no_packs_enabled")
                put(
                    "message",
                    "No offline Knowledge Packs are currently enabled. Let the user know they can import or enable manuals in Settings > Knowledge packs.",
                )
            }
            is KnowledgeToolOutcome.Failed -> buildJsonObject {
                put("status", "error")
                put("error", outcome.reason)
            }
        }

        internal fun encodeSaveMemoryOutcome(outcome: SaveMemoryToolOutcome) = buildJsonObject {
            when (outcome) {
                is SaveMemoryToolOutcome.Saved -> {
                    put("status", "saved")
                    put("section", outcome.section)
                    put("fact", outcome.fact)
                }
                is SaveMemoryToolOutcome.Disabled -> {
                    put("status", "disabled")
                    put("message", "Personal memory is turned off in Settings.")
                }
                is SaveMemoryToolOutcome.Failed -> {
                    put("status", "error")
                    put("error", outcome.reason)
                }
            }
        }

        internal fun encodeWebSearchOutcome(
            query: String,
            outcome: WebSearchToolOutcome,
        ) = when (outcome) {
            is WebSearchToolOutcome.Results -> buildJsonObject {
                put("status", "ok")
                put("query", outcome.response.query.ifEmpty { query })
                put("source", outcome.response.source)
                put(
                    "instruction",
                    "Carefully analyze and cross-check these live web results before answering. Synthesize the clearest, most accurate answer instead of echoing a single snippet verbatim.",
                )
                putJsonArray("results") {
                    for (hit in outcome.response.results) {
                        add(
                            buildJsonObject {
                                put("title", hit.title)
                                put("snippet", hit.snippet)
                                put("url", hit.url)
                            },
                        )
                    }
                }
            }
            is WebSearchToolOutcome.DeniedByUser -> buildJsonObject {
                put("status", "denied_by_user")
                put(
                    "message",
                    "The user declined internet access for this query. Answer using only on-device knowledge and mention that live search was not allowed.",
                )
            }
            is WebSearchToolOutcome.Offline -> buildJsonObject {
                put("status", "offline")
                put(
                    "message",
                    "This phone is currently offline (Airplane Mode or no internet). Inform the user briefly and answer using local knowledge if possible.",
                )
            }
            is WebSearchToolOutcome.Failed -> buildJsonObject {
                put("status", "error")
                put("error", outcome.reason)
            }
        }

        private fun buildQvacHistory(messages: List<ChatTurn>, systemPrompt: String): List<QvacMessage> {
            val result = ArrayList<QvacMessage>(messages.size + 1)
            val trimmedSystem = systemPrompt.trim()
            val hasLeadingSystem = messages.firstOrNull()?.role == MessageRole.SYSTEM
            if (trimmedSystem.isNotEmpty() && !hasLeadingSystem) {
                result.add(QvacMessage.system(trimmedSystem))
            }
            for (turn in messages) {
                when (turn.role) {
                    MessageRole.SYSTEM -> result.add(QvacMessage.system(turn.content))
                    MessageRole.USER -> result.add(QvacMessage.user(turn.content))
                    MessageRole.ASSISTANT -> result.add(QvacMessage.assistant(turn.content, reasoning = turn.thinkingContent))
                }
            }
            return result
        }

        private fun buildCalcTokensHistory(
            messages: List<ChatTurn>,
            systemPrompt: String,
        ): List<CalcTokensHistoryMessage> {
            val result = ArrayList<CalcTokensHistoryMessage>(messages.size + 1)
            val trimmedSystem = systemPrompt.trim()
            val hasLeadingSystem = messages.firstOrNull()?.role == MessageRole.SYSTEM
            if (trimmedSystem.isNotEmpty() && !hasLeadingSystem) {
                result.add(
                    CalcTokensHistoryMessage(
                        role = "system",
                        content = CalcTokensHistoryMessageContent.Variant1(trimmedSystem),
                    ),
                )
            }
            for (turn in messages) {
                result.add(
                    CalcTokensHistoryMessage(
                        role = turn.role.rawValue,
                        content = CalcTokensHistoryMessageContent.Variant1(turn.content),
                        reasoning = if (turn.role == MessageRole.ASSISTANT) turn.thinkingContent else null,
                    ),
                )
            }
            return result
        }

        private fun normalizeBackendDevice(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            return when (raw.lowercase()) {
                "opencl" -> "OpenCL (GPU)"
                "vulkan" -> "Vulkan (GPU)"
                "gpu" -> "GPU"
                "cpu" -> "CPU"
                else -> raw
            }
        }
    }
}
