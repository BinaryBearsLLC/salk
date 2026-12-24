package com.binarybears.salk.runtime

import android.util.Base64
import android.util.Log
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.domain.SupertonicVoice
import com.binarybears.salk.core.protocols.SalkRuntimeError
import com.binarybears.salk.core.protocols.TTSAudioChunk
import com.binarybears.salk.core.protocols.TTSRuntime
import com.binarybears.salk.core.protocols.TTSStreamingSession
import io.tether.qvac.sdk.generated.schema.LoadModelRequest
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequest
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestTtsGgml
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestTtsGgmlModelConfig
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestTtsGgmlModelConfigSupertonic
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestTtsGgmlModelConfigSupertonicLanguage
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestTtsGgmlModelFitPolicy
import io.tether.qvac.sdk.generated.schema.TextToSpeechRequest
import io.tether.qvac.sdk.generated.schema.TextToSpeechResponseStopReason
import io.tether.qvac.sdk.generated.schema.TextToSpeechStreamRequest
import io.tether.qvac.sdk.generated.schema.TextToSpeechStreamRequestSentenceDelimiterPreset
import io.tether.qvac.sdk.models
import io.tether.qvac.sdk.qvacRequestId
import io.tether.qvac.sdk.speech
import io.tether.qvac.sdk.textToSpeech
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

/**
 * On-device Text-to-Speech service backed by QVAC `tts-ggml` (Supertonic 3).
 *
 * Uses `client.textToSpeech(...)` and `client.speech.synthesizeStream(...)` directly so dynamic
 * model sample rates (e.g. 24 kHz / 44.1 kHz) are preserved accurately for playback.
 *
 * In QVAC SDK `0.28.0`, Supertonic 3 configures `voice` and `ttsSpeed` in `modelConfig` at load
 * time and rejects per-request `voice` / `pace` fields on `textToSpeech` / `textToSpeechStream`.
 */
class QvacTTSService(
    private val runtimeManager: QvacRuntimeManager,
    private val modelStore: QvacModelStore,
) : TTSRuntime {

    private val mutex = Mutex()
    private var loadedCatalogModelID: String? = null
    private var loadedRuntimeModelID: String? = null
    private var loadedVoice: SupertonicVoice = SupertonicVoice.F1
    private var loadedSpeed: Double = 1.0

    suspend fun resetLoadedState() = mutex.withLock {
        loadedCatalogModelID = null
        loadedRuntimeModelID = null
    }

    override suspend fun loadedTTSModelID(): String? = mutex.withLock { loadedCatalogModelID }

    override suspend fun loadTTSModel(model: ModelDescriptor, voice: SupertonicVoice) {
        val currentSpeed = mutex.withLock { loadedSpeed }
        loadTTSModelWithSpeed(model = model, voice = voice, speed = currentSpeed)
    }

    private suspend fun loadTTSModelWithSpeed(
        model: ModelDescriptor,
        voice: SupertonicVoice,
        speed: Double,
    ) {
        val clampedSpeed = speed.coerceIn(0.75, 1.40)
        if (!modelStore.isInstalled(model.id)) {
            throw SalkRuntimeError.ModelNotInstalled(model.id)
        }
        mutex.withLock {
            if (loadedCatalogModelID == model.id &&
                loadedRuntimeModelID != null &&
                loadedVoice == voice &&
                abs(loadedSpeed - clampedSpeed) < 0.01
            ) {
                return
            }
        }
        if (mutex.withLock { loadedRuntimeModelID != null }) {
            unloadTTSModel()
        }

        val client = runtimeManager.ensureClient()
        runtimeManager.vulkanCacheDirectory.mkdirs()

        val supertonicConfig = LoadModelSrcRequestTtsGgmlModelConfigSupertonic(
            ttsEngine = model.ttsEngine ?: "supertonic",
            language = LoadModelSrcRequestTtsGgmlModelConfigSupertonicLanguage.EN,
            voice = voice.voiceCode,
            ttsSpeed = clampedSpeed,
            ttsNumInferenceSteps = 5L,
            useGpu = false,
            vulkanCacheDir = runtimeManager.vulkanCacheDirectory.absolutePath,
        )
        val loadRequest = LoadModelRequest.LoadModelSrcRequest(
            LoadModelSrcRequest.TtsGgml(
                LoadModelSrcRequestTtsGgml(
                    modelSrc = model.src,
                    modelName = model.qvacConstantName,
                    sha256Checksum = model.sha256Checksum.ifEmpty { null },
                    requireSecureTransport = true,
                    modelFitPolicy = LoadModelSrcRequestTtsGgmlModelFitPolicy.LOG,
                    modelConfig = LoadModelSrcRequestTtsGgmlModelConfig.Supertonic(supertonicConfig),
                ),
            ),
        )

        try {
            val response = client.models.load(loadRequest)
            if (!response.success || response.modelId.isNullOrEmpty()) {
                throw SalkRuntimeError.ModelLoadFailed(
                    modelID = model.id,
                    reason = response.error ?: "Worker returned empty TTS modelId",
                )
            }
            mutex.withLock {
                loadedCatalogModelID = model.id
                loadedRuntimeModelID = response.modelId
                loadedVoice = voice
                loadedSpeed = clampedSpeed
            }
            Log.i(TAG, "Loaded TTS model=${model.id} voice=${voice.voiceCode} speed=$clampedSpeed")
            runtimeManager.recordError(null)
        } catch (error: Throwable) {
            Log.w(TAG, "Failed to load TTS model=${model.id}: ${error.message}")
            val mapped = QvacErrorMapper.map(error, QvacOperationContext.ModelLoad(model.id))
            runtimeManager.recordError(mapped.message)
            throw mapped
        }
    }

    override suspend fun unloadTTSModel() {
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

    override suspend fun synthesize(
        text: String,
        voice: SupertonicVoice,
        speed: Double,
    ): TTSAudioChunk {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return TTSAudioChunk(FloatArray(0), sampleRate = DEFAULT_SAMPLE_RATE, channels = 1, isFinal = true)
        }

        val runtimeModelID = ensureLoadedRuntimeModelID(voice, speed)
        val client = runtimeManager.ensureClient()

        return try {
            val allSamples = ArrayList<Float>(16_384)
            var resolvedSampleRate = DEFAULT_SAMPLE_RATE

            // Supertonic 3 configures voice & ttsSpeed in modelConfig; per-request voice/pace are rejected.
            val request = TextToSpeechRequest(
                modelId = runtimeModelID,
                text = trimmed,
                stream = true,
            )

            client.textToSpeech(request).collect { frame ->
                val frameRate = frame.sampleRate?.toInt()
                if (frameRate != null && frameRate > 0) {
                    resolvedSampleRate = frameRate
                }
                val pcmBase64 = frame.pcm
                if (!pcmBase64.isNullOrEmpty()) {
                    val decoded = runCatching { Base64.decode(pcmBase64, Base64.DEFAULT) }.getOrNull()
                    if (decoded != null && decoded.isNotEmpty()) {
                        val chunk = TTSAudioChunk.fromPcmInt16LittleEndian(decoded, resolvedSampleRate)
                        for (s in chunk.samples) allSamples.add(s)
                    }
                } else if (frame.buffer.isNotEmpty()) {
                    for (s in normalizeSignedInt16Doubles(frame.buffer)) {
                        allSamples.add(s)
                    }
                }
            }

            TTSAudioChunk(
                samples = allSamples.toFloatArray(),
                sampleRate = resolvedSampleRate,
                channels = 1,
                isFinal = true,
            )
        } catch (error: Throwable) {
            Log.w(TAG, "TTS synthesize failed: ${error.message}")
            val mapped = QvacErrorMapper.map(error, QvacOperationContext.Synthesis)
            runtimeManager.recordError(mapped.message)
            throw mapped
        }
    }

    override suspend fun startStreamingSession(
        voice: SupertonicVoice,
        speed: Double,
        accumulateSentences: Boolean,
    ): TTSStreamingSession {
        val runtimeModelID = ensureLoadedRuntimeModelID(voice, speed)
        val client = runtimeManager.ensureClient()
        val requestId = qvacRequestId()

        // Supertonic 3 configures voice & ttsSpeed in modelConfig; per-request voice/pace are rejected.
        val request = TextToSpeechStreamRequest(
            modelId = runtimeModelID,
            requestId = requestId,
            accumulateSentences = accumulateSentences,
            sentenceDelimiterPreset = TextToSpeechStreamRequestSentenceDelimiterPreset.LATIN,
        )

        return QvacTTSStreamingSession(
            request = request,
            requestId = requestId,
            client = client,
            runtimeManager = runtimeManager,
        )
    }

    private suspend fun ensureLoadedRuntimeModelID(
        preferredVoice: SupertonicVoice,
        preferredSpeed: Double,
    ): String {
        val clampedSpeed = preferredSpeed.coerceIn(0.75, 1.40)
        val (existingId, existingCatalogId, matchesConfig) = mutex.withLock {
            Triple(
                loadedRuntimeModelID,
                loadedCatalogModelID,
                loadedVoice == preferredVoice && abs(loadedSpeed - clampedSpeed) < 0.01,
            )
        }
        if (existingId != null && matchesConfig) return existingId

        val targetModel = existingCatalogId?.let { ModelCatalog.model(it) } ?: ModelCatalog.defaultTTSModel
        loadTTSModelWithSpeed(targetModel, preferredVoice, clampedSpeed)
        return mutex.withLock { loadedRuntimeModelID }
            ?: throw SalkRuntimeError.ModelNotInstalled(targetModel.id)
    }

    companion object {
        private const val TAG = "SalkTTS"
        internal const val DEFAULT_SAMPLE_RATE = 44_100

        /** Converts signed 16-bit integer PCM values stored as Double (`-32768..32767`) into Float32 `[-1, 1]`. */
        internal fun normalizeSignedInt16Doubles(samples: List<Double>): FloatArray {
            if (samples.isEmpty()) return FloatArray(0)
            return FloatArray(samples.size) { i ->
                (samples[i] / 32768.0).toFloat().coerceIn(-1f, 1f)
            }
        }
    }
}

private class QvacTTSStreamingSession(
    request: TextToSpeechStreamRequest,
    private val requestId: String,
    client: io.tether.qvac.sdk.QvacClient,
    private val runtimeManager: QvacRuntimeManager,
) : TTSStreamingSession {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val textInput = Channel<ByteArray>(capacity = 64)
    private val chunkOutput = Channel<TTSAudioChunk>(capacity = Channel.UNLIMITED)
    private val pumpJob: Job

    override val audioChunks: Flow<TTSAudioChunk> = chunkOutput.receiveAsFlow()

    init {
        pumpJob = scope.launch {
            var activeSampleRate = QvacTTSService.DEFAULT_SAMPLE_RATE
            try {
                client.speech.synthesizeStream(request, textInput.consumeAsFlow()).collect { frame ->
                    val frameRate = frame.sampleRate?.toInt()
                    if (frameRate != null && frameRate > 0) {
                        activeSampleRate = frameRate
                    }
                    val isFinalFrame = frame.done || (frame.isLast == true)

                    val pcmBase64 = frame.pcm
                    if (!pcmBase64.isNullOrEmpty()) {
                        val decoded = runCatching { Base64.decode(pcmBase64, Base64.DEFAULT) }.getOrNull()
                        if (decoded != null && decoded.isNotEmpty()) {
                            chunkOutput.trySend(
                                TTSAudioChunk.fromPcmInt16LittleEndian(
                                    pcmData = decoded,
                                    sampleRate = activeSampleRate,
                                    channels = 1,
                                    isFinal = isFinalFrame,
                                ),
                            )
                        }
                    } else if (frame.buffer.isNotEmpty() || isFinalFrame) {
                        val normalized = QvacTTSService.normalizeSignedInt16Doubles(frame.buffer)
                        chunkOutput.trySend(
                            TTSAudioChunk(
                                samples = normalized,
                                sampleRate = activeSampleRate,
                                channels = 1,
                                isFinal = isFinalFrame,
                            ),
                        )
                    }

                    if (frame.stopReason == TextToSpeechResponseStopReason.CANCELLED) {
                        return@collect
                    }
                }
                chunkOutput.close()
            } catch (_: CancellationException) {
                chunkOutput.close()
            } catch (error: Throwable) {
                val mapped = QvacErrorMapper.map(error, QvacOperationContext.Synthesis)
                if (mapped is SalkRuntimeError.Cancelled) {
                    chunkOutput.close()
                } else {
                    chunkOutput.close(mapped)
                }
            }
        }
    }

    override suspend fun writeText(delta: String) {
        if (delta.isEmpty()) return
        runCatching { textInput.send(delta.toByteArray(Charsets.UTF_8)) }
    }

    override suspend fun finishText() {
        textInput.close()
    }

    override suspend fun cancel() {
        textInput.close()
        pumpJob.cancel()
        chunkOutput.close()
        runCatching { runtimeManager.cancel(requestId = requestId, clearCache = false) }
    }
}
