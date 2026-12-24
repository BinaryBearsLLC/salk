import Foundation
import SalkCore
import SwiftData
import XCTest
@testable import Salk

final class SalkPersistenceTests: XCTestCase {

    @MainActor
    func testModelConfigurationDisablesRemoteSyncAndSupportsInMemoryAndDisk() throws {
        let inMemoryConfig = SalkModelContainerFactory.makeConfiguration(isStoredInMemoryOnly: true)
        XCTAssertTrue(inMemoryConfig.isStoredInMemoryOnly)
        XCTAssertEqual(inMemoryConfig.name, SalkModelContainerFactory.storeName)

        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("salk-persistence-config-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let storeURL = tempDir.appendingPathComponent("salk.store")
        let diskConfig = SalkModelContainerFactory.makeConfiguration(
            isStoredInMemoryOnly: false,
            storeURL: storeURL
        )
        XCTAssertFalse(diskConfig.isStoredInMemoryOnly)
        XCTAssertEqual(diskConfig.url, storeURL)
    }

    @MainActor
    func testOnDiskSQLitePersistenceRoundTripAcrossReopen() throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("salk-persistence-disk-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let storeURL = tempDir.appendingPathComponent("salk-local.store")
        let conversationID: UUID

        // Write conversation and rich message metadata into container #1.
        do {
            let container = try SalkModelContainerFactory.makeContainer(
                isStoredInMemoryOnly: false,
                storeURL: storeURL
            )
            let store = LocalConversationStore(container: container)
            let convo = try store.createConversation(
                title: "Jonas Salk History",
                modelId: ModelCatalog.qwen35_4B.id
            )
            conversationID = convo.id

            try store.appendMessage(
                to: convo,
                role: .user,
                content: "Why did Jonas Salk refuse to patent the polio vaccine?",
                isVoiceOrigin: true,
                modelId: ModelCatalog.qwen35_4B.id
            )

            let stats = GenerationStats(
                promptTokens: 42,
                completionTokens: 88,
                cachedTokens: 21,
                tokensPerSecond: 38.4,
                backendDevice: "Metal (Apple Silicon)",
                activeKVFormat: "Q8_0 (Metal FA)"
            )
            try store.appendMessage(
                to: convo,
                role: .assistant,
                content: "He famously asked, \"Could you patent the sun?\"",
                thinkingText: "Recall Salk's 1955 Edward R. Murrow interview.",
                stats: stats,
                isVoiceOrigin: true,
                modelId: ModelCatalog.qwen35_4B.id
            )
        }

        // Reopen container #2 from the same local store URL and verify full fidelity.
        do {
            let reopened = try SalkModelContainerFactory.makeContainer(
                isStoredInMemoryOnly: false,
                storeURL: storeURL
            )
            let store = LocalConversationStore(container: reopened)
            let fetched = try XCTUnwrap(store.fetchConversation(id: conversationID))

            XCTAssertEqual(fetched.title, "Jonas Salk History")
            XCTAssertEqual(fetched.modelId, ModelCatalog.qwen35_4B.id)

            let sorted = fetched.sortedMessages
            XCTAssertEqual(sorted.count, 2)
            XCTAssertEqual(sorted[0].role, .user)
            XCTAssertTrue(sorted[0].isVoiceOrigin)
            XCTAssertEqual(sorted[0].orderIndex, 0)

            XCTAssertEqual(sorted[1].role, .assistant)
            XCTAssertEqual(sorted[1].orderIndex, 1)
            XCTAssertEqual(sorted[1].thinkingText, "Recall Salk's 1955 Edward R. Murrow interview.")
            XCTAssertEqual(sorted[1].tokensPerSecond ?? 0, 38.4, accuracy: 0.01)
            XCTAssertEqual(sorted[1].promptTokens, 42)
            XCTAssertEqual(sorted[1].completionTokens, 88)
            XCTAssertEqual(sorted[1].cachedTokens, 21)
            XCTAssertEqual(sorted[1].backendDevice, "Metal (Apple Silicon)")
            XCTAssertEqual(sorted[1].activeKVFormat, "Q8_0 (Metal FA)")

            let turn = sorted[1].toChatTurn()
            XCTAssertEqual(turn.role, .assistant)
            XCTAssertEqual(turn.thinkingContent, "Recall Salk's 1955 Edward R. Murrow interview.")
            XCTAssertEqual(turn.stats?.tokensPerSecond ?? 0, 38.4, accuracy: 0.01)
            XCTAssertTrue(turn.isVoiceOrigin)
        }
    }

    @MainActor
    func testConversationSearchRemovalAndCascadeDelete() throws {
        let container = try SalkModelContainerFactory.makeContainer(isStoredInMemoryOnly: true)
        let store = LocalConversationStore(container: container)

        let alpha = try store.createConversation(title: "Swift Concurrency Notes")
        let alphaMsg1 = try store.appendMessage(to: alpha, role: .user, content: "Explain actors and Sendable.")
        let alphaMsg2 = try store.appendMessage(to: alpha, role: .assistant, content: "Actors isolate mutable state.")

        let beta = try store.createConversation(title: "Sourdough Recipe")
        try store.appendMessage(to: beta, role: .user, content: "How much hydration for a country loaf?")

        // Search matches title and message body case-insensitively.
        let actorMatches = try store.fetchConversations(matching: "sendable")
        XCTAssertEqual(actorMatches.map(\.id), [alpha.id])

        let breadMatches = try store.fetchConversations(matching: "SOURDOUGH")
        XCTAssertEqual(breadMatches.map(\.id), [beta.id])

        // Removing a single message updates conversation contents cleanly.
        try store.removeMessages(withIDs: [alphaMsg1.id], from: alpha)
        XCTAssertEqual(alpha.sortedMessages.map(\.id), [alphaMsg2.id])

        // Deleting conversation cascades to its child messages.
        let deletedID = try store.deleteConversation(alpha)
        XCTAssertEqual(deletedID, alpha.id)
        XCTAssertNil(try store.fetchConversation(id: alpha.id))

        let remainingMessages = try store.context.fetch(FetchDescriptor<ChatMessageEntity>())
        XCTAssertEqual(remainingMessages.count, 1)
        XCTAssertEqual(remainingMessages.first?.conversation?.id, beta.id)

        // Delete all clears remaining records.
        let clearedIDs = try store.deleteAllConversations()
        XCTAssertEqual(clearedIDs, [beta.id])
        XCTAssertTrue(try store.fetchConversations().isEmpty)
    }

    @MainActor
    func testPreferencesStoreLocalRoundTripAndReset() {
        let suiteName = "com.binarybears.salk.tests.prefs.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let store = SalkPreferencesStore(userDefaults: defaults)
        XCTAssertEqual(store.load(), AppPreferences())

        var custom = AppPreferences()
        custom.selectedChatModelID = ModelCatalog.qwen35_2B.id
        custom.contextWindow = .extended16K
        custom.kvCacheMode = .q8_0
        custom.enableThinking = true
        custom.selectedVoice = .m1
        custom.lowMemoryVoiceMode = true
        custom.hasCompletedOnboarding = true
        store.save(custom)

        let reloaded = store.load()
        XCTAssertEqual(reloaded, custom)

        store.reset()
        XCTAssertEqual(store.load(), AppPreferences())
    }
}
