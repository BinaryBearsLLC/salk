package com.binarybears.salk.viewmodel

import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.GenerationStats
import com.binarybears.salk.core.domain.MessageRole
import com.binarybears.salk.core.memory.ConversationCompactor
import com.binarybears.salk.core.protocols.AudioPipeline
import com.binarybears.salk.core.protocols.LLMGenerationRequest
import com.binarybears.salk.core.protocols.LLMRuntime
import com.binarybears.salk.core.protocols.LLMStreamEvent
import com.binarybears.salk.core.protocols.ModelDownloadRuntime
import com.binarybears.salk.core.protocols.STTStreamEvent
import com.binarybears.salk.core.protocols.STTStreamingSession
import com.binarybears.salk.core.protocols.STTRuntime
import com.binarybears.salk.core.protocols.SalkRuntimeError
import com.binarybears.salk.core.protocols.TTSRuntime
import com.binarybears.salk.core.protocols.TTSStreamingSession
import com.binarybears.salk.core.voice.SentenceChunker
import com.binarybears.salk.core.voice.VoiceLoopEffect
import com.binarybears.salk.core.voice.VoiceLoopEvent
import com.binarybears.salk.core.voice.VoiceLoopState
import com.binarybears.salk.core.voice.VoiceLoopStateMachine
import com.binarybears.salk.core.voice.VoiceMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

data class VoiceLoopUiState(
    val stateMachine: VoiceLoopStateMachine = VoiceLoopStateMachine(),
    val audioLevel: Double = 0.0,
    val isPushToTalkRecording: Boolean = false,
    val isPreparingModels: Boolean = false,
    val preparationStatus: String? = null,
    val errorMessage: String? = null,
) {
    val state: VoiceLoopState get() = stateMachine.state
    val mode: VoiceMode get() = stateMachine.mode
    val isSpeakerMuted: Boolean get() = stateMachine.isSpeakerMuted
    val isMicMuted: Boolean get() = stateMachine.isMicMuted
    val livePartialTranscript: String get() = stateMachine.livePartialTranscript
    val liveAssistantText: String get() = stateMachine.liveAssistantText

    val dictationErrorMessage: String?
        get() = if (stateMachine.state == VoiceLoopState.Idle) errorMessage else null
}

/**
 * ViewModel orchestrating Push-to-Talk dictation and hands-free local Voice Loop
 * (`idle -> listening -> transcribing -> thinking -> speaking -> listening`) with live RMS
 * audio levels, instant barge-in interrupt, speaker mute (silent streaming transcript), and mic mute.
 */
class VoiceLoopViewModel(
    private val scope: CoroutineScope,
    private val llmRuntime: LLMRuntime,
    private val sttRuntime: STTRuntime,
    private val ttsRuntime: TTSRuntime,
    private val downloadRuntime: ModelDownloadRuntime,
    private val audioPipeline: AudioPipeline,
    private val preferencesProvider: () -> AppPreferences,
    private val resolvedContextTokensProvider: () -> Int = { preferencesProvider().contextWindow.tokenCount },
    private val conversationContextProvider: suspend () -> VoiceConversationContext,
    private val onVoiceTurnCompleted: ((String, String, String?, GenerationStats?) -> Unit)? = null,
    private val onDictationCompleted: ((String) -> Unit)? = null,
    private val onDiagnosticsChanged: (suspend () -> Unit)? = null,
    private val chatModelResolver: (AppPreferences) -> ModelDescriptor = { it.resolvedChatModel },
) {
    private val _uiState = MutableStateFlow(VoiceLoopUiState())
    val uiState: StateFlow<VoiceLoopUiState> = _uiState.asStateFlow()

    private var activeSTTSession: STTStreamingSession? = null
    private var activeTTSSession: TTSStreamingSession? = null
    private var captureJob: Job? = null
    private var sttEventsJob: Job? = null
    private var llmTurnJob: Job? = null
    private var ttsPlaybackJob: Job? = null
    private var pttCaptureJob: Job? = null
    private var pttBuffer = ByteArrayOutputStream()

    // MARK: - Push-to-Talk Dictation

    suspend fun togglePushToTalk() {
        if (_uiState.value.isPushToTalkRecording) finishPushToTalk() else startPushToTalk()
    }

    suspend fun startPushToTalk() {
        if (_uiState.value.isPushToTalkRecording) return
        _uiState.update { it.copy(errorMessage = null) }

        val granted = audioPipeline.requestMicrophonePermission()
        if (!granted) {
            _uiState.update { it.copy(errorMessage = SalkRuntimeError.AudioPermissionDenied.message) }
            return
        }

        val prefs = preferencesProvider()
        val sttModel = prefs.resolvedSTTModel
        if (!downloadRuntime.isInstalled(sttModel.id)) {
            _uiState.update { it.copy(errorMessage = SalkRuntimeError.ModelNotInstalled(sttModel.id).message) }
            return
        }

        try {
            if (sttRuntime.loadedSTTModelID() != sttModel.id) {
                _uiState.update { it.copy(isPreparingModels = true, preparationStatus = "Waking up") }
                try {
                    sttRuntime.loadSTTModel(sttModel)
                } finally {
                    _uiState.update { it.copy(isPreparingModels = false, preparationStatus = null) }
                }
            }

            pttBuffer = ByteArrayOutputStream()
            val stream = audioPipeline.startCapture()
            _uiState.update { it.copy(isPushToTalkRecording = true) }

            pttCaptureJob = scope.launch {
                try {
                    stream.collect { chunk ->
                        synchronized(pttBuffer) { pttBuffer.write(chunk.pcm16kMonoInt16) }
                        _uiState.update { it.copy(audioLevel = chunk.rmsLevel.toDouble()) }
                    }
                } catch (_: CancellationException) {
                    // Normal stop
                } catch (error: Throwable) {
                    _uiState.update {
                        it.copy(
                            errorMessage = error.message ?: "Microphone capture failed.",
                            isPushToTalkRecording = false,
                            audioLevel = 0.0,
                        )
                    }
                }
            }
        } catch (error: Throwable) {
            _uiState.update {
                it.copy(
                    errorMessage = error.message ?: "Unable to start dictation.",
                    isPushToTalkRecording = false,
                    audioLevel = 0.0,
                )
            }
        }
    }

    suspend fun finishPushToTalk() {
        if (!_uiState.value.isPushToTalkRecording) return
        _uiState.update { it.copy(isPushToTalkRecording = false, audioLevel = 0.0) }
        pttCaptureJob?.cancel()
        pttCaptureJob = null
        audioPipeline.stopCapture()

        val capturedPcm = synchronized(pttBuffer) { pttBuffer.toByteArray() }
        pttBuffer = ByteArrayOutputStream()
        if (capturedPcm.isEmpty()) {
            audioPipeline.deactivateSession()
            return
        }

        try {
            val result = sttRuntime.transcribe(capturedPcm, language = "en")
            val trimmed = result.text.trim()
            if (trimmed.isNotEmpty()) {
                onDictationCompleted?.invoke(trimmed)
            }
        } catch (error: Throwable) {
            _uiState.update { it.copy(errorMessage = error.message ?: "Transcription failed.") }
        }

        if (preferencesProvider().lowMemoryVoiceMode) {
            sttRuntime.unloadSTTModel()
        }
        audioPipeline.deactivateSession()
        onDiagnosticsChanged?.invoke()
    }

    suspend fun cancelPushToTalk() {
        _uiState.update { it.copy(isPushToTalkRecording = false, audioLevel = 0.0) }
        pttCaptureJob?.cancel()
        pttCaptureJob = null
        pttBuffer = ByteArrayOutputStream()
        audioPipeline.stopCapture()
        audioPipeline.deactivateSession()
    }

    // MARK: - Hands-Free Voice Loop

    suspend fun startHandsFreeLoop() {
        _uiState.update { it.copy(errorMessage = null) }
        val granted = audioPipeline.requestMicrophonePermission()
        if (!granted) {
            val msg = SalkRuntimeError.AudioPermissionDenied.message
            _uiState.update { it.copy(errorMessage = msg) }
            dispatch(VoiceLoopEvent.Fail(msg))
            return
        }

        val prefs = preferencesProvider()
        val chatModel = chatModelResolver(prefs)
        val sttModel = prefs.resolvedSTTModel
        val ttsModel = prefs.resolvedTTSModel

        if (!downloadRuntime.isInstalled(chatModel.id)) {
            val msg = SalkRuntimeError.ModelNotInstalled(chatModel.id).message
            _uiState.update { it.copy(errorMessage = msg) }
            dispatch(VoiceLoopEvent.Fail(msg))
            return
        }
        if (!downloadRuntime.isInstalled(sttModel.id)) {
            val msg = SalkRuntimeError.ModelNotInstalled(sttModel.id).message
            _uiState.update { it.copy(errorMessage = msg) }
            dispatch(VoiceLoopEvent.Fail(msg))
            return
        }

        _uiState.update { it.copy(isPreparingModels = true, preparationStatus = "Waking up") }
        try {
            if (sttRuntime.loadedSTTModelID() != sttModel.id) {
                sttRuntime.loadSTTModel(sttModel)
            }
            if (llmRuntime.loadedChatModelID() != chatModel.id) {
                llmRuntime.loadChatModel(chatModel, resolvedContextTokensProvider(), prefs.kvCachePolicy)
            }
            if (!_uiState.value.isSpeakerMuted &&
                downloadRuntime.isInstalled(ttsModel.id) &&
                ttsRuntime.loadedTTSModelID() != ttsModel.id
            ) {
                ttsRuntime.loadTTSModel(ttsModel, prefs.selectedVoice)
            }
        } catch (error: Throwable) {
            val msg = error.message ?: "Unable to start voice mode."
            _uiState.update { it.copy(errorMessage = msg) }
            dispatch(VoiceLoopEvent.Fail(msg))
            return
        } finally {
            _uiState.update { it.copy(isPreparingModels = false, preparationStatus = null) }
        }

        audioPipeline.setSpeakerMuted(_uiState.value.isSpeakerMuted)
        android.util.Log.i(TAG, "Starting hands-free voice loop speakerMuted=${_uiState.value.isSpeakerMuted}")
        dispatch(VoiceLoopEvent.Start(VoiceMode.HANDS_FREE_LOOP))
        onDiagnosticsChanged?.invoke()
    }

    suspend fun stopSession() {
        dispatch(VoiceLoopEvent.Stop)
        _uiState.update { it.copy(audioLevel = 0.0) }
        if (preferencesProvider().lowMemoryVoiceMode) {
            sttRuntime.unloadSTTModel()
            ttsRuntime.unloadTTSModel()
        }
        onDiagnosticsChanged?.invoke()
    }

    suspend fun bargeIn() {
        val st = _uiState.value.state
        if (st == VoiceLoopState.Thinking || st == VoiceLoopState.Speaking || st == VoiceLoopState.Transcribing) {
            dispatch(VoiceLoopEvent.BargeIn)
        }
    }

    suspend fun finishListeningManually() {
        if (_uiState.value.state == VoiceLoopState.Listening) {
            dispatch(VoiceLoopEvent.EndSpeechDetected)
        }
    }

    suspend fun toggleSpeakerMute() = dispatch(VoiceLoopEvent.ToggleSpeakerMute)
    suspend fun setSpeakerMuted(muted: Boolean) = dispatch(VoiceLoopEvent.SetSpeakerMuted(muted))
    suspend fun toggleMicMute() = dispatch(VoiceLoopEvent.ToggleMicMute)
    suspend fun setMicMuted(muted: Boolean) = dispatch(VoiceLoopEvent.SetMicMuted(muted))

    fun dismissDictationError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    suspend fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
        dispatch(VoiceLoopEvent.ClearError)
    }

    // MARK: - State Machine Effect Runner

    private suspend fun dispatch(event: VoiceLoopEvent) {
        var effects: List<VoiceLoopEffect> = emptyList()
        _uiState.update { s ->
            val (next, emitted) = s.stateMachine.handle(event)
            effects = emitted
            s.copy(stateMachine = next)
        }
        for (effect in effects) {
            execute(effect)
        }
    }

    private suspend fun execute(effect: VoiceLoopEffect) {
        when (effect) {
            is VoiceLoopEffect.StartMicrophoneCapture -> beginStreamingCapture()

            is VoiceLoopEffect.StopMicrophoneCapture -> {
                captureJob?.cancel()
                captureJob = null
                _uiState.update { it.copy(audioLevel = 0.0) }
                audioPipeline.stopCapture()
            }

            is VoiceLoopEffect.FinishTranscription -> {
                try {
                    activeSTTSession?.finishAudio()
                } catch (error: Throwable) {
                    val msg = error.message ?: "Transcription failed."
                    _uiState.update { it.copy(errorMessage = msg) }
                    dispatch(VoiceLoopEvent.Fail(msg))
                }
            }

            is VoiceLoopEffect.SubmitTranscriptToLLM -> beginLLMAndTTSTurn(effect.transcript)

            is VoiceLoopEffect.CancelLLMGeneration -> {
                llmTurnJob?.cancel()
                llmTurnJob = null
                llmRuntime.cancelActiveGeneration()
            }

            is VoiceLoopEffect.CancelTTSSynthesis -> {
                ttsPlaybackJob?.cancel()
                ttsPlaybackJob = null
                activeTTSSession?.let {
                    it.cancel()
                    activeTTSSession = null
                }
            }

            is VoiceLoopEffect.StopAudioPlaybackImmediately -> {
                _uiState.update { it.copy(audioLevel = 0.0) }
                audioPipeline.stopPlaybackImmediately()
            }

            is VoiceLoopEffect.SetSpeakerMuted -> audioPipeline.setSpeakerMuted(effect.muted)

            is VoiceLoopEffect.DeactivateAudioSession -> {
                sttEventsJob?.cancel()
                sttEventsJob = null
                activeSTTSession?.let {
                    it.cancel()
                    activeSTTSession = null
                }
                _uiState.update { it.copy(audioLevel = 0.0) }
                audioPipeline.deactivateSession()
            }
        }
    }

    private suspend fun beginStreamingCapture() {
        captureJob?.cancel()
        sttEventsJob?.cancel()
        activeSTTSession?.let {
            it.cancel()
            activeSTTSession = null
        }

        try {
            val prefs = preferencesProvider()
            val sttModel = prefs.resolvedSTTModel
            if (sttRuntime.loadedSTTModelID() != sttModel.id) {
                sttRuntime.loadSTTModel(sttModel)
            }

            val silenceMs = prefs.voicePauseTolerance.silenceMs.toInt()
            val session = sttRuntime.startStreamingSession(language = "en", endOfTurnSilenceMs = silenceMs)
            activeSTTSession = session

            sttEventsJob = scope.launch {
                try {
                    session.events.collect { event ->
                        when (event) {
                            is STTStreamEvent.SpeechStarted -> Unit
                            is STTStreamEvent.Partial -> dispatch(VoiceLoopEvent.PartialTranscript(event.text))
                            is STTStreamEvent.SpeechEnded -> {
                                android.util.Log.i(TAG, "STT SpeechEnded in state=${_uiState.value.state.statusTitle}")
                                if (_uiState.value.state == VoiceLoopState.Listening) {
                                    dispatch(VoiceLoopEvent.EndSpeechDetected)
                                }
                            }
                            is STTStreamEvent.Final -> {
                                val trimmed = event.result.text.trim()
                                android.util.Log.i(TAG, "STT Final transcript chars=${trimmed.length}")
                                if (trimmed.isEmpty()) {
                                    dispatch(VoiceLoopEvent.EmptyTranscript)
                                } else {
                                    dispatch(VoiceLoopEvent.FinalTranscript(trimmed))
                                }
                            }
                        }
                    }
                } catch (_: CancellationException) {
                    // Expected on barge-in or stop
                } catch (error: Throwable) {
                    android.util.Log.w(TAG, "STT event stream error: ${error.message}")
                    val msg = error.message ?: "Transcription interrupted."
                    _uiState.update { it.copy(errorMessage = msg) }
                    dispatch(VoiceLoopEvent.Fail(msg))
                }
            }

            val audioStream = audioPipeline.startCapture()
            captureJob = scope.launch {
                try {
                    audioStream.collect { chunk ->
                        _uiState.update { it.copy(audioLevel = chunk.rmsLevel.toDouble()) }
                        session.sendAudioChunk(chunk.pcm16kMonoInt16)
                    }
                } catch (_: CancellationException) {
                    // Normal stop
                } catch (error: Throwable) {
                    val msg = error.message ?: "Microphone capture failed."
                    _uiState.update { it.copy(errorMessage = msg) }
                    dispatch(VoiceLoopEvent.Fail(msg))
                }
            }
        } catch (error: Throwable) {
            val msg = error.message ?: "Voice input failed."
            _uiState.update { it.copy(errorMessage = msg) }
            dispatch(VoiceLoopEvent.Fail(msg))
        }
    }

    private suspend fun beginLLMAndTTSTurn(transcript: String) {
        llmTurnJob?.cancel()
        ttsPlaybackJob?.cancel()
        activeTTSSession?.let {
            it.cancel()
            activeTTSSession = null
        }

        val prefs = preferencesProvider()
        val chatModel = chatModelResolver(prefs)
        val ttsModel = prefs.resolvedTTSModel
        val userTurn = ChatTurn(role = MessageRole.USER, content = transcript, isVoiceOrigin = true)

        llmTurnJob = scope.launch {
            try {
                val context = conversationContextProvider()
                val baseVoicePrompt = ConversationCompactor.systemPrompt(prefs.voiceSystemPrompt, context.memory)
                val fullVoicePrompt = buildString {
                    append(baseVoicePrompt)
                    if (!context.userMemoryPrompt.isNullOrBlank()) {
                        append("\n\n").append(context.userMemoryPrompt)
                    }
                    if (!context.knowledgePromptIndex.isNullOrBlank()) {
                        append("\n\n").append(context.knowledgePromptIndex)
                    }
                }
                val request = LLMGenerationRequest(
                    conversationID = context.conversationID,
                    modelID = chatModel.id,
                    messages = context.history + userTurn,
                    systemPrompt = fullVoicePrompt,
                    maxTokens = minOf(prefs.maxResponseTokens, 768),
                    temperature = prefs.temperature,
                    topP = prefs.topP,
                    captureThinking = false,
                    reasoningBudget = null,
                    contextSize = llmRuntime.activeContextSize() ?: resolvedContextTokensProvider(),
                )

                var ttsSession: TTSStreamingSession? = null
                val canSpeak = !_uiState.value.isSpeakerMuted && downloadRuntime.isInstalled(ttsModel.id)
                val turnStartNano = System.nanoTime()
                var firstTokenNano = 0L
                var dispatchedFirstClause = false
                android.util.Log.i(TAG, "Starting voice LLM+TTS turn transcriptChars=${transcript.length} canSpeak=$canSpeak")
                if (canSpeak) {
                    try {
                        if (ttsRuntime.loadedTTSModelID() != ttsModel.id) {
                            ttsRuntime.loadTTSModel(ttsModel, prefs.selectedVoice)
                        }
                        // VoiceLoopViewModel chunks clean sentences via SentenceChunker(fastFirstClause = true)
                        // before calling writeText, so each payload synthesizes immediately while LLM streams.
                        val session = ttsRuntime.startStreamingSession(
                            voice = prefs.selectedVoice,
                            speed = prefs.ttsSpeed,
                            accumulateSentences = false,
                        )
                        ttsSession = session
                        activeTTSSession = session

                        ttsPlaybackJob = scope.launch {
                            var receivedAudio = false
                            var chunkCount = 0
                            var totalSamples = 0
                            try {
                                session.audioChunks.collect { chunk ->
                                    if (_uiState.value.isSpeakerMuted) return@collect
                                    if (chunk.samples.isNotEmpty()) {
                                        chunkCount += 1
                                        totalSamples += chunk.samples.size
                                        if (!receivedAudio) {
                                            receivedAudio = true
                                            val nowNano = System.nanoTime()
                                            val firstTokenToFirstAudioMs = if (firstTokenNano > 0L) {
                                                (nowNano - firstTokenNano) / 1_000_000L
                                            } else {
                                                -1L
                                            }
                                            val turnToFirstAudioMs = (nowNano - turnStartNano) / 1_000_000L
                                            android.util.Log.i(
                                                TAG,
                                                "First TTS audio chunk ready samples=${chunk.samples.size} rate=${chunk.sampleRate} firstTokenToFirstAudioMs=$firstTokenToFirstAudioMs turnToFirstAudioMs=$turnToFirstAudioMs",
                                            )
                                            dispatch(VoiceLoopEvent.FirstAudioChunkReady)
                                        }
                                        _uiState.update { it.copy(audioLevel = computeRms(chunk.samples)) }
                                        audioPipeline.enqueuePlayback(chunk)
                                    }
                                }
                                android.util.Log.i(
                                    TAG,
                                    "TTS audio stream finished chunks=$chunkCount totalSamples=$totalSamples",
                                )
                                if (receivedAudio && !_uiState.value.isSpeakerMuted) {
                                    audioPipeline.waitForPlaybackCompletion()
                                    if (!_uiState.value.isSpeakerMuted) {
                                        _uiState.update { it.copy(audioLevel = 0.0) }
                                        dispatch(VoiceLoopEvent.PlaybackCompleted)
                                    }
                                }
                            } catch (_: CancellationException) {
                                // Barge-in or mute
                            } catch (error: Throwable) {
                                android.util.Log.w(TAG, "TTS playback stream error: ${error.message}")
                                _uiState.update { it.copy(audioLevel = 0.0) }
                                if (_uiState.value.state == VoiceLoopState.Speaking) {
                                    dispatch(VoiceLoopEvent.PlaybackCompleted)
                                }
                            }
                        }
                    } catch (error: Throwable) {
                        android.util.Log.w(TAG, "TTS streaming session failed to start: ${error.message}")
                        ttsSession = null
                    }
                }

                val chunker = SentenceChunker(cleanMarkdownForSpeech = true, fastFirstClause = true)
                val fullReply = StringBuilder()
                val accumulatedThinking = StringBuilder()
                var finalStats: GenerationStats? = null
                var didEmitFirstToken = false

                llmRuntime.streamCompletion(request).collect { event ->
                    when (event) {
                        is LLMStreamEvent.ThinkingDelta -> accumulatedThinking.append(event.delta)
                        is LLMStreamEvent.TextDelta -> {
                            if (!didEmitFirstToken && event.delta.isNotEmpty()) {
                                didEmitFirstToken = true
                                firstTokenNano = System.nanoTime()
                                val ttftMs = (firstTokenNano - turnStartNano) / 1_000_000L
                                android.util.Log.i(TAG, "First voice LLM token arrived ttftMs=$ttftMs")
                                dispatch(VoiceLoopEvent.FirstAssistantToken)
                            }
                            fullReply.append(event.delta)
                            dispatch(VoiceLoopEvent.AssistantTextDelta(event.delta))
                            if (ttsSession != null && !_uiState.value.isSpeakerMuted) {
                                for (sentence in chunker.append(event.delta)) {
                                    if (!dispatchedFirstClause) {
                                        dispatchedFirstClause = true
                                        val deltaMs = if (firstTokenNano > 0L) {
                                            (System.nanoTime() - firstTokenNano) / 1_000_000L
                                        } else {
                                            0L
                                        }
                                        android.util.Log.i(
                                            TAG,
                                            "Dispatched first TTS clause chars=${sentence.length} afterFirstTokenMs=$deltaMs",
                                        )
                                    }
                                    runCatching { ttsSession.writeText(sentence) }
                                }
                            }
                        }
                        is LLMStreamEvent.Completed -> finalStats = event.stats
                        is LLMStreamEvent.ToolStatus -> Unit
                    }
                }

                if (ttsSession != null && !_uiState.value.isSpeakerMuted) {
                    chunker.flush()?.let { tail -> runCatching { ttsSession.writeText(tail) } }
                    runCatching { ttsSession.finishText() }
                }

                val replyText = fullReply.toString()
                if (replyText.isNotBlank()) {
                    onVoiceTurnCompleted?.invoke(
                        transcript,
                        replyText,
                        accumulatedThinking.toString().ifEmpty { null },
                        finalStats,
                    )
                }

                if (ttsSession != null && !_uiState.value.isSpeakerMuted) {
                    ttsPlaybackJob?.join()
                    ttsPlaybackJob = null
                    activeTTSSession = null
                }

                dispatch(VoiceLoopEvent.AssistantFinishedText)
                onDiagnosticsChanged?.invoke()
            } catch (_: CancellationException) {
                // Expected on barge-in or stop
            } catch (error: Throwable) {
                val msg = error.message ?: "Voice reply failed."
                _uiState.update { it.copy(errorMessage = msg) }
                dispatch(VoiceLoopEvent.Fail(msg))
            }
        }
    }

    companion object {
        private const val TAG = "SalkVoice"

        private fun computeRms(samples: FloatArray): Double {
            if (samples.isEmpty()) return 0.0
            val step = maxOf(1, samples.size / 128)
            var sumSq = 0.0
            var count = 0
            var idx = 0
            while (idx < samples.size) {
                val s = samples[idx].toDouble()
                sumSq += s * s
                count += 1
                idx += step
            }
            if (count == 0) return 0.0
            return minOf(1.0, sqrt(sumSq / count.toDouble()) * 3.2)
        }
    }
}
