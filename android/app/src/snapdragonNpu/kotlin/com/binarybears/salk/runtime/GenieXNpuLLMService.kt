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
import com.geniex.sdk.GenieXSdk
import com.geniex.sdk.LlmWrapper
import com.geniex.sdk.bean.ChatMessage
import com.geniex.sdk.bean.ComputeUnitValue
import com.geniex.sdk.bean.GenerationConfig
import com.geniex.sdk.bean.LlmCreateInput
import com.geniex.sdk.bean.LlmStreamResult
import com.geniex.sdk.bean.ModelConfig
import com.geniex.sdk.bean.RuntimeIdValue
import com.geniex.sdk.bean.SamplerConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Experimental opt-in Qualcomm Hexagon NPU (HTP) chat runtime powered by GenieX
 * (`com.qualcomm.qti:geniex-android`, `llama_cpp` plugin + signed `libggml-htp-vXX.so`).
 *
 * Reuses local GGUF weights already downloaded by [QvacModelStore] with zero network access.
 * Automatically falls back to [fallbackLlm] (QVAC OpenCL GPU) if Hexagon initialization or
 * model loading fails on the host device.
 */
class GenieXNpuLLMService(
    context: Context,
    private val runtimeManager: QvacRuntimeManager,
    private val modelStore: QvacModelStore,
    private val memoryObserver: DeviceMemoryObserver,
    private val fallbackLlm: QvacLLMService,
) : LLMTelemetryRuntime {

    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private val modelFiles = ModelFiles(runtimeManager.homeDirectory)

    private var sdkInitialized = false
    private var sdkInitFailed = false
    private var wrapper: LlmWrapper? = null
    private var usingFallback = false

    private var loadedCatalogModelID: String? = null
    private var activeConversationID: String? = null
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
        val targetContext = contextLadder.first()

        mutex.withLock {
            if (!usingFallback &&
                wrapper != null &&
                loadedCatalogModelID == model.id &&
                requestedContextSize == contextSize &&
                currentContextSize <= targetContext &&
                lastLoadResult != null
            ) {
                return lastLoadResult!!
            }
        }

        val ggufResolution = resolveLocalGguf(model)
        if (ggufResolution == null || !ensureGenieXInitialized()) {
            Log.w(TAG, "Falling back to QVAC GPU (ggufResolved=${ggufResolution != null}, sdkFailed=$sdkInitFailed)")
            return loadViaFallback(model, contextSize, kvPolicy)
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
                return result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Hexagon NPU load failed at ctx=$candidateCtx: ${e.message}")
            }
        }

        Log.w(TAG, "All Hexagon NPU load attempts failed for model=${model.id}; falling back to QVAC GPU")
        return loadViaFallback(model, contextSize, kvPolicy)
    }

    override suspend fun unloadChatModel() {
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
                ?: throw SalkRuntimeError.ModelNotInstalled(request.modelID)
            val policy = mutex.withLock { currentKVPolicy }
            loadChatModel(descriptor, request.contextSize, policy)
        }

        val activeWrapper = mutex.withLock { if (usingFallback) null else wrapper }
        if (activeWrapper == null) {
            fallbackLlm.streamCompletion(request).collect { send(it) }
            return@channelFlow
        }

        // Keep conversations cleanly isolated on the NPU runtime.
        val shouldReset = mutex.withLock {
            val changed = activeConversationID != null && activeConversationID != request.conversationID
            activeConversationID = request.conversationID
            changed
        }
        if (shouldReset) {
            runCatching { activeWrapper.reset() }
        }

        val chatMessages = buildChatMessages(request.messages, request.systemPrompt)
        val templated = activeWrapper.applyChatTemplate(
            messages = chatMessages,
            tools = null,
            enableThinking = request.captureThinking,
            addGenerationPrompt = true,
            parallelToolCalls = false,
        ).getOrElse { error ->
            throw SalkRuntimeError.InferenceFailed("Hexagon chat template failed: ${error.message}")
        }

        val maxTokens = if (request.maxTokens > 0) request.maxTokens else 2048
        val genConfig = GenerationConfig(
            maxTokens = maxTokens,
            samplerConfig = SamplerConfig(
                temperature = request.temperature.toFloat(),
                topP = request.topP.toFloat(),
                chatTemplateGrammar = templated.chatTemplateGrammar,
            ),
        )

        val startNano = System.nanoTime()
        var firstTokenNano: Long? = null
        var streamedChars = 0
        val parser = ThinkTagStreamParser(
            initialThinking = request.captureThinking &&
                templated.formattedText.trimEnd().endsWith("<think>", ignoreCase = true),
        )

        try {
            activeWrapper.generateStreamFlow(
                prompt = templated.formattedText,
                config = genConfig,
            ).collect { event ->
                when (event) {
                    is LlmStreamResult.Token -> {
                        if (event.text.isNotEmpty()) {
                            if (firstTokenNano == null) firstTokenNano = System.nanoTime()
                            streamedChars += event.text.length
                            val parsed = parser.push(event.text)
                            if (parsed.thinking.isNotEmpty()) {
                                send(LLMStreamEvent.ThinkingDelta(parsed.thinking))
                            }
                            if (parsed.content.isNotEmpty()) {
                                send(LLMStreamEvent.TextDelta(parsed.content))
                            }
                        }
                    }
                    is LlmStreamResult.Completed -> {
                        val remaining = parser.flush()
                        if (remaining.thinking.isNotEmpty()) {
                            send(LLMStreamEvent.ThinkingDelta(remaining.thinking))
                        }
                        if (remaining.content.isNotEmpty()) {
                            send(LLMStreamEvent.TextDelta(remaining.content))
                        }
                        val endNano = System.nanoTime()
                        val totalDurationMs = maxOf(1.0, (endNano - startNano) / 1_000_000.0)
                        val measuredTtftMs = firstTokenNano?.let { (it - startNano) / 1_000_000.0 } ?: totalDurationMs
                        val profile = event.profile
                        val ttftMs = if (profile.ttftMs > 0.0) profile.ttftMs else measuredTtftMs
                        val decodeTps = if (profile.decodingSpeed > 0.0) {
                            profile.decodingSpeed
                        } else if (profile.generatedTokens > 0L) {
                            profile.generatedTokens.toDouble() / maxOf(0.001, totalDurationMs / 1000.0)
                        } else {
                            0.0
                        }
                        val prefillTps = if (profile.prefillSpeed > 0.0) {
                            profile.prefillSpeed
                        } else if (profile.promptTokens > 0L && ttftMs > 0.0) {
                            profile.promptTokens.toDouble() / (ttftMs / 1000.0)
                        } else {
                            0.0
                        }
                        val kvFormat = mutex.withLock { currentQuantLabel }
                        val stats = GenerationStats(
                            promptTokens = profile.promptTokens.toInt().coerceAtLeast(0),
                            completionTokens = profile.generatedTokens.toInt().coerceAtLeast(0),
                            cachedTokens = maxOf(0L, profile.totalPromptTokens - profile.promptTokens).toInt(),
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
                    }
                    is LlmStreamResult.Error -> {
                        throw SalkRuntimeError.InferenceFailed(
                            event.throwable.message ?: "Hexagon NPU generation error",
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            runCatching { activeWrapper.stopStream() }
            throw e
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

    private data class ParsedChunk(
        val thinking: String,
        val content: String,
    )

    /** Incremental `<think>...</think>` splitter handling tag boundaries split across tokens. */
    private class ThinkTagStreamParser(initialThinking: Boolean) {
        private var inThink = initialThinking
        private val pending = StringBuilder()

        fun push(token: String): ParsedChunk {
            pending.append(token)
            val thinkingOut = StringBuilder()
            val contentOut = StringBuilder()

            while (pending.isNotEmpty()) {
                val tag = if (inThink) "</think>" else "<think>"
                val current = pending.toString()
                val idx = current.indexOf(tag, ignoreCase = true)
                if (idx >= 0) {
                    val before = current.substring(0, idx)
                    if (inThink) thinkingOut.append(before) else contentOut.append(before)
                    pending.delete(0, idx + tag.length)
                    inThink = !inThink
                } else {
                    val keepTail = partialTagSuffixLength(current, tag)
                    val safeEnd = current.length - keepTail
                    if (safeEnd > 0) {
                        val safe = current.substring(0, safeEnd)
                        if (inThink) thinkingOut.append(safe) else contentOut.append(safe)
                        pending.delete(0, safeEnd)
                    }
                    break
                }
            }
            return ParsedChunk(thinking = thinkingOut.toString(), content = contentOut.toString())
        }

        fun flush(): ParsedChunk {
            val rest = pending.toString()
            pending.setLength(0)
            return if (inThink) ParsedChunk(thinking = rest, content = "") else ParsedChunk(thinking = "", content = rest)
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
    }
}
