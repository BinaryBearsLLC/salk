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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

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
    language: String,
    backendLabel: String,
    private val fallbackTranscribe: suspend (ByteArray, String) -> STTTranscriptionResult,
) : STTStreamingSession {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val audioInput = Channel<ByteArray>(capacity = 128)
    private val eventOutput = Channel<STTStreamEvent>(capacity = Channel.UNLIMITED)
    private val pcmLock = Any()
    private val capturedPcm = ByteArrayOutputStream(32_768)
    @Volatile private var peakRms: Double = 0.0
    private val pumpJob: Job
    private var silenceDebounceJob: Job? = null

    override val events: Flow<STTStreamEvent> = eventOutput.receiveAsFlow()

    init {
        val startNano = System.nanoTime()
        val endOfTurnDelayMs = maxOf(1_200L, request.endOfTurnSilenceMs ?: 1_600L)
        pumpJob = scope.launch {
            var accumulatedText = ""
            var isSpeaking = false
            var speechEndedEmitted = false

            fun scheduleSilenceEndOfTurn() {
                if (speechEndedEmitted || accumulatedText.isBlank()) return
                silenceDebounceJob?.cancel()
                silenceDebounceJob = scope.launch {
                    delay(endOfTurnDelayMs)
                    if (!isSpeaking && !speechEndedEmitted && accumulatedText.isNotBlank()) {
                        speechEndedEmitted = true
                        Log.i(QvacSTTService.TAG, "Silence debounce triggered SpeechEnded chars=${accumulatedText.length}")
                        eventOutput.trySend(STTStreamEvent.SpeechEnded)
                    }
                }
            }

            suspend fun tryFallbackWavTranscribe(): String {
                val rawPcm = synchronized(pcmLock) { capturedPcm.toByteArray() }
                // Require at least ~0.25s of 16kHz 16-bit mono PCM (8000 bytes) with audible energy.
                if (rawPcm.size < 8_000 || peakRms < 0.012) return ""
                Log.i(
                    QvacSTTService.TAG,
                    "Streaming STT produced empty text; attempting WAV fallback bytes=${rawPcm.size}",
                )
                return runCatching {
                    fallbackTranscribe(rawPcm, language).text.trim()
                }.onFailure { err ->
                    Log.w(QvacSTTService.TAG, "WAV fallback transcription failed: ${err.message}")
                }.getOrDefault("")
            }

            try {
                client.speech.transcribeStream(request, audioInput.consumeAsFlow()).collect { frame ->
                    frame.error?.let { throw SalkRuntimeError.TranscriptionFailed(it) }

                    frame.vad?.let { vad ->
                        if (vad.speaking) {
                            silenceDebounceJob?.cancel()
                            silenceDebounceJob = null
                            if (!isSpeaking) {
                                isSpeaking = true
                                eventOutput.trySend(STTStreamEvent.SpeechStarted)
                            }
                        } else if (isSpeaking) {
                            // Wait for QVAC's endOfTurn signal or a sustained silence window.
                            isSpeaking = false
                            scheduleSilenceEndOfTurn()
                        }
                    }

                    if (frame.endOfTurn != null && !speechEndedEmitted && accumulatedText.isNotBlank()) {
                        silenceDebounceJob?.cancel()
                        silenceDebounceJob = null
                        isSpeaking = false
                        speechEndedEmitted = true
                        Log.i(QvacSTTService.TAG, "VAD endOfTurn triggered SpeechEnded chars=${accumulatedText.length}")
                        eventOutput.trySend(STTStreamEvent.SpeechEnded)
                    }

                    val seg = frame.segment
                    if (seg != null) {
                        val trimmed = seg.text.trim()
                        if (trimmed.isNotEmpty()) {
                            silenceDebounceJob?.cancel()
                            silenceDebounceJob = null
                            accumulatedText = if (seg.append && accumulatedText.isNotEmpty()) {
                                "$accumulatedText $trimmed"
                            } else {
                                trimmed
                            }
                            eventOutput.trySend(STTStreamEvent.Partial(accumulatedText))
                            if (!isSpeaking) scheduleSilenceEndOfTurn()
                        }
                    } else {
                        val text = frame.text?.trim().orEmpty()
                        if (text.isNotEmpty()) {
                            silenceDebounceJob?.cancel()
                            silenceDebounceJob = null
                            accumulatedText = when {
                                accumulatedText.isEmpty() -> text
                                text.startsWith(accumulatedText) -> text
                                else -> "$accumulatedText $text"
                            }
                            eventOutput.trySend(STTStreamEvent.Partial(accumulatedText))
                            if (!isSpeaking) scheduleSilenceEndOfTurn()
                        }
                    }
                }

                silenceDebounceJob?.cancel()
                var finalText = accumulatedText.trim()
                var usedFallback = false
                if (finalText.isEmpty()) {
                    val recovered = tryFallbackWavTranscribe()
                    if (recovered.isNotEmpty()) {
                        finalText = recovered
                        usedFallback = true
                    }
                }
                val durationMs = (System.nanoTime() - startNano) / 1_000_000.0
                Log.i(
                    QvacSTTService.TAG,
                    "Streaming STT finished chars=${finalText.length} durationMs=${durationMs.toInt()} fallback=$usedFallback",
                )
                eventOutput.trySend(
                    STTStreamEvent.Final(
                        STTTranscriptionResult(
                            text = finalText,
                            language = language,
                            durationMs = durationMs,
                            backendLabel = backendLabel,
                        ),
                    ),
                )
                eventOutput.close()
            } catch (_: CancellationException) {
                silenceDebounceJob?.cancel()
                eventOutput.close()
            } catch (error: Throwable) {
                silenceDebounceJob?.cancel()
                Log.w(QvacSTTService.TAG, "Streaming transcription failed: ${error.message}")
                val mapped = QvacErrorMapper.map(error, QvacOperationContext.Transcription)
                if (mapped is SalkRuntimeError.Cancelled) {
                    eventOutput.close()
                } else {
                    val recovered = tryFallbackWavTranscribe()
                    if (recovered.isNotEmpty()) {
                        val durationMs = (System.nanoTime() - startNano) / 1_000_000.0
                        Log.i(
                            QvacSTTService.TAG,
                            "Recovered transcript via WAV fallback chars=${recovered.length} durationMs=${durationMs.toInt()}",
                        )
                        eventOutput.trySend(
                            STTStreamEvent.Final(
                                STTTranscriptionResult(
                                    text = recovered,
                                    language = language,
                                    durationMs = durationMs,
                                    backendLabel = backendLabel,
                                ),
                            ),
                        )
                        eventOutput.close()
                    } else {
                        eventOutput.close(mapped)
                    }
                }
            }
        }
    }

    override suspend fun sendAudioChunk(pcm16kMonoInt16: ByteArray) {
        if (pcm16kMonoInt16.isEmpty()) return
        synchronized(pcmLock) {
            if (capturedPcm.size() + pcm16kMonoInt16.size <= MAX_FALLBACK_PCM_BYTES) {
                capturedPcm.write(pcm16kMonoInt16)
            }
        }
        val chunkRms = estimatePcm16Rms(pcm16kMonoInt16)
        if (chunkRms > peakRms) peakRms = chunkRms
        runCatching { audioInput.send(pcm16kMonoInt16) }
    }

    override suspend fun finishAudio() {
        silenceDebounceJob?.cancel()
        audioInput.close()
    }

    override suspend fun cancel() {
        silenceDebounceJob?.cancel()
        audioInput.close()
        pumpJob.cancel()
        eventOutput.close()
        runCatching { runtimeManager.cancel(requestId = requestId, clearCache = false) }
    }

    companion object {
        // 45 seconds of 16 kHz mono 16-bit PCM (~1.44 MB) for safe single-shot fallback
        private const val MAX_FALLBACK_PCM_BYTES = 16_000 * 2 * 45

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
