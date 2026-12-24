package com.binarybears.salk.runtime

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.GenerationStats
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
import io.tether.qvac.sdk.QvacCompletionCancelledException
import io.tether.qvac.sdk.QvacCompletionEvent
import io.tether.qvac.sdk.QvacCompletionOptions
import io.tether.qvac.sdk.QvacCompletionRun
import io.tether.qvac.sdk.QvacCompletionStats
import io.tether.qvac.sdk.QvacGenerationOptions
import io.tether.qvac.sdk.QvacKvCache
import io.tether.qvac.sdk.QvacMessage
import io.tether.qvac.sdk.calcTokens
import io.tether.qvac.sdk.completion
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
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestLlamacppCompletionModelConfigCacheCheckpointStorage
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestLlamacppCompletionModelConfigFlashAttention
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestLlamacppCompletionModelConfigLoadMode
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
import kotlin.math.roundToInt
import kotlin.math.roundToLong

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
) : LLMRuntime {

    private val mutex = Mutex()

    private var loadedCatalogModelID: String? = null
    private var loadedRuntimeModelID: String? = null
    private var currentKVFormat: String = "Not Loaded"
    private var currentBackendDevice: String = "Not Loaded"
    private var currentContextSize: Int = ContextWindowPreset.STANDARD_8K.tokenCount
    private var currentKVPolicy: KVCachePolicy = KVCachePolicy.default
    private var lastLoadResult: LLMLoadResult? = null
    private var activeRun: QvacCompletionRun? = null
    private var lastStats: GenerationStats? = null

    suspend fun lastGenerationStats(): GenerationStats? = mutex.withLock { lastStats }

    suspend fun resetLoadedState() = mutex.withLock {
        loadedCatalogModelID = null
        loadedRuntimeModelID = null
        currentKVFormat = "Not Loaded"
        currentBackendDevice = "Not Loaded"
        lastLoadResult = null
        activeRun = null
    }

    override suspend fun loadedChatModelID(): String? = mutex.withLock { loadedCatalogModelID }
    override suspend fun activeKVCacheFormat(): String = mutex.withLock { currentKVFormat }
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
                modelSrc = AssessModelFitRequestModelsItemModelSrc.Variant1(model.src),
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
        val maxSafeContext = ContextWindowPreset.maximumSafe(physicalMemory).tokenCount
        val resolvedContext = maxOf(2048, minOf(contextSize, maxSafeContext))

        mutex.withLock {
            if (loadedCatalogModelID == model.id &&
                loadedRuntimeModelID != null &&
                currentContextSize == resolvedContext &&
                currentKVPolicy == kvPolicy &&
                lastLoadResult != null
            ) {
                return lastLoadResult!!
            }
        }

        if (mutex.withLock { loadedRuntimeModelID != null }) {
            unloadChatModel()
        }

        val client = runtimeManager.ensureClient()
        runtimeManager.checkpointDirectory.mkdirs()
        runtimeManager.openclCacheDirectory.mkdirs()

        val tightMemory = MemoryBudgetGuard.isTightMemory(memoryObserver.currentAvailableMemoryBytes())
        val attempts = kvPolicy.loadAttempts(tightMemory = tightMemory)
        val checkpointStorage = if (kvPolicy.checkpointConfig.cacheCheckpointStorage == "memory") {
            LoadModelSrcRequestLlamacppCompletionModelConfigCacheCheckpointStorage.MEMORY
        } else {
            LoadModelSrcRequestLlamacppCompletionModelConfigCacheCheckpointStorage.DISK
        }

        var lastFailure: Throwable? = null

        // First try letting @qvac/inference pick the optimal Android backend (OpenCL / CPU per device).
        // If every KV attempt fails, make one final explicit CPU + FP16 fallback attempt.
        val loadPlan: List<Pair<com.binarybears.salk.core.memory.KVCacheLoadAttempt, String?>> =
            attempts.map { it to null } + (com.binarybears.salk.core.memory.KVCacheLoadAttempt.f16Auto to "cpu")

        for ((index, entry) in loadPlan.withIndex()) {
            val (attempt, forcedDevice) = entry
            val flashAttn = when (attempt.flashAttention.lowercase()) {
                "on" -> LoadModelSrcRequestLlamacppCompletionModelConfigFlashAttention.ON
                "off" -> LoadModelSrcRequestLlamacppCompletionModelConfigFlashAttention.OFF
                else -> LoadModelSrcRequestLlamacppCompletionModelConfigFlashAttention.AUTO
            }

            val config = LoadModelSrcRequestLlamacppCompletionModelConfig(
                ctxSize = resolvedContext.toDouble(),
                device = forcedDevice,
                gpuLayers = if (forcedDevice == "cpu") 0.0 else null,
                loadMode = LoadModelSrcRequestLlamacppCompletionModelConfigLoadMode.MMAP,
                cacheCheckpoints = kvPolicy.checkpointConfig.cacheCheckpoints.toLong(),
                cacheCheckpointsMaxBytes = kvPolicy.checkpointConfig.cacheCheckpointsMaxBytes.toLong(),
                cacheCheckpointStorage = checkpointStorage,
                cacheCheckpointDir = runtimeManager.checkpointDirectory.absolutePath,
                cacheRamMib = kvPolicy.checkpointConfig.cacheRamMib.toLong(),
                cacheTypeK = attempt.cacheTypeK,
                cacheTypeV = attempt.cacheTypeV,
                flashAttention = flashAttn,
                fit = kvPolicy.checkpointConfig.fit,
                fitCtx = minOf(kvPolicy.checkpointConfig.fitCtx, resolvedContext).toLong(),
                openclCacheDir = runtimeManager.openclCacheDirectory.absolutePath,
            )

            val loadRequest = LoadModelRequest.LoadModelSrcRequest(
                LoadModelSrcRequest.LlamacppCompletion(
                    LoadModelSrcRequestLlamacppCompletion(
                        modelSrc = model.src,
                        modelName = model.qvacConstantName,
                        sha256Checksum = model.sha256Checksum.ifEmpty { null },
                        requireSecureTransport = true,
                        modelFitPolicy = LoadModelSrcRequestLlamacppCompletionModelFitPolicy.LOG,
                        modelConfig = config,
                    ),
                ),
            )

            try {
                val response = client.models.load(loadRequest)
                if (!response.success || response.modelId.isNullOrEmpty()) {
                    throw SalkRuntimeError.ModelLoadFailed(
                        modelID = model.id,
                        reason = response.error ?: "Worker returned empty modelId",
                    )
                }
                val runtimeModelID = response.modelId!!
                val backendLabel = if (forcedDevice == "cpu") "CPU" else "Auto (OpenCL / CPU)"
                val result = LLMLoadResult(
                    modelID = model.id,
                    resolvedContextSize = resolvedContext,
                    appliedAttempt = attempt,
                    backendDevice = backendLabel,
                    usedFallback = index > 0,
                )
                mutex.withLock {
                    loadedCatalogModelID = model.id
                    loadedRuntimeModelID = runtimeModelID
                    currentKVFormat = attempt.displayLabel
                    currentBackendDevice = backendLabel
                    currentContextSize = resolvedContext
                    currentKVPolicy = kvPolicy
                    lastLoadResult = result
                }
                runtimeManager.recordError(null)
                return result
            } catch (error: Throwable) {
                lastFailure = error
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

            val options = QvacCompletionOptions(
                generation = generationOptions,
                stream = true,
                kvCache = QvacKvCache.Key(request.conversationID),
                captureThinking = request.captureThinking,
                requestId = qvacRequestId(),
            )

            val run = client.completion.run(
                modelId = runtimeModelID,
                history = history,
                options = options,
            )
            mutex.withLock { activeRun = run }

            val startNano = System.nanoTime()
            var firstTokenNano: Long? = null
            var latestQvacStats: QvacCompletionStats? = null
            var emittedThinking = false
            var emittedContent = false

            try {
                run.events.collect { event ->
                    when (event) {
                        is QvacCompletionEvent.ThinkingDelta -> {
                            if (event.text.isNotEmpty()) {
                                if (firstTokenNano == null) firstTokenNano = System.nanoTime()
                                emittedThinking = true
                                send(LLMStreamEvent.ThinkingDelta(event.text))
                            }
                        }
                        is QvacCompletionEvent.ContentDelta -> {
                            if (event.text.isNotEmpty()) {
                                if (firstTokenNano == null) firstTokenNano = System.nanoTime()
                                emittedContent = true
                                send(LLMStreamEvent.TextDelta(event.text))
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

                val finalResult = try {
                    run.final.await()
                } catch (_: QvacCompletionCancelledException) {
                    return@channelFlow
                }

                if (!emittedThinking && !finalResult.thinking.isNullOrEmpty()) {
                    send(LLMStreamEvent.ThinkingDelta(finalResult.thinking!!))
                }
                if (!emittedContent && finalResult.text.isNotEmpty()) {
                    send(LLMStreamEvent.TextDelta(finalResult.text))
                }

                val endNano = System.nanoTime()
                val totalDurationMs = maxOf(1.0, (endNano - startNano) / 1_000_000.0)
                val measuredTTFTMs = firstTokenNano?.let { (it - startNano) / 1_000_000.0 } ?: totalDurationMs

                val statsSource = finalResult.stats ?: latestQvacStats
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

                val uncachedPrompt = maxOf(0, promptTokens - cachedTokens)
                val promptEvalTps = if (uncachedPrompt > 0 && ttftMs > 0.0) {
                    uncachedPrompt.toDouble() / (ttftMs / 1000.0)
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
                runtimeManager.recordError(null)
                send(LLMStreamEvent.Completed(generationStats))
            } finally {
                withContext(NonCancellable) {
                    mutex.withLock {
                        if (activeRun?.requestId == run.requestId) {
                            activeRun = null
                        }
                    }
                }
            }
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

    companion object {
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
