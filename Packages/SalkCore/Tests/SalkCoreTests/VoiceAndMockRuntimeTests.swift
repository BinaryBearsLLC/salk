import Foundation
import XCTest
@testable import SalkCore

final class VoiceAndMockRuntimeTests: XCTestCase {
    // MARK: - VoiceLoopStateMachine

    func testHandsFreeVoiceLoopFullCycle() {
        var machine = VoiceLoopStateMachine()
        XCTAssertEqual(machine.state, .idle)

        let startEffects = machine.handle(.start(mode: .handsFreeLoop))
        XCTAssertEqual(machine.state, .listening)
        XCTAssertEqual(startEffects, [.startMicrophoneCapture])

        machine.handle(.partialTranscript("How does Metal"))
        XCTAssertEqual(machine.livePartialTranscript, "How does Metal")

        let endSpeechEffects = machine.handle(.endSpeechDetected)
        XCTAssertEqual(machine.state, .transcribing)
        XCTAssertEqual(endSpeechEffects, [.stopMicrophoneCapture, .finishTranscription])

        let finalEffects = machine.handle(.finalTranscript("How does Metal Flash Attention work?"))
        XCTAssertEqual(machine.state, .thinking)
        XCTAssertEqual(finalEffects, [.stopMicrophoneCapture, .submitTranscriptToLLM("How does Metal Flash Attention work?")])

        machine.handle(.assistantTextDelta("It fuses attention tiles "))
        machine.handle(.firstAudioChunkReady)
        XCTAssertEqual(machine.state, .speaking)

        machine.handle(.assistantTextDelta("in fast GPU SRAM."))
        XCTAssertEqual(machine.handle(.assistantFinishedText), [])
        XCTAssertEqual(machine.state, .speaking)

        let afterPlayback = machine.handle(.playbackCompleted)
        XCTAssertEqual(machine.state, .listening)
        XCTAssertEqual(afterPlayback, [.startMicrophoneCapture])
    }

    func testBargeInInterruptsImmediatelyAndRestartsListeningInHandsFreeMode() {
        var machine = VoiceLoopStateMachine()
        machine.handle(.start(mode: .handsFreeLoop))
        machine.handle(.finalTranscript("Tell me a long story"))
        machine.handle(.firstAudioChunkReady)
        XCTAssertEqual(machine.state, .speaking)

        let effects = machine.handle(.bargeIn)
        XCTAssertEqual(machine.state, .listening)
        XCTAssertEqual(
            effects,
            [
                .cancelLLMGeneration,
                .cancelTTSSynthesis,
                .stopAudioPlaybackImmediately,
                .startMicrophoneCapture,
            ]
        )
    }

    func testPushToTalkReturnsToIdleAfterTurnAndBargeIn() {
        var machine = VoiceLoopStateMachine()
        machine.handle(.start(mode: .pushToTalk))
        machine.handle(.finalTranscript("Quick question"))
        machine.handle(.firstAudioChunkReady)
        machine.handle(.assistantFinishedText)

        let doneEffects = machine.handle(.playbackCompleted)
        XCTAssertEqual(machine.state, .idle)
        XCTAssertEqual(doneEffects, [.deactivateAudioSession])

        // Barge-in during Push-to-Talk returns to idle
        machine.handle(.start(mode: .pushToTalk))
        machine.handle(.finalTranscript("Another question"))
        let interruptEffects = machine.handle(.bargeIn)
        XCTAssertEqual(machine.state, .idle)
        XCTAssertEqual(
            interruptEffects,
            [
                .cancelLLMGeneration,
                .cancelTTSSynthesis,
                .stopAudioPlaybackImmediately,
                .deactivateAudioSession,
            ]
        )
    }

    func testSpeakerMuteSuppressesPlaybackWhileStreamingTranscriptSilently() {
        var machine = VoiceLoopStateMachine()
        machine.handle(.start(mode: .handsFreeLoop))
        machine.handle(.finalTranscript("Summarize offline AI"))
        machine.handle(.firstAudioChunkReady)
        XCTAssertEqual(machine.state, .speaking)

        // Mute mid-speech while tokens are still streaming
        let muteEffects = machine.handle(.toggleSpeakerMute)
        XCTAssertTrue(machine.isSpeakerMuted)
        XCTAssertEqual(machine.state, .thinking)
        XCTAssertEqual(
            muteEffects,
            [.setSpeakerMuted(true), .cancelTTSSynthesis, .stopAudioPlaybackImmediately]
        )

        // Subsequent audio ready events while muted keep state in .thinking
        XCTAssertEqual(machine.handle(.firstAudioChunkReady), [])
        XCTAssertEqual(machine.state, .thinking)

        // When text finishes while muted, hands-free loop advances to listening automatically
        let finishEffects = machine.handle(.assistantFinishedText)
        XCTAssertEqual(machine.state, .listening)
        XCTAssertEqual(finishEffects, [.startMicrophoneCapture])
    }

    func testMicMuteTogglesCaptureDuringListening() {
        var machine = VoiceLoopStateMachine()
        machine.handle(.start(mode: .handsFreeLoop))
        XCTAssertEqual(machine.handle(.toggleMicMute), [.stopMicrophoneCapture])
        XCTAssertTrue(machine.isMicMuted)
        XCTAssertEqual(machine.handle(.toggleMicMute), [.startMicrophoneCapture])
        XCTAssertFalse(machine.isMicMuted)
    }

    // MARK: - SentenceChunker

    func testSentenceChunkerStreamsAndRespectsAbbreviationsAndDecimals() {
        var chunker = SentenceChunker(minSentenceCharacters: 18, maxClauseCharacters: 140)
        var chunks: [String] = []

        let deltas = [
            "Dr. Jonas Salk ",
            "released the vaccine ",
            "at version 3.14 without ",
            "a patent. ",
            "It protected millions ",
            "of people! ",
            "Could you patent the sun?",
        ]

        for delta in deltas {
            chunks.append(contentsOf: chunker.append(delta))
        }
        if let tail = chunker.flush() {
            chunks.append(tail)
        }

        XCTAssertEqual(chunks.count, 3)
        XCTAssertEqual(chunks[0], "Dr. Jonas Salk released the vaccine at version 3.14 without a patent.")
        XCTAssertEqual(chunks[1], "It protected millions of people!")
        XCTAssertEqual(chunks[2], "Could you patent the sun?")
    }

    func testSentenceChunkerSoftSplitsLongClausesAndCleansMarkdown() {
        var chunker = SentenceChunker(minSentenceCharacters: 20, maxClauseCharacters: 80, cleanMarkdownForSpeech: true)
        let longText = "This **offline assistant** runs directly on Apple Silicon, keeps every single conversation completely private, and never sends a single packet to any cloud server"
        var chunks = chunker.append(longText)
        if let tail = chunker.flush() {
            chunks.append(tail)
        }

        XCTAssertGreaterThanOrEqual(chunks.count, 2)
        XCTAssertFalse(chunks.joined(separator: " ").contains("**"))
    }

    func testSentenceChunkerStripsCodeBlocksForSpeech() {
        let cleaned = SentenceChunker.cleanForSpeech("""
        Here is **Swift** code:
        ```swift
        let secret = 42
        ```
        Read [the docs](https://example.com) for more.
        """)
        XCTAssertEqual(cleaned, "Here is Swift code: Read the docs for more.")
    }

    // MARK: - MockSalkRuntime End-to-End Verification

    func testMockSalkRuntimeDownloadLoadStreamAndMemoryPressure() async throws {
        let runtime = MockSalkRuntime(
            tokenDelayNanoseconds: 0,
            downloadStepDelayNanoseconds: 0,
            downloadSteps: 3
        )

        // 1. Download default chat model
        let stream = await runtime.download(ModelCatalog.defaultChatModel)
        var progressEvents: [ModelDownloadProgress] = []
        for try await event in stream {
            progressEvents.append(event)
        }
        XCTAssertEqual(progressEvents.count, 3)
        XCTAssertTrue(progressEvents.last?.isVerifying == true)
        let installedChat = await runtime.isInstalled(modelID: ModelCatalog.defaultChatModel.id)
        XCTAssertTrue(installedChat)

        // 2. Load chat model with .auto KV policy (falls back from TurboQuant to Q8_0 Metal FA)
        let loadResult = try await runtime.loadChatModel(
            ModelCatalog.defaultChatModel,
            contextSize: ContextWindowPreset.standard8K.tokenCount,
            kvPolicy: .default
        )
        XCTAssertTrue(loadResult.usedFallback)
        XCTAssertEqual(loadResult.appliedAttempt, .q8MetalFA)

        // 3. Stream completion with thinking capture
        let convID = UUID()
        let request = LLMGenerationRequest(
            conversationID: convID,
            modelID: ModelCatalog.defaultChatModel.id,
            messages: [ChatTurn(role: .user, content: "Hello")],
            systemPrompt: AppPreferences.defaultSystemPrompt,
            captureThinking: true
        )
        var thinking = ""
        var text = ""
        var completedStats: GenerationStats?
        let completionStream = await runtime.streamCompletion(request)
        for try await event in completionStream {
            switch event {
            case .thinkingDelta(let d): thinking += d
            case .textDelta(let d): text += d
            case .toolStatus: break
            case .completed(let s): completedStats = s
            }
        }
        XCTAssertFalse(thinking.isEmpty)
        XCTAssertTrue(text.contains("Salk"))
        XCTAssertNotNil(completedStats)

        // 4. Load voice models and trigger critical memory pressure
        await runtime.installModelImmediately(ModelCatalog.defaultSTTModel)
        await runtime.installModelImmediately(ModelCatalog.defaultTTSModel)
        try await runtime.loadSTTModel(ModelCatalog.defaultSTTModel)
        try await runtime.loadTTSModel(ModelCatalog.defaultTTSModel, voice: .f1)

        let sttResult = try await runtime.transcribe(pcm16kMonoInt16: Data(repeating: 1, count: 320), language: "en")
        XCTAssertTrue(sttResult.encoderUsedCoreML)

        let ttsChunk = try await runtime.synthesize(text: "Hello offline world", voice: .f1, speed: 1.0)
        XCTAssertGreaterThan(ttsChunk.samples.count, 0)

        let actions = await runtime.handleMemoryPressure(level: .critical)
        XCTAssertEqual(actions, [.unloadIdleVoice, .clearAutoCaches, .unloadLLM])
        let loadedChatAfter = await runtime.loadedChatModelID()
        let loadedSTTAfter = await runtime.loadedSTTModelID()
        let loadedTTSAfter = await runtime.loadedTTSModelID()
        XCTAssertNil(loadedChatAfter)
        XCTAssertNil(loadedSTTAfter)
        XCTAssertNil(loadedTTSAfter)
    }

    func testTTSAudioChunkInt16Conversion() {
        let int16Samples: [Int16] = [0, 16384, -16384]
        let data = int16Samples.withUnsafeBytes { Data($0) }
        let chunk = TTSAudioChunk(pcmInt16Data: data, sampleRate: 24_000, channels: 1, isFinal: true)
        XCTAssertEqual(chunk.samples.count, 3)
        XCTAssertEqual(chunk.samples[0], 0.0, accuracy: 0.001)
        XCTAssertEqual(chunk.samples[1], 0.5, accuracy: 0.001)
        XCTAssertEqual(chunk.samples[2], -0.5, accuracy: 0.001)
    }
}
