package com.binarybears.salk.runtime

import android.util.Log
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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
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
    private var requestedContextSize: Int = ContextWindowPreset.STANDARD_8K.tokenCount
    private var currentDiskAssisted: Boolean = false
    private var currentKVPolicy: KVCachePolicy = KVCachePolicy.default
    private var lastLoadResult: LLMLoadResult? = null
    private var activeRun: QvacCompletionRun? = null
    private var lastStats: GenerationStats? = null
    /** Set once OpenCL reports it does not support quantized KV caches on this GPU, avoiding repeat retries. */
    @Volatile
    private var openclRequiresUnquantizedKV: Boolean = false

    suspend fun lastGenerationStats(): GenerationStats? = mutex.withLock { lastStats }
    suspend fun didContextFallback(): Boolean = mutex.withLock {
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

        mutex.withLock {
            if (loadedCatalogModelID == model.id &&
                loadedRuntimeModelID != null &&
                requestedContextSize == contextSize &&
                currentContextSize <= initialContext &&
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

        val tightMemory = MemoryBudgetGuard.isTightMemory(availableMemory)
        val initialDiskAssisted = MemoryBudgetGuard.shouldUseDiskAssistedMemory(
            physicalMemoryBytes = physicalMemory,
            availableMemoryBytes = availableMemory,
            model = model,
        )
        val criticalMemory = MemoryBudgetGuard.isCriticalAvailableMemory(availableMemory)
        val rawAttempts = kvPolicy.loadAttempts(tightMemory = tightMemory)
        val attempts = if (openclRequiresUnquantizedKV) {
            rawAttempts.filter { it.cacheTypeK == "f16" && it.cacheTypeV == "f16" }
                .ifEmpty { listOf(com.binarybears.salk.core.memory.KVCacheLoadAttempt.f16Auto) }
        } else {
            rawAttempts
        }
        val checkpointStorage = if (kvPolicy.checkpointConfig.cacheCheckpointStorage == "memory") {
            LoadModelSrcRequestLlamacppCompletionModelConfigCacheCheckpointStorage.MEMORY
        } else {
            LoadModelSrcRequestLlamacppCompletionModelConfigCacheCheckpointStorage.DISK
        }

        var lastFailure: Throwable? = null

        // First try letting @qvac/inference pick the optimal Android backend (OpenCL / CPU per device).
        // If every KV attempt fails at a context size, step down the context window ladder before
        // falling back to explicit CPU + FP16.
        val kvLoadPlan: List<Pair<com.binarybears.salk.core.memory.KVCacheLoadAttempt, String?>> =
            attempts.map { it to null } + (com.binarybears.salk.core.memory.KVCacheLoadAttempt.f16Auto to "cpu")

        var totalAttempts = 0
        for (candidateContext in contextLadder) {
            var skipQuantizedForThisContext = openclRequiresUnquantizedKV
            for ((index, entry) in kvLoadPlan.withIndex()) {
                val (attempt, forcedDevice) = entry
                val isQuantizedKV = attempt.cacheTypeK != "f16" || attempt.cacheTypeV != "f16"
                if (forcedDevice == null && skipQuantizedForThisContext && isQuantizedKV) {
                    continue
                }
                // When falling back to uncompressed FP16 KV cache on tight RAM, respect the FP16 RAM/SSD ceiling.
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

                val useDiskAssisted = initialDiskAssisted ||
                    (allowDiskExtension && effectiveCtx > 8192) ||
                    effectiveCtx < initialContext ||
                    forcedDevice == "cpu"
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
                val config = LoadModelSrcRequestLlamacppCompletionModelConfig(
                    ctxSize = effectiveCtx.toDouble(),
                    device = forcedDevice,
                    gpuLayers = if (forcedDevice == "cpu") 0.0 else null,
                    loadMode = LoadModelSrcRequestLlamacppCompletionModelConfigLoadMode.MMAP,
                    tools = true,
                    cacheCheckpoints = kvPolicy.checkpointConfig.cacheCheckpoints.toLong(),
                    cacheCheckpointsMaxBytes = kvPolicy.checkpointConfig.cacheCheckpointsMaxBytes.toLong(),
                    cacheCheckpointStorage = effectiveCheckpointStorage,
                    cacheCheckpointDir = runtimeManager.checkpointDirectory.absolutePath,
                    cacheRamMib = if (useDiskAssisted) 0L else kvPolicy.checkpointConfig.cacheRamMib.toLong(),
                    cacheTypeK = attempt.cacheTypeK,
                    cacheTypeV = attempt.cacheTypeV,
                    flashAttention = flashAttn,
                    fit = kvPolicy.checkpointConfig.fit,
                    fitCtx = effectiveFitCtx,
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
                    Log.i(
                        TAG,
                        "Loading LLM model=${model.id} attempt=$totalAttempts " +
                            "kv=${attempt.cacheTypeK}/${attempt.cacheTypeV} fa=${attempt.flashAttention} " +
                            "ctx=$effectiveCtx (requested=$contextSize) device=${forcedDevice ?: "auto"}",
                    )
                    val response = client.models.load(loadRequest)
                    if (!response.success || response.modelId.isNullOrEmpty()) {
                        throw SalkRuntimeError.ModelLoadFailed(
                            modelID = model.id,
                            reason = response.error ?: "Worker returned empty modelId",
                        )
                    }
                    val runtimeModelID = response.modelId!!
                    val backendLabel = if (forcedDevice == "cpu") "CPU" else "Auto (OpenCL / CPU)"
                    val didFallback = index > 0 || effectiveCtx < contextSize
                    Log.i(
                        TAG,
                        "Loaded LLM model=${model.id} ctx=$effectiveCtx (requested=$contextSize) " +
                            "kv=${attempt.displayLabel} backend=$backendLabel diskAssisted=$useDiskAssisted " +
                            "usedFallback=$didFallback",
                    )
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
                        lastLoadResult = result
                    }
                    runtimeManager.recordError(null)
                    return result
                } catch (error: Throwable) {
                    val msg = error.message.orEmpty()
                    Log.w(
                        TAG,
                        "LLM load attempt $totalAttempts (ctx=$effectiveCtx, ${attempt.displayLabel}, " +
                            "device=${forcedDevice ?: "auto"}) failed: $msg",
                    )
                    if (forcedDevice == null &&
                        isQuantizedKV &&
                        msg.contains("not supported on the OpenCL", ignoreCase = true)
                    ) {
                        openclRequiresUnquantizedKV = true
                        skipQuantizedForThisContext = true
                    }
                    lastFailure = error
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

            val options = QvacCompletionOptions(
                generation = generationOptions,
                stream = true,
                kvCache = QvacKvCache.Key(request.conversationID),
                captureThinking = request.captureThinking,
                toolDialect = toolDialect,
                requestId = qvacRequestId(),
            )

            val run = if (useAnyTool) {
                val tools = buildList {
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
                                    "Call this whenever the user asks about topics covered in their active Knowledge Packs.",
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
                client.completion.orchestrate(
                    modelId = runtimeModelID,
                    history = history,
                    tools = tools,
                    maxToolTurns = 4,
                    options = options,
                )
            } else {
                client.completion.run(
                    modelId = runtimeModelID,
                    history = history,
                    options = options,
                )
            }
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
                Log.i(
                    TAG,
                    "Completion finished backend=${statsSource?.backendDevice ?: deviceLabel} " +
                        "kv=$kvFormat tok/s=${"%.1f".format(tokensPerSecond)} " +
                        "prompt=$promptTokens cached=$cachedTokens gen=$completionTokens ttftMs=${ttftMs.roundToInt()}",
                )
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
        private const val TAG = "SalkLLM"
        internal const val WEB_SEARCH_TOOL_NAME = "web_search"
        internal const val REMEMBER_FACT_TOOL_NAME = "remember_fact"
        internal const val SEARCH_KNOWLEDGE_TOOL_NAME = "search_knowledge"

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
