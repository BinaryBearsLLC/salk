import Foundation

/// High-level functional category for an on-device Salk model.
public enum ModelCategory: String, Codable, Sendable, CaseIterable, Hashable, Identifiable {
    case chat
    case stt
    case tts

    public var id: String { rawValue }

    /// What the model does, in plain words.
    public var displayName: String {
        switch self {
        case .chat: "Thinks and writes"
        case .stt: "Understands your voice"
        case .tts: "Speaks back"
        }
    }

    public var shortName: String {
        switch self {
        case .chat: "Chat"
        case .stt: "Voice input"
        case .tts: "Voice output"
        }
    }
}

/// Curated on-device model descriptor matching exact QVAC SDK 0.28.0 registry constants.
public struct ModelDescriptor: Identifiable, Codable, Sendable, Hashable {
    /// Stable identifier matching the exact `QvacSDK.Models` static constant name.
    public let id: String
    /// Exact `QvacSDK.Models` constant name (identical to `id`).
    public let qvacConstantName: String
    /// Model filename / runtime identifier used by QVAC workers.
    public let modelId: String
    /// Registry source URI (`registry://...`) resolved by QVAC asset downloader.
    public let src: String
    /// Registry path component inside the upstream source.
    public let registryPath: String
    /// Registry host selector (`"hf"` or `"s3"`).
    public let registrySource: String
    /// Exact size in bytes of the model's main file.
    public let expectedSize: Int64
    /// Size in bytes of the files for Apple's chip that the engine downloads along with the main one.
    public let companionSize: Int64
    /// Lowercase hex SHA-256 checksum verified after download.
    public let sha256Checksum: String
    /// QVAC addon name (`"llm"`, `"parakeet"`, `"tts"`).
    public let addon: String
    /// QVAC engine identifier (`"llamacpp-completion"`, `"parakeet-transcription"`, `"tts-ggml"`).
    public let engine: String
    /// Quantization tag (`"q4_k_m"`, `"q8_0"`, `"q4_0"`).
    public let quantization: String
    /// Parameter count string (e.g. `"4B"`, `"2B"`, `"0.8B"`, `"250M"`).
    public let parameterCount: String
    /// Functional category in Salk.
    public let category: ModelCategory
    /// User-facing full display name.
    public let displayName: String
    /// Compact label for pills and headers.
    public let shortName: String
    /// A few plain words on what sets this model apart.
    public let tagline: String
    /// Plain-English explanation of capabilities and tradeoffs.
    public let summary: String
    /// Whether this model is Salk's default choice for its category.
    public let isDefault: Bool
    /// Whether the model runs comfortably on 8 GB iPhones (iPhone 16+).
    public let isRecommendedFor8GB: Bool
    /// Minimum recommended device physical RAM in bytes.
    public let minimumRecommendedRAMBytes: Int64
    /// Estimated peak active RAM footprint in bytes when loaded.
    public let estimatedActiveRAMBytes: Int64
    /// Whether QVAC automatically stages Core ML Apple Neural Engine bundles on iOS 18+.
    public let supportsCoreMLANE: Bool
    /// Whether the model supports native `<think>` reasoning capture.
    public let supportsThinking: Bool
    /// Whether the model supports low-latency streaming voice synthesis.
    public let supportsStreamingVoice: Bool
    /// Default language code passed in QVAC modelConfig when applicable.
    public let defaultLanguage: String?
    /// TTS engine sub-identifier passed in QVAC modelConfig when applicable.
    public let ttsEngine: String?
    /// True when the user imported/downloaded this third-party experimental GGUF model.
    public let isCustom: Bool
    /// Absolute local path to an imported/downloaded custom `.gguf` file, when `isCustom == true`.
    public let customLocalPath: String?
    /// Original HTTPS source URL for a downloaded custom `.gguf` model, if any.
    public let customSourceUrl: String?

    /// Everything that has to be downloaded, in bytes.
    public var downloadSize: Int64 { expectedSize + companionSize }

    public init(
        id: String,
        qvacConstantName: String,
        modelId: String,
        src: String,
        registryPath: String,
        registrySource: String,
        expectedSize: Int64,
        companionSize: Int64 = 0,
        sha256Checksum: String,
        addon: String,
        engine: String,
        quantization: String,
        parameterCount: String,
        category: ModelCategory,
        displayName: String,
        shortName: String,
        tagline: String,
        summary: String,
        isDefault: Bool,
        isRecommendedFor8GB: Bool,
        minimumRecommendedRAMBytes: Int64,
        estimatedActiveRAMBytes: Int64,
        supportsCoreMLANE: Bool = false,
        supportsThinking: Bool = false,
        supportsStreamingVoice: Bool = false,
        defaultLanguage: String? = nil,
        ttsEngine: String? = nil,
        isCustom: Bool = false,
        customLocalPath: String? = nil,
        customSourceUrl: String? = nil
    ) {
        self.id = id
        self.qvacConstantName = qvacConstantName
        self.modelId = modelId
        self.src = src
        self.registryPath = registryPath
        self.registrySource = registrySource
        self.expectedSize = expectedSize
        self.companionSize = companionSize
        self.sha256Checksum = sha256Checksum
        self.addon = addon
        self.engine = engine
        self.quantization = quantization
        self.parameterCount = parameterCount
        self.category = category
        self.displayName = displayName
        self.shortName = shortName
        self.tagline = tagline
        self.summary = summary
        self.isDefault = isDefault
        self.isRecommendedFor8GB = isRecommendedFor8GB
        self.minimumRecommendedRAMBytes = minimumRecommendedRAMBytes
        self.estimatedActiveRAMBytes = estimatedActiveRAMBytes
        self.supportsCoreMLANE = supportsCoreMLANE
        self.supportsThinking = supportsThinking
        self.supportsStreamingVoice = supportsStreamingVoice
        self.defaultLanguage = defaultLanguage
        self.ttsEngine = ttsEngine
        self.isCustom = isCustom
        self.customLocalPath = customLocalPath
        self.customSourceUrl = customSourceUrl
    }

    /// Name shown to people. The technical one stays in `displayName`.
    public var friendlyName: String {
        switch id {
        case ModelCatalog.qwen35_4B.id: "Full Salk"
        case ModelCatalog.qwen35_2B.id: "Smaller Salk"
        case ModelCatalog.qwen35_0_8B.id: "Tiny Salk"
        case ModelCatalog.transcribePsyEU.id: "Voice input"
        case ModelCatalog.transcribePsy2.id: "Voice input 2"
        case ModelCatalog.supertonic3Q8.id: "Salk's voice"
        case ModelCatalog.supertonic3Q4.id: "Salk's voice, light"
        default: displayName
        }
    }

    /// Size without needless digits (e.g. `"2.7 GB"`, `"307 MB"`).
    public var shortSize: String {
        ByteFormatting.formatShort(expectedSize)
    }

    /// Human-readable decimal size (e.g. `"2.74 GB"`, `"307.4 MB"`).
    public var formattedSize: String {
        ByteFormatting.formatBytes(expectedSize)
    }

    /// Shortened SHA-256 fingerprint for UI badges (e.g. `"00fe7986...ef11a4"`).
    public var shortChecksum: String {
        guard sha256Checksum.count >= 16 else { return sha256Checksum }
        return "\(sha256Checksum.prefix(8))...\(sha256Checksum.suffix(6))"
    }

    /// Minimum free disk bytes required before downloading (`expectedSize * 1.25 + 500 MB`).
    public var requiredFreeDiskBytes: Int64 {
        MemoryBudgetGuard.requiredDiskSpaceBytes(forExpectedModelSize: expectedSize)
    }
}

/// Deterministic POSIX decimal byte formatter shared across catalog, downloads, and diagnostics.
public enum ByteFormatting: Sendable {
    public static func formatBytes(_ bytes: Int64) -> String {
        let clamped = max(0, bytes)
        let value = Double(clamped)
        if clamped >= 1_000_000_000 {
            return String(format: "%.2f GB", locale: Locale(identifier: "en_US_POSIX"), value / 1_000_000_000)
        } else if clamped >= 1_000_000 {
            return String(format: "%.1f MB", locale: Locale(identifier: "en_US_POSIX"), value / 1_000_000)
        } else if clamped >= 1_000 {
            return String(format: "%.1f KB", locale: Locale(identifier: "en_US_POSIX"), value / 1_000)
        } else {
            return "\(clamped) B"
        }
    }

    /// Rounded for reading at a glance: one decimal for gigabytes, none for megabytes.
    public static func formatShort(_ bytes: Int64) -> String {
        let value = Double(max(0, bytes))
        if value >= 999_500_000 {
            return String(format: "%.1f GB", locale: Locale(identifier: "en_US_POSIX"), value / 1_000_000_000)
        }
        return String(format: "%.0f MB", locale: Locale(identifier: "en_US_POSIX"), value / 1_000_000)
    }

    public static func formatBytes(_ bytes: UInt64) -> String {
        formatBytes(Int64(min(bytes, UInt64(Int64.max))))
    }

    public static func formatRate(bytesPerSecond: Double) -> String {
        guard bytesPerSecond.isFinite, bytesPerSecond > 0 else { return "0 KB/s" }
        if bytesPerSecond >= 1_000_000 {
            return String(format: "%.1f MB/s", locale: Locale(identifier: "en_US_POSIX"), bytesPerSecond / 1_000_000)
        } else if bytesPerSecond >= 1_000 {
            return String(format: "%.0f KB/s", locale: Locale(identifier: "en_US_POSIX"), bytesPerSecond / 1_000)
        } else {
            return String(format: "%.0f B/s", locale: Locale(identifier: "en_US_POSIX"), bytesPerSecond)
        }
    }
}

/// Curated offline model catalog pinned to `tetherto/qvac-sdk-swift@0.28.0`.
///
/// People already have these files on their iPhones. Adding models is always safe. An entry that has shipped,
/// though, must keep its `id`, `src` and checksum and stay in the catalog, or the app would ask for that download
/// again. A new version of a model is a new entry. `testShippedModelsKeepTheirFiles` guards this.
public enum ModelCatalog: Sendable {
    // MARK: - Chat LLMs

    public static let qwen35_4B = ModelDescriptor(
        id: "QWEN3_5_4B_MULTIMODAL_Q4_K_M",
        qvacConstantName: "QWEN3_5_4B_MULTIMODAL_Q4_K_M",
        modelId: "Qwen3.5-4B-Q4_K_M.gguf",
        src: "registry://hf/unsloth/Qwen3.5-4B-GGUF/resolve/e87f176479d0855a907a41277aca2f8ee7a09523/Qwen3.5-4B-Q4_K_M.gguf",
        registryPath: "unsloth/Qwen3.5-4B-GGUF/resolve/e87f176479d0855a907a41277aca2f8ee7a09523/Qwen3.5-4B-Q4_K_M.gguf",
        registrySource: "hf",
        expectedSize: 2_740_937_888,
        sha256Checksum: "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4",
        addon: "llm",
        engine: "llamacpp-completion",
        quantization: "q4_k_m",
        parameterCount: "4B",
        category: .chat,
        displayName: "Qwen 3.5 4B",
        shortName: "Qwen3.5-4B",
        tagline: "Best answers",
        summary: "The best answers, for iPhones with 8 GB of memory.",
        isDefault: true,
        isRecommendedFor8GB: true,
        minimumRecommendedRAMBytes: 7_500_000_000,
        estimatedActiveRAMBytes: 3_500_000_000,
        supportsCoreMLANE: false,
        supportsThinking: true,
        supportsStreamingVoice: false
    )

    public static let qwen35_2B = ModelDescriptor(
        id: "QWEN3_5_2B_MULTIMODAL_Q4_K_M",
        qvacConstantName: "QWEN3_5_2B_MULTIMODAL_Q4_K_M",
        modelId: "Qwen3.5-2B-Q4_K_M.gguf",
        src: "registry://hf/unsloth/Qwen3.5-2B-GGUF/resolve/f6d5376be1edb4d416d56da11e5397a961aca8ae/Qwen3.5-2B-Q4_K_M.gguf",
        registryPath: "unsloth/Qwen3.5-2B-GGUF/resolve/f6d5376be1edb4d416d56da11e5397a961aca8ae/Qwen3.5-2B-Q4_K_M.gguf",
        registrySource: "hf",
        expectedSize: 1_280_835_840,
        sha256Checksum: "aaf42c8b7c3cab2bf3d69c355048d4a0ee9973d48f16c731c0520ee914699223",
        addon: "llm",
        engine: "llamacpp-completion",
        quantization: "q4_k_m",
        parameterCount: "2B",
        category: .chat,
        displayName: "Qwen 3.5 2B",
        shortName: "Qwen3.5-2B",
        tagline: "Smaller and quicker",
        summary: "Does the same things with simpler answers. Quicker, and takes half the room.",
        isDefault: false,
        isRecommendedFor8GB: true,
        minimumRecommendedRAMBytes: 5_500_000_000,
        estimatedActiveRAMBytes: 1_850_000_000,
        supportsCoreMLANE: false,
        supportsThinking: true,
        supportsStreamingVoice: false
    )

    public static let qwen35_0_8B = ModelDescriptor(
        id: "QWEN3_5_0_8B_MULTIMODAL_Q4_K_M",
        qvacConstantName: "QWEN3_5_0_8B_MULTIMODAL_Q4_K_M",
        modelId: "Qwen3.5-0.8B-Q4_K_M.gguf",
        src: "registry://hf/unsloth/Qwen3.5-0.8B-GGUF/resolve/6ab461498e2023f6e3c1baea90a8f0fe38ab64d0/Qwen3.5-0.8B-Q4_K_M.gguf",
        registryPath: "unsloth/Qwen3.5-0.8B-GGUF/resolve/6ab461498e2023f6e3c1baea90a8f0fe38ab64d0/Qwen3.5-0.8B-Q4_K_M.gguf",
        registrySource: "hf",
        expectedSize: 532_517_120,
        sha256Checksum: "bd258782e35f7f458f8aced1adc053e6e92e89bc735ba3be89d38a06121dc517",
        addon: "llm",
        engine: "llamacpp-completion",
        quantization: "q4_k_m",
        parameterCount: "0.8B",
        category: .chat,
        displayName: "Qwen 3.5 0.8B",
        shortName: "Qwen3.5-0.8B",
        tagline: "The smallest",
        summary: "For quick, simple questions when room is really short.",
        isDefault: false,
        isRecommendedFor8GB: true,
        minimumRecommendedRAMBytes: 3_500_000_000,
        estimatedActiveRAMBytes: 900_000_000,
        supportsCoreMLANE: false,
        supportsThinking: true,
        supportsStreamingVoice: false
    )

    // MARK: - Speech-to-Text (Parakeet)

    public static let transcribePsyEU = ModelDescriptor(
        id: "PARAKEET_TRANSCRIBEPSY_250M_EU_Q8_0",
        qvacConstantName: "PARAKEET_TRANSCRIBEPSY_250M_EU_Q8_0",
        modelId: "transcribepsy-250m-eu.gguf",
        src: "registry://s3/qvac_models_compiled/ggml/transcribepsy/2026-11-09/transcribepsy-250m-eu.gguf",
        registryPath: "qvac_models_compiled/ggml/transcribepsy/2026-11-09/transcribepsy-250m-eu.gguf",
        registrySource: "s3",
        expectedSize: 307_402_624,
        companionSize: 496_220_767,
        sha256Checksum: "1b81d33c96d687b00b4d98068b58e038d5dee909e11f74bada343bb6bedce3b2",
        addon: "parakeet",
        engine: "parakeet-transcription",
        quantization: "q8_0",
        parameterCount: "250M",
        category: .stt,
        displayName: "TranscribePsy 250M EU",
        shortName: "TranscribePsy",
        tagline: "Quick and light on the battery",
        summary: "Quick and light on the battery. Works in English for now.",
        isDefault: true,
        isRecommendedFor8GB: true,
        minimumRecommendedRAMBytes: 4_000_000_000,
        estimatedActiveRAMBytes: 500_000_000,
        supportsCoreMLANE: true,
        supportsThinking: false,
        supportsStreamingVoice: true,
        defaultLanguage: "en"
    )

    public static let transcribePsy2 = ModelDescriptor(
        id: "PARAKEET_TRANSCRIBEPSY2_250M_Q8_0",
        qvacConstantName: "PARAKEET_TRANSCRIBEPSY2_250M_Q8_0",
        modelId: "transcribepsy2-250m-eu-sub-q8_0.gguf",
        src: "registry://hf/qvac/TranscribePsy2-250M-EU-sub-ggufs/resolve/f1e93df6b578d31f9f48a74b588f3de6c7206cab/transcribepsy2-250m-eu-sub-q8_0.gguf",
        registryPath: "qvac/TranscribePsy2-250M-EU-sub-ggufs/resolve/f1e93df6b578d31f9f48a74b588f3de6c7206cab/transcribepsy2-250m-eu-sub-q8_0.gguf",
        registrySource: "hf",
        expectedSize: 304_893_824,
        companionSize: 194_506_379,
        sha256Checksum: "83192e316b0049561715e7793ae457454b271c4aa768ac374200a357bfcea15f",
        addon: "parakeet",
        engine: "parakeet-transcription",
        quantization: "q8_0",
        parameterCount: "250M",
        category: .stt,
        displayName: "TranscribePsy 2 250M",
        shortName: "TranscribePsy 2",
        tagline: "Fewer mistakes",
        summary: "Newer, with fewer mistakes in English. Uses a little more battery.",
        isDefault: false,
        isRecommendedFor8GB: true,
        minimumRecommendedRAMBytes: 4_000_000_000,
        estimatedActiveRAMBytes: 500_000_000,
        supportsCoreMLANE: false,
        supportsThinking: false,
        supportsStreamingVoice: true,
        defaultLanguage: "en"
    )

    // MARK: - Text-to-Speech (Supertonic 3)

    public static let supertonic3Q8 = ModelDescriptor(
        id: "TTS_MULTILINGUAL_SUPERTONIC3_Q8_0",
        qvacConstantName: "TTS_MULTILINGUAL_SUPERTONIC3_Q8_0",
        modelId: "supertonic3-q8_0.gguf",
        src: "registry://s3/qvac_models_compiled/ggml/supertonic/2026-06-15/supertonic3-q8_0.gguf",
        registryPath: "qvac_models_compiled/ggml/supertonic/2026-06-15/supertonic3-q8_0.gguf",
        registrySource: "s3",
        expectedSize: 126_745_792,
        sha256Checksum: "139ba4f76ff1c703cd072030b4e28fa009593162dc686aa2b3ce588991179899",
        addon: "tts",
        engine: "tts-ggml",
        quantization: "q8_0",
        parameterCount: "",
        category: .tts,
        displayName: "Supertonic 3 (Q8_0)",
        shortName: "Supertonic 3",
        tagline: "The clearest voice",
        summary: "The clearest voice, with ten to choose from.",
        isDefault: true,
        isRecommendedFor8GB: true,
        minimumRecommendedRAMBytes: 3_000_000_000,
        estimatedActiveRAMBytes: 320_000_000,
        supportsCoreMLANE: false,
        supportsThinking: false,
        supportsStreamingVoice: true,
        defaultLanguage: "en",
        ttsEngine: "supertonic"
    )

    public static let supertonic3Q4 = ModelDescriptor(
        id: "TTS_MULTILINGUAL_SUPERTONIC3_Q4_0",
        qvacConstantName: "TTS_MULTILINGUAL_SUPERTONIC3_Q4_0",
        modelId: "supertonic3-q4_0.gguf",
        src: "registry://s3/qvac_models_compiled/ggml/supertonic/2026-06-24/supertonic3-q4_0.gguf",
        registryPath: "qvac_models_compiled/ggml/supertonic/2026-06-24/supertonic3-q4_0.gguf",
        registrySource: "s3",
        expectedSize: 84_658_368,
        sha256Checksum: "e3f3edc816b3fb4d8dae0067b2cc7e3dbeaac1e78e21293c803bd57011425fb7",
        addon: "tts",
        engine: "tts-ggml",
        quantization: "q4_0",
        parameterCount: "",
        category: .tts,
        displayName: "Supertonic 3 (Q4_0)",
        shortName: "Supertonic 3 Lite",
        tagline: "A lighter voice",
        summary: "The same voices, a little rougher, in less room.",
        isDefault: false,
        isRecommendedFor8GB: true,
        minimumRecommendedRAMBytes: 3_000_000_000,
        estimatedActiveRAMBytes: 240_000_000,
        supportsCoreMLANE: false,
        supportsThinking: false,
        supportsStreamingVoice: true,
        defaultLanguage: "en",
        ttsEngine: "supertonic"
    )

    // MARK: - Collections & Lookups

    public static let chatModels: [ModelDescriptor] = [
        qwen35_4B,
        qwen35_2B,
        qwen35_0_8B,
    ]

    public static let sttModels: [ModelDescriptor] = [
        transcribePsyEU,
        transcribePsy2,
    ]

    public static let ttsModels: [ModelDescriptor] = [
        supertonic3Q8,
        supertonic3Q4,
    ]

    public static let all: [ModelDescriptor] = chatModels + sttModels + ttsModels

    public static var defaultChatModel: ModelDescriptor { qwen35_4B }
    public static var defaultSTTModel: ModelDescriptor { transcribePsyEU }
    public static var defaultTTSModel: ModelDescriptor { supertonic3Q8 }

    /// Minimum set needed to begin private offline text chat.
    public static let starterPack: [ModelDescriptor] = [qwen35_4B]

    /// Voice add-on pack (local speech-to-text + local text-to-speech).
    public static let voicePack: [ModelDescriptor] = [transcribePsyEU, supertonic3Q8]

    /// Complete default offline suite (Chat + STT + TTS).
    public static let fullPack: [ModelDescriptor] = [qwen35_4B, transcribePsyEU, supertonic3Q8]

    public static func models(in category: ModelCategory) -> [ModelDescriptor] {
        switch category {
        case .chat: chatModels
        case .stt: sttModels
        case .tts: ttsModels
        }
    }

    public static func defaultModel(for category: ModelCategory) -> ModelDescriptor {
        switch category {
        case .chat: defaultChatModel
        case .stt: defaultSTTModel
        case .tts: defaultTTSModel
        }
    }

    public static func model(id: String) -> ModelDescriptor? {
        all.first { $0.id == id || $0.qvacConstantName == id }
    }

    public static func model(forModelId modelId: String) -> ModelDescriptor? {
        all.first { $0.modelId == modelId }
    }

    public static func model(forSource src: String) -> ModelDescriptor? {
        all.first { $0.src == src }
    }

    /// Selects the highest-quality chat model that comfortably fits the device's physical RAM.
    public static func recommendedChatModel(forPhysicalMemoryBytes bytes: UInt64) -> ModelDescriptor {
        if bytes >= MemoryBudgetGuard.recommendedMinimumPhysicalRAMBytes {
            return qwen35_4B
        } else if bytes >= 5_500_000_000 {
            return qwen35_2B
        } else {
            return qwen35_0_8B
        }
    }
}
