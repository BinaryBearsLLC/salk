package com.binarybears.salk.core.protocols

import com.binarybears.salk.core.catalog.ByteFormatting
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.GenerationStats
import com.binarybears.salk.core.domain.KnowledgeChunk
import com.binarybears.salk.core.domain.KnowledgePack
import com.binarybears.salk.core.domain.KnowledgeSearchResponse
import com.binarybears.salk.core.domain.KnowledgeToolOutcome
import com.binarybears.salk.core.domain.RuntimeDiagnostics
import com.binarybears.salk.core.domain.SupertonicVoice
import com.binarybears.salk.core.memory.ContextWindowPreset
import com.binarybears.salk.core.memory.KVCacheLoadAttempt
import com.binarybears.salk.core.memory.KVCachePolicy
import com.binarybears.salk.core.memory.MemoryBudgetGuard
import com.binarybears.salk.core.memory.MemoryPressureLevel
import com.binarybears.salk.core.memory.MemoryRecoveryAction
import com.binarybears.salk.core.platform.currentTimeEpochMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile
import kotlin.math.sin

// MARK: - Runtime Error Surface

/** Unified error surface shared across salk-core, QVAC runtime, and Compose UI. */
sealed class SalkRuntimeError(override val message: String) : Exception(message) {
    data object WorkerNotStarted : SalkRuntimeError(
        "Salk is still waking up. Try again in a moment.",
    )

    data class ModelNotInstalled(val modelID: String) : SalkRuntimeError(
        "${nameOf(modelID)} isn't on this phone. You can download it in Models.",
    )

    data class ModelLoadFailed(val modelID: String, val reason: String) : SalkRuntimeError(
        "${nameOf(modelID)} couldn't start. Close other apps and try again. ($reason)",
    )

    data class InsufficientDiskSpace(val requiredBytes: Long, val availableBytes: Long) : SalkRuntimeError(
        "Not enough room: this needs ${ByteFormatting.formatBytes(requiredBytes)} free, and this phone has ${ByteFormatting.formatBytes(availableBytes)}.",
    )

    data class InsufficientMemory(val reason: String) : SalkRuntimeError(
        "This phone doesn't have enough free memory right now. Close other apps, or choose a smaller model.",
    )

    data class ChecksumMismatch(val modelID: String, val expected: String, val actual: String) : SalkRuntimeError(
        "${nameOf(modelID)} didn't arrive intact, so Salk won't use it. Download it again.",
    )

    data class DownloadFailed(val modelID: String, val reason: String) : SalkRuntimeError(
        "${nameOf(modelID)} didn't finish downloading. ($reason)",
    )

    data class DownloadCancelled(val modelID: String) : SalkRuntimeError("Download cancelled.")

    data class DeletionFailed(val modelID: String) : SalkRuntimeError(
        "${nameOf(modelID)} couldn't be deleted. Close Salk, open it again and retry.",
    )

    data class ContextOverflow(val usedTokens: Int, val maxTokens: Int) : SalkRuntimeError(
        "This chat is full. Let Salk forget the oldest messages, or start a new chat.",
    )

    data class InferenceFailed(val reason: String) : SalkRuntimeError(
        "Salk had a problem while answering. ($reason)",
    )

    data object AudioPermissionDenied : SalkRuntimeError(
        "Salk can't hear you. Turn on the microphone for Salk in Settings.",
    )

    data class AudioSessionFailed(val reason: String) : SalkRuntimeError(
        "The microphone couldn't start. ($reason)",
    )

    data class TranscriptionFailed(val reason: String) : SalkRuntimeError(
        "Salk couldn't turn your voice into text. ($reason)",
    )

    data class SynthesisFailed(val reason: String) : SalkRuntimeError(
        "Salk couldn't speak. ($reason)",
    )

    data object OfflineDownloadUnavailable : SalkRuntimeError(
        "You're offline. What's already on this phone keeps working, but downloads need a connection.",
    )

    data object Cancelled : SalkRuntimeError("Stopped.")

    companion object {
        private fun nameOf(modelID: String): String =
            ModelCatalog.model(modelID)?.friendlyName ?: "This model"
    }
}

// MARK: - LLM Runtime Types & Interface

@Serializable
data class LLMModelFitAssessment(
    val fits: Boolean,
    val recommendedContextSize: Int,
    val estimatedMemoryBytes: Long,
    val availableMemoryBytes: Long,
    val warningMessage: String? = null,
)

@Serializable
data class LLMLoadResult(
    val modelID: String,
    val resolvedContextSize: Int,
    val appliedAttempt: KVCacheLoadAttempt,
    val backendDevice: String,
    val usedFallback: Boolean,
    val isDiskAssistedMemory: Boolean = false,
)

@Serializable
data class WebSearchHit(
    val title: String,
    val snippet: String,
    val url: String,
)

@Serializable
data class WebSearchResponse(
    val query: String,
    val results: List<WebSearchHit>,
    val source: String = "web",
)

sealed class WebSearchToolOutcome {
    data class Results(val response: WebSearchResponse) : WebSearchToolOutcome()
    data object DeniedByUser : WebSearchToolOutcome()
    data object Offline : WebSearchToolOutcome()
    data class Failed(val reason: String) : WebSearchToolOutcome()
}

interface WebSearchRuntime {
    suspend fun search(query: String, maxResults: Int = 5): WebSearchResponse
}

/** Local offline Knowledge Packs runtime (PDF/MD/TXT ingestion + full-text search). */
interface KnowledgeRuntime {
    suspend fun listPacks(): List<KnowledgePack>
    suspend fun listChunks(packId: String): List<KnowledgeChunk>
    suspend fun importTextDocument(
        title: String,
        rawText: String,
        sourceType: String = "txt",
        description: String = "",
    ): KnowledgePack
    suspend fun setPackEnabled(packId: String, enabled: Boolean)
    suspend fun deletePack(packId: String)
    suspend fun search(
        query: String,
        packTitleFilter: String? = null,
        maxResults: Int = 5,
    ): KnowledgeSearchResponse
    suspend fun exportPackToSalkPack(packId: String): Result<Pair<String, String>> =
        Result.failure(UnsupportedOperationException("Pack export not supported by this runtime"))
}

sealed class SaveMemoryToolOutcome {
    data class Saved(val section: String, val fact: String) : SaveMemoryToolOutcome()
    data object Disabled : SaveMemoryToolOutcome()
    data class Failed(val reason: String) : SaveMemoryToolOutcome()
}

data class LLMGenerationRequest(
    val conversationID: String,
    val modelID: String,
    val messages: List<ChatTurn>,
    val systemPrompt: String,
    val maxTokens: Int = 2048,
    val temperature: Double = 0.7,
    val topP: Double = 0.9,
    val captureThinking: Boolean = false,
    val reasoningBudget: Int? = null,
    val contextSize: Int = ContextWindowPreset.STANDARD_8K.tokenCount,
    val enableWebSearch: Boolean = false,
    val webSearchHandler: (suspend (query: String) -> WebSearchToolOutcome)? = null,
    val enableUserMemory: Boolean = false,
    val saveMemoryHandler: (suspend (section: String, fact: String) -> SaveMemoryToolOutcome)? = null,
    val enableKnowledgeSearch: Boolean = false,
    val knowledgeSearchHandler: (suspend (query: String, packName: String?) -> KnowledgeToolOutcome)? = null,
)

sealed class LLMStreamEvent {
    data class ThinkingDelta(val delta: String) : LLMStreamEvent()
    data class TextDelta(val delta: String) : LLMStreamEvent()
    data class ToolStatus(val statusText: String?) : LLMStreamEvent()
    data class Completed(val stats: GenerationStats) : LLMStreamEvent()
}

interface LLMRuntime {
    suspend fun loadedChatModelID(): String?
    suspend fun activeKVCacheFormat(): String
    suspend fun backendDevice(): String
    suspend fun activeContextSize(): Int? = null
    suspend fun isDiskAssistedMemory(): Boolean = false
    suspend fun assessModelFit(model: ModelDescriptor, contextSize: Int): LLMModelFitAssessment
    suspend fun loadChatModel(model: ModelDescriptor, contextSize: Int, kvPolicy: KVCachePolicy): LLMLoadResult
    suspend fun unloadChatModel()
    suspend fun countTokens(modelID: String, messages: List<ChatTurn>, systemPrompt: String): Int
    fun streamCompletion(request: LLMGenerationRequest): Flow<LLMStreamEvent>
    suspend fun cancelActiveGeneration()
    suspend fun clearKVCache(conversationID: String)
    suspend fun clearAllAutoKVCaches()
}

// MARK: - STT Runtime Types & Interface

@Serializable
data class STTTranscriptionResult(
    val text: String,
    val language: String = "en",
    val durationMs: Double = 0.0,
    val backendLabel: String = "On-Device",
)

sealed class STTStreamEvent {
    data object SpeechStarted : STTStreamEvent()
    data class Partial(val text: String) : STTStreamEvent()
    data object SpeechEnded : STTStreamEvent()
    data class Final(val result: STTTranscriptionResult) : STTStreamEvent()
}

interface STTStreamingSession {
    val events: Flow<STTStreamEvent>
    suspend fun sendAudioChunk(pcm16kMonoInt16: ByteArray)
    suspend fun finishAudio()
    suspend fun cancel()
}

interface STTRuntime {
    suspend fun loadedSTTModelID(): String?
    suspend fun lastBackendLabel(): String?
    suspend fun loadSTTModel(model: ModelDescriptor)
    suspend fun unloadSTTModel()
    suspend fun transcribe(pcm16kMonoInt16: ByteArray, language: String = "en"): STTTranscriptionResult
    suspend fun startStreamingSession(language: String = "en", endOfTurnSilenceMs: Int = 1200): STTStreamingSession
}

// MARK: - TTS Runtime Types & Interface

data class TTSAudioChunk(
    /** Normalized mono Float32 PCM audio samples in `[-1.0, 1.0]`. */
    val samples: FloatArray,
    val sampleRate: Int = 24_000,
    val channels: Int = 1,
    val isFinal: Boolean = false,
) {
    val durationSeconds: Double
        get() = if (sampleRate > 0 && channels > 0) {
            samples.size.toDouble() / (sampleRate * channels).toDouble()
        } else {
            0.0
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TTSAudioChunk) return false
        return samples.contentEquals(other.samples) &&
            sampleRate == other.sampleRate &&
            channels == other.channels &&
            isFinal == other.isFinal
    }

    override fun hashCode(): Int {
        var result = samples.contentHashCode()
        result = 31 * result + sampleRate
        result = 31 * result + channels
        result = 31 * result + isFinal.hashCode()
        return result
    }

    companion object {
        fun fromDoubleSamples(
            doubleSamples: List<Double>,
            sampleRate: Int = 24_000,
            channels: Int = 1,
            isFinal: Boolean = false,
        ): TTSAudioChunk {
            val floats = FloatArray(doubleSamples.size) { i ->
                doubleSamples[i].coerceIn(-1.0, 1.0).toFloat()
            }
            return TTSAudioChunk(floats, maxOf(8_000, sampleRate), maxOf(1, channels), isFinal)
        }

        fun fromPcmInt16LittleEndian(
            pcmData: ByteArray,
            sampleRate: Int = 24_000,
            channels: Int = 1,
            isFinal: Boolean = false,
        ): TTSAudioChunk {
            val count = pcmData.size / 2
            val floats = FloatArray(count) { i ->
                val lo = pcmData[i * 2].toInt() and 0xFF
                val hi = pcmData[i * 2 + 1].toInt()
                val sample = ((hi shl 8) or lo).toShort()
                (sample.toFloat() / 32768f).coerceIn(-1f, 1f)
            }
            return TTSAudioChunk(floats, maxOf(8_000, sampleRate), maxOf(1, channels), isFinal)
        }
    }
}

interface TTSStreamingSession {
    val audioChunks: Flow<TTSAudioChunk>
    suspend fun writeText(delta: String)
    suspend fun finishText()
    suspend fun cancel()
}

interface TTSRuntime {
    suspend fun loadedTTSModelID(): String?
    suspend fun loadTTSModel(model: ModelDescriptor, voice: SupertonicVoice)
    suspend fun unloadTTSModel()
    suspend fun synthesize(text: String, voice: SupertonicVoice, speed: Double): TTSAudioChunk
    suspend fun startStreamingSession(
        voice: SupertonicVoice,
        speed: Double,
        accumulateSentences: Boolean = true,
    ): TTSStreamingSession
}

// MARK: - Model Download & Storage Runtime Types & Interface

@Serializable
data class ModelDownloadProgress(
    val modelID: String,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val fractionCompleted: Double = if (totalBytes > 0L) (bytesDownloaded.toDouble() / totalBytes.toDouble()).coerceIn(0.0, 1.0) else 0.0,
    val bytesPerSecond: Double = 0.0,
    val isVerifying: Boolean = false,
)

@Serializable
data class InstalledModelRecord(
    val modelID: String,
    val localPath: String? = null,
    val installedSizeBytes: Long,
    val sha256Verified: Boolean,
    val installedAtEpochMs: Long = currentTimeEpochMs(),
    /** Size of each downloaded file, by relative path inside the engine's folder. */
    val files: Map<String, Long>? = null,
) {
    val id: String get() = modelID
}

/** The list of downloaded models, kept on disk next to them and read again after every app update. */
@Serializable
data class InstalledModelManifest(
    val version: Int = 1,
    val records: Map<String, InstalledModelRecord> = emptyMap(),
)

@Serializable
data class StorageSummary(
    val modelsBytes: Long = 0L,
    val kvCacheBytes: Long = 0L,
    val freeDiskBytes: Long = 0L,
    val perModelBytes: Map<String, Long> = emptyMap(),
) {
    val totalUsedBytes: Long get() = modelsBytes + kvCacheBytes
}

interface ModelDownloadRuntime {
    suspend fun installedModels(): Map<String, InstalledModelRecord>
    suspend fun isInstalled(modelID: String): Boolean
    fun download(model: ModelDescriptor): Flow<ModelDownloadProgress>
    suspend fun pauseDownload(modelID: String)
    suspend fun cancelDownload(modelID: String, clearPartialData: Boolean)
    suspend fun deleteModel(model: ModelDescriptor)
    suspend fun clearCaches()
    suspend fun storageSummary(): StorageSummary
}

// MARK: - Audio Pipeline Types & Interface

data class AudioCaptureChunk(
    val pcm16kMonoInt16: ByteArray,
    val rmsLevel: Float,
    val timestampSeconds: Double = 0.0,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioCaptureChunk) return false
        return pcm16kMonoInt16.contentEquals(other.pcm16kMonoInt16) &&
            rmsLevel == other.rmsLevel &&
            timestampSeconds == other.timestampSeconds
    }

    override fun hashCode(): Int {
        var result = pcm16kMonoInt16.contentHashCode()
        result = 31 * result + rmsLevel.hashCode()
        result = 31 * result + timestampSeconds.hashCode()
        return result
    }
}

interface AudioPipeline {
    suspend fun requestMicrophonePermission(): Boolean
    fun hasMicrophonePermission(): Boolean
    suspend fun startCapture(): Flow<AudioCaptureChunk>
    suspend fun stopCapture()
    suspend fun enqueuePlayback(chunk: TTSAudioChunk)
    suspend fun waitForPlaybackCompletion()
    suspend fun stopPlaybackImmediately()
    suspend fun setSpeakerMuted(muted: Boolean)
    suspend fun isSpeakerMuted(): Boolean
    suspend fun deactivateSession()
}

// MARK: - Runtime Lifecycle Interface

interface RuntimeLifecycle {
    suspend fun startIfNeeded()
    suspend fun pauseForBackground()
    suspend fun resumeFromBackground()
    suspend fun shutdown()
    suspend fun diagnostics(): RuntimeDiagnostics
    suspend fun handleMemoryPressure(level: MemoryPressureLevel): List<MemoryRecoveryAction>
}

// MARK: - Deterministic Mock Runtime for Tests & Compose Previews

class MockSTTStreamingSession(
    private val transcript: String,
    private val backendLabel: String = "GGML (Mock)",
) : STTStreamingSession {
    private val channel = Channel<STTStreamEvent>(Channel.UNLIMITED)
    override val events: Flow<STTStreamEvent> = channel.receiveAsFlow()

    override suspend fun sendAudioChunk(pcm16kMonoInt16: ByteArray) {
        if (pcm16kMonoInt16.isNotEmpty()) {
            channel.trySend(STTStreamEvent.SpeechStarted)
            val firstWord = transcript.split(" ").firstOrNull()
            if (!firstWord.isNullOrEmpty()) {
                channel.trySend(STTStreamEvent.Partial(firstWord))
            }
        }
    }

    override suspend fun finishAudio() {
        channel.trySend(STTStreamEvent.SpeechEnded)
        channel.trySend(
            STTStreamEvent.Final(
                STTTranscriptionResult(
                    text = transcript,
                    language = "en",
                    durationMs = 140.0,
                    backendLabel = backendLabel,
                ),
            ),
        )
        channel.close()
    }

    override suspend fun cancel() {
        channel.close()
    }
}

class MockTTSStreamingSession : TTSStreamingSession {
    private val channel = Channel<TTSAudioChunk>(Channel.UNLIMITED)
    override val audioChunks: Flow<TTSAudioChunk> = channel.receiveAsFlow()

    override suspend fun writeText(delta: String) {
        if (delta.isBlank()) return
        val samples = FloatArray(1200) { idx -> (sin(idx * 0.08) * 0.15).toFloat() }
        channel.trySend(TTSAudioChunk(samples = samples, sampleRate = 24_000, channels = 1, isFinal = false))
    }

    override suspend fun finishText() {
        channel.trySend(TTSAudioChunk(samples = FloatArray(0), sampleRate = 24_000, channels = 1, isFinal = true))
        channel.close()
    }

    override suspend fun cancel() {
        channel.close()
    }
}

/**
 * Full-featured deterministic mock conforming to all six Salk runtime interfaces.
 * Ideal for Compose Previews and fast unit/integration tests with zero native model weights.
 */
class MockSalkRuntime(
    preinstalledModels: List<ModelDescriptor> = emptyList(),
    var scriptedReplyTokens: List<String> = listOf(
        "Hello from ", "**Salk**! ", "Everything runs ", "100% locally ", "on your device.",
    ),
    var scriptedThinkingTokens: List<String> = listOf(
        "Checking local context... ", "Formulating a concise offline answer.",
    ),
    var scriptedTranscript: String = "Explain how Jonas Salk made the polio vaccine free for everyone.",
    var tokenDelayMs: Long = 5L,
    var downloadStepDelayMs: Long = 10L,
    var downloadSteps: Int = 5,
    var playbackDelayMs: Long = 0L,
    var simulatedFreeDiskBytes: Long = 32_000_000_000L,
    var simulatedPhysicalMemoryBytes: Long = 8_589_934_592L,
    var simulatedAvailableMemoryBytes: Long = 5_400_000_000L,
    var simulatedKVCacheBytes: Long = 48_000_000L,
    var simulatedMicrophoneGranted: Boolean = true,
    var simulateTurboQuantFallback: Boolean = true,
    var scriptedWebSearchQuery: String? = null,
    var scriptedMemorySave: Pair<String, String>? = null,
    var scriptedKnowledgeQuery: Pair<String, String?>? = null,
    var simulatedFailureError: SalkRuntimeError? = null,
) : LLMRuntime, STTRuntime, TTSRuntime, ModelDownloadRuntime, AudioPipeline, RuntimeLifecycle {

    private val mutex = Mutex()

    var workerRunning: Boolean = false
        private set
    var workerPaused: Boolean = false
        private set
    var currentChatModelID: String? = null
        private set
    var currentSTTModelID: String? = null
        private set
    var currentTTSModelID: String? = null
        private set
    var currentKVFormat: String = "Not Loaded"
        private set
    var currentBackendDevice: String = "OpenCL / CPU (Mock)"
        private set
    var currentContextSize: Int? = null
        private set
    var speakerMuted: Boolean = false
        private set
    var generationCancelledCount: Int = 0
        private set
    val completionRequests: MutableList<LLMGenerationRequest> = mutableListOf()
    val webSearchOutcomes: MutableList<WebSearchToolOutcome> = mutableListOf()
    val savedMemoryOutcomes: MutableList<SaveMemoryToolOutcome> = mutableListOf()
    val knowledgeSearchOutcomes: MutableList<KnowledgeToolOutcome> = mutableListOf()
    val clearedConversationKVCaches: MutableList<String> = mutableListOf()
    var autoKVCacheClearCount: Int = 0
        private set
    var playbackChunksReceived: Int = 0
        private set
    var playbackStopCount: Int = 0
        private set
    var sessionDeactivatedCount: Int = 0
        private set
    val pausedDownloadIDs: MutableSet<String> = mutableSetOf()
    val cancelledDownloadIDs: MutableSet<String> = mutableSetOf()

    private val installed: MutableMap<String, InstalledModelRecord> = preinstalledModels.associate { model ->
        model.id to InstalledModelRecord(
            modelID = model.id,
            localPath = "/mock/models/${model.modelId}",
            installedSizeBytes = model.downloadSize,
            sha256Verified = true,
        )
    }.toMutableMap()

    private val partialDownloadedBytes: MutableMap<String, Long> = mutableMapOf()
    @Volatile private var activeGenerationCancelled = false
    private var activeCaptureChannel: Channel<AudioCaptureChunk>? = null
    private var lastTokensPerSecond: Double? = null
    private var lastPromptTokens: Int? = null
    private var lastCachedTokens: Int? = null
    private var lastSTTBackend: String? = null
    private var memoryPressureLevel: MemoryPressureLevel = MemoryPressureLevel.NOMINAL

    suspend fun installModelImmediately(model: ModelDescriptor, verified: Boolean = true) = mutex.withLock {
        installed[model.id] = InstalledModelRecord(
            modelID = model.id,
            localPath = "/mock/models/${model.modelId}",
            installedSizeBytes = model.downloadSize,
            sha256Verified = verified,
        )
    }

    // RuntimeLifecycle

    override suspend fun startIfNeeded() = mutex.withLock {
        simulatedFailureError?.let { throw it }
        workerRunning = true
        workerPaused = false
    }

    override suspend fun pauseForBackground() {
        mutex.withLock { workerPaused = true }
        cancelActiveGeneration()
        stopCapture()
        stopPlaybackImmediately()
        deactivateSession()
    }

    override suspend fun resumeFromBackground() = mutex.withLock {
        if (workerRunning) workerPaused = false
    }

    override suspend fun shutdown() = mutex.withLock {
        workerRunning = false
        workerPaused = false
        currentChatModelID = null
        currentSTTModelID = null
        currentTTSModelID = null
        currentKVFormat = "Not Loaded"
    }

    override suspend fun diagnostics(): RuntimeDiagnostics = mutex.withLock {
        val profile = MemoryBudgetGuard.evaluateDeviceMemory(
            physicalMemoryBytes = simulatedPhysicalMemoryBytes,
            availableMemoryBytes = simulatedAvailableMemoryBytes,
            freeDiskSpaceBytes = simulatedFreeDiskBytes,
        )
        val modelBytes = installed.values.sumOf { it.installedSizeBytes }
        val hasChatModel = ModelCatalog.chatModels.any { installed[it.id] != null }
        RuntimeDiagnostics(
            workerRunning = workerRunning,
            workerPaused = workerPaused,
            activeChatModelID = currentChatModelID,
            activeSTTModelID = currentSTTModelID,
            activeTTSModelID = currentTTSModelID,
            llmBackendDevice = if (currentChatModelID == null) "Not Loaded" else currentBackendDevice,
            activeKVCacheFormat = currentKVFormat,
            sttBackendLabel = lastSTTBackend,
            lastTokensPerSecond = lastTokensPerSecond,
            lastPromptTokens = lastPromptTokens,
            lastCachedTokens = lastCachedTokens,
            memoryProfile = profile,
            memoryPressureLevel = memoryPressureLevel,
            totalModelStorageBytes = modelBytes,
            totalCacheStorageBytes = simulatedKVCacheBytes,
            offlineCapable = hasChatModel,
            zeroCloudVerified = true,
        )
    }

    override suspend fun handleMemoryPressure(level: MemoryPressureLevel): List<MemoryRecoveryAction> {
        val actions = mutex.withLock {
            memoryPressureLevel = level
            MemoryBudgetGuard.recoveryActions(
                pressure = level,
                hasLoadedVoiceModels = currentSTTModelID != null || currentTTSModelID != null,
                hasLoadedLLM = currentChatModelID != null,
                availableMemoryBytes = simulatedAvailableMemoryBytes,
            )
        }
        for (action in actions) {
            when (action) {
                MemoryRecoveryAction.UNLOAD_IDLE_VOICE -> {
                    unloadSTTModel()
                    unloadTTSModel()
                }
                MemoryRecoveryAction.CLEAR_AUTO_CACHES -> clearAllAutoKVCaches()
                MemoryRecoveryAction.UNLOAD_LLM -> unloadChatModel()
            }
        }
        return actions
    }

    // LLMRuntime

    override suspend fun loadedChatModelID(): String? = mutex.withLock { currentChatModelID }
    override suspend fun activeKVCacheFormat(): String = mutex.withLock { currentKVFormat }
    override suspend fun backendDevice(): String = mutex.withLock {
        if (currentChatModelID == null) "Not Loaded" else currentBackendDevice
    }
    override suspend fun activeContextSize(): Int? = mutex.withLock { currentContextSize }

    override suspend fun assessModelFit(model: ModelDescriptor, contextSize: Int): LLMModelFitAssessment =
        mutex.withLock {
            simulatedFailureError?.let { throw it }
            val fits = model.estimatedActiveRAMBytes <= simulatedAvailableMemoryBytes
            val safeCtx = ContextWindowPreset.maximumSafe(simulatedPhysicalMemoryBytes).tokenCount
            LLMModelFitAssessment(
                fits = fits,
                recommendedContextSize = minOf(contextSize, safeCtx),
                estimatedMemoryBytes = model.estimatedActiveRAMBytes,
                availableMemoryBytes = simulatedAvailableMemoryBytes,
                warningMessage = if (fits) null else "Consider switching to Qwen 3.5 2B or a 4K context window.",
            )
        }

    override suspend fun loadChatModel(
        model: ModelDescriptor,
        contextSize: Int,
        kvPolicy: KVCachePolicy,
    ): LLMLoadResult = mutex.withLock {
        simulatedFailureError?.let { throw it }
        if (installed[model.id] == null) throw SalkRuntimeError.ModelNotInstalled(model.id)
        workerRunning = true
        val tight = MemoryBudgetGuard.isTightMemory(simulatedAvailableMemoryBytes)
        val attempts = kvPolicy.loadAttempts(tightMemory = tight)
        val usedFallback: Boolean
        val chosen: KVCacheLoadAttempt
        if (simulateTurboQuantFallback && attempts.size > 1 && attempts[0].isTurboQuant) {
            chosen = attempts[1]
            usedFallback = true
        } else {
            chosen = attempts.firstOrNull() ?: KVCacheLoadAttempt.q8FA
            usedFallback = false
        }
        val maxSafe = ContextWindowPreset.maximumSafe(simulatedPhysicalMemoryBytes).tokenCount
        val resolvedCtx = minOf(contextSize, maxSafe)
        currentChatModelID = model.id
        currentKVFormat = chosen.displayLabel
        currentContextSize = resolvedCtx
        LLMLoadResult(
            modelID = model.id,
            resolvedContextSize = resolvedCtx,
            appliedAttempt = chosen,
            backendDevice = currentBackendDevice,
            usedFallback = usedFallback,
        )
    }

    override suspend fun unloadChatModel() = mutex.withLock {
        currentChatModelID = null
        currentKVFormat = "Not Loaded"
        currentContextSize = null
    }

    override suspend fun countTokens(modelID: String, messages: List<ChatTurn>, systemPrompt: String): Int {
        simulatedFailureError?.let { throw it }
        return MemoryBudgetGuard.estimateTokens(messages, systemPrompt)
    }

    override fun streamCompletion(request: LLMGenerationRequest): Flow<LLMStreamEvent> = flow {
        val failure = mutex.withLock {
            activeGenerationCancelled = false
            completionRequests.add(request)
            simulatedFailureError
        }
        if (failure != null) throw failure

        val isInstalled = mutex.withLock { installed[request.modelID] != null }
        if (!isInstalled) throw SalkRuntimeError.ModelNotInstalled(request.modelID)

        val scriptedQuery = scriptedWebSearchQuery
        if (request.enableWebSearch && request.webSearchHandler != null && !scriptedQuery.isNullOrBlank()) {
            emit(LLMStreamEvent.ToolStatus("Requesting web search…"))
            val outcome = request.webSearchHandler.invoke(scriptedQuery)
            mutex.withLock { webSearchOutcomes.add(outcome) }
            emit(LLMStreamEvent.ToolStatus(null))
        }

        val scriptedMem = scriptedMemorySave
        if (request.enableUserMemory && request.saveMemoryHandler != null && scriptedMem != null) {
            emit(LLMStreamEvent.ToolStatus("Saving to memory…"))
            val outcome = request.saveMemoryHandler.invoke(scriptedMem.first, scriptedMem.second)
            mutex.withLock { savedMemoryOutcomes.add(outcome) }
            emit(LLMStreamEvent.ToolStatus(null))
        }

        val scriptedKnowledge = scriptedKnowledgeQuery
        if (request.enableKnowledgeSearch && request.knowledgeSearchHandler != null && scriptedKnowledge != null) {
            emit(LLMStreamEvent.ToolStatus("Searching knowledge packs…"))
            val outcome = request.knowledgeSearchHandler.invoke(scriptedKnowledge.first, scriptedKnowledge.second)
            mutex.withLock { knowledgeSearchOutcomes.add(outcome) }
            emit(LLMStreamEvent.ToolStatus(null))
        }

        if (request.captureThinking) {
            for (chunk in scriptedThinkingTokens) {
                if (activeGenerationCancelled) return@flow
                if (tokenDelayMs > 0L) delay(tokenDelayMs)
                if (activeGenerationCancelled) return@flow
                emit(LLMStreamEvent.ThinkingDelta(chunk))
            }
        }

        val replyTokens = scriptedReplyTokens.toList()
        for (token in replyTokens) {
            if (activeGenerationCancelled) return@flow
            if (tokenDelayMs > 0L) delay(tokenDelayMs)
            if (activeGenerationCancelled) return@flow
            emit(LLMStreamEvent.TextDelta(token))
        }

        val promptTokens = MemoryBudgetGuard.estimateTokens(request.messages, request.systemPrompt)
        val completionTokens = maxOf(1, MemoryBudgetGuard.estimateTokens(replyTokens.joinToString("")))
        val stats = mutex.withLock {
            val s = GenerationStats(
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                cachedTokens = maxOf(0, promptTokens / 2),
                tokensPerSecond = 28.5,
                promptEvalTokensPerSecond = 140.0,
                timeToFirstTokenMs = 180.0,
                totalDurationMs = 950.0,
                backendDevice = currentBackendDevice,
                activeKVFormat = currentKVFormat,
            )
            lastTokensPerSecond = s.tokensPerSecond
            lastPromptTokens = s.promptTokens
            lastCachedTokens = s.cachedTokens
            s
        }
        emit(LLMStreamEvent.Completed(stats))
    }

    override suspend fun cancelActiveGeneration() = mutex.withLock {
        activeGenerationCancelled = true
        generationCancelledCount += 1
    }

    override suspend fun clearKVCache(conversationID: String) {
        mutex.withLock {
            clearedConversationKVCaches.add(conversationID)
        }
    }

    override suspend fun clearAllAutoKVCaches() = mutex.withLock {
        autoKVCacheClearCount += 1
        simulatedKVCacheBytes = 0L
    }

    // STTRuntime

    override suspend fun loadedSTTModelID(): String? = mutex.withLock { currentSTTModelID }
    override suspend fun lastBackendLabel(): String? = mutex.withLock { lastSTTBackend }

    override suspend fun loadSTTModel(model: ModelDescriptor) = mutex.withLock {
        simulatedFailureError?.let { throw it }
        if (installed[model.id] == null) throw SalkRuntimeError.ModelNotInstalled(model.id)
        workerRunning = true
        currentSTTModelID = model.id
        lastSTTBackend = "GGML (Mock)"
    }

    override suspend fun unloadSTTModel() = mutex.withLock {
        currentSTTModelID = null
    }

    override suspend fun transcribe(pcm16kMonoInt16: ByteArray, language: String): STTTranscriptionResult =
        mutex.withLock {
            simulatedFailureError?.let { throw it }
            lastSTTBackend = "GGML (Mock)"
            STTTranscriptionResult(
                text = scriptedTranscript,
                language = language,
                durationMs = 180.0,
                backendLabel = "GGML (Mock)",
            )
        }

    override suspend fun startStreamingSession(
        language: String,
        endOfTurnSilenceMs: Int,
    ): STTStreamingSession = mutex.withLock {
        simulatedFailureError?.let { throw it }
        MockSTTStreamingSession(transcript = scriptedTranscript)
    }

    // TTSRuntime

    override suspend fun loadedTTSModelID(): String? = mutex.withLock { currentTTSModelID }

    override suspend fun loadTTSModel(model: ModelDescriptor, voice: SupertonicVoice) = mutex.withLock {
        simulatedFailureError?.let { throw it }
        if (installed[model.id] == null) throw SalkRuntimeError.ModelNotInstalled(model.id)
        workerRunning = true
        currentTTSModelID = model.id
    }

    override suspend fun unloadTTSModel() = mutex.withLock {
        currentTTSModelID = null
    }

    override suspend fun synthesize(text: String, voice: SupertonicVoice, speed: Double): TTSAudioChunk {
        mutex.withLock { simulatedFailureError?.let { throw it } }
        val samples = FloatArray(1600) { idx -> (sin(idx * 0.06) * 0.2).toFloat() }
        return TTSAudioChunk(samples = samples, sampleRate = 24_000, channels = 1, isFinal = true)
    }

    override suspend fun startStreamingSession(
        voice: SupertonicVoice,
        speed: Double,
        accumulateSentences: Boolean,
    ): TTSStreamingSession = mutex.withLock {
        simulatedFailureError?.let { throw it }
        MockTTSStreamingSession()
    }

    // ModelDownloadRuntime

    override suspend fun installedModels(): Map<String, InstalledModelRecord> = mutex.withLock {
        installed.toMap()
    }

    override suspend fun isInstalled(modelID: String): Boolean = mutex.withLock {
        installed.containsKey(modelID)
    }

    override fun download(model: ModelDescriptor): Flow<ModelDownloadProgress> = flow {
        val failure = mutex.withLock {
            pausedDownloadIDs.remove(model.id)
            cancelledDownloadIDs.remove(model.id)
            simulatedFailureError
        }
        if (failure != null) throw failure

        val room = MemoryBudgetGuard.assessDiskSpace(model, simulatedFreeDiskBytes)
        if (!room.hasSufficientSpace) {
            throw SalkRuntimeError.InsufficientDiskSpace(room.requiredFreeBytes, room.availableFreeBytes)
        }

        val total = model.downloadSize
        val startBytes = mutex.withLock { partialDownloadedBytes[model.id] ?: 0L }
        val steps = maxOf(1, downloadSteps)
        val remaining = maxOf(0L, total - startBytes)

        for (step in 1..steps) {
            val stopped = mutex.withLock {
                model.id in pausedDownloadIDs || model.id in cancelledDownloadIDs
            }
            if (stopped) throw CancellationException("Download stopped")
            if (downloadStepDelayMs > 0L) delay(downloadStepDelayMs)
            val stoppedAfter = mutex.withLock {
                model.id in pausedDownloadIDs || model.id in cancelledDownloadIDs
            }
            if (stoppedAfter) throw CancellationException("Download stopped")

            val currentBytes = minOf(total, startBytes + (remaining * step) / steps)
            mutex.withLock { partialDownloadedBytes[model.id] = currentBytes }
            emit(
                ModelDownloadProgress(
                    modelID = model.id,
                    bytesDownloaded = currentBytes,
                    totalBytes = total,
                    fractionCompleted = currentBytes.toDouble() / maxOf(1L, total).toDouble(),
                    bytesPerSecond = 25_000_000.0,
                    isVerifying = false,
                ),
            )
        }

        emit(
            ModelDownloadProgress(
                modelID = model.id,
                bytesDownloaded = total,
                totalBytes = total,
                fractionCompleted = 1.0,
                bytesPerSecond = 0.0,
                isVerifying = true,
            ),
        )

        mutex.withLock {
            partialDownloadedBytes.remove(model.id)
            installed[model.id] = InstalledModelRecord(
                modelID = model.id,
                localPath = "/mock/models/${model.modelId}",
                installedSizeBytes = total,
                sha256Verified = true,
            )
        }
    }

    override suspend fun pauseDownload(modelID: String) {
        mutex.withLock {
            pausedDownloadIDs.add(modelID)
        }
    }

    override suspend fun cancelDownload(modelID: String, clearPartialData: Boolean) = mutex.withLock {
        cancelledDownloadIDs.add(modelID)
        if (clearPartialData) partialDownloadedBytes.remove(modelID)
    }

    override suspend fun deleteModel(model: ModelDescriptor) = mutex.withLock {
        simulatedFailureError?.let { throw it }
        installed.remove(model.id)
        partialDownloadedBytes.remove(model.id)
        if (currentChatModelID == model.id) currentChatModelID = null
        if (currentSTTModelID == model.id) currentSTTModelID = null
        if (currentTTSModelID == model.id) currentTTSModelID = null
    }

    override suspend fun clearCaches() = mutex.withLock {
        simulatedFailureError?.let { throw it }
        simulatedKVCacheBytes = 0L
        autoKVCacheClearCount += 1
    }

    override suspend fun storageSummary(): StorageSummary = mutex.withLock {
        val perModel = installed.mapValues { it.value.installedSizeBytes }
        StorageSummary(
            modelsBytes = perModel.values.sum(),
            kvCacheBytes = simulatedKVCacheBytes,
            freeDiskBytes = simulatedFreeDiskBytes,
            perModelBytes = perModel,
        )
    }

    // AudioPipeline

    override suspend fun requestMicrophonePermission(): Boolean = simulatedMicrophoneGranted
    override fun hasMicrophonePermission(): Boolean = simulatedMicrophoneGranted

    override suspend fun startCapture(): Flow<AudioCaptureChunk> {
        if (!simulatedMicrophoneGranted) throw SalkRuntimeError.AudioPermissionDenied
        val channel = Channel<AudioCaptureChunk>(Channel.UNLIMITED)
        mutex.withLock {
            activeCaptureChannel?.close()
            activeCaptureChannel = channel
        }
        val dummyPcm = ByteArray(640) { (it % 127).toByte() }
        channel.trySend(AudioCaptureChunk(dummyPcm, rmsLevel = 0.45f, timestampSeconds = 0.02))
        return channel.receiveAsFlow()
    }

    override suspend fun stopCapture() = mutex.withLock {
        activeCaptureChannel?.close()
        activeCaptureChannel = null
    }

    override suspend fun enqueuePlayback(chunk: TTSAudioChunk) {
        if (mutex.withLock { speakerMuted }) return
        mutex.withLock { playbackChunksReceived += 1 }
    }

    override suspend fun waitForPlaybackCompletion() {
        if (playbackDelayMs > 0L) delay(playbackDelayMs)
    }

    override suspend fun stopPlaybackImmediately() = mutex.withLock {
        playbackStopCount += 1
    }

    override suspend fun setSpeakerMuted(muted: Boolean) = mutex.withLock {
        speakerMuted = muted
    }

    override suspend fun isSpeakerMuted(): Boolean = mutex.withLock { speakerMuted }

    override suspend fun deactivateSession() = mutex.withLock {
        sessionDeactivatedCount += 1
    }
}
