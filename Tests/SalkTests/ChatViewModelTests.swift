import Foundation
import SalkCore
import SwiftData
import SwiftUI
import XCTest
@testable import Salk

final class ChatViewModelTests: XCTestCase {

    @MainActor
    func testStreamingTurnPersistsMessagesThinkingAndStats() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: [ModelCatalog.qwen35_4B],
            scriptedReplyTokens: ["Jonas ", "Salk ", "made ", "intelligence ", "free."],
            scriptedThinkingTokens: ["Analyzing question... ", "Keeping response clear."],
            tokenDelayNanoseconds: 2_000_000,
            simulateTurboQuantFallback: true
        )
        defer { harness.tearDown() }

        harness.appViewModel.preferences.enableThinking = true
        await harness.appViewModel.bootstrap()

        let chatVM = harness.chatViewModel
        await chatVM.sendMessage("Who was Jonas Salk?")

        XCTAssertFalse(chatVM.isGenerating)
        XCTAssertNil(chatVM.errorBannerMessage)
        XCTAssertEqual(chatVM.messages.count, 2)

        let userTurn = chatVM.messages[0]
        XCTAssertEqual(userTurn.role, .user)
        XCTAssertEqual(userTurn.content, "Who was Jonas Salk?")

        let assistantTurn = chatVM.messages[1]
        XCTAssertEqual(assistantTurn.role, .assistant)
        XCTAssertFalse(assistantTurn.isStreaming)
        XCTAssertEqual(assistantTurn.content, "Jonas Salk made intelligence free.")
        XCTAssertEqual(assistantTurn.thinkingContent, "Analyzing question... Keeping response clear.")
        XCTAssertEqual(assistantTurn.stats?.tokensPerSecond ?? 0, 34.5, accuracy: 0.01)
        XCTAssertEqual(assistantTurn.stats?.activeKVFormat, KVCacheLoadAttempt.q8MetalFA.displayLabel)

        // Verify local SwiftData persistence reflects both turns and derived title.
        let stored = try harness.store.fetchConversations()
        XCTAssertEqual(stored.count, 1)
        XCTAssertEqual(stored[0].title, "Who was Jonas Salk?")
        XCTAssertEqual(stored[0].sortedMessages.count, 2)
        XCTAssertEqual(stored[0].sortedMessages[1].thinkingText, "Analyzing question... Keeping response clear.")
    }

    @MainActor
    func testStreamingCancellationStopsGenerationAndNotifiesRuntime() async throws {
        let slowTokens = (1...18).map { "token-\($0) " }
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: [ModelCatalog.qwen35_4B],
            scriptedReplyTokens: slowTokens,
            tokenDelayNanoseconds: 40_000_000
        )
        defer { harness.tearDown() }

        await harness.appViewModel.bootstrap()
        let chatVM = harness.chatViewModel

        let sendTask = Task { @MainActor in
            await chatVM.sendMessage("Stream a long offline explanation")
        }

        await SalkTestFactory.waitUntil(
            timeoutSeconds: 4.0,
            description: "assistant streaming to begin emitting tokens"
        ) {
            chatVM.isGenerating && !(chatVM.messages.last?.content.isEmpty ?? true)
        }

        await chatVM.cancelGeneration()
        await sendTask.value

        XCTAssertFalse(chatVM.isGenerating)
        let cancelCount = await harness.runtime.generationCancelledCount
        XCTAssertGreaterThanOrEqual(cancelCount, 1)

        // Partial content streamed before cancellation should be retained, not all 18 tokens.
        let finalContent = chatVM.messages.last(where: { $0.role == .assistant })?.content ?? ""
        XCTAssertFalse(finalContent.isEmpty)
        XCTAssertNotEqual(finalContent, slowTokens.joined())
    }

    @MainActor
    func testContextBudgetWarningAndHistoryTrimmingClearsKVCache() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: [ModelCatalog.qwen35_4B]
        )
        defer { harness.tearDown() }

        harness.appViewModel.preferences.contextWindow = .compact4K
        await harness.appViewModel.bootstrap()

        let chatVM = harness.chatViewModel
        let convo = try XCTUnwrap(chatVM.createNewConversation())

        // Populate enough long turns to push compact 4K context well past 90%.
        let longChunk = String(repeating: "Offline local silicon privacy architecture details. ", count: 40)
        for idx in 1...6 {
            try harness.store.appendMessage(
                to: convo,
                role: .user,
                content: "Question \(idx): \(longChunk)"
            )
            try harness.store.appendMessage(
                to: convo,
                role: .assistant,
                content: "Answer \(idx): \(longChunk)"
            )
        }

        chatVM.reloadConversations()
        await chatVM.refreshContextBudget()

        XCTAssertEqual(chatVM.messages.count, 12)
        XCTAssertTrue(
            chatVM.contextBudget.level == .critical || chatVM.contextBudget.level == .overflow,
            "Expected critical/overflow context budget, got \(chatVM.contextBudget.level) (\(chatVM.contextBudget.percentUsed)%)"
        )
        XCTAssertTrue(chatVM.contextBudget.shouldOfferTrim)

        let dropped = await chatVM.trimActiveConversationHistory()
        XCTAssertGreaterThan(dropped, 0)
        XCTAssertLessThan(chatVM.messages.count, 12)
        XCTAssertGreaterThanOrEqual(chatVM.messages.count, 2)
        XCTAssertTrue(chatVM.messages.last?.content.contains("Answer 6:") == true)
        XCTAssertNotNil(chatVM.statusBannerMessage)

        let clearedIDs = await harness.runtime.clearedConversationKVCaches
        XCTAssertTrue(clearedIDs.contains(convo.id))
    }

    @MainActor
    func testRegenerateAndDeleteConversationCleanUpKVCache() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: [ModelCatalog.qwen35_4B],
            scriptedReplyTokens: ["First ", "answer."]
        )
        defer { harness.tearDown() }

        await harness.appViewModel.bootstrap()
        let chatVM = harness.chatViewModel

        await chatVM.sendMessage("Tell me something concise.")
        let conversation = try XCTUnwrap(chatVM.activeConversation)
        XCTAssertEqual(chatVM.messages.last?.content, "First answer.")

        await harness.runtime.setScriptedReply(["Regenerated ", "offline ", "answer."])
        await chatVM.regenerateLastResponse()
        XCTAssertEqual(chatVM.messages.count, 2)
        XCTAssertEqual(chatVM.messages.last?.content, "Regenerated offline answer.")

        let clearedAfterRegen = await harness.runtime.clearedConversationKVCaches
        XCTAssertEqual(clearedAfterRegen.filter { $0 == conversation.id }.count, 1)

        await chatVM.deleteConversation(conversation)
        XCTAssertTrue(chatVM.conversations.isEmpty)
        XCTAssertNil(chatVM.activeConversation)

        let clearedAfterDelete = await harness.runtime.clearedConversationKVCaches
        XCTAssertEqual(clearedAfterDelete.filter { $0 == conversation.id }.count, 2)
    }

    @MainActor
    func testSendingWithoutInstalledModelShowsDownloadGuidance() async throws {
        let harness = try SalkTestFactory.makeHarness(preinstalledModels: [])
        defer { harness.tearDown() }

        await harness.appViewModel.bootstrap()
        await harness.chatViewModel.sendMessage("Hello offline?")

        XCTAssertFalse(harness.chatViewModel.isGenerating)
        XCTAssertNotNil(harness.chatViewModel.errorBannerMessage)
        XCTAssertTrue(harness.chatViewModel.errorBannerMessage?.contains("not downloaded") == true)
    }

    @MainActor
    func testScenePhasePauseResumeAndCriticalMemoryPressureRecovery() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: ModelCatalog.fullPack
        )
        defer { harness.tearDown() }

        await harness.appViewModel.bootstrap()
        _ = try await harness.runtime.loadChatModel(
            ModelCatalog.qwen35_4B,
            contextSize: ContextWindowPreset.standard8K.tokenCount,
            kvPolicy: .default
        )
        try await harness.runtime.loadSTTModel(ModelCatalog.transcribePsyEU)
        try await harness.runtime.loadTTSModel(ModelCatalog.supertonic3Q8, voice: .f1)

        await harness.appViewModel.handleScenePhase(.background)
        let pausedInBg = await harness.runtime.workerPaused
        XCTAssertTrue(pausedInBg)

        await harness.appViewModel.handleScenePhase(.active)
        let pausedAfterActive = await harness.runtime.workerPaused
        XCTAssertFalse(pausedAfterActive)

        // Critical memory pressure unloads voice models, clears auto KV caches, and unloads LLM.
        await harness.appViewModel.handleMemoryPressure(level: .critical)

        let chatLoaded = await harness.runtime.loadedChatModelID()
        let sttLoaded = await harness.runtime.loadedSTTModelID()
        let ttsLoaded = await harness.runtime.loadedTTSModelID()
        let autoClears = await harness.runtime.autoKVCacheClearCount

        XCTAssertNil(chatLoaded)
        XCTAssertNil(sttLoaded)
        XCTAssertNil(ttsLoaded)
        XCTAssertGreaterThanOrEqual(autoClears, 1)
        XCTAssertNotNil(harness.appViewModel.memoryWarningBanner)
    }
}
