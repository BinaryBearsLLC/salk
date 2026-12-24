import Foundation
import XCTest
@testable import SalkCore

final class MemoryBudgetGuardTests: XCTestCase {
    func testPhysicalRAMWarningAndTierClassification() {
        let constrained = MemoryBudgetGuard.evaluateDeviceMemory(
            physicalMemoryBytes: 6_000_000_000,
            availableMemoryBytes: 3_000_000_000,
            freeDiskSpaceBytes: 20_000_000_000
        )
        XCTAssertTrue(constrained.isBelowRecommendedRAM)
        XCTAssertEqual(constrained.memoryTier, .constrainedUnder8GB)
        XCTAssertEqual(constrained.recommendedChatModelID, ModelCatalog.qwen35_2B.id)

        let iphone16 = MemoryBudgetGuard.evaluateDeviceMemory(
            physicalMemoryBytes: 8_000_000_000,
            availableMemoryBytes: 5_200_000_000,
            freeDiskSpaceBytes: 50_000_000_000
        )
        XCTAssertFalse(iphone16.isBelowRecommendedRAM)
        XCTAssertEqual(iphone16.memoryTier, .standard8GB)
        XCTAssertEqual(iphone16.recommendedMaxContext, .extended16K)
        XCTAssertEqual(iphone16.recommendedChatModelID, ModelCatalog.qwen35_4B.id)

        let pro12GB = MemoryBudgetGuard.evaluateDeviceMemory(
            physicalMemoryBytes: 12_884_901_888,
            availableMemoryBytes: 8_500_000_000,
            freeDiskSpaceBytes: 100_000_000_000
        )
        XCTAssertFalse(pro12GB.isBelowRecommendedRAM)
        XCTAssertEqual(pro12GB.memoryTier, .high12GBPlus)
        XCTAssertEqual(pro12GB.recommendedMaxContext, .large32K)
    }

    func testDiskSpaceGuardFormula() {
        let qwen4B = ModelCatalog.qwen35_4B
        // 2,740,937,888 * 1.25 = 3,426,172,360 + 500,000,000 = 3,926,172,360
        let required = MemoryBudgetGuard.requiredDiskSpaceBytes(forExpectedModelSize: qwen4B.expectedSize)
        XCTAssertEqual(required, 3_926_172_360)

        let enough = MemoryBudgetGuard.assessDiskSpace(for: qwen4B, availableFreeBytes: 4_000_000_000)
        XCTAssertTrue(enough.hasSufficientSpace)
        XCTAssertEqual(enough.shortfallBytes, 0)

        let tight = MemoryBudgetGuard.assessDiskSpace(for: qwen4B, availableFreeBytes: 3_000_000_000)
        XCTAssertFalse(tight.hasSufficientSpace)
        XCTAssertEqual(tight.shortfallBytes, 926_172_360)
    }

    func testContextUsageClassificationThresholds() {
        // max = 8192, reserved = 192 -> effectiveLimit = 8000 for clean threshold checks
        let normal = MemoryBudgetGuard.evaluateContextBudget(usedTokens: 6399, maxContextTokens: 8192, reservedResponseTokens: 192)
        XCTAssertEqual(normal.level, .normal)
        XCTAssertFalse(normal.shouldOfferTrim)

        let warning = MemoryBudgetGuard.evaluateContextBudget(usedTokens: 6400, maxContextTokens: 8192, reservedResponseTokens: 192)
        XCTAssertEqual(warning.level, .warning)
        XCTAssertEqual(warning.percentUsed, 80)
        XCTAssertTrue(warning.shouldOfferTrim)

        let critical = MemoryBudgetGuard.evaluateContextBudget(usedTokens: 7200, maxContextTokens: 8192, reservedResponseTokens: 192)
        XCTAssertEqual(critical.level, .critical)
        XCTAssertEqual(critical.percentUsed, 90)
        XCTAssertTrue(critical.shouldOfferTrim)

        let overflow = MemoryBudgetGuard.evaluateContextBudget(usedTokens: 8001, maxContextTokens: 8192, reservedResponseTokens: 192)
        XCTAssertEqual(overflow.level, .overflow)
        XCTAssertTrue(overflow.shouldOfferTrim)
    }

    func testHistoryWindowTrimmerPreservesSystemAndRecentTurns() {
        let systemTurn = ChatTurn(role: .system, content: "Pinned context note")
        let turns: [ChatTurn] = [
            systemTurn,
            ChatTurn(role: .user, content: String(repeating: "old question ", count: 40)),
            ChatTurn(role: .assistant, content: String(repeating: "old answer ", count: 40)),
            ChatTurn(role: .user, content: String(repeating: "middle question ", count: 40)),
            ChatTurn(role: .assistant, content: String(repeating: "middle answer ", count: 40)),
            ChatTurn(role: .user, content: "Latest question about Metal KV cache"),
            ChatTurn(role: .assistant, content: "Latest concise answer"),
        ]

        let result = MemoryBudgetGuard.trimHistory(
            turns,
            systemPrompt: "You are Salk.",
            maxPromptTokens: 90,
            minimumRecentTurns: 2
        )

        XCTAssertTrue(result.didTrim)
        XCTAssertGreaterThan(result.droppedTurnCount, 0)
        XCTAssertEqual(result.keptTurns.first?.role, .system)
        XCTAssertEqual(result.keptTurns.last?.content, "Latest concise answer")
        XCTAssertTrue(result.keptTurns.contains(where: { $0.content == "Latest question about Metal KV cache" }))
        XCTAssertFalse(result.keptTurns.contains(where: { $0.content.hasPrefix("old question") }))
        XCTAssertLessThan(result.estimatedTokensAfter, result.estimatedTokensBefore)
    }

    func testHistoryTrimmerNoOpWhenWithinBudget() {
        let turns = [
            ChatTurn(role: .user, content: "Hi"),
            ChatTurn(role: .assistant, content: "Hello!"),
        ]
        let result = MemoryBudgetGuard.trimHistory(turns, systemPrompt: "Salk", maxPromptTokens: 4096)
        XCTAssertFalse(result.didTrim)
        XCTAssertEqual(result.droppedTurnCount, 0)
        XCTAssertEqual(result.keptTurns, turns)
    }

    func testMemoryPressureRecoveryActionLadder() {
        XCTAssertEqual(MemoryBudgetGuard.recoveryLadder(for: .nominal), [])
        XCTAssertEqual(MemoryBudgetGuard.recoveryLadder(for: .warning), [.unloadIdleVoice, .clearAutoCaches])
        XCTAssertEqual(MemoryBudgetGuard.recoveryLadder(for: .critical), [.unloadIdleVoice, .clearAutoCaches, .unloadLLM])

        let criticalAllLoaded = MemoryBudgetGuard.recoveryActions(
            for: .critical,
            hasLoadedVoiceModels: true,
            hasLoadedLLM: true
        )
        XCTAssertEqual(criticalAllLoaded, [.unloadIdleVoice, .clearAutoCaches, .unloadLLM])

        let criticalNoVoice = MemoryBudgetGuard.recoveryActions(
            for: .critical,
            hasLoadedVoiceModels: false,
            hasLoadedLLM: true
        )
        XCTAssertEqual(criticalNoVoice, [.clearAutoCaches, .unloadLLM])

        let lowAvailableEscalation = MemoryBudgetGuard.recoveryActions(
            for: .nominal,
            hasLoadedVoiceModels: true,
            hasLoadedLLM: true,
            availableMemoryBytes: 900_000_000
        )
        XCTAssertEqual(lowAvailableEscalation, [.unloadIdleVoice, .clearAutoCaches])
    }
}
