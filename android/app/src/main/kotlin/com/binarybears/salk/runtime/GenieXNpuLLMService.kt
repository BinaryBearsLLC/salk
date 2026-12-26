package com.binarybears.salk.runtime

import android.content.Context
import android.util.Log
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.GenerationStats
import com.binarybears.salk.core.domain.MessageRole
import com.binarybears.salk.core.memory.ContextWindowPreset
import com.binarybears.salk.core.memory.KVCacheLoadAttempt
import com.binarybears.salk.core.memory.KVCachePolicy
import com.binarybears.salk.core.memory.MemoryBudgetGuard
import com.binarybears.salk.core.protocols.LLMGenerationRequest
import com.binarybears.salk.core.protocols.LLMLoadResult
import com.binarybears.salk.core.protocols.LLMModelFitAssessment
import com.binarybears.salk.core.protocols.LLMStreamEvent
import com.binarybears.salk.core.protocols.SalkRuntimeError
import com.binarybears.salk.core.protocols.WebSearchToolOutcome
import com.geniex.sdk.GenieXSdk
import com.geniex.sdk.LlmWrapper
import com.geniex.sdk.bean.ChatMessage
import com.geniex.sdk.bean.ComputeUnitValue
import com.geniex.sdk.bean.GenerationConfig
import com.geniex.sdk.bean.LlmCreateInput
import com.geniex.sdk.bean.LlmStreamResult
import com.geniex.sdk.bean.ModelConfig
import com.geniex.sdk.bean.ProfilingData
import com.geniex.sdk.bean.RuntimeIdValue
import com.geniex.sdk.bean.SamplerConfig
import com.geniex.sdk.bean.ToolCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Experimental opt-in Qualcomm Hexagon NPU (HTP) chat runtime powered by GenieX
 * (`com.qualcomm.qti:geniex-android`, `llama_cpp` plugin + signed `libggml-htp-vXX.so`).
 *
 * Reuses local GGUF weights already downloaded by [QvacModelStore] with zero network access,
 * supports full Qwen 3.5 tool calling (`web_search`, `remember_fact`, `search_knowledge`) with
 * automatic web-search synthesis reasoning, and transparently falls back to [fallbackLlm]
 * (QVAC OpenCL GPU) if Hexagon initialization or model loading fails on the host device.
 */
class GenieXNpuLLMService(
    context: Context,
    private val runtimeManager: QvacRuntimeManager,
    private val modelStore: QvacModelStore,
    private val memoryObserver: DeviceMemoryObserver,
    private val fallbackLlm: QvacLLMService,
    private val customModelResolver: (String) -> ModelDescriptor? = { null },
) : LLMTelemetryRuntime {

    private val appContext = context.applicationContext
    private val mutex = Mutex()
    /** Serializes native Hexagon HTP0 create/destroy lifecycle calls so FastRPC CDSP never deadlocks. */
    private val loadMutex = Mutex()
    private val modelFiles = ModelFiles(runtimeManager.homeDirectory)

    private var sdkInitialized = false
    private var sdkInitFailed = false
    private var wrapper: LlmWrapper? = null
    private var usingFallback = false

    private var loadedCatalogModelID: String? = null
    private var activeConversationID: String? = null
    private var lastSystemPrompt: String? = null
    private var currentContextSize: Int = ContextWindowPreset.STANDARD_8K.tokenCount
    private var requestedContextSize: Int = ContextWindowPreset.STANDARD_8K.tokenCount
    private var currentKVPolicy: KVCachePolicy = KVCachePolicy.default
    private var currentQuantLabel: String = "NPU (GenieX)"
    private var lastLoadResult: LLMLoadResult? = null
    private var lastStats: GenerationStats? = null

    override suspend fun lastGenerationStats(): GenerationStats? {
        val fallbackActive = mutex.withLock { usingFallback }
        return if (fallbackActive) fallbackLlm.lastGenerationStats() else mutex.withLock { lastStats }
    }

    override suspend fun didContextFallback(): Boolean {
        val fallbackActive = mutex.withLock { usingFallback }
        return if (fallbackActive) {
            fallbackLlm.didContextFallback()
        } else {
            mutex.withLock { wrapper != null && currentContextSize < requestedContextSize }
        }
    }

    override suspend fun loadedChatModelID(): String? {
        val fallbackActive = mutex.withLock { usingFallback }
        return if (fallbackActive) fallbackLlm.loadedChatModelID() else mutex.withLock { loadedCatalogModelID }
    }

    override suspend fun activeKVCacheFormat(): String {
        val fallbackActive = mutex.withLock { usingFallback }
        return if (fallbackActive) {
            fallbackLlm.activeKVCacheFormat()
        } else {
            mutex.withLock { if (wrapper != null) currentQuantLabel else "Not Loaded" }
        }
    }

    override suspend fun activeContextSize(): Int? {
        val fallbackActive = mutex.withLock { usingFallback }
        return if (fallbackActive) {
            fallbackLlm.activeContextSize()
        } else {
            mutex.withLock { if (wrapper != null) currentContextSize else null }
        }
    }

    override suspend fun isDiskAssistedMemory(): Boolean {
        val fallbackActive = mutex.withLock { usingFallback }
        return if (fallbackActive) fallbackLlm.isDiskAssistedMemory() else false
    }

    override suspend fun backendDevice(): String {
        val fallbackActive = mutex.withLock { usingFallback }
        return if (fallbackActive) {
            fallbackLlm.backendDevice()
        } else {
            mutex.withLock { if (wrapper != null) BACKEND_LABEL else "Not Loaded" }
        }
    }

    override suspend fun assessModelFit(model: ModelDescriptor, contextSize: Int): LLMModelFitAssessment =
        fallbackLlm.assessModelFit(model, contextSize)

    override suspend fun loadChatModel(
        model: ModelDescriptor,
        contextSize: Int,
        kvPolicy: KVCachePolicy,
    ): LLMLoadResult = loadMutex.withLock {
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
        val targetContext = contextLadder.first()

        val cachedLoad = mutex.withLock {
            if (!usingFallback &&
                wrapper != null &&
                loadedCatalogModelID == model.id &&
                (requestedContextSize == contextSize || currentContextSize == targetContext) &&
                currentContextSize <= targetContext &&
                lastLoadResult != null
            ) {
                lastLoadResult
            } else {
                null
            }
        }
        if (cachedLoad != null) {
            return@withLock cachedLoad
        }

        val ggufResolution = resolveLocalGguf(model)
        if (ggufResolution == null || !ensureGenieXInitialized()) {
            Log.w(TAG, "Falling back to QVAC GPU (ggufResolved=${ggufResolution != null}, sdkFailed=$sdkInitFailed)")
            return@withLock loadViaFallback(model, contextSize, kvPolicy)
        }

        // Release any previously loaded NPU or QVAC chat model so two 3 GB models never coexist.
        unloadLocalWrapper()
        fallbackLlm.unloadChatModel()

        val (ggufFile, quantLabel) = ggufResolution
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val nThreads = minOf(4, cores)
        val nThreadsBatch = minOf(6, cores)

        for (candidateCtx in contextLadder) {
            val loadStartNano = System.nanoTime()
            try {
                Log.i(
                    TAG,
                    "Loading Hexagon NPU model=${model.id} quant=$quantLabel ctx=$candidateCtx " +
                        "(requested=$contextSize) threads=$nThreads/$nThreadsBatch computeUnit=npu",
                )
                val modelConfig = ModelConfig(
                    nCtx = candidateCtx,
                    nThreads = nThreads,
                    nThreadsBatch = nThreadsBatch,
                    nBatch = 2048,
                    nUBatch = 512,
                    nSeqMax = 1,
                    nGpuLayers = -1,
                    power_mode = "burst",
                )
                val createInput = LlmCreateInput(
                    model_path = ggufFile.absolutePath,
                    config = modelConfig,
                    runtime_id = RuntimeIdValue.LLAMA_CPP.value,
                    compute_unit = ComputeUnitValue.NPU.value,
                )
                val built = LlmWrapper.builder()
                    .llmCreateInput(createInput)
                    .dispatcher(Dispatchers.IO)
                    .build()
                    .getOrThrow()

                val loadDurationMs = ((System.nanoTime() - loadStartNano) / 1_000_000.0).roundToLong()
                val kvDisplay = "NPU $quantLabel (GenieX)"
                val appliedAttempt = KVCacheLoadAttempt(
                    cacheTypeK = "f16",
                    cacheTypeV = "f16",
                    flashAttention = "auto",
                    displayLabel = kvDisplay,
                )
                val result = LLMLoadResult(
                    modelID = model.id,
                    resolvedContextSize = candidateCtx,
                    appliedAttempt = appliedAttempt,
                    backendDevice = BACKEND_LABEL,
                    usedFallback = candidateCtx < contextSize,
                    isDiskAssistedMemory = false,
                )
                mutex.withLock {
                    wrapper = built
                    usingFallback = false
                    loadedCatalogModelID = model.id
                    activeConversationID = null
                    lastSystemPrompt = null
                    requestedContextSize = contextSize
                    currentContextSize = candidateCtx
                    currentKVPolicy = kvPolicy
                    currentQuantLabel = kvDisplay
                    lastLoadResult = result
                }
                Log.i(
                    LLM_TAG,
                    "Loaded LLM model=${model.id} ctx=$candidateCtx (requested=$contextSize) " +
                        "kv=$kvDisplay backend=$BACKEND_LABEL loadMs=$loadDurationMs",
                )
                return@withLock result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Hexagon NPU load failed at ctx=$candidateCtx: ${e.message}")
            }
        }

        Log.w(TAG, "All Hexagon NPU load attempts failed for model=${model.id}; falling back to QVAC GPU")
        loadViaFallback(model, contextSize, kvPolicy)
    }

    override suspend fun unloadChatModel() = loadMutex.withLock {
        unloadLocalWrapper()
        fallbackLlm.unloadChatModel()
        mutex.withLock {
            usingFallback = false
        }
    }

    override suspend fun countTokens(
        modelID: String,
        messages: List<ChatTurn>,
        systemPrompt: String,
    ): Int {
        val fallbackActive = mutex.withLock { usingFallback }
        if (fallbackActive) {
            return fallbackLlm.countTokens(modelID, messages, systemPrompt)
        }
        return MemoryBudgetGuard.estimateTokens(messages, systemPrompt)
    }

    override fun streamCompletion(request: LLMGenerationRequest): Flow<LLMStreamEvent> = channelFlow {
        val needsLoad = mutex.withLock {
            if (usingFallback) {
                false
            } else {
                wrapper == null || loadedCatalogModelID != request.modelID
            }
        }
        if (needsLoad) {
            val descriptor = ModelCatalog.model(request.modelID)
                ?: customModelResolver(request.modelID)
                ?: throw SalkRuntimeError.ModelNotInstalled(request.modelID)
            val policy = mutex.withLock { currentKVPolicy }
            loadChatModel(descriptor, request.contextSize, policy)
        }

        val activeWrapper = mutex.withLock { if (usingFallback) null else wrapper }
        if (activeWrapper == null) {
            fallbackLlm.streamCompletion(request).collect { send(it) }
            return@channelFlow
        }

        // Keep conversations and updated system prompts (fresh date/time, memory, packs)
        // cleanly isolated on the NPU runtime so stale cached prefixes are never reused.
        val shouldReset = mutex.withLock {
            val convoChanged = activeConversationID != null && activeConversationID != request.conversationID
            val systemChanged = lastSystemPrompt != null && lastSystemPrompt != request.systemPrompt
            activeConversationID = request.conversationID
            lastSystemPrompt = request.systemPrompt
            convoChanged || systemChanged
        }
        if (shouldReset) {
            runCatching { activeWrapper.reset() }
        }

        val useWebSearchTool = request.enableWebSearch && request.webSearchHandler != null
        val useMemoryTool = request.enableUserMemory && request.saveMemoryHandler != null
        val useKnowledgeTool = request.enableKnowledgeSearch && request.knowledgeSearchHandler != null
        val toolsJson = buildToolsSchemaJson(
            enableWebSearch = useWebSearchTool,
            enableUserMemory = useMemoryTool,
            enableKnowledgeSearch = useKnowledgeTool,
        )

        val workingMessages = buildChatMessages(request.messages, request.systemPrompt).toMutableList()
        var activeCaptureThinking = request.captureThinking
        var activeReasoningBudget = request.reasoningBudget
        var receivedWebSearchResults = false

        val overallStartNano = System.nanoTime()
        var firstTokenNano: Long? = null
        var lastProfile: ProfilingData? = null
        var totalPromptTokens = 0
        var totalGeneratedTokens = 0
        var lastCachedTokens = 0

        try {
            for (turnIndex in 0..MAX_TOOL_TURNS) {
                val allowToolsThisTurn = toolsJson != null && turnIndex < MAX_TOOL_TURNS
                val templated = activeWrapper.applyChatTemplate(
                    messages = workingMessages.toTypedArray(),
                    tools = if (allowToolsThisTurn) toolsJson else null,
                    enableThinking = activeCaptureThinking,
                    addGenerationPrompt = true,
                    parallelToolCalls = true,
                ).getOrElse { error ->
                    throw SalkRuntimeError.InferenceFailed("Hexagon chat template failed: ${error.message}")
                }

                val baseMaxTokens = if (request.maxTokens > 0) request.maxTokens else 2048
                val effectiveReasoningBudget = resolveEffectiveReasoningBudget(
                    captureThinking = activeCaptureThinking,
                    requestedBudget = activeReasoningBudget,
                )
                val activeCtx = mutex.withLock { currentContextSize }
                val maxTokens = computeSinglePassMaxTokens(
                    baseMaxTokens = baseMaxTokens,
                    captureThinking = activeCaptureThinking,
                    effectiveReasoningBudget = effectiveReasoningBudget,
                    activeContextSize = activeCtx,
                )
                val genConfig = GenerationConfig(
                    maxTokens = maxTokens,
                    samplerConfig = SamplerConfig(
                        temperature = request.temperature.toFloat(),
                        topP = request.topP.toFloat(),
                        chatTemplateGrammar = templated.chatTemplateGrammar,
                    ),
                )

                val parser = ThinkingAndToolStreamParser(
                    initialThinking = activeCaptureThinking &&
                        templated.formattedText.trimEnd().endsWith("<think>", ignoreCase = true),
                )
                val turnThinking = StringBuilder()
                val turnContent = StringBuilder()
                var turnToolHintShown = false
                var thinkingTokenCount = 0
                var thinkingBudgetExceeded = false

                activeWrapper.generateStreamFlow(
                    prompt = templated.formattedText,
                    config = genConfig,
                ).collect { event ->
                    when (event) {
                        is LlmStreamResult.Token -> {
                            if (event.text.isNotEmpty() && !thinkingBudgetExceeded) {
                                val wasThinking = parser.isInThinkingMode()
                                val parsed = parser.push(event.text)
                                val stillThinking = parser.isInThinkingMode()
                                if (parsed.thinking.isNotEmpty()) {
                                    if (firstTokenNano == null) firstTokenNano = System.nanoTime()
                                    turnThinking.append(parsed.thinking)
                                    send(LLMStreamEvent.ToolStatus(null))
                                    send(LLMStreamEvent.ThinkingDelta(parsed.thinking))
                                }
                                if (parsed.content.isNotEmpty()) {
                                    if (firstTokenNano == null) firstTokenNano = System.nanoTime()
                                    turnContent.append(parsed.content)
                                    send(LLMStreamEvent.ToolStatus(null))
                                    send(LLMStreamEvent.TextDelta(parsed.content))
                                }
                                if (parsed.enteredToolCall && !turnToolHintShown) {
                                    turnToolHintShown = true
                                    send(LLMStreamEvent.ToolStatus("Preparing tool call…"))
                                }
                                if (effectiveReasoningBudget != null && (wasThinking || stillThinking) && stillThinking) {
                                    thinkingTokenCount += 1
                                    if (thinkingTokenCount >= effectiveReasoningBudget) {
                                        thinkingBudgetExceeded = true
                                        Log.i(
                                            LLM_TAG,
                                            "Hexagon NPU reached reasoningBudget=$effectiveReasoningBudget; " +
                                                "closing thinking for answer continuation pass",
                                        )
                                        runCatching { activeWrapper.stopStream() }
                                    }
                                }
                            }
                        }
                        is LlmStreamResult.Completed -> {
                            val remaining = parser.flush()
                            if (remaining.thinking.isNotEmpty()) {
                                turnThinking.append(remaining.thinking)
                                send(LLMStreamEvent.ToolStatus(null))
                                send(LLMStreamEvent.ThinkingDelta(remaining.thinking))
                            }
                            if (remaining.content.isNotEmpty() && !thinkingBudgetExceeded) {
                                turnContent.append(remaining.content)
                                send(LLMStreamEvent.ToolStatus(null))
                                send(LLMStreamEvent.TextDelta(remaining.content))
                            }
                            lastProfile = event.profile
                            totalPromptTokens += event.profile.promptTokens.toInt().coerceAtLeast(0)
                            totalGeneratedTokens += event.profile.generatedTokens.toInt().coerceAtLeast(0)
                            lastCachedTokens = maxOf(0L, event.profile.totalPromptTokens - event.profile.promptTokens).toInt()
                        }
                        is LlmStreamResult.Error -> {
                            if (!thinkingBudgetExceeded) {
                                throw SalkRuntimeError.InferenceFailed(
                                    event.throwable.message ?: "Hexagon NPU generation error",
                                )
                            }
                        }
                    }
                }

                val collectedToolBlocks = parser.completedToolCallBlocks().toMutableList()

                // If thinking hit the configured reasoning budget (or exhausted tokens inside <think>
                // without emitting a visible answer), gracefully close </think> and run an answer-only
                // continuation pass reusing the exact KV prefix so Hexagon NPU never returns a blank reply.
                val needsAnswerContinuation = thinkingBudgetExceeded || (
                    activeCaptureThinking &&
                        parser.isInThinkingMode() &&
                        turnContent.isEmpty() &&
                        collectedToolBlocks.isEmpty()
                    )
                if (needsAnswerContinuation) {
                    val tail = parser.flush()
                    if (tail.thinking.isNotEmpty()) {
                        turnThinking.append(tail.thinking)
                        send(LLMStreamEvent.ThinkingDelta(tail.thinking))
                    }
                    val continuationPrompt = buildThinkingContinuationPrompt(
                        templatedPrompt = templated.formattedText,
                        partialThinking = turnThinking.toString(),
                    )
                    val continuationConfig = GenerationConfig(
                        maxTokens = baseMaxTokens,
                        samplerConfig = SamplerConfig(
                            temperature = request.temperature.toFloat(),
                            topP = request.topP.toFloat(),
                            chatTemplateGrammar = templated.chatTemplateGrammar,
                        ),
                    )
                    val continuationParser = ThinkingAndToolStreamParser(initialThinking = false)
                    activeWrapper.generateStreamFlow(
                        prompt = continuationPrompt,
                        config = continuationConfig,
                    ).collect { event ->
                        when (event) {
                            is LlmStreamResult.Token -> {
                                if (event.text.isNotEmpty()) {
                                    val parsed = continuationParser.push(event.text)
                                    if (parsed.content.isNotEmpty()) {
                                        if (firstTokenNano == null) firstTokenNano = System.nanoTime()
                                        turnContent.append(parsed.content)
                                        send(LLMStreamEvent.ToolStatus(null))
                                        send(LLMStreamEvent.TextDelta(parsed.content))
                                    }
                                    if (parsed.enteredToolCall && !turnToolHintShown) {
                                        turnToolHintShown = true
                                        send(LLMStreamEvent.ToolStatus("Preparing tool call…"))
                                    }
                                }
                            }
                            is LlmStreamResult.Completed -> {
                                val remaining = continuationParser.flush()
                                if (remaining.content.isNotEmpty()) {
                                    turnContent.append(remaining.content)
                                    send(LLMStreamEvent.ToolStatus(null))
                                    send(LLMStreamEvent.TextDelta(remaining.content))
                                }
                                lastProfile = event.profile
                                totalGeneratedTokens += event.profile.generatedTokens.toInt().coerceAtLeast(0)
                            }
                            is LlmStreamResult.Error -> {
                                throw SalkRuntimeError.InferenceFailed(
                                    event.throwable.message ?: "Hexagon NPU answer continuation error",
                                )
                            }
                        }
                    }
                    collectedToolBlocks.addAll(continuationParser.completedToolCallBlocks())
                }

                val parsedCalls = if (allowToolsThisTurn) {
                    parseToolCallBlocks(collectedToolBlocks)
                } else {
                    emptyList()
                }
                if (parsedCalls.isEmpty()) {
                    send(LLMStreamEvent.ToolStatus(null))
                    break
                }

                val hadWebResultsBefore = receivedWebSearchResults
                val genieToolCalls = parsedCalls.map { call ->
                    ToolCall(
                        id = call.id,
                        name = call.name,
                        arguments = call.arguments.toString(),
                    )
                }
                workingMessages.add(
                    ChatMessage(
                        role = "assistant",
                        content = turnContent.toString().trim(),
                        toolCalls = genieToolCalls,
                        reasoningContent = turnThinking.toString().trim().ifEmpty { null },
                    ),
                )

                for (call in parsedCalls) {
                    val toolResultJson = executeToolCall(
                        call = call,
                        request = request,
                        emitStatus = { status -> send(LLMStreamEvent.ToolStatus(status)) },
                        onWebSearchResults = { receivedWebSearchResults = true },
                    )
                    workingMessages.add(
                        ChatMessage(
                            role = "tool",
                            content = toolResultJson.toString(),
                            toolCallId = call.id,
                            toolName = call.name,
                        ),
                    )
                }

                send(LLMStreamEvent.ToolStatus(null))

                val (nextThinking, nextBudget) = QvacLLMService.resolvePostToolReasoning(
                    initialCaptureThinking = activeCaptureThinking,
                    initialReasoningBudget = activeReasoningBudget,
                    receivedWebSearchResults = receivedWebSearchResults,
                )
                if (!hadWebResultsBefore && receivedWebSearchResults && nextThinking && !activeCaptureThinking) {
                    Log.i(LLM_TAG, "Auto-enabling reasoning for web_search synthesis budget=$nextBudget")
                    send(LLMStreamEvent.ToolStatus("Analyzing web results…"))
                }
                activeCaptureThinking = nextThinking
                activeReasoningBudget = nextBudget.toInt().takeIf { it > 0 } ?: activeReasoningBudget
            }

            val endNano = System.nanoTime()
            val totalDurationMs = maxOf(1.0, (endNano - overallStartNano) / 1_000_000.0)
            val measuredTtftMs = firstTokenNano?.let { (it - overallStartNano) / 1_000_000.0 } ?: totalDurationMs
            val profile = lastProfile
            val ttftMs = if (profile != null && profile.ttftMs > 0.0) profile.ttftMs else measuredTtftMs
            val decodeTps = when {
                profile != null && profile.decodingSpeed > 0.0 -> profile.decodingSpeed
                totalGeneratedTokens > 0 -> totalGeneratedTokens.toDouble() / maxOf(0.001, totalDurationMs / 1000.0)
                else -> 0.0
            }
            val prefillTps = when {
                profile != null && profile.prefillSpeed > 0.0 -> profile.prefillSpeed
                totalPromptTokens > 0 && ttftMs > 0.0 -> totalPromptTokens.toDouble() / (ttftMs / 1000.0)
                else -> 0.0
            }
            val kvFormat = mutex.withLock { currentQuantLabel }
            val stats = GenerationStats(
                promptTokens = totalPromptTokens,
                completionTokens = totalGeneratedTokens,
                cachedTokens = lastCachedTokens,
                tokensPerSecond = decodeTps,
                promptEvalTokensPerSecond = prefillTps,
                timeToFirstTokenMs = ttftMs,
                totalDurationMs = totalDurationMs,
                backendDevice = BACKEND_LABEL,
                activeKVFormat = kvFormat,
            )
            mutex.withLock { lastStats = stats }
            Log.i(
                LLM_TAG,
                "Completion finished backend=$BACKEND_LABEL kv=$kvFormat " +
                    "tok/s=${String.format(Locale.US, "%.1f", decodeTps)} " +
                    "promptTps=${String.format(Locale.US, "%.1f", prefillTps)} " +
                    "prompt=${stats.promptTokens} cached=${stats.cachedTokens} " +
                    "gen=${stats.completionTokens} ttftMs=${ttftMs.roundToInt()}",
            )
            send(LLMStreamEvent.Completed(stats))
        } catch (e: CancellationException) {
            runCatching { activeWrapper.stopStream() }
            throw e
        }
    }

    private suspend fun executeToolCall(
        call: ParsedToolCall,
        request: LLMGenerationRequest,
        emitStatus: suspend (String?) -> Unit,
        onWebSearchResults: () -> Unit,
    ): JsonElement = when (call.name) {
        QvacLLMService.WEB_SEARCH_TOOL_NAME -> {
            val handler = request.webSearchHandler
            val query = call.arguments["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (handler == null || !request.enableWebSearch) {
                buildJsonObject {
                    put("status", "disabled")
                    put("message", "Web search is turned off.")
                }
            } else if (query.isEmpty()) {
                buildJsonObject {
                    put("status", "error")
                    put("error", "Search query must not be empty.")
                }
            } else {
                emitStatus("Requesting web search…")
                Log.i(LLM_TAG, "Model requested web_search tool call")
                val outcome = handler(query)
                if (outcome is WebSearchToolOutcome.Results) {
                    onWebSearchResults()
                }
                emitStatus(null)
                QvacLLMService.encodeWebSearchOutcome(query, outcome)
            }
        }
        QvacLLMService.REMEMBER_FACT_TOOL_NAME -> {
            val handler = request.saveMemoryHandler
            val section = call.arguments["section"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val fact = call.arguments["fact"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (handler == null || !request.enableUserMemory) {
                buildJsonObject {
                    put("status", "disabled")
                    put("message", "Personal memory is turned off in Settings.")
                }
            } else if (fact.isEmpty()) {
                buildJsonObject {
                    put("status", "error")
                    put("error", "Fact must not be empty.")
                }
            } else {
                emitStatus("Saving to memory…")
                Log.i(LLM_TAG, "Model requested remember_fact tool call")
                val outcome = handler(section.ifEmpty { "General" }, fact)
                emitStatus(null)
                QvacLLMService.encodeSaveMemoryOutcome(outcome)
            }
        }
        QvacLLMService.SEARCH_KNOWLEDGE_TOOL_NAME -> {
            val handler = request.knowledgeSearchHandler
            val query = call.arguments["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val pack = call.arguments["pack"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            if (handler == null || !request.enableKnowledgeSearch) {
                buildJsonObject {
                    put("status", "no_packs_enabled")
                    put("message", "No offline Knowledge Packs are currently enabled.")
                }
            } else if (query.isEmpty()) {
                buildJsonObject {
                    put("status", "error")
                    put("error", "Search query must not be empty.")
                }
            } else {
                emitStatus("Searching knowledge packs…")
                Log.i(LLM_TAG, "Model requested search_knowledge tool call")
                val outcome = handler(query, pack)
                emitStatus(null)
                QvacLLMService.encodeKnowledgeSearchOutcome(query, outcome)
            }
        }
        else -> {
            Log.w(TAG, "Unknown tool requested by model: ${call.name}")
            buildJsonObject {
                put("status", "error")
                put("error", "Unknown tool '${call.name}'.")
            }
        }
    }

    override suspend fun cancelActiveGeneration() {
        val activeWrapper = mutex.withLock { wrapper }
        if (activeWrapper != null) {
            runCatching { activeWrapper.stopStream() }
        }
        fallbackLlm.cancelActiveGeneration()
    }

    override suspend fun clearKVCache(conversationID: String) {
        val activeWrapper = mutex.withLock {
            if (activeConversationID == conversationID) {
                activeConversationID = null
                lastSystemPrompt = null
                wrapper
            } else {
                null
            }
        }
        if (activeWrapper != null) {
            runCatching { activeWrapper.reset() }
        }
        fallbackLlm.clearKVCache(conversationID)
    }

    override suspend fun clearAllAutoKVCaches() {
        val activeWrapper = mutex.withLock {
            activeConversationID = null
            lastSystemPrompt = null
            wrapper
        }
        if (activeWrapper != null) {
            runCatching { activeWrapper.reset() }
        }
        fallbackLlm.clearAllAutoKVCaches()
    }

    private suspend fun ensureGenieXInitialized(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (sdkInitialized) return@withLock true
            if (sdkInitFailed) return@withLock false
            var ok = false
            var failureReason: String? = null
            try {
                GenieXSdk.getInstance().init(
                    appContext,
                    object : GenieXSdk.InitCallback {
                        override fun onSuccess() {
                            ok = true
                        }

                        override fun onFailure(reason: String) {
                            failureReason = reason
                        }
                    },
                )
            } catch (t: Throwable) {
                failureReason = t.message ?: t.javaClass.simpleName
            }
            if (ok) {
                sdkInitialized = true
                Log.i(TAG, "GenieXSdk initialized sdkVersion=${runCatching { GenieXSdk.getInstance().getSdkVersion() }.getOrDefault("unknown")}")
                true
            } else {
                sdkInitFailed = true
                Log.w(TAG, "GenieXSdk init failed: ${failureReason ?: "unknown"}")
                false
            }
        }
    }

    private suspend fun unloadLocalWrapper() {
        val existing = mutex.withLock {
            val w = wrapper
            wrapper = null
            loadedCatalogModelID = null
            activeConversationID = null
            lastSystemPrompt = null
            lastLoadResult = null
            w
        }
        if (existing != null) {
            withContext(Dispatchers.IO) {
                runCatching { existing.close() }
            }
        }
    }

    private suspend fun loadViaFallback(
        model: ModelDescriptor,
        contextSize: Int,
        kvPolicy: KVCachePolicy,
    ): LLMLoadResult {
        unloadLocalWrapper()
        mutex.withLock { usingFallback = true }
        return fallbackLlm.loadChatModel(model, contextSize, kvPolicy)
    }

    /**
     * Resolves the local GGUF file on disk. Prefers an optional `Q4_0` NPU-optimized GGUF if
     * staged under `filesDir/npu-models/` for the matching model family, otherwise reuses the
     * QVAC-downloaded GGUF directly with zero extra download.
     */
    private fun resolveLocalGguf(model: ModelDescriptor): Pair<File, String>? {
        model.customLocalPath?.let { path ->
            val customFile = File(path)
            if (customFile.isFile) {
                val quant = model.quantization.uppercase(Locale.ROOT).ifEmpty { "GGUF" }
                return customFile to quant
            }
        }

        val npuDir = File(runtimeManager.homeDirectory, "npu-models")
        if (npuDir.isDirectory) {
            val paramToken = model.parameterCount.lowercase(Locale.ROOT)
            val q40Candidate = npuDir.listFiles()
                ?.firstOrNull { file ->
                    file.isFile &&
                        file.name.endsWith(".gguf", ignoreCase = true) &&
                        file.name.contains("q4_0", ignoreCase = true) &&
                        (paramToken.isEmpty() || file.name.contains(paramToken, ignoreCase = true))
                }
            if (q40Candidate != null) {
                return q40Candidate to "Q4_0"
            }
        }

        val files = modelFiles.files(model) ?: return null
        val mainRelPath = files.entries.firstOrNull { it.value == model.expectedSize }?.key
            ?: files.keys.firstOrNull { it.endsWith(".gguf", ignoreCase = true) }
            ?: return null
        val file = File(runtimeManager.homeDirectory, mainRelPath)
        if (!file.isFile) return null
        val quant = model.quantization.uppercase(Locale.ROOT).ifEmpty { "GGUF" }
        return file to quant
    }

    private fun buildChatMessages(messages: List<ChatTurn>, systemPrompt: String): Array<ChatMessage> {
        val out = ArrayList<ChatMessage>(messages.size + 1)
        val trimmedSystem = systemPrompt.trim()
        val hasLeadingSystem = messages.firstOrNull()?.role == MessageRole.SYSTEM
        if (trimmedSystem.isNotEmpty() && !hasLeadingSystem) {
            out.add(ChatMessage(role = "system", content = trimmedSystem))
        }
        for (turn in messages) {
            out.add(
                ChatMessage(
                    role = turn.role.rawValue,
                    content = turn.content,
                    reasoningContent = if (turn.role == MessageRole.ASSISTANT) turn.thinkingContent else null,
                ),
            )
        }
        return out.toTypedArray()
    }

    internal data class ParsedToolCall(
        val id: String,
        val name: String,
        val arguments: JsonObject,
    )

    internal data class ParsedChunk(
        val thinking: String,
        val content: String,
        val enteredToolCall: Boolean = false,
    )

    /**
     * Incremental parser splitting `<think>...</think>` into thinking deltas, suppressing
     * `<tool_call>...</tool_call>` blocks from visible text, and capturing each tool call block.
     */
    internal class ThinkingAndToolStreamParser(initialThinking: Boolean) {
        private enum class Mode { CONTENT, THINK, TOOL_CALL }

        private var mode = if (initialThinking) Mode.THINK else Mode.CONTENT
        private val pending = StringBuilder()
        private val currentToolCall = StringBuilder()
        private val toolCalls = mutableListOf<String>()

        fun isInThinkingMode(): Boolean = mode == Mode.THINK

        fun completedToolCallBlocks(): List<String> = toolCalls.toList()

        fun push(token: String): ParsedChunk {
            pending.append(token)
            val thinkingOut = StringBuilder()
            val contentOut = StringBuilder()
            var enteredToolCall = false

            while (pending.isNotEmpty()) {
                val current = pending.toString()
                when (mode) {
                    Mode.THINK -> {
                        val idx = current.indexOf(THINK_CLOSE, ignoreCase = true)
                        if (idx >= 0) {
                            thinkingOut.append(current, 0, idx)
                            pending.delete(0, idx + THINK_CLOSE.length)
                            mode = Mode.CONTENT
                        } else {
                            val keepTail = partialTagSuffixLength(current, THINK_CLOSE)
                            val safeEnd = current.length - keepTail
                            if (safeEnd > 0) {
                                thinkingOut.append(current, 0, safeEnd)
                                pending.delete(0, safeEnd)
                            }
                            break
                        }
                    }
                    Mode.TOOL_CALL -> {
                        val idx = current.indexOf(TOOL_CALL_CLOSE, ignoreCase = true)
                        if (idx >= 0) {
                            currentToolCall.append(current, 0, idx)
                            val raw = currentToolCall.toString().trim()
                            if (raw.isNotEmpty()) toolCalls.add(raw)
                            currentToolCall.setLength(0)
                            pending.delete(0, idx + TOOL_CALL_CLOSE.length)
                            mode = Mode.CONTENT
                        } else {
                            val keepTail = partialTagSuffixLength(current, TOOL_CALL_CLOSE)
                            val safeEnd = current.length - keepTail
                            if (safeEnd > 0) {
                                currentToolCall.append(current, 0, safeEnd)
                                pending.delete(0, safeEnd)
                            }
                            break
                        }
                    }
                    Mode.CONTENT -> {
                        val thinkIdx = current.indexOf(THINK_OPEN, ignoreCase = true)
                        val toolIdx = current.indexOf(TOOL_CALL_OPEN, ignoreCase = true)
                        val nextIdx = when {
                            thinkIdx >= 0 && toolIdx >= 0 -> minOf(thinkIdx, toolIdx)
                            thinkIdx >= 0 -> thinkIdx
                            toolIdx >= 0 -> toolIdx
                            else -> -1
                        }
                        if (nextIdx >= 0) {
                            contentOut.append(current, 0, nextIdx)
                            if (nextIdx == thinkIdx) {
                                pending.delete(0, nextIdx + THINK_OPEN.length)
                                mode = Mode.THINK
                            } else {
                                pending.delete(0, nextIdx + TOOL_CALL_OPEN.length)
                                mode = Mode.TOOL_CALL
                                enteredToolCall = true
                            }
                        } else {
                            val keepTail = maxOf(
                                partialTagSuffixLength(current, THINK_OPEN),
                                partialTagSuffixLength(current, TOOL_CALL_OPEN),
                            )
                            val safeEnd = current.length - keepTail
                            if (safeEnd > 0) {
                                contentOut.append(current, 0, safeEnd)
                                pending.delete(0, safeEnd)
                            }
                            break
                        }
                    }
                }
            }
            return ParsedChunk(
                thinking = thinkingOut.toString(),
                content = contentOut.toString(),
                enteredToolCall = enteredToolCall,
            )
        }

        fun flush(): ParsedChunk {
            val rest = pending.toString()
            pending.setLength(0)
            return when (mode) {
                Mode.THINK -> ParsedChunk(thinking = rest, content = "")
                Mode.TOOL_CALL -> {
                    currentToolCall.append(rest)
                    val raw = currentToolCall.toString().trim()
                    if (raw.isNotEmpty()) toolCalls.add(raw)
                    currentToolCall.setLength(0)
                    ParsedChunk(thinking = "", content = "")
                }
                Mode.CONTENT -> ParsedChunk(thinking = "", content = rest)
            }
        }

        private fun partialTagSuffixLength(text: String, tag: String): Int {
            val maxLen = minOf(text.length, tag.length - 1)
            for (len in maxLen downTo 1) {
                if (text.regionMatches(text.length - len, tag, 0, len, ignoreCase = true)) {
                    return len
                }
            }
            return 0
        }
    }

    companion object {
        private const val TAG = "SalkNPU"
        private const val LLM_TAG = "SalkLLM"
        private const val BACKEND_LABEL = "Hexagon NPU (HTP)"
        private const val MAX_TOOL_TURNS = 4
        internal const val MIN_REASONING_BUDGET = 128
        internal const val DEFAULT_REASONING_BUDGET = 1024

        private const val THINK_OPEN = "<think>"
        private const val THINK_CLOSE = "</think>"
        private const val TOOL_CALL_OPEN = "<tool_call>"
        private const val TOOL_CALL_CLOSE = "</tool_call>"

        internal fun resolveEffectiveReasoningBudget(
            captureThinking: Boolean,
            requestedBudget: Int?,
        ): Int? {
            if (!captureThinking) return null
            return (requestedBudget ?: DEFAULT_REASONING_BUDGET).coerceAtLeast(MIN_REASONING_BUDGET)
        }

        internal fun computeSinglePassMaxTokens(
            baseMaxTokens: Int,
            captureThinking: Boolean,
            effectiveReasoningBudget: Int?,
            activeContextSize: Int,
        ): Int {
            val safeBase = baseMaxTokens.coerceAtLeast(1)
            if (!captureThinking) return safeBase
            val budget = (effectiveReasoningBudget ?: DEFAULT_REASONING_BUDGET).coerceAtLeast(MIN_REASONING_BUDGET)
            val desired = safeBase + budget
            val ctxCeiling = (activeContextSize - 256).coerceAtLeast(safeBase)
            return minOf(desired, ctxCeiling)
        }

        /**
         * Closes an interrupted `<think>` trace cleanly right onto the templated prompt prefix
         * so Hexagon HTP0 reuses its exact KV cache and immediately emits the visible final answer.
         */
        internal fun buildThinkingContinuationPrompt(
            templatedPrompt: String,
            partialThinking: String,
        ): String {
            val cleanPartial = partialThinking.trimEnd()
            return if (templatedPrompt.trimEnd().endsWith(THINK_OPEN, ignoreCase = true)) {
                "$templatedPrompt$cleanPartial\n$THINK_CLOSE\n"
            } else {
                "$templatedPrompt$THINK_OPEN\n$cleanPartial\n$THINK_CLOSE\n"
            }
        }

        private val xmlFunctionRegex = Regex("""<function=([^>\s]+)>([\s\S]*?)(?:</function>|\z)""")
        private val xmlParameterRegex = Regex("""<parameter=([^>\s]+)>([\s\S]*?)</parameter>""")
        private val lenientJson = Json { ignoreUnknownKeys = true }

        /** Builds OpenAI-format tool definitions JSON accepted by GenieX `applyChatTemplate`. */
        internal fun buildToolsSchemaJson(
            enableWebSearch: Boolean,
            enableUserMemory: Boolean,
            enableKnowledgeSearch: Boolean,
        ): String? {
            if (!enableWebSearch && !enableUserMemory && !enableKnowledgeSearch) return null
            val array = buildJsonArray {
                if (enableWebSearch) {
                    add(
                        buildJsonObject {
                            put("type", "function")
                            putJsonObject("function") {
                                put("name", QvacLLMService.WEB_SEARCH_TOOL_NAME)
                                put(
                                    "description",
                                    "Search the public internet for real-time or up-to-date information " +
                                        "(such as current weather, news, live prices, recent events, or facts after your knowledge cutoff). " +
                                        "Only call this when live information is genuinely required; never call it for general knowledge.",
                                )
                                putJsonObject("parameters") {
                                    put("type", "object")
                                    putJsonObject("properties") {
                                        putJsonObject("query") {
                                            put("type", "string")
                                            put("description", "Concise web search query")
                                        }
                                    }
                                    putJsonArray("required") { add(JsonPrimitive("query")) }
                                }
                            }
                        },
                    )
                }
                if (enableUserMemory) {
                    add(
                        buildJsonObject {
                            put("type", "function")
                            putJsonObject("function") {
                                put("name", QvacLLMService.REMEMBER_FACT_TOOL_NAME)
                                put(
                                    "description",
                                    "Save a durable personal fact, preference, or ongoing project about the user " +
                                        "to strictly local on-device memory organized into a short section title. " +
                                        "Call this when the user asks you to remember something or shares lasting personal context useful across chats. " +
                                        "Never save temporary one-off questions or repeat facts already saved in memory.",
                                )
                                putJsonObject("parameters") {
                                    put("type", "object")
                                    putJsonObject("properties") {
                                        putJsonObject("section") {
                                            put("type", "string")
                                            put("description", "Short section title grouping related facts (e.g. Profile, Preferences, Work, Projects, Interests, Goals)")
                                        }
                                        putJsonObject("fact") {
                                            put("type", "string")
                                            put("description", "Concise durable fact about the user to remember locally")
                                        }
                                    }
                                    putJsonArray("required") {
                                        add(JsonPrimitive("section"))
                                        add(JsonPrimitive("fact"))
                                    }
                                }
                            }
                        },
                    )
                }
                if (enableKnowledgeSearch) {
                    add(
                        buildJsonObject {
                            put("type", "function")
                            putJsonObject("function") {
                                put("name", QvacLLMService.SEARCH_KNOWLEDGE_TOOL_NAME)
                                put(
                                    "description",
                                    "Search the user's strictly local offline Knowledge Packs (imported PDF, Markdown, and text manuals) " +
                                        "for relevant passages. Works 100% offline with zero network calls. " +
                                        "Call this whenever the user asks about topics covered in their active Knowledge Packs. " +
                                        "Write the query keywords in the same language as the active Knowledge Pack's title/sections " +
                                        "(e.g. English if the manual is in English), then answer in the user's language.",
                                )
                                putJsonObject("parameters") {
                                    put("type", "object")
                                    putJsonObject("properties") {
                                        putJsonObject("query") {
                                            put("type", "string")
                                            put("description", "Concise search query keywords in the language of the active Knowledge Pack")
                                        }
                                        putJsonObject("pack") {
                                            put("type", "string")
                                            put("description", "Optional Knowledge Pack title to narrow the search to a specific manual")
                                        }
                                    }
                                    putJsonArray("required") { add(JsonPrimitive("query")) }
                                }
                            }
                        },
                    )
                }
            }
            return array.toString()
        }

        /**
         * Parses captured `<tool_call>` bodies supporting both Qwen 3.5 XML
         * (`<function=name><parameter=k>v</parameter></function>`) and standard JSON
         * (`{"name":"...","arguments":{...}}`) formats.
         */
        internal fun parseToolCallBlocks(blocks: List<String>): List<ParsedToolCall> {
            val out = mutableListOf<ParsedToolCall>()
            var callIndex = 0
            for (rawBlock in blocks) {
                val trimmed = rawBlock.trim()
                if (trimmed.isEmpty()) continue

                val xmlMatches = xmlFunctionRegex.findAll(trimmed).toList()
                if (xmlMatches.isNotEmpty()) {
                    for (fnMatch in xmlMatches) {
                        val fnName = fnMatch.groupValues[1].trim()
                        val body = fnMatch.groupValues[2]
                        if (fnName.isEmpty()) continue
                        val args = buildJsonObject {
                            for (paramMatch in xmlParameterRegex.findAll(body)) {
                                val key = paramMatch.groupValues[1].trim()
                                val rawValue = paramMatch.groupValues[2]
                                    .removePrefix("\n")
                                    .removeSuffix("\n")
                                    .trim()
                                if (key.isNotEmpty()) {
                                    put(key, rawValue)
                                }
                            }
                        }
                        out.add(ParsedToolCall(id = "npu_call_${callIndex++}", name = fnName, arguments = args))
                    }
                    continue
                }

                // Fallback: JSON {"name": "...", "arguments": {...}}
                runCatching {
                    val obj = lenientJson.parseToJsonElement(trimmed).jsonObject
                    val fnName = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (fnName.isNotEmpty()) {
                        val argsElem = obj["arguments"]
                        val argsObj = when {
                            argsElem is JsonObject -> argsElem
                            argsElem is JsonPrimitive && argsElem.isString ->
                                runCatching { lenientJson.parseToJsonElement(argsElem.content).jsonObject }
                                    .getOrDefault(buildJsonObject {})
                            else -> buildJsonObject {}
                        }
                        out.add(ParsedToolCall(id = "npu_call_${callIndex++}", name = fnName, arguments = argsObj))
                    }
                }
            }
            return out
        }
    }
}
