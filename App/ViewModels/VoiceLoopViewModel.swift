import Foundation
import Observation
import SalkCore

/// Main-actor ViewModel orchestrating Push-to-Talk dictation and hands-free local Voice Loop
/// (`idle -> listening -> transcribing -> thinking -> speaking -> listening`) with live RMS
/// audio levels, instant barge-in interrupt, speaker mute (silent streaming transcript), and mic mute.
@MainActor
@Observable
public final class VoiceLoopViewModel {

    // MARK: - Observable State

    public private(set) var stateMachine = VoiceLoopStateMachine()
    public private(set) var audioLevel: Double = 0.0
    public private(set) var usesCoreMLANE: Bool = false
    public private(set) var isPushToTalkRecording: Bool = false
    public private(set) var isPreparingModels: Bool = false
    public private(set) var preparationStatus: String?
    public private(set) var errorMessage: String?

    /// A problem with dictation, to show in the chat. Problems in voice mode have their own screen.
    public var dictationErrorMessage: String? {
        stateMachine.state == .idle ? errorMessage : nil
    }

    public var state: VoiceLoopState { stateMachine.state }
    public var mode: VoiceMode { stateMachine.mode }
    public var isSpeakerMuted: Bool { stateMachine.isSpeakerMuted }
    public var isMicMuted: Bool { stateMachine.isMicMuted }
    public var livePartialTranscript: String { stateMachine.livePartialTranscript }
    public var liveAssistantText: String { stateMachine.liveAssistantText }

    // MARK: - Dependencies

    private let llmRuntime: any LLMRuntimeProtocol
    private let sttRuntime: any STTRuntimeProtocol
    private let ttsRuntime: any TTSRuntimeProtocol
    private let downloadRuntime: any ModelDownloadRuntimeProtocol
    private let audioPipeline: any AudioPipelineProtocol
    private let preferencesProvider: @MainActor () -> AppPreferences
    private let resolvedContextTokensProvider: (@MainActor () -> Int)?
    private let conversationContextProvider: @MainActor () async -> VoiceConversationContext
    private let onVoiceTurnCompleted: (@MainActor (_ userTranscript: String, _ assistantReply: String, _ thinking: String?, _ stats: GenerationStats?) -> Void)?
    private let onDictationCompleted: (@MainActor (String) -> Void)?
    private let onDiagnosticsChanged: (@MainActor () async -> Void)?

    /// 6–8 GB iPhones (`< 9.5 GiB` physical RAM) keep at most ONE voice model (`STT` OR `TTS`)
    /// resident alongside the active Chat LLM so Voice Loop never triggers iOS Jetsam OOM.
    private static let voiceCoResidencyMinRamBytes: UInt64 = 10_200_547_328

    private var shouldConserveVoiceMemory: Bool {
        preferencesProvider().lowMemoryVoiceMode
            || ProcessInfo.processInfo.physicalMemory < Self.voiceCoResidencyMinRamBytes
    }

    private func targetContextTokens(for prefs: AppPreferences) -> Int {
        let base = resolvedContextTokensProvider?() ?? prefs.contextWindow.tokenCount
        return shouldConserveVoiceMemory ? min(base, 4096) : base
    }

    // MARK: - Active Session Handles

    private var activeSTTSession: (any STTStreamingSessionProtocol)?
    private var activeTTSSession: (any TTSStreamingSessionProtocol)?
    private var captureTask: Task<Void, Never>?
    private var sttEventsTask: Task<Void, Never>?
    private var llmTurnTask: Task<Void, Never>?
    private var ttsPlaybackTask: Task<Void, Never>?
    private var pttCaptureTask: Task<Void, Never>?
    private var pttBuffer = Data()

    // MARK: - Init

    public init(
        llmRuntime: any LLMRuntimeProtocol,
        sttRuntime: any STTRuntimeProtocol,
        ttsRuntime: any TTSRuntimeProtocol,
        downloadRuntime: any ModelDownloadRuntimeProtocol,
        audioPipeline: any AudioPipelineProtocol,
        preferencesProvider: @escaping @MainActor () -> AppPreferences,
        resolvedContextTokensProvider: (@MainActor () -> Int)? = nil,
        conversationContextProvider: @escaping @MainActor () async -> VoiceConversationContext,
        onVoiceTurnCompleted: (@MainActor (_ userTranscript: String, _ assistantReply: String, _ thinking: String?, _ stats: GenerationStats?) -> Void)? = nil,
        onDictationCompleted: (@MainActor (String) -> Void)? = nil,
        onDiagnosticsChanged: (@MainActor () async -> Void)? = nil
    ) {
        self.llmRuntime = llmRuntime
        self.sttRuntime = sttRuntime
        self.ttsRuntime = ttsRuntime
        self.downloadRuntime = downloadRuntime
        self.audioPipeline = audioPipeline
        self.preferencesProvider = preferencesProvider
        self.resolvedContextTokensProvider = resolvedContextTokensProvider
        self.conversationContextProvider = conversationContextProvider
        self.onVoiceTurnCompleted = onVoiceTurnCompleted
        self.onDictationCompleted = onDictationCompleted
        self.onDiagnosticsChanged = onDiagnosticsChanged
    }

    // MARK: - Push-to-Talk Dictation (Composer Mic Button)

    public func togglePushToTalk() async {
        if isPushToTalkRecording {
            await finishPushToTalk()
        } else {
            await startPushToTalk()
        }
    }

    public func startPushToTalk() async {
        guard !isPushToTalkRecording else { return }
        errorMessage = nil

        let granted = await audioPipeline.requestMicrophonePermission()
        guard granted else {
            errorMessage = SalkRuntimeError.audioPermissionDenied.localizedDescription
            return
        }

        let prefs = preferencesProvider()
        let sttModel = prefs.resolvedSTTModel
        guard await downloadRuntime.isInstalled(modelID: sttModel.id) else {
            errorMessage = SalkRuntimeError.modelNotInstalled(modelID: sttModel.id).localizedDescription
            return
        }

        do {
            if await sttRuntime.loadedSTTModelID() != sttModel.id {
                isPreparingModels = true
                preparationStatus = "Waking up"
                defer {
                    isPreparingModels = false
                    preparationStatus = nil
                }
                try await sttRuntime.loadSTTModel(sttModel)
            }

            let diag = await sttRuntime.lastCoreMLDiagnostics()
            usesCoreMLANE = diag.encoder ?? sttModel.supportsCoreMLANE

            pttBuffer = Data()
            let stream = try await audioPipeline.startCapture()
            isPushToTalkRecording = true

            pttCaptureTask = Task { @MainActor [weak self] in
                guard let self else { return }
                do {
                    for try await chunk in stream {
                        if Task.isCancelled { break }
                        self.pttBuffer.append(chunk.pcm16kMonoInt16)
                        self.audioLevel = Double(chunk.rmsLevel)
                    }
                } catch is CancellationError {
                    // Normal stop
                } catch {
                    self.errorMessage = error.localizedDescription
                    self.isPushToTalkRecording = false
                    self.audioLevel = 0
                }
            }
        } catch {
            errorMessage = error.localizedDescription
            isPushToTalkRecording = false
            audioLevel = 0
        }
    }

    public func finishPushToTalk() async {
        guard isPushToTalkRecording else { return }
        isPushToTalkRecording = false
        pttCaptureTask?.cancel()
        pttCaptureTask = nil
        await audioPipeline.stopCapture()
        audioLevel = 0

        let capturedPCM = pttBuffer
        pttBuffer = Data()
        guard !capturedPCM.isEmpty else {
            await audioPipeline.deactivateSession()
            return
        }

        do {
            let result = try await sttRuntime.transcribe(
                pcm16kMonoInt16: capturedPCM,
                language: "en"
            )
            usesCoreMLANE = result.encoderUsedCoreML
            let trimmed = result.text.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmed.isEmpty {
                onDictationCompleted?(trimmed)
            }
        } catch {
            errorMessage = error.localizedDescription
        }

        if shouldConserveVoiceMemory {
            await sttRuntime.unloadSTTModel()
        }
        await audioPipeline.deactivateSession()
        await onDiagnosticsChanged?()
    }

    public func cancelPushToTalk() async {
        isPushToTalkRecording = false
        pttCaptureTask?.cancel()
        pttCaptureTask = nil
        pttBuffer = Data()
        audioLevel = 0
        await audioPipeline.stopCapture()
        await audioPipeline.deactivateSession()
    }

    // MARK: - Hands-Free Voice Loop

    public func startHandsFreeLoop() async {
        errorMessage = nil
        let granted = await audioPipeline.requestMicrophonePermission()
        guard granted else {
            let msg = SalkRuntimeError.audioPermissionDenied.localizedDescription
            errorMessage = msg
            await dispatch(.fail(msg))
            return
        }

        let prefs = preferencesProvider()
        let chatModel = prefs.resolvedChatModel
        let sttModel = prefs.resolvedSTTModel
        let ttsModel = prefs.resolvedTTSModel

        guard await downloadRuntime.isInstalled(modelID: chatModel.id) else {
            let msg = SalkRuntimeError.modelNotInstalled(modelID: chatModel.id).localizedDescription
            errorMessage = msg
            await dispatch(.fail(msg))
            return
        }
        guard await downloadRuntime.isInstalled(modelID: sttModel.id) else {
            let msg = SalkRuntimeError.modelNotInstalled(modelID: sttModel.id).localizedDescription
            errorMessage = msg
            await dispatch(.fail(msg))
            return
        }

        isPreparingModels = true
        defer {
            isPreparingModels = false
            preparationStatus = nil
        }

        let conserveMemory = shouldConserveVoiceMemory
        let targetCtx = targetContextTokens(for: prefs)

        do {
            // On 6–8 GB iPhones, never hold LLM + Parakeet ANE + Supertonic 3 simultaneously in RAM:
            // unload TTS before entering the listening phase; TTS will load on-demand after STT unloads.
            if conserveMemory, await ttsRuntime.loadedTTSModelID() != nil {
                await ttsRuntime.unloadTTSModel()
            }

            if await sttRuntime.loadedSTTModelID() != sttModel.id {
                preparationStatus = "Waking up"
                try await sttRuntime.loadSTTModel(sttModel)
            }
            let sttDiag = await sttRuntime.lastCoreMLDiagnostics()
            usesCoreMLANE = sttDiag.encoder ?? sttModel.supportsCoreMLANE

            if await llmRuntime.loadedChatModelID() != chatModel.id {
                preparationStatus = "Waking up"
                _ = try await llmRuntime.loadChatModel(
                    chatModel,
                    contextSize: targetCtx,
                    kvPolicy: prefs.kvCachePolicy
                )
            }

            if !conserveMemory,
               !stateMachine.isSpeakerMuted,
               await downloadRuntime.isInstalled(modelID: ttsModel.id),
               await ttsRuntime.loadedTTSModelID() != ttsModel.id {
                preparationStatus = "Waking up"
                try await ttsRuntime.loadTTSModel(ttsModel, voice: prefs.selectedVoice)
            }
        } catch {
            errorMessage = error.localizedDescription
            await dispatch(.fail(error.localizedDescription))
            return
        }

        await audioPipeline.setSpeakerMuted(stateMachine.isSpeakerMuted)
        await dispatch(.start(mode: .handsFreeLoop))
        await onDiagnosticsChanged?()
    }

    public func stopSession() async {
        await dispatch(.stop)
        audioLevel = 0
        if shouldConserveVoiceMemory {
            await sttRuntime.unloadSTTModel()
            await ttsRuntime.unloadTTSModel()
        }
        await onDiagnosticsChanged?()
    }

    /// Instant barge-in interrupt: stops TTS audio & cancels LLM generation and returns to listening.
    public func bargeIn() async {
        guard stateMachine.state == .thinking
                || stateMachine.state == .speaking
                || stateMachine.state == .transcribing else {
            return
        }
        await dispatch(.bargeIn)
    }

    /// Manually signals end of speech while listening (for noisy environments or immediate submission).
    public func finishListeningManually() async {
        guard stateMachine.state == .listening else { return }
        await dispatch(.endSpeechDetected)
    }

    public func toggleSpeakerMute() async {
        await dispatch(.toggleSpeakerMute)
    }

    public func setSpeakerMuted(_ muted: Bool) async {
        await dispatch(.setSpeakerMuted(muted))
    }

    public func toggleMicMute() async {
        await dispatch(.toggleMicMute)
    }

    public func setMicMuted(_ muted: Bool) async {
        await dispatch(.setMicMuted(muted))
    }

    public func dismissDictationError() {
        errorMessage = nil
    }

    public func clearError() async {
        errorMessage = nil
        await dispatch(.clearError)
    }

    // MARK: - State Machine Effect Runner

    private func dispatch(_ event: VoiceLoopEvent) async {
        let effects = stateMachine.handle(event)
        for effect in effects {
            await execute(effect)
        }
    }

    private func execute(_ effect: VoiceLoopEffect) async {
        switch effect {
        case .startMicrophoneCapture:
            await beginStreamingCapture()

        case .stopMicrophoneCapture:
            captureTask?.cancel()
            captureTask = nil
            audioLevel = 0
            await audioPipeline.stopCapture()

        case .finishTranscription:
            do {
                try await activeSTTSession?.finishAudio()
            } catch {
                errorMessage = error.localizedDescription
                await dispatch(.fail(error.localizedDescription))
            }

        case .submitTranscriptToLLM(let transcript):
            await beginLLMAndTTSTurn(transcript: transcript)

        case .cancelLLMGeneration:
            llmTurnTask?.cancel()
            llmTurnTask = nil
            await llmRuntime.cancelActiveGeneration()

        case .cancelTTSSynthesis:
            ttsPlaybackTask?.cancel()
            ttsPlaybackTask = nil
            if let tts = activeTTSSession {
                await tts.cancel()
                activeTTSSession = nil
            }

        case .stopAudioPlaybackImmediately:
            audioLevel = 0
            await audioPipeline.stopPlaybackImmediately()

        case .setSpeakerMuted(let muted):
            await audioPipeline.setSpeakerMuted(muted)

        case .deactivateAudioSession:
            sttEventsTask?.cancel()
            sttEventsTask = nil
            if let stt = activeSTTSession {
                await stt.cancel()
                activeSTTSession = nil
            }
            audioLevel = 0
            await audioPipeline.deactivateSession()
        }
    }

    // MARK: - Streaming STT Capture

    private func beginStreamingCapture() async {
        captureTask?.cancel()
        sttEventsTask?.cancel()
        if let previous = activeSTTSession {
            await previous.cancel()
            activeSTTSession = nil
        }

        do {
            let prefs = preferencesProvider()
            let sttModel = prefs.resolvedSTTModel
            if shouldConserveVoiceMemory, await ttsRuntime.loadedTTSModelID() != nil {
                await ttsRuntime.unloadTTSModel()
            }
            if await sttRuntime.loadedSTTModelID() != sttModel.id {
                try await sttRuntime.loadSTTModel(sttModel)
            }

            let session = try await sttRuntime.startStreamingSession(
                language: "en",
                endOfTurnSilenceMs: prefs.voicePauseTolerance.silenceMs
            )
            activeSTTSession = session

            sttEventsTask = Task { @MainActor [weak self] in
                guard let self else { return }
                do {
                    for try await event in session.events {
                        if Task.isCancelled { break }
                        switch event {
                        case .speechStarted:
                            break
                        case .partial(let text):
                            await self.dispatch(.partialTranscript(text))
                        case .speechEnded:
                            if self.stateMachine.state == .listening {
                                await self.dispatch(.endSpeechDetected)
                            }
                        case .final(let result):
                            self.usesCoreMLANE = result.encoderUsedCoreML
                            let trimmed = result.text.trimmingCharacters(in: .whitespacesAndNewlines)
                            if trimmed.isEmpty {
                                await self.dispatch(.emptyTranscript)
                            } else {
                                await self.dispatch(.finalTranscript(trimmed))
                            }
                        }
                    }
                } catch is CancellationError {
                    // Expected on barge-in or stop
                } catch {
                    self.errorMessage = error.localizedDescription
                    await self.dispatch(.fail(error.localizedDescription))
                }
            }

            let audioStream = try await audioPipeline.startCapture()
            captureTask = Task { @MainActor [weak self] in
                guard let self else { return }
                do {
                    for try await chunk in audioStream {
                        if Task.isCancelled { break }
                        self.audioLevel = Double(chunk.rmsLevel)
                        try await session.sendAudioChunk(chunk.pcm16kMonoInt16)
                    }
                } catch is CancellationError {
                    // Normal stop
                } catch {
                    self.errorMessage = error.localizedDescription
                    await self.dispatch(.fail(error.localizedDescription))
                }
            }
        } catch {
            errorMessage = error.localizedDescription
            await dispatch(.fail(error.localizedDescription))
        }
    }

    // MARK: - Streaming LLM + Duplex TTS Turn

    private func beginLLMAndTTSTurn(transcript: String) async {
        llmTurnTask?.cancel()
        ttsPlaybackTask?.cancel()
        if let prevTTS = activeTTSSession {
            await prevTTS.cancel()
            activeTTSSession = nil
        }

        let prefs = preferencesProvider()
        let chatModel = prefs.resolvedChatModel
        let ttsModel = prefs.resolvedTTSModel
        let userTurn = ChatTurn(role: .user, content: transcript, isVoiceOrigin: true)

        llmTurnTask = Task { @MainActor [weak self] in
            guard let self else { return }

            // Summing up a long chat can take a moment, and the person may interrupt meanwhile.
            let context = await self.conversationContextProvider()
            guard !Task.isCancelled else { return }
            let baseVoice = ConversationCompactor.systemPrompt(prefs.voiceSystemPrompt, memory: context.memory)
            var fullVoicePrompt = baseVoice
            if let mem = context.userMemoryPrompt, !mem.isEmpty {
                fullVoicePrompt += "\n\n\(mem)"
            }
            if let kb = context.knowledgePromptIndex, !kb.isEmpty {
                fullVoicePrompt += "\n\n\(kb)"
            }
            let targetCtx = self.targetContextTokens(for: prefs)
            let request = LLMGenerationRequest(
                conversationID: context.conversationID,
                modelID: chatModel.id,
                messages: context.history + [userTurn],
                systemPrompt: fullVoicePrompt,
                maxTokens: min(prefs.maxResponseTokens, 768),
                temperature: prefs.temperature,
                topP: prefs.topP,
                captureThinking: false,
                reasoningBudget: nil,
                contextSize: targetCtx
            )

            // Start duplex streaming TTS if speaker isn't muted and TTS model is installed.
            var ttsSession: (any TTSStreamingSessionProtocol)?
            let canSpeak: Bool
            if !self.stateMachine.isSpeakerMuted {
                canSpeak = await self.downloadRuntime.isInstalled(modelID: ttsModel.id)
            } else {
                canSpeak = false
            }

            if canSpeak {
                do {
                    // On 6–8 GB iPhones, release Parakeet STT before loading Supertonic 3 TTS so
                    // peak memory stays safely below Jetsam limits throughout the full Voice Loop.
                    if self.shouldConserveVoiceMemory, await self.sttRuntime.loadedSTTModelID() != nil {
                        await self.sttRuntime.unloadSTTModel()
                    }
                    let session = try await self.ttsRuntime.startStreamingSession(
                        voice: prefs.selectedVoice,
                        speed: prefs.ttsSpeed,
                        accumulateSentences: true
                    )
                    ttsSession = session
                    self.activeTTSSession = session

                    self.ttsPlaybackTask = Task { @MainActor [weak self] in
                        guard let self else { return }
                        var receivedAudio = false
                        do {
                            for try await chunk in session.audioChunks {
                                if Task.isCancelled || self.stateMachine.isSpeakerMuted { break }
                                if !chunk.samples.isEmpty {
                                    if !receivedAudio {
                                        receivedAudio = true
                                        await self.dispatch(.firstAudioChunkReady)
                                    }
                                    self.audioLevel = Self.computeRMS(samples: chunk.samples)
                                    try await self.audioPipeline.enqueuePlayback(chunk)
                                }
                            }
                            if !Task.isCancelled && receivedAudio && !self.stateMachine.isSpeakerMuted {
                                await self.audioPipeline.waitForPlaybackCompletion()
                                guard !Task.isCancelled, !self.stateMachine.isSpeakerMuted else { return }
                                self.audioLevel = 0
                                await self.dispatch(.playbackCompleted)
                            }
                        } catch is CancellationError {
                            // Barge-in or mute
                        } catch {
                            self.audioLevel = 0
                            if self.stateMachine.state == .speaking {
                                await self.dispatch(.playbackCompleted)
                            }
                        }
                    }
                } catch {
                    // Gracefully continue with text transcript even if TTS init fails.
                    ttsSession = nil
                }
            }

            var chunker = SentenceChunker(cleanMarkdownForSpeech: true)
            var fullReply = ""
            var accumulatedThinking = ""
            var finalStats: GenerationStats?
            var didEmitFirstToken = false

            let stream = await self.llmRuntime.streamCompletion(request)
            do {
                for try await event in stream {
                    if Task.isCancelled { break }
                    switch event {
                    case .thinkingDelta(let delta):
                        accumulatedThinking += delta
                    case .textDelta(let delta):
                        if !didEmitFirstToken {
                            didEmitFirstToken = true
                            await self.dispatch(.firstAssistantToken)
                        }
                        fullReply += delta
                        await self.dispatch(.assistantTextDelta(delta))

                        if let ttsSession, !self.stateMachine.isSpeakerMuted {
                            let sentences = chunker.append(delta)
                            for sentence in sentences {
                                try? await ttsSession.writeText(sentence)
                            }
                        }
                    case .toolStatus:
                        break
                    case .completed(let stats):
                        finalStats = stats
                    }
                }

                if Task.isCancelled { return }

                if let ttsSession, !self.stateMachine.isSpeakerMuted {
                    if let tail = chunker.flush() {
                        try? await ttsSession.writeText(tail)
                    }
                    try? await ttsSession.finishText()
                }

                if !fullReply.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    self.onVoiceTurnCompleted?(
                        transcript,
                        fullReply,
                        accumulatedThinking.isEmpty ? nil : accumulatedThinking,
                        finalStats
                    )
                }

                if ttsSession != nil && !self.stateMachine.isSpeakerMuted,
                   let playbackTask = self.ttsPlaybackTask {
                    await playbackTask.value
                    guard !Task.isCancelled else { return }
                    self.ttsPlaybackTask = nil
                    self.activeTTSSession = nil
                }

                guard !Task.isCancelled else { return }

                await self.dispatch(.assistantFinishedText)
                await self.onDiagnosticsChanged?()
            } catch is CancellationError {
                // Expected on barge-in or stop
            } catch {
                self.errorMessage = error.localizedDescription
                await self.dispatch(.fail(error.localizedDescription))
            }
        }
    }

    private static func computeRMS(samples: [Float]) -> Double {
        guard !samples.isEmpty else { return 0 }
        let strideStep = max(1, samples.count / 128)
        var sumSq: Double = 0
        var count = 0
        var idx = 0
        while idx < samples.count {
            let s = Double(samples[idx])
            sumSq += s * s
            count += 1
            idx += strideStep
        }
        guard count > 0 else { return 0 }
        return min(1.0, sqrt(sumSq / Double(count)) * 3.2)
    }
}
