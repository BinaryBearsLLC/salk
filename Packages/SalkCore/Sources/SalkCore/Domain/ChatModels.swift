import Foundation

/// Role of a turn within a local conversation transcript.
public enum MessageRole: String, Codable, Sendable, CaseIterable, Hashable {
    case system
    case user
    case assistant
}

/// Performance and runtime telemetry attached to a completed assistant generation.
public struct GenerationStats: Codable, Sendable, Hashable {
    public let promptTokens: Int
    public let completionTokens: Int
    public let cachedTokens: Int
    public let tokensPerSecond: Double
    public let promptEvalTokensPerSecond: Double
    public let timeToFirstTokenMs: Double
    public let totalDurationMs: Double
    public let backendDevice: String
    public let activeKVFormat: String?

    public init(
        promptTokens: Int = 0,
        completionTokens: Int = 0,
        cachedTokens: Int = 0,
        tokensPerSecond: Double = 0,
        promptEvalTokensPerSecond: Double = 0,
        timeToFirstTokenMs: Double = 0,
        totalDurationMs: Double = 0,
        backendDevice: String = "Metal",
        activeKVFormat: String? = nil
    ) {
        self.promptTokens = promptTokens
        self.completionTokens = completionTokens
        self.cachedTokens = cachedTokens
        self.tokensPerSecond = tokensPerSecond
        self.promptEvalTokensPerSecond = promptEvalTokensPerSecond
        self.timeToFirstTokenMs = timeToFirstTokenMs
        self.totalDurationMs = totalDurationMs
        self.backendDevice = backendDevice
        self.activeKVFormat = activeKVFormat
    }

    public var totalTokens: Int {
        promptTokens + completionTokens
    }

    public var formattedSpeed: String {
        String(format: "%.1f tok/s", locale: Locale(identifier: "en_US_POSIX"), tokensPerSecond)
    }
}

/// Pure-value domain model representing one chat message turn.
public struct ChatTurn: Identifiable, Codable, Sendable, Hashable {
    public let id: UUID
    public let role: MessageRole
    public var content: String
    public var thinkingContent: String?
    /// Seconds spent reasoning before the first word of the answer.
    public var thinkingDuration: TimeInterval?
    public let createdAt: Date
    public var stats: GenerationStats?
    public var isVoiceOrigin: Bool
    public var isStreaming: Bool
    public var errorMessage: String?

    public init(
        id: UUID = UUID(),
        role: MessageRole,
        content: String,
        thinkingContent: String? = nil,
        thinkingDuration: TimeInterval? = nil,
        createdAt: Date = Date(),
        stats: GenerationStats? = nil,
        isVoiceOrigin: Bool = false,
        isStreaming: Bool = false,
        errorMessage: String? = nil
    ) {
        self.id = id
        self.role = role
        self.content = content
        self.thinkingContent = thinkingContent
        self.thinkingDuration = thinkingDuration
        self.createdAt = createdAt
        self.stats = stats
        self.isVoiceOrigin = isVoiceOrigin
        self.isStreaming = isStreaming
        self.errorMessage = errorMessage
    }
}

/// Lightweight summary used for conversation sidebars and search lists.
public struct ConversationSummary: Identifiable, Codable, Sendable, Hashable {
    public let id: UUID
    public var title: String
    public var preview: String
    public let createdAt: Date
    public var updatedAt: Date
    public var messageCount: Int
    public var modelID: String
    public var projectName: String?
    public var tagColor: ChatTagColor
    public var tagIcon: ChatTagIcon

    public init(
        id: UUID = UUID(),
        title: String = "New Chat",
        preview: String = "",
        createdAt: Date = Date(),
        updatedAt: Date = Date(),
        messageCount: Int = 0,
        modelID: String = ModelCatalog.defaultChatModel.id,
        projectName: String? = nil,
        tagColor: ChatTagColor = .none,
        tagIcon: ChatTagIcon = .none
    ) {
        self.id = id
        self.title = title
        self.preview = preview
        self.createdAt = createdAt
        self.updatedAt = updatedAt
        self.messageCount = messageCount
        self.modelID = modelID
        self.projectName = projectName
        self.tagColor = tagColor
        self.tagIcon = tagIcon
    }
}

/// Optional Solar color accent a user can assign to a chat conversation.
public enum ChatTagColor: String, Codable, Sendable, CaseIterable, Hashable, Identifiable {
    case none
    case amber
    case coral
    case sage
    case sky
    case violet
    case rose

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .none: "None"
        case .amber: "Amber"
        case .coral: "Coral"
        case .sage: "Sage"
        case .sky: "Sky"
        case .violet: "Violet"
        case .rose: "Rose"
        }
    }
}

/// Optional visual icon a user can assign to a chat conversation.
public enum ChatTagIcon: String, Codable, Sendable, CaseIterable, Hashable, Identifiable {
    case none
    case star
    case work
    case code
    case idea
    case heart
    case book
    case home

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .none: "None"
        case .star: "Star"
        case .work: "Work"
        case .code: "Code"
        case .idea: "Idea"
        case .heart: "Health"
        case .book: "Study"
        case .home: "Personal"
        }
    }

    public var sfSymbolName: String? {
        switch self {
        case .none: nil
        case .star: "star.fill"
        case .work: "briefcase.fill"
        case .code: "chevron.left.forwardslash.chevron.right"
        case .idea: "lightbulb.fill"
        case .heart: "heart.fill"
        case .book: "book.closed.fill"
        case .home: "house.fill"
        }
    }
}

/// A single strictly local personal fact saved by the `remember_fact` tool.
public struct UserMemoryItem: Identifiable, Codable, Sendable, Hashable {
    public let id: UUID
    public var section: String
    public var fact: String
    public let createdAt: Date
    public var updatedAt: Date

    public init(
        id: UUID = UUID(),
        section: String,
        fact: String,
        createdAt: Date = Date(),
        updatedAt: Date = Date()
    ) {
        self.id = id
        self.section = UserMemoryFormatter.normalizeSection(section)
        self.fact = UserMemoryFormatter.normalizeFact(fact)
        self.createdAt = createdAt
        self.updatedAt = updatedAt
    }
}

/// Grouped section of remembered user facts displayed in the Memory Inspector.
public struct UserMemorySection: Identifiable, Codable, Sendable, Hashable {
    public var id: String { title.lowercased() }
    public let title: String
    public let items: [UserMemoryItem]

    public init(title: String, items: [UserMemoryItem]) {
        self.title = title
        self.items = items
    }

    public var latestUpdatedAt: Date {
        items.map(\.updatedAt).max() ?? .distantPast
    }
}

/// Grouping and system-prompt formatting helpers for strictly local user memory.
public enum UserMemoryFormatter: Sendable {
    public static let maxSectionChars = 48
    public static let maxFactChars = 220
    public static let maxPromptItems = 40
    public static let maxPromptChars = 2400

    public static func normalizeSection(_ raw: String) -> String {
        let collapsed = raw
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: CharacterSet(charactersIn: "[]:-\"'"))
        let clipped = String(collapsed.prefix(maxSectionChars))
        return clipped.isEmpty ? "General" : clipped
    }

    public static func normalizeFact(_ raw: String) -> String {
        var cleaned = raw
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
        if cleaned.hasPrefix("- ") {
            cleaned.removeFirst(2)
        } else if cleaned.hasPrefix("• ") {
            cleaned.removeFirst(2)
        }
        return String(cleaned.prefix(maxFactChars))
    }

    public static func groupBySection(_ items: [UserMemoryItem]) -> [UserMemorySection] {
        guard !items.isEmpty else { return [] }
        let sorted = items.sorted { $0.updatedAt > $1.updatedAt }
        var order: [String] = []
        var buckets: [String: [UserMemoryItem]] = [:]
        for item in sorted {
            let key = normalizeSection(item.section).lowercased()
            if buckets[key] == nil { order.append(key) }
            buckets[key, default: []].append(item)
        }
        return order.compactMap { key in
            guard let group = buckets[key], let first = group.first else { return nil }
            return UserMemorySection(
                title: normalizeSection(first.section),
                items: group.sorted { $0.updatedAt > $1.updatedAt }
            )
        }
        .sorted { $0.latestUpdatedAt > $1.latestUpdatedAt }
    }

    public static func formatForSystemPrompt(_ items: [UserMemoryItem]) -> String? {
        let sections = groupBySection(items)
        guard !sections.isEmpty else { return nil }
        var lines = "Saved personal memory about the user (100% local on this iPhone; apply naturally without awkwardly repeating it):\n"
        var itemCount = 0
        for section in sections {
            if itemCount >= maxPromptItems || lines.count >= maxPromptChars { break }
            let header = "[\(section.title)]\n"
            if lines.count + header.count > maxPromptChars { break }
            lines += header
            for item in section.items {
                if itemCount >= maxPromptItems { break }
                let line = "- \(normalizeFact(item.fact))\n"
                if lines.count + line.count > maxPromptChars { break }
                lines += line
                itemCount += 1
            }
        }
        return itemCount > 0 ? lines.trimmingCharacters(in: .whitespacesAndNewlines) : nil
    }
}

/// User-selectable on-device AI compute backend preference on iOS (Metal GPU vs CPU).
public enum HardwareBackendMode: String, Codable, Sendable, CaseIterable, Hashable, Identifiable {
    case auto = "AUTO"
    case gpu = "GPU"
    case cpu = "CPU"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .auto: "Automatic"
        case .gpu: "Graphics (Metal GPU)"
        case .cpu: "Processor (CPU)"
        }
    }

    public var shortLabel: String {
        switch self {
        case .auto: "Auto"
        case .gpu: "GPU"
        case .cpu: "CPU"
        }
    }
}

/// Plain-language chat speed & length strategy matching Android's Settings UI.
public enum ContextMemoryMode: String, Codable, Sendable, CaseIterable, Hashable, Identifiable {
    case autoFastRam = "AUTO_FAST_RAM"
    case autoExtendedSsd = "AUTO_EXTENDED_SSD"
    case manual = "MANUAL"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .autoFastRam: "Fast (RAM)"
        case .autoExtendedSsd: "Extended (SSD)"
        case .manual: "Manual"
        }
    }

    public var subtitle: String {
        switch self {
        case .autoFastRam: "Snappy replies sized automatically to free memory"
        case .autoExtendedSsd: "Longer chats using disk-backed checkpoints"
        case .manual: "Use a fixed context size from Advanced settings"
        }
    }
}

/// Casual-friendly speaking pace presets matching Android (`0.88 / 1.0 / 1.15`).
public enum VoicePacePreset: String, Codable, Sendable, CaseIterable, Hashable, Identifiable {
    case relaxed = "RELAXED"
    case normal = "NORMAL"
    case brisk = "BRISK"

    public var id: String { rawValue }

    public var speedMultiplier: Double {
        switch self {
        case .relaxed: 0.88
        case .normal: 1.0
        case .brisk: 1.15
        }
    }

    public var displayName: String {
        switch self {
        case .relaxed: "Relaxed"
        case .normal: "Normal"
        case .brisk: "Brisk"
        }
    }

    public static func nearest(to speed: Double) -> VoicePacePreset {
        if speed < 0.94 { return .relaxed }
        if speed > 1.07 { return .brisk }
        return .normal
    }
}

/// End-of-turn silence tolerance before Voice Loop sends the spoken turn (`750 / 1150 / 1750 ms`).
public enum VoicePauseTolerance: String, Codable, Sendable, CaseIterable, Hashable, Identifiable {
    case quick = "QUICK"
    case balanced = "BALANCED"
    case patient = "PATIENT"

    public var id: String { rawValue }

    public var silenceMs: Int {
        switch self {
        case .quick: 750
        case .balanced: 1150
        case .patient: 1750
        }
    }

    public var displayName: String {
        switch self {
        case .quick: "Quick"
        case .balanced: "Balanced"
        case .patient: "Patient"
        }
    }
}

/// Persistent policy for strictly opt-in live web search tool calls.
public enum WebSearchPermissionMode: String, Codable, Sendable, CaseIterable, Hashable, Identifiable {
    case ask = "ASK"
    case alwaysAllow = "ALWAYS_ALLOW"
    case off = "OFF"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .ask: "Ask each time"
        case .alwaysAllow: "Always allow"
        case .off: "Off (strictly offline)"
        }
    }

    public var subtitle: String {
        switch self {
        case .ask: "Show a confirmation pop-up before sending any search query"
        case .alwaysAllow: "Run live web searches automatically when real-time info is needed"
        case .off: "Never allow internet lookups; answer only from on-device models"
        }
    }
}

/// Startup preloading configuration for on-device voice and chat models.
public struct StartupPreloadConfig: Codable, Sendable, Hashable {
    public var preloadTTSOnLaunch: Bool
    public var preloadSTTOnLaunch: Bool
    public var preloadLLMOnLaunch: Bool
    public var hasCustomizedStartupPreload: Bool

    public init(
        preloadTTSOnLaunch: Bool = true,
        preloadSTTOnLaunch: Bool = true,
        preloadLLMOnLaunch: Bool = true,
        hasCustomizedStartupPreload: Bool = false
    ) {
        self.preloadTTSOnLaunch = preloadTTSOnLaunch
        self.preloadSTTOnLaunch = preloadSTTOnLaunch
        self.preloadLLMOnLaunch = preloadLLMOnLaunch
        self.hasCustomizedStartupPreload = hasCustomizedStartupPreload
    }
}

/// Built-in English voices bundled inside the Supertonic 3 `tts-ggml` model.
public enum SupertonicVoice: String, Codable, Sendable, CaseIterable, Hashable, Identifiable {
    case f1 = "F1"
    case f2 = "F2"
    case f3 = "F3"
    case f4 = "F4"
    case f5 = "F5"
    case m1 = "M1"
    case m2 = "M2"
    case m3 = "M3"
    case m4 = "M4"
    case m5 = "M5"

    public var id: String { rawValue }

    /// Exact voice code passed to QVAC `synthesize` / `synthesizeSession`.
    public var voiceCode: String { rawValue }

    public var displayName: String {
        switch self {
        case .f1: "Clara (F1)"
        case .f2: "Maya (F2)"
        case .f3: "Nora (F3)"
        case .f4: "Elena (F4)"
        case .f5: "Iris (F5)"
        case .m1: "Jonas (M1)"
        case .m2: "Liam (M2)"
        case .m3: "Owen (M3)"
        case .m4: "Theo (M4)"
        case .m5: "Arthur (M5)"
        }
    }

    /// Just the name, without the technical code.
    public var firstName: String {
        displayName.split(separator: " ").first.map(String.init) ?? displayName
    }

    public var toneDescription: String {
        switch self {
        case .f1: "Warm & balanced"
        case .f2: "Bright & conversational"
        case .f3: "Calm & clear"
        case .f4: "Crisp & studio"
        case .f5: "Soft & expressive"
        case .m1: "Calm & steady"
        case .m2: "Clear & friendly"
        case .m3: "Deep & composed"
        case .m4: "Energetic & direct"
        case .m5: "Warm & measured"
        }
    }
}

/// Persistent user preferences stored strictly on-device.
public struct AppPreferences: Codable, Sendable, Hashable {
    public static let defaultSystemPrompt = """
    You are Salk, a private, 100% offline AI assistant running directly on the user's device. \
    Be clear, accurate, direct, and helpful. Format code and structured answers cleanly in Markdown.
    """

    public static let defaultVoiceSystemPrompt = """
    You are Salk, a private offline voice assistant running on the user's device. \
    Respond naturally in concise spoken English—avoid Markdown formatting, tables, bullet symbols, or raw code blocks unless explicitly asked.
    """

    public var selectedChatModelID: String
    public var selectedSTTModelID: String
    public var selectedTTSModelID: String
    public var contextWindow: ContextWindowPreset
    public var contextWindowAuto: Bool
    public var diskAssistedContext: Bool
    public var hardwareBackendMode: HardwareBackendMode
    public var kvCacheMode: KVCacheCompressionMode
    public var enableThinking: Bool
    public var reasoningBudget: Int
    public var temperature: Double
    public var topP: Double
    public var maxResponseTokens: Int
    public var systemPrompt: String
    public var voiceSystemPrompt: String
    public var selectedVoice: SupertonicVoice
    public var ttsSpeed: Double
    public var voicePace: VoicePacePreset
    public var voicePauseTolerance: VoicePauseTolerance
    public var lowMemoryVoiceMode: Bool
    public var voiceIdleUnloadSeconds: TimeInterval
    /// Sum up the oldest messages when a chat gets long.
    public var autoTrimContext: Bool
    /// Persistent policy for opt-in live web search tool calls.
    public var webSearchMode: WebSearchPermissionMode
    /// Remember durable user facts locally across chats, organized into inspectable sections.
    public var enableUserMemory: Bool
    /// Preload local engines on app launch so voice and chat respond immediately.
    public var preloadTTSOnLaunch: Bool
    public var preloadSTTOnLaunch: Bool
    public var preloadLLMOnLaunch: Bool
    public var hasCustomizedStartupPreload: Bool
    /// Show how fast each answer was written.
    public var showsSpeed: Bool
    /// Downloads the person asked for that haven't finished yet. They carry on by themselves.
    public var pendingDownloadIDs: [String]
    public var hasCompletedOnboarding: Bool
    public var hasRunDeviceCheck: Bool
    public var hasSeenFeatureTour: Bool
    public var hasUserCustomizedBudgets: Bool

    public init(
        selectedChatModelID: String = ModelCatalog.defaultChatModel.id,
        selectedSTTModelID: String = ModelCatalog.defaultSTTModel.id,
        selectedTTSModelID: String = ModelCatalog.defaultTTSModel.id,
        contextWindow: ContextWindowPreset = .standard8K,
        contextWindowAuto: Bool = true,
        diskAssistedContext: Bool = false,
        hardwareBackendMode: HardwareBackendMode = .auto,
        kvCacheMode: KVCacheCompressionMode = .auto,
        enableThinking: Bool = false,
        reasoningBudget: Int = 1024,
        temperature: Double = 0.7,
        topP: Double = 0.9,
        maxResponseTokens: Int = 2048,
        systemPrompt: String = AppPreferences.defaultSystemPrompt,
        voiceSystemPrompt: String = AppPreferences.defaultVoiceSystemPrompt,
        selectedVoice: SupertonicVoice = .f1,
        ttsSpeed: Double = 1.0,
        voicePace: VoicePacePreset = .normal,
        voicePauseTolerance: VoicePauseTolerance = .balanced,
        lowMemoryVoiceMode: Bool = false,
        voiceIdleUnloadSeconds: TimeInterval = 300,
        autoTrimContext: Bool = true,
        webSearchMode: WebSearchPermissionMode = .ask,
        enableUserMemory: Bool = true,
        preloadTTSOnLaunch: Bool = true,
        preloadSTTOnLaunch: Bool = true,
        preloadLLMOnLaunch: Bool = true,
        hasCustomizedStartupPreload: Bool = false,
        showsSpeed: Bool = false,
        pendingDownloadIDs: [String] = [],
        hasCompletedOnboarding: Bool = false,
        hasRunDeviceCheck: Bool = false,
        hasSeenFeatureTour: Bool = false,
        hasUserCustomizedBudgets: Bool = false
    ) {
        self.selectedChatModelID = selectedChatModelID
        self.selectedSTTModelID = selectedSTTModelID
        self.selectedTTSModelID = selectedTTSModelID
        self.contextWindow = contextWindow
        self.contextWindowAuto = contextWindowAuto
        self.diskAssistedContext = diskAssistedContext
        self.hardwareBackendMode = hardwareBackendMode
        self.kvCacheMode = kvCacheMode
        self.enableThinking = enableThinking
        self.reasoningBudget = reasoningBudget
        self.temperature = temperature
        self.topP = topP
        self.maxResponseTokens = maxResponseTokens
        self.systemPrompt = systemPrompt
        self.voiceSystemPrompt = voiceSystemPrompt
        self.selectedVoice = selectedVoice
        self.ttsSpeed = ttsSpeed
        self.voicePace = voicePace
        self.voicePauseTolerance = voicePauseTolerance
        self.lowMemoryVoiceMode = lowMemoryVoiceMode
        self.voiceIdleUnloadSeconds = voiceIdleUnloadSeconds
        self.autoTrimContext = autoTrimContext
        self.webSearchMode = webSearchMode
        self.enableUserMemory = enableUserMemory
        self.preloadTTSOnLaunch = preloadTTSOnLaunch
        self.preloadSTTOnLaunch = preloadSTTOnLaunch
        self.preloadLLMOnLaunch = preloadLLMOnLaunch
        self.hasCustomizedStartupPreload = hasCustomizedStartupPreload
        self.showsSpeed = showsSpeed
        self.pendingDownloadIDs = pendingDownloadIDs
        self.hasCompletedOnboarding = hasCompletedOnboarding
        self.hasRunDeviceCheck = hasRunDeviceCheck
        self.hasSeenFeatureTour = hasSeenFeatureTour
        self.hasUserCustomizedBudgets = hasUserCustomizedBudgets
    }

    /// Falls back to the default for any setting that is missing or no longer valid,
    /// so adding one in an update never resets the others.
    public init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        let defaults = AppPreferences()
        func read<Value: Decodable>(_ key: CodingKeys, _ fallback: Value) -> Value {
            (try? values.decodeIfPresent(Value.self, forKey: key)) ?? fallback
        }
        let decodedSpeed = read(.ttsSpeed, defaults.ttsSpeed)
        let decodedPace = (try? values.decodeIfPresent(VoicePacePreset.self, forKey: .voicePace))
            ?? VoicePacePreset.nearest(to: decodedSpeed)
        self.init(
            selectedChatModelID: read(.selectedChatModelID, defaults.selectedChatModelID),
            selectedSTTModelID: read(.selectedSTTModelID, defaults.selectedSTTModelID),
            selectedTTSModelID: read(.selectedTTSModelID, defaults.selectedTTSModelID),
            contextWindow: read(.contextWindow, defaults.contextWindow),
            contextWindowAuto: read(.contextWindowAuto, defaults.contextWindowAuto),
            diskAssistedContext: read(.diskAssistedContext, defaults.diskAssistedContext),
            hardwareBackendMode: read(.hardwareBackendMode, defaults.hardwareBackendMode),
            kvCacheMode: read(.kvCacheMode, defaults.kvCacheMode),
            enableThinking: read(.enableThinking, defaults.enableThinking),
            reasoningBudget: read(.reasoningBudget, defaults.reasoningBudget),
            temperature: read(.temperature, defaults.temperature),
            topP: read(.topP, defaults.topP),
            maxResponseTokens: read(.maxResponseTokens, defaults.maxResponseTokens),
            systemPrompt: read(.systemPrompt, defaults.systemPrompt),
            voiceSystemPrompt: read(.voiceSystemPrompt, defaults.voiceSystemPrompt),
            selectedVoice: read(.selectedVoice, defaults.selectedVoice),
            ttsSpeed: decodedSpeed,
            voicePace: decodedPace,
            voicePauseTolerance: read(.voicePauseTolerance, defaults.voicePauseTolerance),
            lowMemoryVoiceMode: read(.lowMemoryVoiceMode, defaults.lowMemoryVoiceMode),
            voiceIdleUnloadSeconds: read(.voiceIdleUnloadSeconds, defaults.voiceIdleUnloadSeconds),
            autoTrimContext: read(.autoTrimContext, defaults.autoTrimContext),
            webSearchMode: read(.webSearchMode, defaults.webSearchMode),
            enableUserMemory: read(.enableUserMemory, defaults.enableUserMemory),
            preloadTTSOnLaunch: read(.preloadTTSOnLaunch, defaults.preloadTTSOnLaunch),
            preloadSTTOnLaunch: read(.preloadSTTOnLaunch, defaults.preloadSTTOnLaunch),
            preloadLLMOnLaunch: read(.preloadLLMOnLaunch, defaults.preloadLLMOnLaunch),
            hasCustomizedStartupPreload: read(.hasCustomizedStartupPreload, defaults.hasCustomizedStartupPreload),
            showsSpeed: read(.showsSpeed, defaults.showsSpeed),
            pendingDownloadIDs: read(.pendingDownloadIDs, defaults.pendingDownloadIDs),
            hasCompletedOnboarding: read(.hasCompletedOnboarding, defaults.hasCompletedOnboarding),
            hasRunDeviceCheck: read(.hasRunDeviceCheck, defaults.hasRunDeviceCheck),
            hasSeenFeatureTour: read(.hasSeenFeatureTour, defaults.hasSeenFeatureTour),
            hasUserCustomizedBudgets: read(.hasUserCustomizedBudgets, defaults.hasUserCustomizedBudgets)
        )
    }

    public var contextMemoryMode: ContextMemoryMode {
        get {
            if !contextWindowAuto { return .manual }
            return diskAssistedContext ? .autoExtendedSsd : .autoFastRam
        }
        set {
            switch newValue {
            case .autoFastRam:
                contextWindowAuto = true
                diskAssistedContext = false
            case .autoExtendedSsd:
                contextWindowAuto = true
                diskAssistedContext = true
            case .manual:
                contextWindowAuto = false
            }
        }
    }

    public var startupPreloadConfig: StartupPreloadConfig {
        get {
            StartupPreloadConfig(
                preloadTTSOnLaunch: preloadTTSOnLaunch,
                preloadSTTOnLaunch: preloadSTTOnLaunch,
                preloadLLMOnLaunch: preloadLLMOnLaunch,
                hasCustomizedStartupPreload: hasCustomizedStartupPreload
            )
        }
        set {
            preloadTTSOnLaunch = newValue.preloadTTSOnLaunch
            preloadSTTOnLaunch = newValue.preloadSTTOnLaunch
            preloadLLMOnLaunch = newValue.preloadLLMOnLaunch
            hasCustomizedStartupPreload = newValue.hasCustomizedStartupPreload
        }
    }

    public var resolvedChatModel: ModelDescriptor {
        ModelCatalog.model(id: selectedChatModelID) ?? ModelCatalog.defaultChatModel
    }

    public var resolvedSTTModel: ModelDescriptor {
        ModelCatalog.model(id: selectedSTTModelID) ?? ModelCatalog.defaultSTTModel
    }

    public var resolvedTTSModel: ModelDescriptor {
        ModelCatalog.model(id: selectedTTSModelID) ?? ModelCatalog.defaultTTSModel
    }

    public var kvCachePolicy: KVCachePolicy {
        KVCachePolicy(
            mode: kvCacheMode,
            checkpointConfig: diskAssistedContext ? .diskExtended : .diskBackedDefault
        )
    }
}

/// Hardware RAM and disk capability snapshot computed by `MemoryBudgetGuard`.
public struct DeviceMemoryProfile: Codable, Sendable, Hashable {
    public let physicalMemoryBytes: UInt64
    public let availableMemoryBytes: UInt64
    public let freeDiskSpaceBytes: Int64
    public let memoryTier: MemoryTier
    public let isBelowRecommendedRAM: Bool
    public let recommendedMaxContext: ContextWindowPreset
    public let recommendedChatModelID: String

    public init(
        physicalMemoryBytes: UInt64,
        availableMemoryBytes: UInt64,
        freeDiskSpaceBytes: Int64,
        memoryTier: MemoryTier,
        isBelowRecommendedRAM: Bool,
        recommendedMaxContext: ContextWindowPreset,
        recommendedChatModelID: String
    ) {
        self.physicalMemoryBytes = physicalMemoryBytes
        self.availableMemoryBytes = availableMemoryBytes
        self.freeDiskSpaceBytes = freeDiskSpaceBytes
        self.memoryTier = memoryTier
        self.isBelowRecommendedRAM = isBelowRecommendedRAM
        self.recommendedMaxContext = recommendedMaxContext
        self.recommendedChatModelID = recommendedChatModelID
    }

    public static func evaluate(
        physicalMemoryBytes: UInt64,
        availableMemoryBytes: UInt64,
        freeDiskSpaceBytes: Int64
    ) -> DeviceMemoryProfile {
        MemoryBudgetGuard.evaluateDeviceMemory(
            physicalMemoryBytes: physicalMemoryBytes,
            availableMemoryBytes: availableMemoryBytes,
            freeDiskSpaceBytes: freeDiskSpaceBytes
        )
    }

    public var physicalMemoryGB: Double {
        Double(physicalMemoryBytes) / 1_073_741_824.0
    }

    public var availableMemoryGB: Double {
        Double(availableMemoryBytes) / 1_073_741_824.0
    }

    public var formattedPhysicalMemory: String {
        String(format: "%.1f GB", locale: Locale(identifier: "en_US_POSIX"), physicalMemoryGB)
    }

    public var formattedAvailableMemory: String {
        String(format: "%.2f GB", locale: Locale(identifier: "en_US_POSIX"), availableMemoryGB)
    }

    public var formattedFreeDisk: String {
        ByteFormatting.formatBytes(freeDiskSpaceBytes)
    }
}

/// Live local-runtime health, hardware acceleration, and privacy diagnostics snapshot.
public struct RuntimeDiagnostics: Codable, Sendable, Hashable {
    public var workerRunning: Bool
    public var workerPaused: Bool
    public var activeChatModelID: String?
    public var activeSTTModelID: String?
    public var activeTTSModelID: String?
    public var llmBackendDevice: String
    public var activeKVCacheFormat: String
    public var activeContextTokens: Int?
    public var didContextFallback: Bool
    public var isDiskAssistedMemory: Bool
    public var sttEncoderUsedCoreML: Bool?
    public var sttDecoderUsedCoreML: Bool?
    public var lastTokensPerSecond: Double?
    public var lastPromptTokens: Int?
    public var lastCachedTokens: Int?
    public var memoryProfile: DeviceMemoryProfile
    public var memoryPressureLevel: MemoryPressureLevel
    public var totalModelStorageBytes: Int64
    public var totalCacheStorageBytes: Int64
    public var offlineCapable: Bool
    public var zeroCloudVerified: Bool
    public var lastErrorMessage: String?
    public var updatedAt: Date

    public init(
        workerRunning: Bool = false,
        workerPaused: Bool = false,
        activeChatModelID: String? = nil,
        activeSTTModelID: String? = nil,
        activeTTSModelID: String? = nil,
        llmBackendDevice: String = "Not Loaded",
        activeKVCacheFormat: String = "Not Loaded",
        activeContextTokens: Int? = nil,
        didContextFallback: Bool = false,
        isDiskAssistedMemory: Bool = false,
        sttEncoderUsedCoreML: Bool? = nil,
        sttDecoderUsedCoreML: Bool? = nil,
        lastTokensPerSecond: Double? = nil,
        lastPromptTokens: Int? = nil,
        lastCachedTokens: Int? = nil,
        memoryProfile: DeviceMemoryProfile = DeviceMemoryProfile.evaluate(
            physicalMemoryBytes: 8_589_934_592,
            availableMemoryBytes: 5_000_000_000,
            freeDiskSpaceBytes: 20_000_000_000
        ),
        memoryPressureLevel: MemoryPressureLevel = .nominal,
        totalModelStorageBytes: Int64 = 0,
        totalCacheStorageBytes: Int64 = 0,
        offlineCapable: Bool = false,
        zeroCloudVerified: Bool = true,
        lastErrorMessage: String? = nil,
        updatedAt: Date = Date()
    ) {
        self.workerRunning = workerRunning
        self.workerPaused = workerPaused
        self.activeChatModelID = activeChatModelID
        self.activeSTTModelID = activeSTTModelID
        self.activeTTSModelID = activeTTSModelID
        self.llmBackendDevice = llmBackendDevice
        self.activeKVCacheFormat = activeKVCacheFormat
        self.activeContextTokens = activeContextTokens
        self.didContextFallback = didContextFallback
        self.isDiskAssistedMemory = isDiskAssistedMemory
        self.sttEncoderUsedCoreML = sttEncoderUsedCoreML
        self.sttDecoderUsedCoreML = sttDecoderUsedCoreML
        self.lastTokensPerSecond = lastTokensPerSecond
        self.lastPromptTokens = lastPromptTokens
        self.lastCachedTokens = lastCachedTokens
        self.memoryProfile = memoryProfile
        self.memoryPressureLevel = memoryPressureLevel
        self.totalModelStorageBytes = totalModelStorageBytes
        self.totalCacheStorageBytes = totalCacheStorageBytes
        self.offlineCapable = offlineCapable
        self.zeroCloudVerified = zeroCloudVerified
        self.lastErrorMessage = lastErrorMessage
        self.updatedAt = updatedAt
    }
}
