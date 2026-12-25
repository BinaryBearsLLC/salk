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
import android.os.Build
import android.util.Log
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Local half-duplex Android audio I/O service backed by [AudioRecord] and [AudioTrack].
 *
 * - Captures 16 kHz mono signed 16-bit PCM using [MediaRecorder.AudioSource.VOICE_RECOGNITION]
 *   (falling back to [MediaRecorder.AudioSource.MIC]) so Android never switches into VoIP/earpiece
 *   routing, emitting normalized RMS signal levels for Salk's solar voice animation.
 * - Streams Float32 PCM playback over [AudioAttributes.USAGE_MEDIA] / [AudioAttributes.CONTENT_TYPE_SPEECH]
 *   at dynamic model sample rates so replies always route loudly to the loudspeaker or connected headset
 *   with instant barge-in stop, audio focus handling, and `ACTION_AUDIO_BECOMING_NOISY` protection.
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
    private var lastPlayedEpoch: Long = -1L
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

            var sourceName = "VOICE_RECOGNITION"
            var recorder = tryCreateRecorder(
                audioSource = MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate = sampleRate,
                channelConfig = channelConfig,
                audioFormat = audioFormat,
                bufferSize = bufferSize,
            )
            if (recorder == null) {
                sourceName = "MIC"
                recorder = tryCreateRecorder(
                    audioSource = MediaRecorder.AudioSource.MIC,
                    sampleRate = sampleRate,
                    channelConfig = channelConfig,
                    audioFormat = audioFormat,
                    bufferSize = bufferSize,
                )
            }

            if (recorder == null) {
                close(SalkRuntimeError.AudioSessionFailed("Microphone hardware could not initialize."))
                return@callbackFlow
            }

            activeRecorder = recorder
            val startNano = System.nanoTime()

            val readJob = scope.launch(Dispatchers.IO) {
                val frameSamples = 1024 // ~64ms at 16 kHz
                val shortBuf = ShortArray(frameSamples)
                var totalFrames = 0
                try {
                    recorder.startRecording()
                    Log.i(TAG, "AudioRecord started source=$sourceName rate=$sampleRate bufBytes=$bufferSize")
                    while (isActive && recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        val readCount = recorder.read(shortBuf, 0, shortBuf.size)
                        if (readCount > 0) {
                            totalFrames += 1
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
                            Log.w(TAG, "AudioRecord read returned $readCount")
                            break
                        }
                    }
                } catch (error: Throwable) {
                    Log.w(TAG, "AudioRecord read error: ${error.message}")
                    close(SalkRuntimeError.AudioSessionFailed(error.message ?: "Microphone read error"))
                } finally {
                    runCatching { recorder.stop() }
                    runCatching { recorder.release() }
                    if (activeRecorder === recorder) activeRecorder = null
                    Log.i(TAG, "AudioRecord stopped source=$sourceName frames=$totalFrames")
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
            withTimeoutOrNull(600L) { job?.join() }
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
        val startEpoch = playbackEpoch.get()
        val waiter = synchronized(playbackLock) {
            if (pendingChunks <= 0 || speakerMuted.get()) return
            CompletableDeferred<Unit>().also { completionWaiters.add(it) }
        }
        waiter.await()
        // Allow AudioTrack's internal hardware ring buffer (~180ms) to finish draining so the last
        // syllable is never clipped or picked up when the microphone reopens in hands-free mode.
        if (!speakerMuted.get() && playbackEpoch.get() == startEpoch) {
            delay(180L)
        }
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
                    preparePlaybackRouting()
                    val track = ensureAudioTrack(item.chunk.sampleRate, item.chunk.channels)
                    // Flush any residual samples cleanly when starting a fresh playback epoch (e.g. switching voice previews).
                    if (item.epoch != lastPlayedEpoch) {
                        lastPlayedEpoch = item.epoch
                        runCatching {
                            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                                track.pause()
                            }
                            track.flush()
                        }
                    }

                    // Soft-clamp to [-0.98, 0.98] to prevent digital clipping on high-amplitude peaks.
                    val rawSamples = item.chunk.samples
                    val samples = FloatArray(rawSamples.size)
                    var peakAbs = 0f
                    var sumSq = 0.0
                    for (i in rawSamples.indices) {
                        val clamped = rawSamples[i].coerceIn(-0.98f, 0.98f)
                        samples[i] = clamped
                        val a = abs(clamped)
                        if (a > peakAbs) peakAbs = a
                        sumSq += clamped.toDouble() * clamped.toDouble()
                    }
                    val rms = if (samples.isNotEmpty()) sqrt(sumSq / samples.size.toDouble()).toFloat() else 0f

                    // Write in small slices so barge-in cancellation interrupts almost instantaneously (<25ms).
                    // Pre-fill the first slice before calling track.play() so playback starts with 0 underruns.
                    val sliceSize = maxOf(1024, item.chunk.sampleRate / 25) // ~40ms slices
                    var offset = 0
                    if (track.playState != AudioTrack.PLAYSTATE_PLAYING && samples.isNotEmpty()) {
                        val prefill = minOf(sliceSize, samples.size)
                        val written = track.write(samples, 0, prefill, AudioTrack.WRITE_NON_BLOCKING)
                        if (written > 0) offset = written
                        track.play()
                    }
                    while (offset < samples.size) {
                        if (item.epoch != playbackEpoch.get() || speakerMuted.get()) break
                        val count = minOf(sliceSize, samples.size - offset)
                        val written = track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
                        if (written <= 0) {
                            Log.w(TAG, "AudioTrack write returned $written")
                            break
                        }
                        offset += written
                    }

                    // Stop AudioTrack cleanly once the utterance queue is drained so MODE_STREAM finishes
                    // playing the hardware ring buffer and enters PLAYSTATE_STOPPED with ZERO idle underruns.
                    val shouldStopAfterDrain = synchronized(playbackLock) {
                        pendingChunks <= 1
                    }
                    if (shouldStopAfterDrain && item.epoch == playbackEpoch.get() && !speakerMuted.get()) {
                        runCatching {
                            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                                track.stop()
                            }
                        }
                    }

                    val durationMs = if (item.chunk.sampleRate > 0) (offset * 1000L) / item.chunk.sampleRate else 0L
                    Log.i(
                        TAG,
                        "AudioTrack played samples=$offset/${samples.size} rate=${item.chunk.sampleRate} ch=${item.chunk.channels} durationMs=$durationMs peakAbs=${"%.3f".format(Locale.US, peakAbs)} rms=${"%.3f".format(Locale.US, rms)} underruns=${track.underrunCount} stopped=$shouldStopAfterDrain isFinal=${item.chunk.isFinal}",
                    )
                } catch (error: Throwable) {
                    Log.w(TAG, "AudioTrack playback interrupted: ${error.message}")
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
                        .setUsage(AudioAttributes.USAGE_MEDIA)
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

            Log.i(TAG, "AudioTrack created rate=$sampleRate channels=$channels usage=MEDIA bufBytes=$bufferBytes state=${track.state}")
            audioTrack = track
            trackSampleRate = sampleRate
            trackChannels = channels
            return track
        }
    }

    private fun preparePlaybackRouting() {
        runCatching {
            if (audioManager.mode != AudioManager.MODE_NORMAL) {
                audioManager.mode = AudioManager.MODE_NORMAL
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun tryCreateRecorder(
        audioSource: Int,
        sampleRate: Int,
        channelConfig: Int,
        audioFormat: Int,
        bufferSize: Int,
    ): AudioRecord? {
        val candidate = runCatching {
            AudioRecord(audioSource, sampleRate, channelConfig, audioFormat, bufferSize)
        }.getOrNull() ?: return null
        if (candidate.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { candidate.release() }
            return null
        }
        return candidate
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
                    .setUsage(AudioAttributes.USAGE_MEDIA)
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

    companion object {
        private const val TAG = "SalkAudio"
    }
}
