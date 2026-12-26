package com.binarybears.salk.core.voice

import kotlinx.serialization.Serializable

/** Voice interaction cadence supported by Salk's local voice pipeline. */
@Serializable
enum class VoiceMode {
    /** Hold or tap once to dictate a single turn. */
    PUSH_TO_TALK,

    /** Continuous hands-free conversational loop (listening -> transcribing -> thinking -> speaking -> listening). */
    HANDS_FREE_LOOP,
}

/** Explicit states of Salk's local voice loop. */
sealed class VoiceLoopState {
    data object Idle : VoiceLoopState()
    data object Listening : VoiceLoopState()
    data object Transcribing : VoiceLoopState()
    data object Thinking : VoiceLoopState()
    data object Speaking : VoiceLoopState()
    data class Error(val message: String) : VoiceLoopState()

    val isActive: Boolean
        get() = this is Listening || this is Transcribing || this is Thinking || this is Speaking

    val isListening: Boolean get() = this is Listening
    val isSpeaking: Boolean get() = this is Speaking
    val isThinking: Boolean get() = this is Thinking
    val isTranscribing: Boolean get() = this is Transcribing

    val statusTitle: String
        get() = when (this) {
            is Idle -> "Ready"
            is Listening -> "Listening"
            is Transcribing -> "Transcribing"
            is Thinking -> "Thinking"
            is Speaking -> "Speaking"
            is Error -> "Voice Error"
        }

    fun statusBadge(hardwareAccel: Boolean, speakerMuted: Boolean): String = when (this) {
        is Idle -> "Offline Voice Ready"
        is Listening -> if (hardwareAccel) "Listening · On-Device STT" else "Listening · Local STT"
        is Transcribing -> "Transcribing · On-Device"
        is Thinking -> if (speakerMuted) "Thinking · Local (Muted)" else "Thinking · On-Device"
        is Speaking -> "Speaking · Local TTS"
        is Error -> message
    }
}

/** Inputs driving [VoiceLoopStateMachine]. */
sealed class VoiceLoopEvent {
    data class Start(val mode: VoiceMode) : VoiceLoopEvent()
    data object Stop : VoiceLoopEvent()
    data object EndSpeechDetected : VoiceLoopEvent()
    data class PartialTranscript(val text: String) : VoiceLoopEvent()
    data class FinalTranscript(val text: String) : VoiceLoopEvent()
    data object EmptyTranscript : VoiceLoopEvent()
    data object FirstAssistantToken : VoiceLoopEvent()
    data class AssistantTextDelta(val delta: String) : VoiceLoopEvent()
    data object FirstAudioChunkReady : VoiceLoopEvent()
    data object AssistantFinishedText : VoiceLoopEvent()
    data object PlaybackCompleted : VoiceLoopEvent()
    data object BargeIn : VoiceLoopEvent()
    data object ToggleSpeakerMute : VoiceLoopEvent()
    data class SetSpeakerMuted(val muted: Boolean) : VoiceLoopEvent()
    data object ToggleMicMute : VoiceLoopEvent()
    data class SetMicMuted(val muted: Boolean) : VoiceLoopEvent()
    data class Fail(val message: String) : VoiceLoopEvent()
    data object ClearError : VoiceLoopEvent()
}

/** Side-effect commands emitted by [VoiceLoopStateMachine] for the ViewModel/Coordinator to execute. */
sealed class VoiceLoopEffect {
    data object StartMicrophoneCapture : VoiceLoopEffect()
    data object StopMicrophoneCapture : VoiceLoopEffect()
    data object FinishTranscription : VoiceLoopEffect()
    data class SubmitTranscriptToLLM(val transcript: String) : VoiceLoopEffect()
    data object CancelLLMGeneration : VoiceLoopEffect()
    data object CancelTTSSynthesis : VoiceLoopEffect()
    data object StopAudioPlaybackImmediately : VoiceLoopEffect()
    data class SetSpeakerMuted(val muted: Boolean) : VoiceLoopEffect()
    data object DeactivateAudioSession : VoiceLoopEffect()
}

/**
 * Deterministic state machine for Push-to-Talk, hands-free Voice Loop, instant barge-in,
 * and independent speaker/microphone mute controls.
 */
data class VoiceLoopStateMachine(
    val state: VoiceLoopState = VoiceLoopState.Idle,
    val mode: VoiceMode = VoiceMode.HANDS_FREE_LOOP,
    val isSpeakerMuted: Boolean = false,
    val isMicMuted: Boolean = false,
    val livePartialTranscript: String = "",
    val liveAssistantText: String = "",
    val assistantTextCompleted: Boolean = false,
) {
    fun handle(event: VoiceLoopEvent): Pair<VoiceLoopStateMachine, List<VoiceLoopEffect>> = when (event) {
        is VoiceLoopEvent.Start -> copy(
            mode = event.mode,
            isMicMuted = false,
            livePartialTranscript = "",
            liveAssistantText = "",
            assistantTextCompleted = false,
            state = VoiceLoopState.Listening,
        ) to listOf(VoiceLoopEffect.StartMicrophoneCapture)

        is VoiceLoopEvent.Stop -> {
            val wasActive = state.isActive
            val next = copy(
                state = VoiceLoopState.Idle,
                livePartialTranscript = "",
                liveAssistantText = "",
                assistantTextCompleted = false,
            )
            val effects = if (wasActive) {
                listOf(
                    VoiceLoopEffect.StopMicrophoneCapture,
                    VoiceLoopEffect.CancelLLMGeneration,
                    VoiceLoopEffect.CancelTTSSynthesis,
                    VoiceLoopEffect.StopAudioPlaybackImmediately,
                    VoiceLoopEffect.DeactivateAudioSession,
                )
            } else {
                listOf(VoiceLoopEffect.DeactivateAudioSession)
            }
            next to effects
        }

        is VoiceLoopEvent.EndSpeechDetected -> {
            if (state != VoiceLoopState.Listening) {
                this to emptyList()
            } else {
                copy(state = VoiceLoopState.Transcribing) to listOf(
                    VoiceLoopEffect.StopMicrophoneCapture,
                    VoiceLoopEffect.FinishTranscription,
                )
            }
        }

        is VoiceLoopEvent.PartialTranscript -> {
            if (state == VoiceLoopState.Listening || state == VoiceLoopState.Transcribing) {
                copy(livePartialTranscript = event.text) to emptyList()
            } else {
                this to emptyList()
            }
        }

        is VoiceLoopEvent.FinalTranscript -> {
            if (state != VoiceLoopState.Listening && state != VoiceLoopState.Transcribing) {
                this to emptyList()
            } else {
                val trimmed = event.text.trim()
                if (trimmed.isEmpty()) {
                    handleEmptyTranscript()
                } else {
                    copy(
                        livePartialTranscript = trimmed,
                        liveAssistantText = "",
                        assistantTextCompleted = false,
                        state = VoiceLoopState.Thinking,
                    ) to listOf(
                        VoiceLoopEffect.StopMicrophoneCapture,
                        VoiceLoopEffect.SubmitTranscriptToLLM(trimmed),
                    )
                }
            }
        }

        is VoiceLoopEvent.EmptyTranscript -> {
            if (state != VoiceLoopState.Listening && state != VoiceLoopState.Transcribing) {
                this to emptyList()
            } else {
                handleEmptyTranscript()
            }
        }

        is VoiceLoopEvent.FirstAssistantToken -> this to emptyList()

        is VoiceLoopEvent.AssistantTextDelta -> {
            if (state == VoiceLoopState.Thinking || state == VoiceLoopState.Speaking) {
                copy(liveAssistantText = liveAssistantText + event.delta) to emptyList()
            } else {
                this to emptyList()
            }
        }

        is VoiceLoopEvent.FirstAudioChunkReady -> {
            if (state != VoiceLoopState.Thinking || isSpeakerMuted) {
                this to emptyList()
            } else {
                copy(state = VoiceLoopState.Speaking) to emptyList()
            }
        }

        is VoiceLoopEvent.AssistantFinishedText -> {
            if (state != VoiceLoopState.Thinking && state != VoiceLoopState.Speaking) {
                this to emptyList()
            } else {
                val updated = copy(assistantTextCompleted = true)
                if (updated.state == VoiceLoopState.Thinking) {
                    updated.completeTurnAndAdvance()
                } else {
                    updated to emptyList()
                }
            }
        }

        is VoiceLoopEvent.PlaybackCompleted -> {
            if (state != VoiceLoopState.Speaking) {
                this to emptyList()
            } else if (assistantTextCompleted) {
                completeTurnAndAdvance()
            } else {
                copy(state = VoiceLoopState.Thinking) to emptyList()
            }
        }

        is VoiceLoopEvent.BargeIn -> {
            if (state != VoiceLoopState.Thinking && state != VoiceLoopState.Speaking && state != VoiceLoopState.Transcribing) {
                this to emptyList()
            } else {
                val effects = mutableListOf<VoiceLoopEffect>(
                    VoiceLoopEffect.CancelLLMGeneration,
                    VoiceLoopEffect.CancelTTSSynthesis,
                    VoiceLoopEffect.StopAudioPlaybackImmediately,
                )
                if (mode == VoiceMode.HANDS_FREE_LOOP) {
                    effects.add(VoiceLoopEffect.StartMicrophoneCapture)
                    copy(
                        livePartialTranscript = "",
                        liveAssistantText = "",
                        assistantTextCompleted = false,
                        isMicMuted = false,
                        state = VoiceLoopState.Listening,
                    ) to effects
                } else {
                    effects.add(VoiceLoopEffect.DeactivateAudioSession)
                    copy(
                        livePartialTranscript = "",
                        liveAssistantText = "",
                        assistantTextCompleted = false,
                        state = VoiceLoopState.Idle,
                    ) to effects
                }
            }
        }

        is VoiceLoopEvent.ToggleSpeakerMute -> applySpeakerMute(!isSpeakerMuted)
        is VoiceLoopEvent.SetSpeakerMuted -> applySpeakerMute(event.muted)
        is VoiceLoopEvent.ToggleMicMute -> applyMicMute(!isMicMuted)
        is VoiceLoopEvent.SetMicMuted -> applyMicMute(event.muted)

        is VoiceLoopEvent.Fail -> copy(
            state = VoiceLoopState.Error(event.message),
            assistantTextCompleted = false,
        ) to listOf(
            VoiceLoopEffect.StopMicrophoneCapture,
            VoiceLoopEffect.CancelLLMGeneration,
            VoiceLoopEffect.CancelTTSSynthesis,
            VoiceLoopEffect.StopAudioPlaybackImmediately,
            VoiceLoopEffect.DeactivateAudioSession,
        )

        is VoiceLoopEvent.ClearError -> {
            if (state is VoiceLoopState.Error) copy(state = VoiceLoopState.Idle) to emptyList()
            else this to emptyList()
        }
    }

    private fun handleEmptyTranscript(): Pair<VoiceLoopStateMachine, List<VoiceLoopEffect>> =
        if (mode == VoiceMode.HANDS_FREE_LOOP && !isMicMuted) {
            copy(livePartialTranscript = "", state = VoiceLoopState.Listening) to
                listOf(VoiceLoopEffect.StartMicrophoneCapture)
        } else {
            copy(livePartialTranscript = "", state = VoiceLoopState.Idle) to
                listOf(VoiceLoopEffect.StopMicrophoneCapture, VoiceLoopEffect.DeactivateAudioSession)
        }

    private fun completeTurnAndAdvance(): Pair<VoiceLoopStateMachine, List<VoiceLoopEffect>> =
        if (mode == VoiceMode.HANDS_FREE_LOOP && !isMicMuted) {
            copy(
                assistantTextCompleted = false,
                livePartialTranscript = "",
                state = VoiceLoopState.Listening,
            ) to listOf(VoiceLoopEffect.StartMicrophoneCapture)
        } else {
            copy(
                assistantTextCompleted = false,
                state = VoiceLoopState.Idle,
            ) to listOf(VoiceLoopEffect.DeactivateAudioSession)
        }

    private fun applySpeakerMute(muted: Boolean): Pair<VoiceLoopStateMachine, List<VoiceLoopEffect>> {
        if (isSpeakerMuted == muted) return this to emptyList()
        var next = copy(isSpeakerMuted = muted)
        val effects = mutableListOf<VoiceLoopEffect>(VoiceLoopEffect.SetSpeakerMuted(muted))
        if (muted && state == VoiceLoopState.Speaking) {
            effects.add(VoiceLoopEffect.CancelTTSSynthesis)
            effects.add(VoiceLoopEffect.StopAudioPlaybackImmediately)
            if (assistantTextCompleted) {
                val (advanced, advanceEffects) = next.completeTurnAndAdvance()
                next = advanced
                effects.addAll(advanceEffects)
            } else {
                next = next.copy(state = VoiceLoopState.Thinking)
            }
        }
        return next to effects
    }

    private fun applyMicMute(muted: Boolean): Pair<VoiceLoopStateMachine, List<VoiceLoopEffect>> {
        if (isMicMuted == muted) return this to emptyList()
        val next = copy(isMicMuted = muted)
        if (state != VoiceLoopState.Listening) return next to emptyList()
        return next to listOf(
            if (muted) VoiceLoopEffect.StopMicrophoneCapture else VoiceLoopEffect.StartMicrophoneCapture,
        )
    }
}
