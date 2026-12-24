import Foundation
import SalkCore
import SwiftData
import XCTest
@testable import Salk

/// Deterministic main-actor test harness bundling an isolated `AppViewModel`,
/// in-memory SwiftData `ModelContainer`, isolated `UserDefaults` suite, and `MockSalkRuntime`.
@MainActor
struct SalkTestHarness {
    let runtime: MockSalkRuntime
    let container: ModelContainer
    let store: LocalConversationStore
    let preferencesStore: SalkPreferencesStore
    let userDefaultsSuiteName: String
    let appViewModel: AppViewModel

    var chatViewModel: ChatViewModel { appViewModel.chatViewModel }
    var modelManagerViewModel: ModelManagerViewModel { appViewModel.modelManagerViewModel }
    var voiceLoopViewModel: VoiceLoopViewModel { appViewModel.voiceLoopViewModel }

    func tearDown() {
        UserDefaults.standard.removePersistentDomain(forName: userDefaultsSuiteName)
    }
}

@MainActor
enum SalkTestFactory {
    static func makeHarness(
        preinstalledModels: [ModelDescriptor] = [],
        scriptedReplyTokens: [String] = [
            "Hello from ", "**Salk**! ", "Everything runs ", "100% locally ", "on your device."
        ],
        scriptedThinkingTokens: [String] = [
            "Checking local context... ", "Drafting a clear offline response."
        ],
        scriptedTranscript: String = "Explain how Jonas Salk made the polio vaccine free for everyone.",
        tokenDelayNanoseconds: UInt64 = 2_000_000,
        downloadStepDelayNanoseconds: UInt64 = 5_000_000,
        downloadSteps: Int = 4,
        simulatedFreeDiskBytes: Int64 = 32_000_000_000,
        simulatedPhysicalMemoryBytes: UInt64 = 8_589_934_592,
        simulatedAvailableMemoryBytes: UInt64 = 5_400_000_000,
        simulatedMicrophoneGranted: Bool = true,
        simulateTurboQuantFallback: Bool = true,
        completeOnboarding: Bool = true,
        selectedChatModelID: String? = nil
    ) throws -> SalkTestHarness {
        let suiteName = "com.binarybears.salk.tests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName) ?? .standard
        defaults.removePersistentDomain(forName: suiteName)

        let prefsStore = SalkPreferencesStore(userDefaults: defaults)
        if completeOnboarding {
            var prefs = AppPreferences()
            prefs.hasCompletedOnboarding = true
            if let selectedChatModelID { prefs.selectedChatModelID = selectedChatModelID }
            prefsStore.save(prefs)
        }

        let container = try SalkModelContainerFactory.makeContainer(isStoredInMemoryOnly: true)
        let runtime = MockSalkRuntime(
            preinstalledModels: preinstalledModels,
            scriptedReplyTokens: scriptedReplyTokens,
            scriptedThinkingTokens: scriptedThinkingTokens,
            scriptedTranscript: scriptedTranscript,
            tokenDelayNanoseconds: tokenDelayNanoseconds,
            downloadStepDelayNanoseconds: downloadStepDelayNanoseconds,
            downloadSteps: downloadSteps,
            simulatedFreeDiskBytes: simulatedFreeDiskBytes,
            simulatedPhysicalMemoryBytes: simulatedPhysicalMemoryBytes,
            simulatedAvailableMemoryBytes: simulatedAvailableMemoryBytes,
            simulatedMicrophoneGranted: simulatedMicrophoneGranted,
            simulateTurboQuantFallback: simulateTurboQuantFallback
        )

        let appVM = AppViewModel(
            runtime: runtime,
            modelContainer: container,
            preferencesStore: prefsStore,
            startSystemObservers: false
        )

        return SalkTestHarness(
            runtime: runtime,
            container: container,
            store: appVM.conversationStore,
            preferencesStore: prefsStore,
            userDefaultsSuiteName: suiteName,
            appViewModel: appVM
        )
    }

    /// Polls a `@MainActor` predicate until it becomes true or times out, avoiding brittle blind sleeps.
    static func waitUntil(
        timeoutSeconds: TimeInterval = 5.0,
        pollIntervalNanoseconds: UInt64 = 10_000_000,
        description: String,
        file: StaticString = #filePath,
        line: UInt = #line,
        condition: @MainActor () async -> Bool
    ) async {
        let deadline = Date().addingTimeInterval(timeoutSeconds)
        while Date() < deadline {
            if await condition() {
                return
            }
            try? await Task.sleep(nanoseconds: pollIntervalNanoseconds)
        }
        let finalCheck = await condition()
        XCTAssertTrue(finalCheck, "Timed out waiting for: \(description)", file: file, line: line)
    }
}
