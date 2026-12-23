import Foundation

/// Voice interaction cadence supported by Salk's local voice pipeline.
public enum VoiceMode: String, Codable, Sendable, Hashable, CaseIterable {
    /// Hold or tap once to dictate a single turn.
    case pushToTalk
    /// Continuous hands-free conversational loop (`listening → transcribing → thinking → speaking → listening`).
    case handsFreeLoop
}

/// Explicit states of Salk's local voice loop.
public enum VoiceLoopState: Sendable, Hashable {
    case idle
    case listening
    case transcribing
    case thinking
    case speaking
    case error(String)

    public var isActive: Bool {
        switch self {
        case .idle, .error:
            return false
        case .listening, .transcribing, .thinking, .speaking:
            return true
        }
    }

    public var isListening: Bool { self == .listening }
    public var isSpeaking: Bool { self == .speaking }
    public var isThinking: Bool { self == .thinking }
    public var isTranscribing: Bool { self == .transcribing }

    public var statusTitle: String {
        switch self {
        case .idle: "Ready"
        case .listening: "Listening"
        case .transcribing: "Transcribing"
        case .thinking: "Thinking"
        case .speaking: "Speaking"
        case .error: "Voice Error"
        }
    }

    public func statusBadge(usesCoreMLANE: Bool, speakerMuted: Bool) -> String {
        switch self {
        case .idle:
            return "Offline Voice Ready"
        case .listening:
            return usesCoreMLANE ? "Listening · Core ML" : "Listening · Local STT"
        case .transcribing:
            return usesCoreMLANE ? "Transcribing · Core ML" : "Transcribing · On-Device"
        case .thinking:
            return speakerMuted ? "Thinking · Metal (Muted)" : "Thinking · Metal"
        case .speaking:
            return "Speaking · Local TTS"
        case .error(let message):
            return message
        }
    }
}

/// Inputs driving `VoiceLoopStateMachine`.
public enum VoiceLoopEvent: Sendable, Hashable {
    case start(mode: VoiceMode)
    case stop
    case endSpeechDetected
    case partialTranscript(String)
    case finalTranscript(String)
    case emptyTranscript
    case firstAssistantToken
    case assistantTextDelta(String)
    case firstAudioChunkReady
    case assistantFinishedText
    case playbackCompleted
    case bargeIn
    case toggleSpeakerMute
    case setSpeakerMuted(Bool)
    case toggleMicMute
    case setMicMuted(Bool)
    case fail(String)
    case clearError
}

/// Side-effect commands emitted by `VoiceLoopStateMachine` for the ViewModel/Coordinator to execute.
public enum VoiceLoopEffect: Sendable, Hashable {
    case startMicrophoneCapture
    case stopMicrophoneCapture
    case finishTranscription
    case submitTranscriptToLLM(String)
    case cancelLLMGeneration
    case cancelTTSSynthesis
    case stopAudioPlaybackImmediately
    case setSpeakerMuted(Bool)
    case deactivateAudioSession
}

/// Deterministic state machine for Push-to-Talk, hands-free Voice Loop, instant barge-in,
/// and independent speaker/microphone mute controls.
public struct VoiceLoopStateMachine: Sendable, Hashable {
    public private(set) var state: VoiceLoopState = .idle
    public private(set) var mode: VoiceMode = .handsFreeLoop
    public private(set) var isSpeakerMuted: Bool = false
    public private(set) var isMicMuted: Bool = false
    public private(set) var livePartialTranscript: String = ""
    public private(set) var liveAssistantText: String = ""
    public private(set) var assistantTextCompleted: Bool = false

    public init(
        state: VoiceLoopState = .idle,
        mode: VoiceMode = .handsFreeLoop,
        isSpeakerMuted: Bool = false,
        isMicMuted: Bool = false
    ) {
        self.state = state
        self.mode = mode
        self.isSpeakerMuted = isSpeakerMuted
        self.isMicMuted = isMicMuted
    }

    @discardableResult
    public mutating func handle(_ event: VoiceLoopEvent) -> [VoiceLoopEffect] {
        switch event {
        case .start(let requestedMode):
            mode = requestedMode
            isMicMuted = false
            livePartialTranscript = ""
            liveAssistantText = ""
            assistantTextCompleted = false
            state = .listening
            return [.startMicrophoneCapture]

        case .stop:
            let wasActive = state.isActive
            state = .idle
            livePartialTranscript = ""
            liveAssistantText = ""
            assistantTextCompleted = false
            guard wasActive else { return [.deactivateAudioSession] }
            return [
                .stopMicrophoneCapture,
                .cancelLLMGeneration,
                .cancelTTSSynthesis,
                .stopAudioPlaybackImmediately,
                .deactivateAudioSession,
            ]

        case .endSpeechDetected:
            guard state == .listening else { return [] }
            state = .transcribing
            return [.stopMicrophoneCapture, .finishTranscription]

        case .partialTranscript(let text):
            if state == .listening || state == .transcribing {
                livePartialTranscript = text
            }
            return []

        case .finalTranscript(let rawText):
            guard state == .listening || state == .transcribing else { return [] }
            let trimmed = rawText.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else {
                return handleEmptyTranscript()
            }
            livePartialTranscript = trimmed
            liveAssistantText = ""
            assistantTextCompleted = false
            state = .thinking
            return [.stopMicrophoneCapture, .submitTranscriptToLLM(trimmed)]

        case .emptyTranscript:
            guard state == .listening || state == .transcribing else { return [] }
            return handleEmptyTranscript()

        case .firstAssistantToken:
            return []

        case .assistantTextDelta(let delta):
            if state == .thinking || state == .speaking {
                liveAssistantText.append(delta)
            }
            return []

        case .firstAudioChunkReady:
            guard state == .thinking else { return [] }
            if isSpeakerMuted {
                // Keep streaming the transcript silently without claiming to speak audio.
                return []
            }
            state = .speaking
            return []

        case .assistantFinishedText:
            guard state == .thinking || state == .speaking else { return [] }
            assistantTextCompleted = true
            if state == .thinking {
                // Either speaker was muted or no audio chunks arrived; advance loop immediately.
                return completeTurnAndAdvance()
            }
            // Still speaking audio; wait for `.playbackCompleted`.
            return []

        case .playbackCompleted:
            guard state == .speaking else { return [] }
            if assistantTextCompleted {
                return completeTurnAndAdvance()
            }
            // Audio caught up while tokens are still streaming; return to thinking until next chunk/finish.
            state = .thinking
            return []

        case .bargeIn:
            guard state == .thinking || state == .speaking || state == .transcribing else {
                return []
            }
            livePartialTranscript = ""
            liveAssistantText = ""
            assistantTextCompleted = false

            var effects: [VoiceLoopEffect] = [
                .cancelLLMGeneration,
                .cancelTTSSynthesis,
                .stopAudioPlaybackImmediately,
            ]

            if mode == .handsFreeLoop {
                isMicMuted = false
                state = .listening
                effects.append(.startMicrophoneCapture)
            } else {
                state = .idle
                effects.append(.deactivateAudioSession)
            }
            return effects

        case .toggleSpeakerMute:
            return applySpeakerMute(!isSpeakerMuted)

        case .setSpeakerMuted(let muted):
            return applySpeakerMute(muted)

        case .toggleMicMute:
            return applyMicMute(!isMicMuted)

        case .setMicMuted(let muted):
            return applyMicMute(muted)

        case .fail(let message):
            state = .error(message)
            assistantTextCompleted = false
            return [
                .stopMicrophoneCapture,
                .cancelLLMGeneration,
                .cancelTTSSynthesis,
                .stopAudioPlaybackImmediately,
                .deactivateAudioSession,
            ]

        case .clearError:
            if case .error = state {
                state = .idle
            }
            return []
        }
    }

    // MARK: - Private Transition Helpers

    private mutating func handleEmptyTranscript() -> [VoiceLoopEffect] {
        livePartialTranscript = ""
        if mode == .handsFreeLoop && !isMicMuted {
            state = .listening
            return [.startMicrophoneCapture]
        } else {
            state = .idle
            return [.stopMicrophoneCapture, .deactivateAudioSession]
        }
    }

    private mutating func completeTurnAndAdvance() -> [VoiceLoopEffect] {
        assistantTextCompleted = false
        if mode == .handsFreeLoop && !isMicMuted {
            livePartialTranscript = ""
            state = .listening
            return [.startMicrophoneCapture]
        } else {
            state = .idle
            return [.deactivateAudioSession]
        }
    }

    private mutating func applySpeakerMute(_ muted: Bool) -> [VoiceLoopEffect] {
        guard isSpeakerMuted != muted else { return [] }
        isSpeakerMuted = muted
        var effects: [VoiceLoopEffect] = [.setSpeakerMuted(muted)]

        if muted && state == .speaking {
            effects.append(.cancelTTSSynthesis)
            effects.append(.stopAudioPlaybackImmediately)
            if assistantTextCompleted {
                effects.append(contentsOf: completeTurnAndAdvance())
            } else {
                // Keep assistant text streaming silently in thinking state.
                state = .thinking
            }
        }
        return effects
    }

    private mutating func applyMicMute(_ muted: Bool) -> [VoiceLoopEffect] {
        guard isMicMuted != muted else { return [] }
        isMicMuted = muted
        guard state == .listening else { return [] }
        return muted ? [.stopMicrophoneCapture] : [.startMicrophoneCapture]
    }
}
