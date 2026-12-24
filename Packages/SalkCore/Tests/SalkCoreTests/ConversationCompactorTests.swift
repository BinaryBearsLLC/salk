import XCTest
@testable import SalkCore

final class ConversationCompactorTests: XCTestCase {

    private func exchanges(_ count: Int, characters: Int = 380) -> [ChatTurn] {
        (1...count).flatMap { index in
            [
                ChatTurn(role: .user, content: "Q\(index) " + String(repeating: "a", count: characters)),
                ChatTurn(role: .assistant, content: "A\(index) " + String(repeating: "b", count: characters))
            ]
        }
    }

    func testPlanKeepsRecentPartWithinItsShareAndStartsOnAQuestion() throws {
        let turns = exchanges(12)
        let measured = MemoryBudgetGuard.estimateTokens(for: turns, systemPrompt: "")
        let plan = try XCTUnwrap(ConversationCompactor.plan(for: turns, measuredTokens: measured, promptLimit: 3000))

        XCTAssertEqual(plan.older + plan.recent, turns)
        XCTAssertEqual(plan.recent.first?.role, .user)
        XCTAssertGreaterThanOrEqual(plan.recent.count, 4)
        let kept = MemoryBudgetGuard.estimateTokens(for: plan.recent, systemPrompt: "")
        XCTAssertLessThanOrEqual(Double(kept), 3000 * ConversationCompactor.recentFraction)
    }

    func testPlanTrustsMeasuredTokensOverTheEstimate() throws {
        let turns = exchanges(12)
        let estimate = MemoryBudgetGuard.estimateTokens(for: turns, systemPrompt: "")
        let relaxed = try XCTUnwrap(ConversationCompactor.plan(for: turns, measuredTokens: estimate, promptLimit: 3000))
        let strict = try XCTUnwrap(ConversationCompactor.plan(for: turns, measuredTokens: estimate * 2, promptLimit: 3000))
        XCTAssertLessThan(strict.recent.count, relaxed.recent.count)
    }

    func testPlanAlwaysKeepsTheLastExchangeAndNeedsSomethingOlder() throws {
        let huge = exchanges(2, characters: 40_000)
        let plan = try XCTUnwrap(ConversationCompactor.plan(for: huge, measuredTokens: 0, promptLimit: 3000))
        XCTAssertEqual(plan.recent, Array(huge.suffix(2)))

        XCTAssertNil(ConversationCompactor.plan(for: exchanges(1), measuredTokens: 0, promptLimit: 10))
        XCTAssertNil(ConversationCompactor.plan(for: [], measuredTokens: 0, promptLimit: 10))
    }

    func testRememberedTurnsStartAtTheBoundaryAndSkipWhatHasNoText() {
        var turns = exchanges(3)
        turns[3].content = "  "
        let memory = ConversationMemory(summary: "notes", firstRememberedID: turns[2].id)
        let sent = ConversationCompactor.rememberedTurns(in: turns, memory: memory)
        XCTAssertEqual(sent.map(\.id), [turns[2].id, turns[4].id, turns[5].id])

        let unknown = ConversationMemory(firstRememberedID: UUID())
        XCTAssertEqual(ConversationCompactor.rememberedTurns(in: exchanges(2), memory: unknown).count, 4)
    }

    func testSystemPromptCarriesTheNotesOnlyWhenThereAreSome() {
        XCTAssertEqual(ConversationCompactor.systemPrompt("Base", memory: .full), "Base")
        let prompt = ConversationCompactor.systemPrompt("Base", memory: ConversationMemory(summary: "Marta wants a cat."))
        XCTAssertTrue(prompt.hasPrefix("Base"))
        XCTAssertTrue(prompt.hasSuffix("Marta wants a cat."))
    }

    func testSummaryPromptFitsTheContextAndKeepsShortMessagesWhole() {
        var turns = exchanges(4, characters: 30_000)
        turns.insert(ChatTurn(role: .user, content: "My sister is called Ada."), at: 0)
        let prompt = ConversationCompactor.summaryPrompt(
            for: turns, previousSummary: "Earlier notes.", tokenRatio: 1.5, contextTokens: 8192
        )
        XCTAssertTrue(prompt.contains("My sister is called Ada."))
        XCTAssertTrue(prompt.contains("Earlier notes."))
        let tokens = Double(MemoryBudgetGuard.estimateTokens(for: prompt)) * 1.5
        XCTAssertLessThan(tokens, Double(8192 - ConversationCompactor.summaryTokenLimit))
    }

    func testCleanSummaryDropsReasoningAndRejectsEmptyNotes() {
        XCTAssertEqual(
            ConversationCompactor.cleanSummary("<think>hmm</think>\nThe person is planning a trip.\n"),
            "The person is planning a trip."
        )
        XCTAssertNil(ConversationCompactor.cleanSummary("<think>never closed"))
        XCTAssertNil(ConversationCompactor.cleanSummary("  \n"))
    }

    func testReplyAlwaysFitsNextToThePrompt() {
        let context = 8192
        let reserved = ConversationCompactor.reservedResponseTokens(maxResponseTokens: 2048, contextTokens: context)
        XCTAssertEqual(reserved, 2048)
        XCTAssertEqual(ConversationCompactor.reservedResponseTokens(maxResponseTokens: 4096, contextTokens: 4096), 1024)
        let limit = ConversationCompactor.responseTokenLimit(maxResponseTokens: 4096, promptTokens: 6000, contextTokens: context)
        XCTAssertLessThanOrEqual(limit + 6000, context)
    }
}

final class DitheredSunTests: XCTestCase {
    func testSmallSunIsSymmetric() {
        let pixels = 24
        for mode in [SunMode.idle, .still] {
            let frame = SunFrame(pose: SunPose(x: 18, y: 18, radius: 15), mode: mode)
            var lit = Set<[Int]>()
            for run in DitheredSun.runs(for: frame, width: 36, height: 36, cell: 1.5) {
                for column in run.column..<(run.column + run.length) { lit.insert([column, run.row]) }
            }
            XCTAssertFalse(lit.isEmpty)
            XCTAssertEqual(lit, Set(lit.map { [pixels - 1 - $0[0], $0[1]] }), "\(mode) leans to one side")
            XCTAssertEqual(lit, Set(lit.map { [$0[0], pixels - 1 - $0[1]] }), "\(mode) leans up or down")
        }
    }


    private func width(of mode: SunMode, radius: Double, time: Double) -> Double {
        let side = radius * 2.6
        let cell = DitheredSun.cellSize(forRadius: radius)
        let pose = SunPose(x: side / 2, y: side / 2, radius: radius)
        let runs = DitheredSun.runs(for: SunFrame(pose: pose, mode: mode, time: time), width: side, height: side, cell: cell)
        let left = runs.map(\.column).min() ?? 0
        let right = runs.map { $0.column + $0.length }.max() ?? 0
        return Double(right - left) * cell
    }

    func testEveryStateHasTheSameSize() {
        // The outermost pixels come and go with the dither, so allow a couple of cells per side.
        for (radius, tolerance) in [(15.0, 0.2), (132.0, 0.14)] {
            for mode in SunMode.allCases where mode != .still {
                for time in stride(from: 0.0, to: 4.0, by: 0.37) {
                    let ratio = width(of: mode, radius: radius, time: time) / (radius * 2)
                    XCTAssertEqual(ratio, 1, accuracy: tolerance, "\(mode) at r=\(radius), t=\(time)")
                }
            }
        }
    }

    func testReflectionOnlyShowsBelowAnActiveHorizon() {
        let cell = 3.0
        let risen = SunPose(x: 200, y: 260, radius: 120, horizon: 300, horizonOpacity: 1)
        let rows = DitheredSun.runs(for: SunFrame(pose: risen, mode: .idle), width: 400, height: 800, cell: cell).map(\.row)
        XCTAssertLessThanOrEqual(Double(rows.max() ?? 0) * cell, 300 + 48)

        var free = risen
        free.horizonOpacity = 0
        let freeRows = DitheredSun.runs(for: SunFrame(pose: free, mode: .idle), width: 400, height: 800, cell: cell).map(\.row)
        XCTAssertGreaterThan(Double(freeRows.max() ?? 0) * cell, 360)
    }
}

final class AppPreferencesDecodingTests: XCTestCase {
    func testSettingsSavedByAnOlderVersionAreKept() throws {
        let old = #"{"selectedChatModelID":"custom","enableThinking":true,"hasCompletedOnboarding":true}"#
        let decoded = try JSONDecoder().decode(AppPreferences.self, from: Data(old.utf8))
        XCTAssertEqual(decoded.selectedChatModelID, "custom")
        XCTAssertTrue(decoded.enableThinking)
        XCTAssertTrue(decoded.hasCompletedOnboarding)
        XCTAssertFalse(decoded.showsSpeed)
        XCTAssertTrue(decoded.autoTrimContext)

        let roundTrip = try JSONDecoder().decode(AppPreferences.self, from: JSONEncoder().encode(decoded))
        XCTAssertEqual(roundTrip, decoded)
    }
}

final class SpeechSegmentTests: XCTestCase {
    func testCaptionShowsWordsWithoutMarks() {
        XCTAssertEqual(
            SentenceChunker.caption(for: "**Pick the moment.** Ask for\n\n- a *short* meeting\n\n**Bring"),
            "Pick the moment. Ask for\n\na short meeting\n\nBring"
        )
    }

    func testAnswerIsReadBlockByBlockWithoutCode() {
        let segments = SpeechSegment.segments(from: """
        First **bold** paragraph.

        - One
        - Two!

        ```swift
        let secret = 1
        ```

        Last one.
        """)
        XCTAssertEqual(segments.map(\.text), ["First bold paragraph.", "One. Two!", "Last one."])
        XCTAssertEqual(Set(segments.map(\.blockID)).count, 3)
    }
}
