package com.binarybears.salk.runtime

import android.util.Log
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.protocols.STTStreamEvent
import com.binarybears.salk.core.protocols.STTStreamingSession
import com.binarybears.salk.core.protocols.STTRuntime
import com.binarybears.salk.core.protocols.STTTranscriptionResult
import com.binarybears.salk.core.protocols.SalkRuntimeError
import io.tether.qvac.sdk.QvacDataInput
import io.tether.qvac.sdk.generated.schema.LoadModelRequest
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequest
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestParakeetTranscription
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestParakeetTranscriptionModelConfig
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestParakeetTranscriptionModelFitPolicy
import io.tether.qvac.sdk.generated.schema.TranscribeStreamRequest
import io.tether.qvac.sdk.generated.schema.TranscribeStreamRequestParakeetStreamingConfig
import io.tether.qvac.sdk.models
import io.tether.qvac.sdk.qvacRequestId
import io.tether.qvac.sdk.speech
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * On-device Speech-to-Text service backed by QVAC `parakeet-transcription` on Android arm64-v8a.
 * Supports both single-shot WAV dictation and duplex VAD streaming transcription.
 */
class QvacSTTService(
    private val runtimeManager: QvacRuntimeManager,
    private val modelStore: QvacModelStore,
    private val tempDir: File,
) : STTRuntime {

    private val mutex = Mutex()
    private var loadedCatalogModelID: String? = null
    private var loadedRuntimeModelID: String? = null
    private var lastBackend: String? = null

    suspend fun resetLoadedState() = mutex.withLock {
        loadedCatalogModelID = null
        loadedRuntimeModelID = null
    }

    override suspend fun loadedSTTModelID(): String? = mutex.withLock { loadedCatalogModelID }
    override suspend fun lastBackendLabel(): String? = mutex.withLock { lastBackend }

    override suspend fun loadSTTModel(model: ModelDescriptor) {
        if (!modelStore.isInstalled(model.id)) {
            throw SalkRuntimeError.ModelNotInstalled(model.id)
        }
        mutex.withLock {
            if (loadedCatalogModelID == model.id && loadedRuntimeModelID != null) return
        }
        if (mutex.withLock { loadedRuntimeModelID != null }) {
            unloadSTTModel()
        }

        val client = runtimeManager.ensureClient()
        // 4 CPU threads is fast, deterministic, and avoids mobile GPU shader quirks on Parakeet.
        val threads = minOf(4, maxOf(2, Runtime.getRuntime().availableProcessors() / 2)).toLong()
        val config = LoadModelSrcRequestParakeetTranscriptionModelConfig(
            threads = threads,
            useGpu = false,
            sampleRate = 16_000L,
            channels = 1L,
            streaming = true,
            streamingChunkMs = 640L,
            streamingEmitPartials = true,
            streamingEnergyVad = true,
            language = model.defaultLanguage ?: "en",
        )
        val loadRequest = LoadModelRequest.LoadModelSrcRequest(
            LoadModelSrcRequest.ParakeetTranscription(
                LoadModelSrcRequestParakeetTranscription(
                    modelSrc = model.src,
                    modelName = model.qvacConstantName,
                    sha256Checksum = model.sha256Checksum.ifEmpty { null },
                    requireSecureTransport = true,
                    modelFitPolicy = LoadModelSrcRequestParakeetTranscriptionModelFitPolicy.LOG,
                    modelConfig = config,
                ),
            ),
        )

        try {
            val response = client.models.load(loadRequest)
            if (!response.success || response.modelId.isNullOrEmpty()) {
                throw SalkRuntimeError.ModelLoadFailed(
                    modelID = model.id,
                    reason = response.error ?: "Worker returned empty STT modelId",
                )
            }
            mutex.withLock {
                loadedCatalogModelID = model.id
                loadedRuntimeModelID = response.modelId
                lastBackend = "GGML CPU ($threads threads)"
            }
            Log.i(TAG, "Loaded STT model=${model.id} backend=GGML CPU ($threads threads)")
            runtimeManager.recordError(null)
        } catch (error: Throwable) {
            Log.w(TAG, "Failed to load STT model=${model.id}: ${error.message}")
            val mapped = QvacErrorMapper.map(error, QvacOperationContext.ModelLoad(model.id))
            runtimeManager.recordError(mapped.message)
            throw mapped
        }
    }

    override suspend fun unloadSTTModel() {
        val runtimeModelID = mutex.withLock {
            val id = loadedRuntimeModelID
            loadedCatalogModelID = null
            loadedRuntimeModelID = null
            id
        } ?: return

        val client = runtimeManager.currentClientIfRunning()
        if (client != null) {
            runCatching { client.models.unload(runtimeModelID) }
        }
    }

    override suspend fun transcribe(pcm16kMonoInt16: ByteArray, language: String): STTTranscriptionResult {
        if (pcm16kMonoInt16.isEmpty()) {
            return STTTranscriptionResult(
                text = "",
                language = language,
                durationMs = 0.0,
                backendLabel = mutex.withLock { lastBackend } ?: "GGML CPU",
            )
        }

        val runtimeModelID = ensureLoadedRuntimeModelID()
        val client = runtimeManager.ensureClient()
        tempDir.mkdirs()
        val tempWav = File(tempDir, "salk-stt-${UUID.randomUUID()}.wav")
        try {
            tempWav.writeBytes(encodeWav(pcm16kMonoInt16, sampleRate = 16_000, channels = 1))
            val startNano = System.nanoTime()
            val response = client.speech.transcribe(
                modelId = runtimeModelID,
                audio = QvacDataInput.FilePath(tempWav.absolutePath),
                prompt = null,
                metadata = false,
            )
            val elapsedMs = (System.nanoTime() - startNano) / 1_000_000.0
            val backend = mutex.withLock { lastBackend } ?: "GGML CPU"
            return STTTranscriptionResult(
                text = response.text.trim(),
                language = language,
                durationMs = elapsedMs,
                backendLabel = backend,
            )
        } catch (error: Throwable) {
            val mapped = QvacErrorMapper.map(error, QvacOperationContext.Transcription)
            runtimeManager.recordError(mapped.message)
            throw mapped
        } finally {
            runCatching { tempWav.delete() }
        }
    }

    override suspend fun startStreamingSession(
        language: String,
        endOfTurnSilenceMs: Int,
    ): STTStreamingSession {
        val runtimeModelID = ensureLoadedRuntimeModelID()
        val client = runtimeManager.ensureClient()
        val requestId = qvacRequestId()
        val backend = mutex.withLock { lastBackend } ?: "GGML CPU"

        val request = TranscribeStreamRequest(
            modelId = runtimeModelID,
            prompt = null,
            metadata = false,
            emitVadEvents = true,
            endOfTurnSilenceMs = endOfTurnSilenceMs.toLong(),
            parakeetStreamingConfig = TranscribeStreamRequestParakeetStreamingConfig(
                chunkMs = 640L,
                emitPartials = true,
                emitEnergyVad = true,
            ),
            requestId = requestId,
        )

        Log.i(TAG, "Starting streaming STT session endOfTurnSilenceMs=$endOfTurnSilenceMs")
        return QvacSTTStreamingSession(
            request = request,
            requestId = requestId,
            client = client,
            runtimeManager = runtimeManager,
            language = language,
            backendLabel = backend,
            fallbackTranscribe = { pcm, lang -> transcribe(pcm, lang) },
        )
    }

    private suspend fun ensureLoadedRuntimeModelID(): String {
        mutex.withLock { loadedRuntimeModelID }?.let { return it }
        val defaultModel = ModelCatalog.defaultSTTModel
        loadSTTModel(defaultModel)
        return mutex.withLock { loadedRuntimeModelID }
            ?: throw SalkRuntimeError.ModelNotInstalled(defaultModel.id)
    }

    companion object {
        internal const val TAG = "SalkSTT"

        /** Wraps raw 16 kHz mono signed 16-bit little-endian PCM into a standard 44-byte RIFF WAVE container. */
        internal fun encodeWav(pcm16kMonoInt16: ByteArray, sampleRate: Int, channels: Int): ByteArray {
            val bitsPerSample = 16
            val byteRate = sampleRate * channels * (bitsPerSample / 8)
            val blockAlign = channels * (bitsPerSample / 8)
            val dataSize = pcm16kMonoInt16.size
            val chunkSize = 36 + dataSize

            val out = ByteArrayOutputStream(44 + dataSize)
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray(Charsets.US_ASCII))
            header.putInt(chunkSize)
            header.put("WAVE".toByteArray(Charsets.US_ASCII))
            header.put("fmt ".toByteArray(Charsets.US_ASCII))
            header.putInt(16)
            header.putShort(1) // PCM
            header.putShort(channels.toShort())
            header.putInt(sampleRate)
            header.putInt(byteRate)
            header.putShort(blockAlign.toShort())
            header.putShort(bitsPerSample.toShort())
            header.put("data".toByteArray(Charsets.US_ASCII))
            header.putInt(dataSize)
            out.write(header.array())
            out.write(pcm16kMonoInt16)
            return out.toByteArray()
        }
    }
}

private class QvacSTTStreamingSession(
    request: TranscribeStreamRequest,
    private val requestId: String,
    client: io.tether.qvac.sdk.QvacClient,
    private val runtimeManager: QvacRuntimeManager,
    private val language: String,
    private val backendLabel: String,
    private val fallbackTranscribe: suspend (ByteArray, String) -> STTTranscriptionResult,
) : STTStreamingSession {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val audioInput = Channel<ByteArray>(capacity = 128)
    private val eventOutput = Channel<STTStreamEvent>(capacity = Channel.UNLIMITED)
    private val pcmLock = Any()
    private val capturedPcm = ByteArrayOutputStream(32_768)

    private val stateLock = Any()
    private val finalEmitted = AtomicBoolean(false)
    private val speechStartedEmitted = AtomicBoolean(false)
    private val speechEndedEmitted = AtomicBoolean(false)

    private val sessionStartNano = System.nanoTime()
    @Volatile private var finishRequestedNano: Long = 0L
    @Volatile private var peakRms: Double = 0.0
    @Volatile private var noiseFloorRms: Double = INITIAL_NOISE_FLOOR_RMS
    @Volatile private var consecutiveSpeechFrames: Int = 0
    @Volatile private var sawSpeech: Boolean = false
    @Volatile private var isUserCurrentlySpeaking: Boolean = false
    @Volatile private var lastSpeechActivityMs: Long = 0L
    @Volatile private var latestTranscript: String = ""
    @Volatile private var parakeetEndOfTurnSeen: Boolean = false
    @Volatile private var audioFinished: Boolean = false
    @Volatile private var finalizingByTimeout: Boolean = false

    private val openClauseSilenceMs = maxOf(650L, request.endOfTurnSilenceMs ?: DEFAULT_OPEN_CLAUSE_SILENCE_MS)
    private val terminalSilenceMs = minOf(TERMINAL_PUNCTUATION_SILENCE_MS, openClauseSilenceMs)

    private val pumpJob: Job
    private var silenceWatchdogJob: Job? = null
    private var finalizeTimeoutJob: Job? = null

    override val events: Flow<STTStreamEvent> = eventOutput.receiveAsFlow()

    init {
        pumpJob = scope.launch {
            var lastVadSpeaking = false

            try {
                client.speech.transcribeStream(request, audioInput.consumeAsFlow()).collect { frame ->
                    frame.error?.let { throw SalkRuntimeError.TranscriptionFailed(it) }

                    frame.vad?.let { vad ->
                        // Edge-trigger on false -> true so a stuck energy VAD never freezes the silence watchdog.
                        if (vad.speaking && !lastVadSpeaking) {
                            markSpeechActivity(fromMicRms = false)
                        }
                        lastVadSpeaking = vad.speaking
                    }

                    if (frame.endOfTurn != null) {
                        parakeetEndOfTurnSeen = true
                        if (latestTranscript.isNotBlank() && !isUserCurrentlySpeaking) {
                            val silentMs = elapsedSilenceMs()
                            if (silentMs >= terminalSilenceMs) {
                                triggerSpeechEnded(reason = "parakeet_eot", silentMs = silentMs)
                            } else {
                                ensureSilenceWatchdogRunning()
                            }
                        }
                    }

                    val seg = frame.segment
                    if (seg != null) {
                        val trimmed = seg.text.trim()
                        if (trimmed.isNotEmpty()) {
                            val updated = synchronized(stateLock) {
                                val next = if (seg.append && latestTranscript.isNotEmpty()) {
                                    "$latestTranscript $trimmed"
                                } else {
                                    trimmed
                                }
                                val changed = next != latestTranscript
                                latestTranscript = next
                                next to changed
                            }
                            if (updated.second) {
                                sawSpeech = true
                                if (lastSpeechActivityMs == 0L) {
                                    lastSpeechActivityMs = nowMs()
                                }
                                ensureSilenceWatchdogRunning()
                            }
                            eventOutput.trySend(STTStreamEvent.Partial(updated.first))
                        }
                    } else {
                        val text = frame.text?.trim().orEmpty()
                        if (text.isNotEmpty()) {
                            val updated = synchronized(stateLock) {
                                val next = when {
                                    latestTranscript.isEmpty() -> text
                                    text.startsWith(latestTranscript) -> text
                                    else -> "$latestTranscript $text"
                                }
                                val changed = next != latestTranscript
                                latestTranscript = next
                                next to changed
                            }
                            if (updated.second) {
                                sawSpeech = true
                                if (lastSpeechActivityMs == 0L) {
                                    lastSpeechActivityMs = nowMs()
                                }
                                ensureSilenceWatchdogRunning()
                            }
                            eventOutput.trySend(STTStreamEvent.Partial(updated.first))
                        }
                    }
                }

                finalizeTimeoutJob?.cancel()
                silenceWatchdogJob?.cancel()

                var finalText = latestTranscript.trim()
                var usedFallback = false
                if (finalText.isEmpty()) {
                    val recovered = tryFallbackWavTranscribe("empty_stream")
                    if (recovered.isNotEmpty()) {
                        finalText = recovered
                        usedFallback = true
                    }
                }
                emitFinalAndClose(finalText, usedFallback = usedFallback, timedOut = false)
            } catch (_: CancellationException) {
                silenceWatchdogJob?.cancel()
                if (!finalizingByTimeout) {
                    finalizeTimeoutJob?.cancel()
                    if (!finalEmitted.get()) {
                        eventOutput.close()
                    }
                }
            } catch (error: Throwable) {
                finalizeTimeoutJob?.cancel()
                silenceWatchdogJob?.cancel()
                Log.w(QvacSTTService.TAG, "Streaming transcription failed: ${error.message}")
                val mapped = QvacErrorMapper.map(error, QvacOperationContext.Transcription)
                if (mapped is SalkRuntimeError.Cancelled) {
                    if (!finalEmitted.get()) eventOutput.close()
                } else {
                    val recovered = latestTranscript.trim().ifEmpty {
                        tryFallbackWavTranscribe("stream_error")
                    }
                    if (recovered.isNotEmpty()) {
                        emitFinalAndClose(recovered, usedFallback = true, timedOut = false)
                    } else if (finalEmitted.compareAndSet(false, true)) {
                        eventOutput.close(mapped)
                    }
                }
            }
        }
    }

    override suspend fun sendAudioChunk(pcm16kMonoInt16: ByteArray) {
        if (pcm16kMonoInt16.isEmpty() || audioFinished) return
        synchronized(pcmLock) {
            if (capturedPcm.size() + pcm16kMonoInt16.size <= MAX_FALLBACK_PCM_BYTES) {
                capturedPcm.write(pcm16kMonoInt16)
            }
        }
        val chunkRms = estimatePcm16Rms(pcm16kMonoInt16)
        if (chunkRms > peakRms) peakRms = chunkRms

        val speechThreshold = maxOf(MIN_SPEECH_RMS, noiseFloorRms * NOISE_FLOOR_MULTIPLIER + SPEECH_RMS_MARGIN)
        if (chunkRms >= speechThreshold) {
            consecutiveSpeechFrames += 1
            if (consecutiveSpeechFrames >= SPEECH_CONFIRM_FRAMES) {
                markSpeechActivity(fromMicRms = true)
            }
        } else {
            consecutiveSpeechFrames = 0
            // Slowly adapt ambient noise floor during quiet frames.
            noiseFloorRms = (noiseFloorRms * 0.92 + chunkRms * 0.08).coerceIn(0.003, 0.045)
            if (isUserCurrentlySpeaking) {
                isUserCurrentlySpeaking = false
            }
            if (sawSpeech && !speechEndedEmitted.get() && !audioFinished) {
                ensureSilenceWatchdogRunning()
            }
        }

        runCatching { audioInput.send(pcm16kMonoInt16) }
    }

    override suspend fun finishAudio() {
        if (audioFinished) return
        audioFinished = true
        finishRequestedNano = System.nanoTime()
        silenceWatchdogJob?.cancel()
        audioInput.close()

        // Guard against a stalled streaming EOF: recover fast within 1.5s via accumulated text or WAV fallback.
        finalizeTimeoutJob?.cancel()
        finalizeTimeoutJob = scope.launch {
            delay(FINALIZE_STALL_TIMEOUT_MS)
            if (finalEmitted.get()) return@launch
            finalizingByTimeout = true
            Log.w(
                QvacSTTService.TAG,
                "Streaming STT finalize stalled >${FINALIZE_STALL_TIMEOUT_MS}ms; recovering via fallback",
            )
            pumpJob.cancel()
            runCatching { runtimeManager.cancel(requestId = requestId, clearCache = false) }
            val accumulated = latestTranscript.trim()
            val recovered = accumulated.ifEmpty { tryFallbackWavTranscribe("finalize_timeout") }
            emitFinalAndClose(
                text = recovered,
                usedFallback = accumulated.isEmpty() && recovered.isNotEmpty(),
                timedOut = true,
            )
        }
    }

    override suspend fun cancel() {
        audioFinished = true
        finalizeTimeoutJob?.cancel()
        silenceWatchdogJob?.cancel()
        audioInput.close()
        pumpJob.cancel()
        if (finalEmitted.compareAndSet(false, true)) {
            eventOutput.close()
        }
        runCatching { runtimeManager.cancel(requestId = requestId, clearCache = false) }
    }

    private fun markSpeechActivity(fromMicRms: Boolean) {
        sawSpeech = true
        lastSpeechActivityMs = nowMs()
        if (fromMicRms) {
            isUserCurrentlySpeaking = true
        }
        if (speechStartedEmitted.compareAndSet(false, true)) {
            eventOutput.trySend(STTStreamEvent.SpeechStarted)
        }
        ensureSilenceWatchdogRunning()
    }

    private fun ensureSilenceWatchdogRunning() {
        synchronized(stateLock) {
            if (speechEndedEmitted.get() || audioFinished) return
            if (silenceWatchdogJob?.isActive == true) return
            silenceWatchdogJob = scope.launch {
                while (isActive && !speechEndedEmitted.get() && !audioFinished) {
                    delay(WATCHDOG_POLL_MS)
                    if (!sawSpeech || isUserCurrentlySpeaking || speechEndedEmitted.get() || audioFinished) {
                        continue
                    }
                    val silentMs = elapsedSilenceMs()
                    val trimmed = latestTranscript.trim()
                    val hasTerminal = trimmed.isNotEmpty() && trimmed.last() in TERMINAL_PUNCTUATION
                    val targetMs = if (hasTerminal || (parakeetEndOfTurnSeen && trimmed.isNotEmpty())) {
                        terminalSilenceMs
                    } else {
                        openClauseSilenceMs
                    }
                    if (silentMs >= targetMs) {
                        val reason = when {
                            hasTerminal -> "terminal_punctuation"
                            parakeetEndOfTurnSeen && trimmed.isNotEmpty() -> "parakeet_eot"
                            trimmed.isNotEmpty() -> "open_clause_silence"
                            else -> "rms_silence"
                        }
                        triggerSpeechEnded(reason = reason, silentMs = silentMs)
                        break
                    }
                }
            }
        }
    }

    private fun triggerSpeechEnded(reason: String, silentMs: Long) {
        if (!speechEndedEmitted.compareAndSet(false, true)) return
        Log.i(
            QvacSTTService.TAG,
            "Auto SpeechEnded reason=$reason silentMs=$silentMs partialChars=${latestTranscript.trim().length} noiseFloor=${"%.4f".format(noiseFloorRms)}",
        )
        eventOutput.trySend(STTStreamEvent.SpeechEnded)
    }

    private fun elapsedSilenceMs(): Long {
        val last = lastSpeechActivityMs
        if (last <= 0L) return 0L
        return (nowMs() - last).coerceAtLeast(0L)
    }

    private suspend fun tryFallbackWavTranscribe(reason: String): String {
        val rawPcm = synchronized(pcmLock) { capturedPcm.toByteArray() }
        // Require at least ~0.25s of 16kHz 16-bit mono PCM (8000 bytes) with audible energy.
        if (rawPcm.size < 8_000 || peakRms < 0.012) return ""
        Log.i(
            QvacSTTService.TAG,
            "Attempting WAV fallback reason=$reason bytes=${rawPcm.size}",
        )
        return runCatching {
            fallbackTranscribe(rawPcm, language).text.trim()
        }.onFailure { err ->
            Log.w(QvacSTTService.TAG, "WAV fallback transcription failed: ${err.message}")
        }.getOrDefault("")
    }

    private fun emitFinalAndClose(text: String, usedFallback: Boolean, timedOut: Boolean) {
        if (!finalEmitted.compareAndSet(false, true)) return
        val nowNano = System.nanoTime()
        val totalMs = (nowNano - sessionStartNano) / 1_000_000.0
        val finalizeMs = if (finishRequestedNano > 0L) {
            (nowNano - finishRequestedNano) / 1_000_000L
        } else {
            0L
        }
        Log.i(
            QvacSTTService.TAG,
            "Streaming STT final chars=${text.length} finalizeMs=$finalizeMs totalMs=${totalMs.toInt()} fallback=$usedFallback timedOut=$timedOut",
        )
        eventOutput.trySend(
            STTStreamEvent.Final(
                STTTranscriptionResult(
                    text = text,
                    language = language,
                    durationMs = totalMs,
                    backendLabel = backendLabel,
                ),
            ),
        )
        eventOutput.close()
    }

    companion object {
        // 45 seconds of 16 kHz mono 16-bit PCM (~1.44 MB) for safe single-shot fallback
        private const val MAX_FALLBACK_PCM_BYTES = 16_000 * 2 * 45
        private const val INITIAL_NOISE_FLOOR_RMS = 0.008
        private const val MIN_SPEECH_RMS = 0.018
        private const val NOISE_FLOOR_MULTIPLIER = 2.6
        private const val SPEECH_RMS_MARGIN = 0.006
        private const val SPEECH_CONFIRM_FRAMES = 2
        private const val WATCHDOG_POLL_MS = 100L
        private const val TERMINAL_PUNCTUATION_SILENCE_MS = 600L
        private const val DEFAULT_OPEN_CLAUSE_SILENCE_MS = 1_150L
        private const val FINALIZE_STALL_TIMEOUT_MS = 1_500L
        private val TERMINAL_PUNCTUATION = charArrayOf('.', '?', '!')

        private fun nowMs(): Long = System.nanoTime() / 1_000_000L

        private fun estimatePcm16Rms(bytes: ByteArray): Double {
            val sampleCount = bytes.size / 2
            if (sampleCount == 0) return 0.0
            var sumSq = 0.0
            var i = 0
            while (i + 1 < bytes.size) {
                val lo = bytes[i].toInt() and 0xFF
                val hi = bytes[i + 1].toInt()
                val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
                sumSq += sample * sample
                i += 2
            }
            return kotlin.math.sqrt(sumSq / sampleCount.toDouble())
        }
    }
}
