import Foundation
import SalkCore
import XCTest
@testable import Salk

final class VoiceLoopViewModelTests: XCTestCase {

    @MainActor
    func testHandsFreeVoiceLoopCompletesCyclePlaysAudioAndRecordsTurn() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: ModelCatalog.fullPack,
            scriptedReplyTokens: [
                "Jonas Salk gave away the polio vaccine freely. ",
                "Salk brings that same open spirit to offline AI."
            ],
            scriptedTranscript: "Tell me about Jonas Salk.",
            tokenDelayNanoseconds: 5_000_000
        )
        defer { harness.tearDown() }

        await harness.appViewModel.bootstrap()
        let voiceVM = harness.voiceLoopViewModel

        await voiceVM.startHandsFreeLoop()
        XCTAssertEqual(voiceVM.state, .listening)
        XCTAssertTrue(voiceVM.usesCoreMLANE)

        // Wait for initial microphone capture chunk to flow through captureTask.
        await SalkTestFactory.waitUntil(
            timeoutSeconds: 3.0,
            description: "initial audio chunk RMS to be observed while listening"
        ) {
            voiceVM.audioLevel > 0
        }

        await voiceVM.finishListeningManually()

        // Wait until STT -> LLM -> TTS finishes and hands-free loop advances back to listening.
        await SalkTestFactory.waitUntil(
            timeoutSeconds: 5.0,
            description: "voice loop turn to complete, persist in chat, and return to listening"
        ) {
            harness.chatViewModel.messages.count == 2 && voiceVM.state == .listening
        }

        let playbackChunks = await harness.runtime.playbackChunksReceived
        XCTAssertGreaterThan(playbackChunks, 0)

        XCTAssertEqual(harness.chatViewModel.messages[0].role, .user)
        XCTAssertEqual(harness.chatViewModel.messages[0].content, "Tell me about Jonas Salk.")
        XCTAssertTrue(harness.chatViewModel.messages[0].isVoiceOrigin)

        XCTAssertEqual(harness.chatViewModel.messages[1].role, .assistant)
        XCTAssertTrue(harness.chatViewModel.messages[1].content.contains("Jonas Salk"))
        XCTAssertTrue(harness.chatViewModel.messages[1].isVoiceOrigin)

        await voiceVM.stopSession()
        XCTAssertEqual(voiceVM.state, .idle)
        let deactivations = await harness.runtime.sessionDeactivatedCount
        XCTAssertGreaterThanOrEqual(deactivations, 1)
    }

    @MainActor
    func testBargeInInterruptsGenerationStopsPlaybackAndReturnsToListening() async throws {
        let slowSentences = (1...14).map { "Sentence number \($0) runs completely offline on Apple Silicon. " }
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: ModelCatalog.fullPack,
            scriptedReplyTokens: slowSentences,
            scriptedTranscript: "Give me a detailed local explanation.",
            tokenDelayNanoseconds: 45_000_000
        )
        defer { harness.tearDown() }

        await harness.appViewModel.bootstrap()
        let voiceVM = harness.voiceLoopViewModel

        await voiceVM.startHandsFreeLoop()
        await SalkTestFactory.waitUntil(
            timeoutSeconds: 3.0,
            description: "microphone capture to start"
        ) {
            voiceVM.state == .listening && voiceVM.audioLevel > 0
        }

        await voiceVM.finishListeningManually()

        await SalkTestFactory.waitUntil(
            timeoutSeconds: 4.0,
            description: "voice loop to reach thinking or speaking state"
        ) {
            voiceVM.state == .thinking || voiceVM.state == .speaking
        }

        await voiceVM.bargeIn()

        XCTAssertEqual(voiceVM.state, .listening)
        let stopCount = await harness.runtime.playbackStopCount
        let cancelCount = await harness.runtime.generationCancelledCount
        XCTAssertGreaterThanOrEqual(stopCount, 1)
        XCTAssertGreaterThanOrEqual(cancelCount, 1)

        await voiceVM.stopSession()
        XCTAssertEqual(voiceVM.state, .idle)
    }

    @MainActor
    func testSpeakerMuteSuppressesAudioWhileKeepingSilentTranscript() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: ModelCatalog.fullPack,
            scriptedReplyTokens: ["Silent mode ", "still streams ", "your full local reply."],
            scriptedTranscript: "Respond silently please.",
            tokenDelayNanoseconds: 5_000_000
        )
        defer { harness.tearDown() }

        await harness.appViewModel.bootstrap()
        let voiceVM = harness.voiceLoopViewModel

        await voiceVM.toggleSpeakerMute()
        XCTAssertTrue(voiceVM.isSpeakerMuted)
        let runtimeMuted = await harness.runtime.isSpeakerMuted()
        XCTAssertTrue(runtimeMuted)

        await voiceVM.startHandsFreeLoop()
        await SalkTestFactory.waitUntil(
            timeoutSeconds: 3.0,
            description: "muted voice loop to start listening"
        ) {
            voiceVM.state == .listening && voiceVM.audioLevel > 0
        }

        await voiceVM.finishListeningManually()

        await SalkTestFactory.waitUntil(
            timeoutSeconds: 5.0,
            description: "muted voice turn to persist transcript and return to listening"
        ) {
            harness.chatViewModel.messages.count == 2 && voiceVM.state == .listening
        }

        let playbackChunks = await harness.runtime.playbackChunksReceived
        XCTAssertEqual(playbackChunks, 0)
        XCTAssertEqual(
            harness.chatViewModel.messages[1].content,
            "Silent mode still streams your full local reply."
        )

        await voiceVM.stopSession()
    }

    @MainActor
    func testPushToTalkDictationPopulatesComposerDraft() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: ModelCatalog.fullPack,
            scriptedTranscript: "Draft a short release note for Salk"
        )
        defer { harness.tearDown() }

        await harness.appViewModel.bootstrap()
        let voiceVM = harness.voiceLoopViewModel

        await voiceVM.startPushToTalk()
        XCTAssertTrue(voiceVM.isPushToTalkRecording)

        await SalkTestFactory.waitUntil(
            timeoutSeconds: 3.0,
            description: "push-to-talk capture task to buffer PCM chunk"
        ) {
            voiceVM.audioLevel > 0
        }

        await voiceVM.finishPushToTalk()

        XCTAssertFalse(voiceVM.isPushToTalkRecording)
        XCTAssertEqual(harness.chatViewModel.draftText, "Draft a short release note for Salk")
    }

    @MainActor
    func testMicrophonePermissionDeniedSurfacesErrorWithoutListening() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: ModelCatalog.fullPack,
            simulatedMicrophoneGranted: false
        )
        defer { harness.tearDown() }

        await harness.appViewModel.bootstrap()
        let voiceVM = harness.voiceLoopViewModel

        await voiceVM.startHandsFreeLoop()

        if case .error(let message) = voiceVM.state {
            XCTAssertTrue(message.lowercased().contains("microphone"))
        } else {
            XCTFail("Expected .error state when microphone denied, got \(voiceVM.state)")
        }
        XCTAssertNotNil(voiceVM.errorMessage)
    }

    @MainActor
    func testLowMemoryVoiceModeUnloadsTTSDuringListeningAndSTTDuringSpeaking() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: ModelCatalog.fullPack,
            scriptedReplyTokens: ["Local audio stays safe on eight gigabyte phones."],
            scriptedTranscript: "Check voice memory mode.",
            tokenDelayNanoseconds: 5_000_000
        )
        defer { harness.tearDown() }

        await harness.appViewModel.bootstrap()
        harness.appViewModel.preferences.lowMemoryVoiceMode = true
        let voiceVM = harness.voiceLoopViewModel

        await voiceVM.startHandsFreeLoop()
        XCTAssertEqual(voiceVM.state, .listening)

        // While listening under low-memory voice mode, STT is loaded and TTS must NOT be co-resident.
        let sttWhileListening = await harness.runtime.loadedSTTModelID()
        let ttsWhileListening = await harness.runtime.loadedTTSModelID()
        XCTAssertNotNil(sttWhileListening)
        XCTAssertNil(ttsWhileListening)

        await SalkTestFactory.waitUntil(
            timeoutSeconds: 3.0,
            description: "audio capture RMS observed"
        ) {
            voiceVM.audioLevel > 0
        }

        await voiceVM.finishListeningManually()

        await SalkTestFactory.waitUntil(
            timeoutSeconds: 5.0,
            description: "turn completes and returns to listening"
        ) {
            harness.chatViewModel.messages.count == 2 && voiceVM.state == .listening
        }

        // Back in listening: TTS was unloaded again before reloading STT.
        let ttsAfterReturnToListening = await harness.runtime.loadedTTSModelID()
        XCTAssertNil(ttsAfterReturnToListening)

        await voiceVM.stopSession()
        let sttAfterStop = await harness.runtime.loadedSTTModelID()
        let ttsAfterStop = await harness.runtime.loadedTTSModelID()
        XCTAssertNil(sttAfterStop)
        XCTAssertNil(ttsAfterStop)
    }
}
