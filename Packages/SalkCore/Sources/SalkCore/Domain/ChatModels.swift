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

    public init(
        id: UUID = UUID(),
        title: String = "New Chat",
        preview: String = "",
        createdAt: Date = Date(),
        updatedAt: Date = Date(),
        messageCount: Int = 0,
        modelID: String = ModelCatalog.defaultChatModel.id
    ) {
        self.id = id
        self.title = title
        self.preview = preview
        self.createdAt = createdAt
        self.updatedAt = updatedAt
        self.messageCount = messageCount
        self.modelID = modelID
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
    public var lowMemoryVoiceMode: Bool
    public var voiceIdleUnloadSeconds: TimeInterval
    /// Sum up the oldest messages when a chat gets long.
    public var autoTrimContext: Bool
    /// Show how fast each answer was written.
    public var showsSpeed: Bool
    /// Downloads the person asked for that haven't finished yet. They carry on by themselves.
    public var pendingDownloadIDs: [String]
    public var hasCompletedOnboarding: Bool

    public init(
        selectedChatModelID: String = ModelCatalog.defaultChatModel.id,
        selectedSTTModelID: String = ModelCatalog.defaultSTTModel.id,
        selectedTTSModelID: String = ModelCatalog.defaultTTSModel.id,
        contextWindow: ContextWindowPreset = .standard8K,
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
        lowMemoryVoiceMode: Bool = false,
        voiceIdleUnloadSeconds: TimeInterval = 300,
        autoTrimContext: Bool = true,
        showsSpeed: Bool = false,
        pendingDownloadIDs: [String] = [],
        hasCompletedOnboarding: Bool = false
    ) {
        self.selectedChatModelID = selectedChatModelID
        self.selectedSTTModelID = selectedSTTModelID
        self.selectedTTSModelID = selectedTTSModelID
        self.contextWindow = contextWindow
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
        self.lowMemoryVoiceMode = lowMemoryVoiceMode
        self.voiceIdleUnloadSeconds = voiceIdleUnloadSeconds
        self.autoTrimContext = autoTrimContext
        self.showsSpeed = showsSpeed
        self.pendingDownloadIDs = pendingDownloadIDs
        self.hasCompletedOnboarding = hasCompletedOnboarding
    }

    /// Falls back to the default for any setting that is missing or no longer valid,
    /// so adding one in an update never resets the others.
    public init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        let defaults = AppPreferences()
        func read<Value: Decodable>(_ key: CodingKeys, _ fallback: Value) -> Value {
            (try? values.decodeIfPresent(Value.self, forKey: key)) ?? fallback
        }
        self.init(
            selectedChatModelID: read(.selectedChatModelID, defaults.selectedChatModelID),
            selectedSTTModelID: read(.selectedSTTModelID, defaults.selectedSTTModelID),
            selectedTTSModelID: read(.selectedTTSModelID, defaults.selectedTTSModelID),
            contextWindow: read(.contextWindow, defaults.contextWindow),
            kvCacheMode: read(.kvCacheMode, defaults.kvCacheMode),
            enableThinking: read(.enableThinking, defaults.enableThinking),
            reasoningBudget: read(.reasoningBudget, defaults.reasoningBudget),
            temperature: read(.temperature, defaults.temperature),
            topP: read(.topP, defaults.topP),
            maxResponseTokens: read(.maxResponseTokens, defaults.maxResponseTokens),
            systemPrompt: read(.systemPrompt, defaults.systemPrompt),
            voiceSystemPrompt: read(.voiceSystemPrompt, defaults.voiceSystemPrompt),
            selectedVoice: read(.selectedVoice, defaults.selectedVoice),
            ttsSpeed: read(.ttsSpeed, defaults.ttsSpeed),
            lowMemoryVoiceMode: read(.lowMemoryVoiceMode, defaults.lowMemoryVoiceMode),
            voiceIdleUnloadSeconds: read(.voiceIdleUnloadSeconds, defaults.voiceIdleUnloadSeconds),
            autoTrimContext: read(.autoTrimContext, defaults.autoTrimContext),
            showsSpeed: read(.showsSpeed, defaults.showsSpeed),
            pendingDownloadIDs: read(.pendingDownloadIDs, defaults.pendingDownloadIDs),
            hasCompletedOnboarding: read(.hasCompletedOnboarding, defaults.hasCompletedOnboarding)
        )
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
        KVCachePolicy(mode: kvCacheMode)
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
