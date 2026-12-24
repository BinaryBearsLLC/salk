import Foundation
import SalkCore
import SwiftData

/// Runs the whole interface with a scripted model, without downloading anything.
///
/// Debug builds only. Set `SALK_DEMO` when launching:
/// `onboarding`, `empty`, `chat` (a finished answer), `long` (a chat about to be summed up),
/// `summed` (one that already was) or `full` (one that can't be summed up again).
/// Nothing is saved: chats and settings disappear when the app closes.
@MainActor
struct SalkDemo {
    let container: ModelContainer
    let appViewModel: AppViewModel

    static func makeFromEnvironment() -> SalkDemo? {
        #if DEBUG
        guard let scene = ProcessInfo.processInfo.environment["SALK_DEMO"] else { return nil }
        return try? make(scene: scene)
        #else
        return nil
        #endif
    }

    #if DEBUG
    private static func make(scene: String) throws -> SalkDemo {
        let suite = "com.binarybears.salk.demo"
        let defaults = UserDefaults(suiteName: suite) ?? .standard
        defaults.removePersistentDomain(forName: suite)
        let store = SalkPreferencesStore(userDefaults: defaults)
        var preferences = AppPreferences()
        preferences.hasCompletedOnboarding = scene != "onboarding"
        preferences.enableThinking = true
        if scene == "long" || scene == "full" { preferences.contextWindow = .compact4K }
        store.save(preferences)

        let runtime = MockSalkRuntime(
            preinstalledModels: scene == "onboarding" ? [] : ModelCatalog.fullPack,
            scriptedReplyTokens: tokens(reply),
            scriptedThinkingTokens: tokens(reasoning),
            tokenDelayNanoseconds: 45_000_000,
            downloadStepDelayNanoseconds: 100_000_000,
            downloadSteps: 220,
            playbackNanoseconds: 3_000_000_000
        )
        let container = try SalkModelContainerFactory.makeContainer(isStoredInMemoryOnly: true)
        let appViewModel = AppViewModel(
            runtime: runtime,
            modelContainer: container,
            preferencesStore: store,
            startSystemObservers: true
        )
        let exchanges = ["chat": 1, "summed": 2, "long": 9, "full": 11]
        if let count = exchanges[scene] {
            let chat = try addChats(to: appViewModel.conversationStore, exchanges: count)
            if scene == "summed" {
                chat.memory = ConversationMemory(
                    summary: notes, firstRememberedID: chat.sortedMessages[2].id, compactionCount: 1
                )
            } else if scene == "full" {
                chat.memory = ConversationMemory(summary: notes, compactionCount: 3)
            }
            appViewModel.chatViewModel.reloadConversations()
        }
        return SalkDemo(container: container, appViewModel: appViewModel)
    }

    private static func addChats(to store: LocalConversationStore, exchanges: Int) throws -> ConversationEntity {
        let older = ["What to bring to a housewarming", "Explain my electricity bill", "Names for a grey cat"]
        for (index, title) in older.enumerated() {
            let chat = try store.createConversation(title: title)
            try store.appendMessage(to: chat, role: .user, content: title)
            try store.appendMessage(to: chat, role: .assistant, content: "Here are a few ideas.")
            chat.updatedAt = Date().addingTimeInterval(-86_400 * Double(index * 2 + 1))
        }
        let chat = try store.createConversation(title: "Asking for a raise")
        for _ in 0..<exchanges {
            try store.appendMessage(to: chat, role: .user, content: "How do I ask my boss for a raise?")
            try store.appendMessage(
                to: chat,
                role: .assistant,
                content: exchanges > 2 ? String(repeating: reply + "\n\n", count: 2) : reply,
                thinkingText: reasoning,
                thinkingSeconds: 9
            )
        }
        return chat
    }

    private static func tokens(_ text: String) -> [String] {
        text.split(separator: " ", omittingEmptySubsequences: false).map { $0 + " " }
    }

    private static let notes = """
    - Wants to ask for a raise, from 31,000 to 34,000
    - Took on the Rossi account, which grew by a third
    - Prefers short, direct wording
    """

    private static let reasoning = """
    They want a raise but may be nervous about asking. Timing matters most: a one-to-one, not a hallway chat. \
    A number is easier to answer than a feeling. I should give them words they can use as they are. \
    What if the boss says no? Then they need a next step and a date. Keep it short and practical.
    """

    private static let reply = """
    **Pick the moment.** Ask for a short meeting of its own, ideally right after something you did went well.

    **Bring one number.** Say what you earn, what you'd like, and the two results that explain it.

    **Try these words.** "I'd like to talk about my salary. This year I took on the Rossi account and it grew by a third. I think 34,000 reflects that."

    If the answer is no, ask what would make it a yes, and by when.
    """
    #endif
}
