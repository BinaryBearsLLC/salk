import Foundation

public let salkEvalSuiteVersion = "1.0.0"
public let salkEvalSchemaVersion = "1.0"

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
        osVersionLabel: String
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

    public init(
        schemaVersion: String = salkEvalSchemaVersion,
        suiteVersion: String = salkEvalSuiteVersion,
        environment: EvalEnvironmentMetadata,
        overallScorePercent: Double,
        passedCases: Int,
        totalCases: Int,
        categories: [EvalCategorySummary],
        speed: EvalSpeedSummary,
        cases: [EvalCaseResult]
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
