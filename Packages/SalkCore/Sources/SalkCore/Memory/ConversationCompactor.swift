import Foundation

/// What the model still knows about a chat once its oldest messages no longer fit.
///
/// The messages themselves are never touched: this only decides what is sent to the model.
public struct ConversationMemory: Codable, Sendable, Hashable {
    /// Notes standing in for the messages before `firstRememberedID`. `nil` when they were simply forgotten.
    public var summary: String?
    /// First message still sent to the model word for word. `nil` means the whole chat.
    public var firstRememberedID: UUID?
    /// How many times this chat has been summed up since it was last allowed to forget.
    public var compactionCount: Int

    public init(summary: String? = nil, firstRememberedID: UUID? = nil, compactionCount: Int = 0) {
        self.summary = summary
        self.firstRememberedID = firstRememberedID
        self.compactionCount = max(0, compactionCount)
    }

    public static let full = ConversationMemory()
}

/// Which messages to sum up and which to keep word for word.
public struct CompactionPlan: Sendable, Hashable {
    public let older: [ChatTurn]
    public let recent: [ChatTurn]
    /// Measured tokens divided by estimated ones, for this very chat.
    public let tokenRatio: Double

    public var firstRememberedID: UUID? { recent.first?.id }
}

/// Pure logic behind "Salk summed up the messages above".
public enum ConversationCompactor {
    /// Below this the chat never mentions how long it is.
    public static let noticeThreshold = 0.70
    /// Once a reply is finished, sum up from here on.
    public static let compactionThreshold = 0.80
    /// Before a new reply, make room first from here on.
    public static let urgentThreshold = 0.90
    /// After this many summaries of summaries, ask the person instead.
    public static let maximumCompactions = 3
    /// Part of the prompt that recent messages may keep.
    public static let recentFraction = 0.35
    /// Longest reply allowed for the notes.
    public static let summaryTokenLimit = 420

    private static let turnOverhead = 6

    /// Tokens to leave free for the next reply.
    public static func reservedResponseTokens(maxResponseTokens: Int, contextTokens: Int) -> Int {
        min(max(256, maxResponseTokens), max(256, contextTokens / 4))
    }

    /// Longest reply that still fits next to a prompt of `promptTokens`.
    public static func responseTokenLimit(maxResponseTokens: Int, promptTokens: Int, contextTokens: Int) -> Int {
        min(maxResponseTokens, max(256, contextTokens - promptTokens - 32))
    }

    /// Messages to send to the model, oldest first.
    public static func rememberedTurns(in turns: [ChatTurn], memory: ConversationMemory) -> [ChatTurn] {
        let start = memory.firstRememberedID.flatMap { id in turns.firstIndex { $0.id == id } } ?? 0
        return turns[start...].filter { turn in
            !turn.isStreaming
                && turn.errorMessage == nil
                && !turn.content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        }
    }

    /// System prompt with the notes about the messages the model no longer sees.
    public static func systemPrompt(_ base: String, memory: ConversationMemory) -> String {
        guard let summary = memory.summary, !summary.isEmpty else { return base }
        return base + "\n\nNotes from the earlier part of this chat, which you can no longer see in full:\n" + summary
    }

    /// Splits a chat so that the recent part takes at most `recentFraction` of the prompt.
    ///
    /// The recent part always starts with something the person wrote and always holds the last exchange.
    /// Returns `nil` when there is nothing older to sum up.
    public static func plan(for turns: [ChatTurn], measuredTokens: Int, promptLimit: Int) -> CompactionPlan? {
        guard let lastQuestion = turns.lastIndex(where: { $0.role == .user }), lastQuestion > 0 else { return nil }

        let costs = turns.map { MemoryBudgetGuard.estimateTokens(for: $0.content) + turnOverhead }
        let estimated = max(1, costs.reduce(0, +))
        let ratio = min(6, max(1, Double(measuredTokens) / Double(estimated)))
        let budget = Double(max(1, promptLimit)) * recentFraction

        var cut = lastQuestion
        var running = costs[lastQuestion...].reduce(0, +)
        var index = lastQuestion - 1
        while index > 0 {
            running += costs[index]
            if Double(running) * ratio > budget { break }
            if turns[index].role == .user { cut = index }
            index -= 1
        }

        return CompactionPlan(
            older: Array(turns[..<cut]),
            recent: Array(turns[cut...]),
            tokenRatio: ratio
        )
    }

    /// The request that turns older messages into notes.
    public static func summaryPrompt(
        for turns: [ChatTurn],
        previousSummary: String?,
        tokenRatio: Double,
        contextTokens: Int
    ) -> String {
        let instructions = """
        Below is the earlier part of a chat between a person and Salk, an assistant. \
        Salk will soon lose it and will only have your notes, so write down what is needed to carry on: \
        what the person wants, the facts and names they gave, the answers and decisions already reached, \
        and whatever is still open. Skip greetings and long explanations.

        Write in the same language as the chat, in short plain sentences, 200 words at most. \
        Reply with the notes only.
        """
        let earlier = previousSummary.map { "\n\nNotes you already had:\n\($0)" } ?? ""
        let fixedTokens = Double(MemoryBudgetGuard.estimateTokens(for: instructions + earlier)) * tokenRatio
        let freeTokens = max(200, Double(contextTokens - summaryTokenLimit - 128) - fixedTokens)
        let characterLimit = Int(freeTokens / max(1, tokenRatio) * 3.8 * 0.95)

        return instructions + earlier + "\n\nChat:\n" + transcript(of: turns, characterLimit: characterLimit)
    }

    /// Tidies up the model's notes. `nil` when there is nothing usable.
    public static func cleanSummary(_ raw: String) -> String? {
        var text = raw
        while let open = text.range(of: "<think>") {
            let end = text.range(of: "</think>", range: open.upperBound..<text.endIndex)?.upperBound ?? text.endIndex
            text.removeSubrange(open.lowerBound..<end)
        }
        text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return text.count >= 12 ? text : nil
    }

    /// Writes the chat out as text, shortening only the longest messages when it doesn't fit.
    static func transcript(of turns: [ChatTurn], characterLimit: Int) -> String {
        let spoken = turns.filter { $0.role != .system }
        let labels = 10 * spoken.count
        let cap = perMessageCap(lengths: spoken.map(\.content.count), limit: max(80 * spoken.count, characterLimit - labels))
        return spoken.map { turn in
            (turn.role == .user ? "Person: " : "Salk: ") + shortened(turn.content, to: cap)
        }
        .joined(separator: "\n")
    }

    /// Largest length every message can have so that all of them fit in `limit`.
    private static func perMessageCap(lengths: [Int], limit: Int) -> Int {
        guard lengths.reduce(0, +) > limit else { return .max }
        var remaining = limit
        var left = lengths.count
        for length in lengths.sorted() {
            let share = remaining / max(1, left)
            if length > share { return share }
            remaining -= length
            left -= 1
        }
        return .max
    }

    private static func shortened(_ text: String, to limit: Int) -> String {
        guard text.count > limit else { return text }
        let head = limit * 2 / 3
        return text.prefix(head) + " […] " + text.suffix(max(0, limit - head - 5))
    }
}
