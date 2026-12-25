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
import com.binarybears.salk.core.voice.SentenceChunker
import io.tether.qvac.sdk.generated.schema.LoadModelRequest
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequest
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestTtsGgml
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestTtsGgmlModelConfig
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestTtsGgmlModelConfigSupertonic
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestTtsGgmlModelConfigSupertonicLanguage
import io.tether.qvac.sdk.generated.schema.LoadModelSrcRequestTtsGgmlModelFitPolicy
import io.tether.qvac.sdk.generated.schema.TextToSpeechRequest
import io.tether.qvac.sdk.models
import io.tether.qvac.sdk.textToSpeech
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

/**
 * On-device Text-to-Speech service backed by QVAC `tts-ggml` (Supertonic 3).
 *
 * Uses the proven `client.textToSpeech(...)` streaming RPC for both Read Aloud and sentence-by-sentence
 * Voice Loop streaming so dynamic model sample rates (e.g. 24 kHz / 44.1 kHz) and audio frames are
 * delivered reliably with low latency.
 *
 * In QVAC SDK `0.28.0`, Supertonic 3 configures `voice` and `ttsSpeed` in `modelConfig` at load
 * time and rejects per-request `voice` / `pace` fields on `textToSpeech`.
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

        val ttsThreads = minOf(4, maxOf(2, Runtime.getRuntime().availableProcessors() / 2)).toLong()
        val supertonicConfig = LoadModelSrcRequestTtsGgmlModelConfigSupertonic(
            ttsEngine = model.ttsEngine ?: "supertonic",
            language = LoadModelSrcRequestTtsGgmlModelConfigSupertonicLanguage.EN,
            voice = voice.voiceCode,
            ttsSpeed = clampedSpeed,
            ttsNumInferenceSteps = SUPERTONIC_INFERENCE_STEPS,
            useGpu = false,
            threads = ttsThreads,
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
            Log.i(
                TAG,
                "Loaded TTS model=${model.id} voice=${voice.voiceCode} speed=$clampedSpeed steps=$SUPERTONIC_INFERENCE_STEPS threads=$ttsThreads",
            )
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
            val synthStartNano = System.nanoTime()
            val allSamples = ArrayList<Float>(16_384)
            var resolvedSampleRate = DEFAULT_SAMPLE_RATE
            var frameCount = 0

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
                val decodedSamples = if (!pcmBase64.isNullOrEmpty()) {
                    val decoded = runCatching { Base64.decode(pcmBase64, Base64.DEFAULT) }.getOrNull()
                    if (decoded != null && decoded.isNotEmpty()) {
                        TTSAudioChunk.fromPcmInt16LittleEndian(decoded, resolvedSampleRate).samples
                    } else {
                        FloatArray(0)
                    }
                } else if (frame.buffer.isNotEmpty()) {
                    normalizeSignedInt16Doubles(frame.buffer)
                } else {
                    FloatArray(0)
                }
                if (decodedSamples.isNotEmpty()) {
                    frameCount += 1
                    for (s in decodedSamples) allSamples.add(s)
                }
            }

            val finalSamples = allSamples.toFloatArray()
            val (peakAbs, rms) = measureAmplitude(finalSamples)
            val synthMs = (System.nanoTime() - synthStartNano) / 1_000_000L
            val audioDurationMs = if (resolvedSampleRate > 0) (finalSamples.size * 1000L) / resolvedSampleRate else 0L
            Log.i(
                TAG,
                "Synthesized chars=${trimmed.length} frames=$frameCount samples=${finalSamples.size} rate=$resolvedSampleRate audioMs=$audioDurationMs synthMs=$synthMs steps=$SUPERTONIC_INFERENCE_STEPS peakAbs=${"%.3f".format(java.util.Locale.US, peakAbs)} rms=${"%.3f".format(java.util.Locale.US, rms)}",
            )
            TTSAudioChunk(
                samples = finalSamples,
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
        Log.i(
            TAG,
            "Starting sentence-streaming TTS session voice=${voice.voiceCode} speed=${speed.coerceIn(0.75, 1.40)} accumulate=$accumulateSentences",
        )
        return QvacSentenceTTSStreamingSession(
            runtimeModelID = runtimeModelID,
            accumulateSentences = accumulateSentences,
            client = client,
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
        internal const val TAG = "SalkTTS"
        internal const val DEFAULT_SAMPLE_RATE = 44_100
        // Supertonic 3 flow-matching needs >= 5–6 steps for natural, artifact-free speech (3 steps sounds metallic/warped).
        internal const val SUPERTONIC_INFERENCE_STEPS = 6L

        /** Converts signed 16-bit integer PCM values stored as Double (`-32768..32767`) into Float32 `[-1, 1]`. */
        internal fun normalizeSignedInt16Doubles(samples: List<Double>): FloatArray {
            if (samples.isEmpty()) return FloatArray(0)
            return FloatArray(samples.size) { i ->
                (samples[i] / 32768.0).toFloat().coerceIn(-1f, 1f)
            }
        }

        internal fun measureAmplitude(samples: FloatArray): Pair<Float, Float> {
            if (samples.isEmpty()) return 0f to 0f
            var peak = 0f
            var sumSq = 0.0
            for (s in samples) {
                val a = abs(s)
                if (a > peak) peak = a
                sumSq += s.toDouble() * s.toDouble()
            }
            val rms = kotlin.math.sqrt(sumSq / samples.size.toDouble()).toFloat()
            return peak to rms
        }
    }
}

/**
 * Reliable streaming TTS session for Supertonic 3 that synthesizes each sentence sequentially via
 * `client.textToSpeech(TextToSpeechRequest(..., stream = true))` and forwards PCM audio frames
 * immediately as they arrive.
 */
private class QvacSentenceTTSStreamingSession(
    private val runtimeModelID: String,
    private val accumulateSentences: Boolean,
    private val client: io.tether.qvac.sdk.QvacClient,
) : TTSStreamingSession {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val textInput = Channel<String>(capacity = Channel.UNLIMITED)
    // Buffered prefetch channel decouples sentence synthesis from AudioTrack playback so sentence #2
    // synthesizes concurrently while sentence #1 is already playing.
    private val chunkOutput = Channel<TTSAudioChunk>(capacity = 8)
    private val pumpJob: Job

    override val audioChunks: Flow<TTSAudioChunk> = chunkOutput.receiveAsFlow()

    init {
        pumpJob = scope.launch {
            val chunker = if (accumulateSentences) {
                SentenceChunker(cleanMarkdownForSpeech = true, fastFirstClause = true)
            } else {
                null
            }
            var lastSampleRate = QvacTTSService.DEFAULT_SAMPLE_RATE
            var totalSentences = 0
            var totalSamples = 0

            suspend fun synthesizeSentence(rawSentence: String) {
                val clean = rawSentence.trim()
                if (clean.isEmpty()) return
                val synthStartNano = System.nanoTime()
                var firstFrameMs = -1L
                val request = TextToSpeechRequest(
                    modelId = runtimeModelID,
                    text = clean,
                    stream = true,
                )
                var sentenceSamples = 0
                var sentenceFrames = 0
                client.textToSpeech(request).collect { frame ->
                    val frameRate = frame.sampleRate?.toInt()
                    if (frameRate != null && frameRate > 0) {
                        lastSampleRate = frameRate
                    }
                    val pcmBase64 = frame.pcm
                    val samples = if (!pcmBase64.isNullOrEmpty()) {
                        val decoded = runCatching { Base64.decode(pcmBase64, Base64.DEFAULT) }.getOrNull()
                        if (decoded != null && decoded.isNotEmpty()) {
                            TTSAudioChunk.fromPcmInt16LittleEndian(decoded, lastSampleRate).samples
                        } else {
                            FloatArray(0)
                        }
                    } else if (frame.buffer.isNotEmpty()) {
                        QvacTTSService.normalizeSignedInt16Doubles(frame.buffer)
                    } else {
                        FloatArray(0)
                    }

                    if (samples.isNotEmpty()) {
                        if (firstFrameMs < 0L) {
                            firstFrameMs = (System.nanoTime() - synthStartNano) / 1_000_000L
                        }
                        sentenceFrames += 1
                        sentenceSamples += samples.size
                        totalSamples += samples.size
                        chunkOutput.send(
                            TTSAudioChunk(
                                samples = samples,
                                sampleRate = lastSampleRate,
                                channels = 1,
                                isFinal = false,
                            ),
                        )
                    }
                }
                totalSentences += 1
                val totalMs = (System.nanoTime() - synthStartNano) / 1_000_000L
                Log.i(
                    QvacTTSService.TAG,
                    "Stream sentence #$totalSentences synthesized chars=${clean.length} frames=$sentenceFrames samples=$sentenceSamples rate=$lastSampleRate firstFrameMs=$firstFrameMs totalMs=$totalMs",
                )
            }

            try {
                for (delta in textInput) {
                    if (chunker != null) {
                        for (sentence in chunker.append(delta)) {
                            synthesizeSentence(sentence)
                        }
                    } else {
                        synthesizeSentence(delta)
                    }
                }
                chunker?.flush()?.let { tail -> synthesizeSentence(tail) }

                chunkOutput.send(
                    TTSAudioChunk(
                        samples = FloatArray(0),
                        sampleRate = lastSampleRate,
                        channels = 1,
                        isFinal = true,
                    ),
                )
                Log.i(
                    QvacTTSService.TAG,
                    "Streaming TTS session completed sentences=$totalSentences totalSamples=$totalSamples rate=$lastSampleRate",
                )
                chunkOutput.close()
            } catch (_: CancellationException) {
                Log.i(QvacTTSService.TAG, "Streaming TTS session cancelled sentences=$totalSentences")
                chunkOutput.close()
            } catch (error: Throwable) {
                Log.w(QvacTTSService.TAG, "Streaming TTS synthesis failed: ${error.message}")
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
        runCatching { textInput.send(delta) }
    }

    override suspend fun finishText() {
        textInput.close()
    }

    override suspend fun cancel() {
        textInput.close()
        pumpJob.cancel()
        chunkOutput.close()
    }
}
