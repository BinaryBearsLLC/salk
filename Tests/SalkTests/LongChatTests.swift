import Foundation
import SalkCore
import XCTest
@testable import Salk

/// Summing up long chats: what the model remembers changes, what the person can read never does.
final class LongChatTests: XCTestCase {

    private static let chunk = String(repeating: "Offline local silicon privacy architecture details. ", count: 40)

    /// A 4K chat with `exchanges` long questions and answers already in it.
    @MainActor
    private func makeLongChat(
        exchanges: Int,
        memory: ConversationMemory = .full,
        reply: [String] = ["- The person is planning a trip ", "to Lisbon with Marta."],
        tokenDelayNanoseconds: UInt64 = 1_000_000
    ) async throws -> SalkTestHarness {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: ModelCatalog.fullPack,
            scriptedReplyTokens: reply,
            tokenDelayNanoseconds: tokenDelayNanoseconds
        )
        harness.appViewModel.preferences.contextWindow = .compact4K
        await harness.appViewModel.bootstrap()
        let chat = try XCTUnwrap(harness.chatViewModel.createNewConversation())
        for index in 1...exchanges {
            try harness.store.appendMessage(to: chat, role: .user, content: "Question \(index): \(Self.chunk)")
            try harness.store.appendMessage(to: chat, role: .assistant, content: "Answer \(index): \(Self.chunk)")
        }
        chat.memory = memory
        harness.chatViewModel.reloadConversations()
        harness.chatViewModel.selectConversation(chat)
        await harness.chatViewModel.refreshContextBudget()
        return harness
    }

    @MainActor
    func testFullChatIsSummedUpBeforeAnsweringAndKeepsEveryMessage() async throws {
        let harness = try await makeLongChat(exchanges: 6)
        defer { harness.tearDown() }
        let chatVM = harness.chatViewModel
        let chat = try XCTUnwrap(chatVM.activeConversation)
        XCTAssertGreaterThanOrEqual(chatVM.contextBudget.fractionUsed, ConversationCompactor.urgentThreshold)

        await chatVM.sendMessage("And what about the hotel?")

        XCTAssertEqual(chatVM.messages.count, 14, "Nothing the person can read may disappear")
        XCTAssertEqual(try harness.store.fetchConversations().first { $0.id == chat.id }?.sortedMessages.count, 14)
        XCTAssertEqual(chatVM.memory.compactionCount, 1)
        XCTAssertEqual(chatVM.memory.summary, "- The person is planning a trip to Lisbon with Marta.")
        XCTAssertNotNil(chatVM.memory.firstRememberedID)
        XCTAssertLessThan(chatVM.contextBudget.fractionUsed, ConversationCompactor.compactionThreshold)
        XCTAssertFalse(chatVM.isCompacting)
        XCTAssertNil(chatVM.preparation)

        // First the notes, then the answer, which must see the notes and only the recent messages.
        let requests = await harness.runtime.completionRequests
        XCTAssertEqual(requests.count, 2)
        let answer = try XCTUnwrap(requests.last)
        XCTAssertEqual(answer.conversationID, chat.id)
        XCTAssertNotEqual(requests[0].conversationID, chat.id)
        XCTAssertTrue(answer.systemPrompt.contains("Lisbon with Marta"))
        XCTAssertEqual(answer.messages.first?.id, chatVM.memory.firstRememberedID)
        XCTAssertEqual(answer.messages.last?.content, "And what about the hotel?")
        XCTAssertLessThan(answer.messages.count, 13)

        let cleared = await harness.runtime.clearedConversationKVCaches
        XCTAssertTrue(cleared.contains(chat.id))
    }

    @MainActor
    func testChatIsSummedUpByItselfOnceTheAnswerIsFinished() async throws {
        let harness = try await makeLongChat(exchanges: 2)
        defer { harness.tearDown() }
        let chatVM = harness.chatViewModel
        // Grow the chat until it sits between "sum up later" and "make room now".
        let chat = try XCTUnwrap(chatVM.activeConversation)
        for _ in 1...20 where chatVM.contextBudget.fractionUsed < ConversationCompactor.compactionThreshold {
            try harness.store.appendMessage(to: chat, role: .user, content: String(repeating: "word ", count: 60))
            try harness.store.appendMessage(to: chat, role: .assistant, content: "Fine.")
            chatVM.reloadConversations()
            await chatVM.refreshContextBudget()
        }
        XCTAssertGreaterThanOrEqual(chatVM.contextBudget.fractionUsed, ConversationCompactor.compactionThreshold)
        XCTAssertLessThan(chatVM.contextBudget.fractionUsed, ConversationCompactor.urgentThreshold)
        let before = chatVM.messages.count

        await chatVM.sendMessage("One more thing")

        let requests = await harness.runtime.completionRequests
        XCTAssertEqual(requests.count, 2)
        XCTAssertEqual(requests.first?.conversationID, chat.id, "The answer comes first, the summary after")
        XCTAssertEqual(chatVM.memory.compactionCount, 1)
        XCTAssertEqual(chatVM.messages.count, before + 2)
    }

    @MainActor
    func testAfterThreeSummariesThePersonChoosesAndForgettingKeepsMessages() async throws {
        let harness = try await makeLongChat(
            exchanges: 6, memory: ConversationMemory(summary: "Old notes", compactionCount: 3)
        )
        defer { harness.tearDown() }
        let chatVM = harness.chatViewModel
        XCTAssertTrue(chatVM.needsLongChatChoice)

        await chatVM.forgetOldestMessages()

        XCTAssertFalse(chatVM.needsLongChatChoice)
        XCTAssertEqual(chatVM.messages.count, 12)
        XCTAssertNil(chatVM.memory.summary)
        XCTAssertEqual(chatVM.memory.compactionCount, 0)
        XCTAssertNotNil(chatVM.memory.firstRememberedID)
        let requests = await harness.runtime.completionRequests
        XCTAssertTrue(requests.isEmpty, "Forgetting needs no summary")
    }

    @MainActor
    func testUselessSummaryChangesNothingUnlessRoomIsNeededNow() async throws {
        let harness = try await makeLongChat(exchanges: 6, reply: [" "])
        defer { harness.tearDown() }
        let chatVM = harness.chatViewModel

        let didMakeRoom = await chatVM.makeRoom()
        XCTAssertFalse(didMakeRoom)
        XCTAssertEqual(chatVM.memory, .full)

        await chatVM.sendMessage("Still there?")
        XCTAssertNil(chatVM.memory.summary)
        XCTAssertNotNil(chatVM.memory.firstRememberedID)
        XCTAssertEqual(chatVM.messages.filter { $0.role == .user }.count, 7)
    }

    @MainActor
    func testStoppingDuringTheSummaryStopsTheAnswerAndForgetsNothing() async throws {
        let harness = try await makeLongChat(
            exchanges: 6, reply: (1...60).map { "note\($0) " }, tokenDelayNanoseconds: 25_000_000
        )
        defer { harness.tearDown() }
        let chatVM = harness.chatViewModel

        let sending = Task { @MainActor in await chatVM.sendMessage("Hello?") }
        await SalkTestFactory.waitUntil(description: "the summary to start") { chatVM.preparation == .makingRoom }
        await chatVM.cancelGeneration()
        await sending.value

        XCTAssertFalse(chatVM.isGenerating)
        XCTAssertFalse(chatVM.isCompacting)
        XCTAssertEqual(chatVM.memory, .full)
        XCTAssertEqual(chatVM.messages.last?.role, .assistant)
        XCTAssertEqual(chatVM.messages.last?.content, "")
        XCTAssertNil(chatVM.errorBannerMessage)
    }

    @MainActor
    func testAutomaticSummariesCanBeTurnedOff() async throws {
        let harness = try await makeLongChat(exchanges: 5)
        defer { harness.tearDown() }
        harness.appViewModel.preferences.autoTrimContext = false
        await harness.chatViewModel.refreshContextBudget()
        XCTAssertTrue(harness.chatViewModel.needsLongChatChoice)

        await harness.chatViewModel.sendMessage("Short question")
        XCTAssertEqual(harness.chatViewModel.memory, .full)
    }

    @MainActor
    func testVoiceModeGetsTheNotesAndTheRecentMessages() async throws {
        let harness = try await makeLongChat(exchanges: 6)
        defer { harness.tearDown() }
        _ = await harness.chatViewModel.makeRoom()

        let context = await harness.chatViewModel.prepareVoiceTurn()
        XCTAssertEqual(context.conversationID, harness.chatViewModel.activeConversation?.id)
        XCTAssertEqual(context.memory.summary, harness.chatViewModel.memory.summary)
        XCTAssertEqual(context.history.first?.id, harness.chatViewModel.memory.firstRememberedID)
        XCTAssertLessThan(context.history.count, 12)
    }

    @MainActor
    func testMemoryAndThinkingTimeSurviveReopening() async throws {
        let harness = try await makeLongChat(exchanges: 6)
        defer { harness.tearDown() }
        harness.appViewModel.preferences.enableThinking = true
        _ = await harness.chatViewModel.makeRoom()
        await harness.chatViewModel.sendMessage("Short question")

        let reopened = LocalConversationStore(container: harness.container)
        let chat = try XCTUnwrap(try reopened.fetchConversations().first)
        XCTAssertEqual(chat.memory, harness.chatViewModel.memory)
        XCTAssertNotNil(chat.memory.summary)
        XCTAssertNotNil(chat.sortedMessages.last?.toChatTurn().thinkingDuration)
    }

    @MainActor
    func testLongChatIndicatorStaysHiddenWhileThereIsRoom() async throws {
        let short = try await makeLongChat(exchanges: 1)
        defer { short.tearDown() }
        XCTAssertNil(short.chatViewModel.visibleContextFraction)
        let long = try await makeLongChat(exchanges: 5)
        defer { long.tearDown() }
        XCTAssertNotNil(long.chatViewModel.visibleContextFraction)
    }

    @MainActor
    func testReadAloudFollowsParagraphsAndStops() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: ModelCatalog.fullPack,
            scriptedReplyTokens: ["First paragraph.\n\n", "Second paragraph."]
        )
        defer { harness.tearDown() }
        await harness.appViewModel.bootstrap()
        await harness.chatViewModel.sendMessage("Tell me")
        let answer = try XCTUnwrap(harness.chatViewModel.messages.last)

        await harness.chatViewModel.toggleReadAloud(for: answer)
        XCTAssertEqual(harness.chatViewModel.speakingMessageID, answer.id)
        await SalkTestFactory.waitUntil(description: "both paragraphs to be read") {
            harness.chatViewModel.speakingMessageID == nil
        }
        let chunks = await harness.runtime.playbackChunksReceived
        XCTAssertEqual(chunks, 2)
        XCTAssertNil(harness.chatViewModel.speakingBlockID)
    }
}
