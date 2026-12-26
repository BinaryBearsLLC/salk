import Foundation

/// Curated offline starter prompt displayed in empty chat views.
public struct StarterPrompt: Identifiable, Codable, Sendable, Hashable {
    public let id: String
    public let category: String
    public let title: String
    public let prompt: String

    public init(id: String, category: String, title: String, prompt: String) {
        self.id = id
        self.category = category
        self.title = title
        self.prompt = prompt
    }
}

/// Curated offline starter prompts (hydrated from KMP `SalkSharedBridge` when linked, with rich pure-Swift fallback).
public enum StarterPromptsCatalog: Sendable {
    public static let fallbackPrompts: [StarterPrompt] = [
        StarterPrompt(id: "sp_01", category: "Writing", title: "Draft a clear email", prompt: "Help me write a concise, polite email following up on a project deadline."),
        StarterPrompt(id: "sp_02", category: "Writing", title: "Tighten my paragraph", prompt: "Make this paragraph clearer and more direct without losing its meaning:"),
        StarterPrompt(id: "sp_03", category: "Writing", title: "Summarize meeting notes", prompt: "Turn these rough notes into 3 crisp action items with owners:"),
        StarterPrompt(id: "sp_04", category: "Thinking", title: "Weigh two choices", prompt: "Help me compare the pros, cons, and hidden risks of two options:"),
        StarterPrompt(id: "sp_05", category: "Thinking", title: "Explain simply", prompt: "Explain how public-key encryption works in plain English using an everyday analogy."),
        StarterPrompt(id: "sp_06", category: "Thinking", title: "Challenge my plan", prompt: "Play devil's advocate and find the three biggest weak spots in this plan:"),
        StarterPrompt(id: "sp_07", category: "Code", title: "Explain a regex", prompt: "Break down what this regular expression matches, piece by piece:"),
        StarterPrompt(id: "sp_08", category: "Code", title: "Write a Swift helper", prompt: "Write a clean, thread-safe Swift 6 helper to debounce async search queries."),
        StarterPrompt(id: "sp_09", category: "Code", title: "Review for edge cases", prompt: "Review this function for concurrency bugs and edge cases:"),
        StarterPrompt(id: "sp_10", category: "Everyday", title: "Cook from my fridge", prompt: "Give me a quick 20-minute dinner idea using eggs, spinach, garlic, and rice."),
        StarterPrompt(id: "sp_11", category: "Everyday", title: "Pack for a weekend trip", prompt: "Build a minimalist carry-on packing checklist for a 3-day cool-weather trip."),
        StarterPrompt(id: "sp_12", category: "Everyday", title: "Plan a calm morning", prompt: "Design a realistic 30-minute morning routine that doesn't feel rushed."),
        StarterPrompt(id: "sp_13", category: "Learning", title: "Quiz me offline", prompt: "Quiz me with 5 quick questions on human anatomy, one question at a time."),
        StarterPrompt(id: "sp_14", category: "Learning", title: "Practice a language", prompt: "Let's have a short beginner conversation in Spanish—correct my mistakes gently."),
        StarterPrompt(id: "sp_15", category: "Travel", title: "Offline survival phrases", prompt: "Give me 10 essential polite travel phrases in Japanese with simple pronunciation."),
        StarterPrompt(id: "sp_16", category: "Privacy", title: "Why offline AI matters", prompt: "Give me 5 practical reasons why running AI locally on your own phone matters."),
    ]

    public static func sample(from pool: [StarterPrompt] = fallbackPrompts, count: Int = 4, seed: Int? = nil) -> [StarterPrompt] {
        guard !pool.isEmpty else { return [] }
        let target = min(max(1, count), pool.count)
        if let seed {
            var shuffled = pool
            var state = UInt64(bitPattern: Int64(seed)) ^ 0x9E37_79B9_7F4A_7C15
            for i in stride(from: shuffled.count - 1, through: 1, by: -1) {
                state = state &* 6364136223846793005 &+ 1442695040888963407
                let j = Int(state % UInt64(i + 1))
                shuffled.swapAt(i, j)
            }
            return Array(shuffled.prefix(target))
        }
        return Array(pool.shuffled().prefix(target))
    }
}
