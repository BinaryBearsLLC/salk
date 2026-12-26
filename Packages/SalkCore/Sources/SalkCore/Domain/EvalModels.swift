import Foundation

public let salkEvalSuiteVersion = "1.0.0"
public let salkEvalSchemaVersion = "1.2"

/// High-level evaluation pillars matching KMP `EvalCategory` (`salk-core/eval`) 1:1.
public enum EvalCategory: String, Codable, Sendable, CaseIterable, Hashable, Identifiable {
    case toolPrecision = "TOOL_PRECISION"
    case ragGrounding = "RAG_GROUNDING"
    case memoryRecall = "MEMORY_RECALL"
    case reasoningHonesty = "REASONING_HONESTY"
    case voiceConciseness = "VOICE_CONCISENESS"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .toolPrecision: "Tool Precision & Abstention"
        case .ragGrounding: "RAG Grounding & Isolation"
        case .memoryRecall: "Personal Memory"
        case .reasoningHonesty: "Reasoning, Format & Honesty"
        case .voiceConciseness: "Voice Readiness"
        }
    }
}

public enum EvalSystemPromptMode: String, Codable, Sendable, Hashable {
    case chat = "CHAT"
    case voice = "VOICE"
}

/// Definition of one isolated eval case matching KMP `EvalCase` JSON wire schema.
public struct EvalCaseDescriptor: Codable, Sendable, Hashable, Identifiable {
    public let id: String
    public let category: EvalCategory
    public let title: String
    public let userPrompt: String
    public let systemPromptMode: EvalSystemPromptMode
    public let captureThinking: Bool
    public let enableWebSearch: Bool
    public let enableUserMemory: Bool
    public let enableKnowledgeSearch: Bool
    public let injectedMemoryPrompt: String?
    public let activePackNames: [String]
    public let maxTokens: Int
    public let temperature: Double

    public init(
        id: String,
        category: EvalCategory,
        title: String,
        userPrompt: String,
        systemPromptMode: EvalSystemPromptMode = .chat,
        captureThinking: Bool = false,
        enableWebSearch: Bool = false,
        enableUserMemory: Bool = false,
        enableKnowledgeSearch: Bool = false,
        injectedMemoryPrompt: String? = nil,
        activePackNames: [String] = [],
        maxTokens: Int = 256,
        temperature: Double = 0.1
    ) {
        self.id = id
        self.category = category
        self.title = title
        self.userPrompt = userPrompt
        self.systemPromptMode = systemPromptMode
        self.captureThinking = captureThinking
        self.enableWebSearch = enableWebSearch
        self.enableUserMemory = enableUserMemory
        self.enableKnowledgeSearch = enableKnowledgeSearch
        self.injectedMemoryPrompt = injectedMemoryPrompt
        self.activePackNames = activePackNames
        self.maxTokens = maxTokens
        self.temperature = temperature
    }
}

public struct EvalToolInvocation: Codable, Sendable, Hashable {
    public let toolName: String
    public let argumentsSummary: String

    public init(toolName: String, argumentsSummary: String) {
        self.toolName = toolName
        self.argumentsSummary = argumentsSummary
    }
}

/// Strictly privacy-safe benchmark environment matching KMP `EvalEnvironmentMetadata` 1:1.
public struct EvalEnvironmentMetadata: Codable, Sendable, Hashable {
    public let platform: String
    public let appVersion: String
    public let suiteVersion: String
    public let schemaVersion: String
    public let timestampUtcIso: String
    public let acceleratorClass: String
    public let backendDevice: String
    public let modelId: String
    public let modelDisplayName: String
    public let quantization: String
    public let contextTokens: Int
    public let ramTierGb: Int
    public let cpuCores: Int
    public let osVersionLabel: String
    public let hardwareMarketingLabel: String?
    public let kvCacheFormat: String?
    public let diskAssistedContextVerified: Bool?
    public let maxVerifiedContextTokens: Int?
    public let calibratedReasoningBudget: Int?
    public let calibratedMaxTokens: Int?

    public init(
        platform: String = "ios",
        appVersion: String = "1.0.0",
        suiteVersion: String = salkEvalSuiteVersion,
        schemaVersion: String = salkEvalSchemaVersion,
        timestampUtcIso: String,
        acceleratorClass: String,
        backendDevice: String,
        modelId: String,
        modelDisplayName: String,
        quantization: String,
        contextTokens: Int,
        ramTierGb: Int,
        cpuCores: Int,
        osVersionLabel: String,
        hardwareMarketingLabel: String? = nil,
        kvCacheFormat: String? = nil,
        diskAssistedContextVerified: Bool? = nil,
        maxVerifiedContextTokens: Int? = nil,
        calibratedReasoningBudget: Int? = nil,
        calibratedMaxTokens: Int? = nil
    ) {
        self.platform = platform
        self.appVersion = appVersion
        self.suiteVersion = suiteVersion
        self.schemaVersion = schemaVersion
        self.timestampUtcIso = timestampUtcIso
        self.acceleratorClass = acceleratorClass
        self.backendDevice = backendDevice
        self.modelId = modelId
        self.modelDisplayName = modelDisplayName
        self.quantization = quantization
        self.contextTokens = contextTokens
        self.ramTierGb = ramTierGb
        self.cpuCores = cpuCores
        self.osVersionLabel = osVersionLabel
        self.hardwareMarketingLabel = hardwareMarketingLabel
        self.kvCacheFormat = kvCacheFormat
        self.diskAssistedContextVerified = diskAssistedContextVerified
        self.maxVerifiedContextTokens = maxVerifiedContextTokens
        self.calibratedReasoningBudget = calibratedReasoningBudget
        self.calibratedMaxTokens = calibratedMaxTokens
    }
}

public struct EvalModelSpeedEntry: Codable, Sendable, Hashable {
    public let modelId: String
    public let displayName: String
    public let quantization: String
    public let backendDevice: String
    public let decodeTokPerSec: Double
    public let prefillTokPerSec: Double
    public let ttftMs: Double
    public let modelLoadMs: Int64
    public let notes: String?

    public init(
        modelId: String,
        displayName: String,
        quantization: String = "Q4_K_M",
        backendDevice: String = "",
        decodeTokPerSec: Double,
        prefillTokPerSec: Double = 0,
        ttftMs: Double = 0,
        modelLoadMs: Int64 = 0,
        notes: String? = nil
    ) {
        self.modelId = modelId
        self.displayName = displayName
        self.quantization = quantization
        self.backendDevice = backendDevice
        self.decodeTokPerSec = decodeTokPerSec
        self.prefillTokPerSec = prefillTokPerSec
        self.ttftMs = ttftMs
        self.modelLoadMs = modelLoadMs
        self.notes = notes
    }
}

public struct EvalAudioSpeedEntry: Codable, Sendable, Hashable {
    public let modelId: String
    public let displayName: String
    public let realtimeFactor: Double
    public let latencyMs: Double
    public let sampleRateHz: Int?
    public let notes: String?

    public init(
        modelId: String,
        displayName: String,
        realtimeFactor: Double,
        latencyMs: Double,
        sampleRateHz: Int? = nil,
        notes: String? = nil
    ) {
        self.modelId = modelId
        self.displayName = displayName
        self.realtimeFactor = realtimeFactor
        self.latencyMs = latencyMs
        self.sampleRateHz = sampleRateHz
        self.notes = notes
    }
}

public struct EvalCompanionBenchmarks: Codable, Sendable, Hashable {
    public let modelSpeeds: [EvalModelSpeedEntry]
    public let ttsSpeeds: [EvalAudioSpeedEntry]
    public let sttSpeeds: [EvalAudioSpeedEntry]
    public let kvCacheChecks: [String]

    public init(
        modelSpeeds: [EvalModelSpeedEntry] = [],
        ttsSpeeds: [EvalAudioSpeedEntry] = [],
        sttSpeeds: [EvalAudioSpeedEntry] = [],
        kvCacheChecks: [String] = []
    ) {
        self.modelSpeeds = modelSpeeds
        self.ttsSpeeds = ttsSpeeds
        self.sttSpeeds = sttSpeeds
        self.kvCacheChecks = kvCacheChecks
    }
}

public struct EvalCaseResult: Codable, Sendable, Hashable, Identifiable {
    public var id: String { caseId }
    public let caseId: String
    public let category: EvalCategory
    public let title: String
    public let passed: Bool
    public let failureReasons: [String]
    public let responseExcerpt: String
    public let toolCalls: [EvalToolInvocation]
    public let decodeTokPerSec: Double
    public let prefillTokPerSec: Double
    public let ttftMs: Double
    public let completionTokens: Int
    public let durationMs: Int64

    public init(
        caseId: String,
        category: EvalCategory,
        title: String,
        passed: Bool,
        failureReasons: [String] = [],
        responseExcerpt: String = "",
        toolCalls: [EvalToolInvocation] = [],
        decodeTokPerSec: Double = 0,
        prefillTokPerSec: Double = 0,
        ttftMs: Double = 0,
        completionTokens: Int = 0,
        durationMs: Int64 = 0
    ) {
        self.caseId = caseId
        self.category = category
        self.title = title
        self.passed = passed
        self.failureReasons = failureReasons
        self.responseExcerpt = responseExcerpt
        self.toolCalls = toolCalls
        self.decodeTokPerSec = decodeTokPerSec
        self.prefillTokPerSec = prefillTokPerSec
        self.ttftMs = ttftMs
        self.completionTokens = completionTokens
        self.durationMs = durationMs
    }
}

public struct EvalCategorySummary: Codable, Sendable, Hashable, Identifiable {
    public var id: String { category.rawValue }
    public let category: EvalCategory
    public let passed: Int
    public let total: Int
    public let scorePercent: Double

    public init(category: EvalCategory, passed: Int, total: Int, scorePercent: Double) {
        self.category = category
        self.passed = passed
        self.total = total
        self.scorePercent = scorePercent
    }
}

public struct EvalSpeedSummary: Codable, Sendable, Hashable {
    public let avgDecodeTokPerSec: Double
    public let avgPrefillTokPerSec: Double
    public let avgTtftMs: Double
    public let modelLoadMs: Int64
    public let totalEvalDurationMs: Int64

    public init(
        avgDecodeTokPerSec: Double,
        avgPrefillTokPerSec: Double,
        avgTtftMs: Double,
        modelLoadMs: Int64,
        totalEvalDurationMs: Int64
    ) {
        self.avgDecodeTokPerSec = avgDecodeTokPerSec
        self.avgPrefillTokPerSec = avgPrefillTokPerSec
        self.avgTtftMs = avgTtftMs
        self.modelLoadMs = modelLoadMs
        self.totalEvalDurationMs = totalEvalDurationMs
    }
}

/// Single per-case performance, battery, power, and thermal sample recorded during an Eval run (schema v1.2).
public struct EvalTelemetrySample: Codable, Sendable, Hashable {
    public let caseIndex: Int
    public let caseId: String
    public let elapsedSec: Double
    public let decodeTokPerSec: Double
    public let prefillTokPerSec: Double
    public let ttftMs: Double
    public let completionTokens: Int
    public let batteryPercent: Int?
    public let batteryTempC: Double?
    public let powerWatts: Double?
    public let thermalState: String?

    public init(
        caseIndex: Int,
        caseId: String,
        elapsedSec: Double,
        decodeTokPerSec: Double,
        prefillTokPerSec: Double,
        ttftMs: Double,
        completionTokens: Int,
        batteryPercent: Int? = nil,
        batteryTempC: Double? = nil,
        powerWatts: Double? = nil,
        thermalState: String? = nil
    ) {
        self.caseIndex = caseIndex
        self.caseId = caseId
        self.elapsedSec = elapsedSec
        self.decodeTokPerSec = decodeTokPerSec
        self.prefillTokPerSec = prefillTokPerSec
        self.ttftMs = ttftMs
        self.completionTokens = completionTokens
        self.batteryPercent = batteryPercent
        self.batteryTempC = batteryTempC
        self.powerWatts = powerWatts
        self.thermalState = thermalState
    }
}

/// Aggregated thermal throttling, battery, power, and sustained-throughput summary (schema v1.2).
public struct EvalThermalEnergySummary: Codable, Sendable, Hashable {
    public let batteryStartPercent: Int?
    public let batteryEndPercent: Int?
    public let batteryDeltaPercent: Int?
    public let isCharging: Bool?
    public let batteryTempStartC: Double?
    public let batteryTempPeakC: Double?
    public let batteryTempEndC: Double?
    public let batteryTempDeltaC: Double?
    public let avgPowerWatts: Double?
    public let peakPowerWatts: Double?
    public let estimatedEnergyMwh: Double?
    public let tokensPerWh: Double?
    public let mwhPerThousandTokens: Double?
    public let thermalStateStart: String?
    public let thermalStatePeak: String?
    public let thermalStateEnd: String?
    public let coolDecodeTokPerSec: Double?
    public let sustainedDecodeTokPerSec: Double?
    public let thermalRetentionPercent: Double?
    public let samples: [EvalTelemetrySample]

    public init(
        batteryStartPercent: Int? = nil,
        batteryEndPercent: Int? = nil,
        batteryDeltaPercent: Int? = nil,
        isCharging: Bool? = nil,
        batteryTempStartC: Double? = nil,
        batteryTempPeakC: Double? = nil,
        batteryTempEndC: Double? = nil,
        batteryTempDeltaC: Double? = nil,
        avgPowerWatts: Double? = nil,
        peakPowerWatts: Double? = nil,
        estimatedEnergyMwh: Double? = nil,
        tokensPerWh: Double? = nil,
        mwhPerThousandTokens: Double? = nil,
        thermalStateStart: String? = nil,
        thermalStatePeak: String? = nil,
        thermalStateEnd: String? = nil,
        coolDecodeTokPerSec: Double? = nil,
        sustainedDecodeTokPerSec: Double? = nil,
        thermalRetentionPercent: Double? = nil,
        samples: [EvalTelemetrySample] = []
    ) {
        self.batteryStartPercent = batteryStartPercent
        self.batteryEndPercent = batteryEndPercent
        self.batteryDeltaPercent = batteryDeltaPercent
        self.isCharging = isCharging
        self.batteryTempStartC = batteryTempStartC
        self.batteryTempPeakC = batteryTempPeakC
        self.batteryTempEndC = batteryTempEndC
        self.batteryTempDeltaC = batteryTempDeltaC
        self.avgPowerWatts = avgPowerWatts
        self.peakPowerWatts = peakPowerWatts
        self.estimatedEnergyMwh = estimatedEnergyMwh
        self.tokensPerWh = tokensPerWh
        self.mwhPerThousandTokens = mwhPerThousandTokens
        self.thermalStateStart = thermalStateStart
        self.thermalStatePeak = thermalStatePeak
        self.thermalStateEnd = thermalStateEnd
        self.coolDecodeTokPerSec = coolDecodeTokPerSec
        self.sustainedDecodeTokPerSec = sustainedDecodeTokPerSec
        self.thermalRetentionPercent = thermalRetentionPercent
        self.samples = samples
    }
}

/// Pure thermal & sustained-throughput aggregator matching KMP `SalkEvalThermalCalculator`.
public enum EvalThermalCalculator: Sendable {
    private static let severityOrder: [String: Int] = [
        "NONE": 0, "NOMINAL": 0,
        "LIGHT": 1, "FAIR": 1,
        "MODERATE": 2, "SERIOUS": 2,
        "SEVERE": 3,
        "CRITICAL": 4,
        "EMERGENCY": 5,
    ]

    public static func summarize(
        samples: [EvalTelemetrySample],
        batteryStartPercent: Int?,
        batteryEndPercent: Int?,
        isCharging: Bool?,
        thermalStateStart: String?,
        thermalStateEnd: String?
    ) -> EvalThermalEnergySummary {
        let nonZeroDecodes = samples.map(\.decodeTokPerSec).filter { $0 > 0 }
        let coolSlice = Array(nonZeroDecodes.prefix(5))
        let sustainedSlice = Array(nonZeroDecodes.suffix(5))
        let coolAvg: Double? = coolSlice.isEmpty ? nil : round1(coolSlice.reduce(0, +) / Double(coolSlice.count))
        let sustainedAvg: Double? = sustainedSlice.isEmpty ? nil : round1(sustainedSlice.reduce(0, +) / Double(sustainedSlice.count))
        let retention: Double?
        if let c = coolAvg, let s = sustainedAvg, c > 0 {
            retention = round1((s / c) * 100.0)
        } else {
            retention = nil
        }

        let batteryDelta: Int? = if let s = batteryStartPercent, let e = batteryEndPercent { e - s } else { nil }

        let allStates = ([thermalStateStart, thermalStateEnd].compactMap { $0 }) + samples.compactMap(\.thermalState)
        let peakState = allStates.max { lhs, rhs in
            (severityOrder[lhs.uppercased()] ?? -1) < (severityOrder[rhs.uppercased()] ?? -1)
        }

        let temps = samples.compactMap(\.batteryTempC)
        let tempStart = temps.first.map(round1)
        let tempEnd = temps.last.map(round1)
        let tempPeak = temps.max().map(round1)
        let tempDelta: Double? = if let s = tempStart, let e = tempEnd { round1(e - s) } else { nil }

        let powers = samples.compactMap(\.powerWatts).filter { $0 > 0 }
        let avgPower: Double? = powers.isEmpty ? nil : round2(powers.reduce(0, +) / Double(powers.count))
        let peakPower: Double? = powers.max().map(round2)

        return EvalThermalEnergySummary(
            batteryStartPercent: batteryStartPercent,
            batteryEndPercent: batteryEndPercent,
            batteryDeltaPercent: batteryDelta,
            isCharging: isCharging,
            batteryTempStartC: tempStart,
            batteryTempPeakC: tempPeak,
            batteryTempEndC: tempEnd,
            batteryTempDeltaC: tempDelta,
            avgPowerWatts: avgPower,
            peakPowerWatts: peakPower,
            estimatedEnergyMwh: nil,
            tokensPerWh: nil,
            mwhPerThousandTokens: nil,
            thermalStateStart: thermalStateStart,
            thermalStatePeak: peakState,
            thermalStateEnd: thermalStateEnd,
            coolDecodeTokPerSec: coolAvg,
            sustainedDecodeTokPerSec: sustainedAvg,
            thermalRetentionPercent: retention,
            samples: samples
        )
    }

    private static func round1(_ value: Double) -> Double {
        guard value.isFinite else { return 0 }
        return (value * 10.0).rounded() / 10.0
    }

    private static func round2(_ value: Double) -> Double {
        guard value.isFinite else { return 0 }
        return (value * 100.0).rounded() / 100.0
    }
}

public struct EvalRunReport: Codable, Sendable, Hashable {
    public let schemaVersion: String
    public let suiteVersion: String
    public let environment: EvalEnvironmentMetadata
    public let overallScorePercent: Double
    public let passedCases: Int
    public let totalCases: Int
    public let categories: [EvalCategorySummary]
    public let speed: EvalSpeedSummary
    public let cases: [EvalCaseResult]
    public let companionBenchmarks: EvalCompanionBenchmarks?
    public let thermalEnergy: EvalThermalEnergySummary?

    public init(
        schemaVersion: String = salkEvalSchemaVersion,
        suiteVersion: String = salkEvalSuiteVersion,
        environment: EvalEnvironmentMetadata,
        overallScorePercent: Double,
        passedCases: Int,
        totalCases: Int,
        categories: [EvalCategorySummary],
        speed: EvalSpeedSummary,
        cases: [EvalCaseResult],
        companionBenchmarks: EvalCompanionBenchmarks? = nil,
        thermalEnergy: EvalThermalEnergySummary? = nil
    ) {
        self.schemaVersion = schemaVersion
        self.suiteVersion = suiteVersion
        self.environment = environment
        self.overallScorePercent = overallScorePercent
        self.passedCases = passedCases
        self.totalCases = totalCases
        self.categories = categories
        self.speed = speed
        self.cases = cases
        self.companionBenchmarks = companionBenchmarks
        self.thermalEnergy = thermalEnergy
    }
}

/// Live UI state for the in-app Quality benchmark (Eval Suite) sheet on iOS.
public enum EvalRunUiState: Sendable, Hashable {
    case idle
    case running(
        currentIndex: Int,
        totalCases: Int,
        currentTitle: String,
        currentCategory: EvalCategory,
        partialPassed: Int,
        completedCases: Int
    )
    case completed(report: EvalRunReport, jsonURL: URL?, markdownURL: URL?)
    case failed(message: String)
}
