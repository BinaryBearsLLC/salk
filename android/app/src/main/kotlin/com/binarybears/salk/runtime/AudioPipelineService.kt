package com.binarybears.salk.runtime

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import androidx.core.content.ContextCompat
import com.binarybears.salk.core.protocols.AudioCaptureChunk
import com.binarybears.salk.core.protocols.AudioPipeline
import com.binarybears.salk.core.protocols.SalkRuntimeError
import com.binarybears.salk.core.protocols.TTSAudioChunk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

/**
 * Full-duplex Android local audio I/O service backed by [AudioRecord] and [AudioTrack].
 *
 * - Captures 16 kHz mono signed 16-bit PCM directly with hardware AEC & noise suppression
 *   when available, emitting normalized RMS signal levels for Salk's solar voice animation.
 * - Streams Float32 PCM playback at dynamic model sample rates with instant barge-in stop,
 *   audio focus handling, and automatic stop on headset disconnect (`ACTION_AUDIO_BECOMING_NOISY`).
 */
class AudioPipelineService(
    context: Context,
    private val permissionRequester: suspend () -> Boolean = { false },
) : AudioPipeline {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val speakerMuted = AtomicBoolean(false)
    private val playbackEpoch = AtomicLong(0L)

    @Volatile
    private var activeRecorder: AudioRecord? = null

    @Volatile
    private var activeCaptureJob: Job? = null

    private val playbackLock = Any()
    private var audioTrack: AudioTrack? = null
    private var trackSampleRate: Int = 0
    private var trackChannels: Int = 0
    private var playbackQueue = Channel<PlaybackItem>(Channel.UNLIMITED)
    private var playbackWorkerJob: Job? = null
    private var pendingChunks = 0
    private val completionWaiters = mutableListOf<CompletableDeferred<Unit>>()

    private var focusRequest: AudioFocusRequest? = null
    private var noisyReceiverRegistered = false

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                scope.launch { stopPlaybackImmediately() }
            }
        }
    }

    private data class PlaybackItem(val chunk: TTSAudioChunk, val epoch: Long)

    init {
        startPlaybackWorker()
    }

    override fun hasMicrophonePermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    override suspend fun requestMicrophonePermission(): Boolean {
        if (hasMicrophonePermission()) return true
        return permissionRequester()
    }

    @SuppressLint("MissingPermission")
    override suspend fun startCapture(): Flow<AudioCaptureChunk> {
        if (!requestMicrophonePermission()) {
            throw SalkRuntimeError.AudioPermissionDenied
        }
        stopCapture()

        return callbackFlow {
            requestAudioFocus()
            val sampleRate = 16_000
            val channelConfig = AudioFormat.CHANNEL_IN_MONO
            val audioFormat = AudioFormat.ENCODING_PCM_16BIT
            val minBuffer = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
            if (minBuffer <= 0) {
                close(SalkRuntimeError.AudioSessionFailed("Microphone buffer unavailable ($minBuffer)."))
                return@callbackFlow
            }
            val bufferSize = maxOf(minBuffer * 2, 4096)

            val recorder = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    sampleRate,
                    channelConfig,
                    audioFormat,
                    bufferSize,
                )
            } catch (error: Throwable) {
                close(SalkRuntimeError.AudioSessionFailed(error.message ?: "Unable to initialize AudioRecord"))
                return@callbackFlow
            }

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                close(SalkRuntimeError.AudioSessionFailed("Microphone hardware could not initialize."))
                return@callbackFlow
            }

            val aec = if (AcousticEchoCanceler.isAvailable()) {
                runCatching { AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true } }.getOrNull()
            } else null
            val ns = if (NoiseSuppressor.isAvailable()) {
                runCatching { NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true } }.getOrNull()
            } else null

            activeRecorder = recorder
            val startNano = System.nanoTime()

            val readJob = scope.launch(Dispatchers.IO) {
                val frameSamples = 1024 // ~64ms at 16 kHz
                val shortBuf = ShortArray(frameSamples)
                try {
                    recorder.startRecording()
                    while (isActive && recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        val readCount = recorder.read(shortBuf, 0, shortBuf.size)
                        if (readCount > 0) {
                            val bytes = ByteArray(readCount * 2)
                            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                            var sumSq = 0.0
                            for (i in 0 until readCount) {
                                val s = shortBuf[i]
                                bb.putShort(s)
                                val norm = s.toDouble() / 32768.0
                                sumSq += norm * norm
                            }
                            val rms = sqrt(sumSq / readCount.toDouble())
                            val scaledRms = (rms * 3.5).toFloat().coerceIn(0f, 1f)
                            val elapsedSec = (System.nanoTime() - startNano) / 1_000_000_000.0
                            trySend(AudioCaptureChunk(bytes, scaledRms, elapsedSec))
                        } else if (readCount < 0) {
                            break
                        }
                    }
                } catch (error: Throwable) {
                    close(SalkRuntimeError.AudioSessionFailed(error.message ?: "Microphone read error"))
                } finally {
                    runCatching { recorder.stop() }
                    runCatching { aec?.release() }
                    runCatching { ns?.release() }
                    runCatching { recorder.release() }
                    if (activeRecorder === recorder) activeRecorder = null
                }
            }
            activeCaptureJob = readJob

            awaitClose {
                readJob.cancel()
                runCatching { recorder.stop() }
            }
        }
    }

    override suspend fun stopCapture() {
        val job = activeCaptureJob
        activeCaptureJob = null
        val rec = activeRecorder
        activeRecorder = null
        job?.cancel()
        withContext(Dispatchers.IO) {
            runCatching { rec?.stop() }
        }
    }

    override suspend fun enqueuePlayback(chunk: TTSAudioChunk) {
        if (chunk.samples.isEmpty() || speakerMuted.get()) return
        registerNoisyReceiver()
        requestAudioFocus()
        val currentEpoch = playbackEpoch.get()
        synchronized(playbackLock) {
            if (speakerMuted.get() || playbackEpoch.get() != currentEpoch) return
            pendingChunks += 1
        }
        playbackQueue.send(PlaybackItem(chunk, currentEpoch))
    }

    override suspend fun waitForPlaybackCompletion() {
        val waiter = synchronized(playbackLock) {
            if (pendingChunks <= 0 || speakerMuted.get()) return
            CompletableDeferred<Unit>().also { completionWaiters.add(it) }
        }
        waiter.await()
    }

    override suspend fun stopPlaybackImmediately() {
        playbackEpoch.incrementAndGet()
        drainQueue()
        withContext(Dispatchers.IO) {
            synchronized(playbackLock) {
                audioTrack?.let { track ->
                    runCatching {
                        if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                            track.pause()
                        }
                        track.flush()
                    }
                }
            }
        }
        completeAllWaiters()
    }

    override suspend fun setSpeakerMuted(muted: Boolean) {
        speakerMuted.set(muted)
        if (muted) {
            stopPlaybackImmediately()
        }
    }

    override suspend fun isSpeakerMuted(): Boolean = speakerMuted.get()

    override suspend fun deactivateSession() {
        stopCapture()
        stopPlaybackImmediately()
        unregisterNoisyReceiver()
        abandonAudioFocus()
        withContext(Dispatchers.IO) {
            synchronized(playbackLock) {
                audioTrack?.let { runCatching { it.release() } }
                audioTrack = null
                trackSampleRate = 0
                trackChannels = 0
            }
        }
    }

    private fun startPlaybackWorker() {
        playbackWorkerJob?.cancel()
        playbackWorkerJob = scope.launch(Dispatchers.IO) {
            for (item in playbackQueue) {
                if (item.epoch != playbackEpoch.get() || speakerMuted.get()) {
                    decrementPending()
                    continue
                }
                try {
                    val track = ensureAudioTrack(item.chunk.sampleRate, item.chunk.channels)
                    if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        track.play()
                    }
                    // Write in small slices so barge-in cancellation interrupts almost instantaneously (<25ms).
                    val samples = item.chunk.samples
                    val sliceSize = maxOf(512, item.chunk.sampleRate / 40)
                    var offset = 0
                    while (offset < samples.size) {
                        if (item.epoch != playbackEpoch.get() || speakerMuted.get()) break
                        val count = minOf(sliceSize, samples.size - offset)
                        val written = track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
                        if (written <= 0) break
                        offset += written
                    }
                } catch (_: Throwable) {
                    // Track reset or stopped cleanly on interruption
                } finally {
                    decrementPending()
                }
            }
        }
    }

    private fun ensureAudioTrack(sampleRate: Int, channels: Int): AudioTrack {
        synchronized(playbackLock) {
            val existing = audioTrack
            if (existing != null &&
                existing.state == AudioTrack.STATE_INITIALIZED &&
                trackSampleRate == sampleRate &&
                trackChannels == channels
            ) {
                return existing
            }
            existing?.let { runCatching { it.release() } }

            val channelMask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
            val minBuf = AudioTrack.getMinBufferSize(sampleRate, channelMask, AudioFormat.ENCODING_PCM_FLOAT)
            val bufferBytes = maxOf(minBuf * 2, sampleRate * channels * 4 / 5)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(channelMask)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufferBytes)
                .build()

            audioTrack = track
            trackSampleRate = sampleRate
            trackChannels = channels
            return track
        }
    }

    private fun drainQueue() {
        while (playbackQueue.tryReceive().isSuccess) {
            // discard queued audio chunks
        }
    }

    private fun decrementPending() {
        val waitersToRelease = synchronized(playbackLock) {
            pendingChunks = maxOf(0, pendingChunks - 1)
            if (pendingChunks == 0) {
                val list = completionWaiters.toList()
                completionWaiters.clear()
                list
            } else {
                emptyList()
            }
        }
        waitersToRelease.forEach { it.complete(Unit) }
    }

    private fun completeAllWaiters() {
        val waitersToRelease = synchronized(playbackLock) {
            pendingChunks = 0
            val list = completionWaiters.toList()
            completionWaiters.clear()
            list
        }
        waitersToRelease.forEach { it.complete(Unit) }
    }

    private fun requestAudioFocus() {
        if (focusRequest != null) return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    scope.launch {
                        stopCapture()
                        stopPlaybackImmediately()
                    }
                }
            }
            .build()
        audioManager.requestAudioFocus(req)
        focusRequest = req
    }

    private fun abandonAudioFocus() {
        val req = focusRequest ?: return
        focusRequest = null
        runCatching { audioManager.abandonAudioFocusRequest(req) }
    }

    private fun registerNoisyReceiver() {
        if (noisyReceiverRegistered) return
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            noisyReceiverRegistered = true
        }
    }

    private fun unregisterNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        noisyReceiverRegistered = false
        runCatching { appContext.unregisterReceiver(noisyReceiver) }
    }
}
