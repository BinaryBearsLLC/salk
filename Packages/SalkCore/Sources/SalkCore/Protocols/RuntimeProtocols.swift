import Foundation

// MARK: - Runtime Error Surface

/// Unified error surface shared across SalkCore, SalkQvacRuntime, and Salk UI.
public enum SalkRuntimeError: Error, LocalizedError, Sendable, Equatable {
    case workerNotStarted
    case modelNotInstalled(modelID: String)
    case modelLoadFailed(modelID: String, reason: String)
    case insufficientDiskSpace(requiredBytes: Int64, availableBytes: Int64)
    case insufficientMemory(reason: String)
    case checksumMismatch(modelID: String, expected: String, actual: String)
    case downloadFailed(modelID: String, reason: String)
    case downloadCancelled(modelID: String)
    case deletionFailed(modelID: String)
    case contextOverflow(usedTokens: Int, maxTokens: Int)
    case inferenceFailed(reason: String)
    case audioPermissionDenied
    case audioSessionFailed(reason: String)
    case transcriptionFailed(reason: String)
    case synthesisFailed(reason: String)
    case offlineDownloadUnavailable
    case cancelled

    /// Shown to the person as is, so it says what happened and what to do next.
    /// Technical reasons are kept for Diagnostics.
    public var errorDescription: String? {
        switch self {
        case .workerNotStarted:
            return "Salk is still waking up. Try again in a moment."
        case .modelNotInstalled(let modelID):
            return "\(Self.name(of: modelID)) isn't on this iPhone. You can download it in Models."
        case .modelLoadFailed(let modelID, let reason):
            return "\(Self.name(of: modelID)) couldn't start. Close other apps and try again. (\(reason))"
        case .insufficientDiskSpace(let requiredBytes, let availableBytes):
            return "Not enough room: this needs \(ByteFormatting.formatBytes(requiredBytes)) free, and this iPhone has \(ByteFormatting.formatBytes(availableBytes))."
        case .insufficientMemory:
            return "This iPhone doesn't have enough free memory right now. Close other apps, or choose a smaller model."
        case .checksumMismatch(let modelID, _, _):
            return "\(Self.name(of: modelID)) didn't arrive intact, so Salk won't use it. Download it again."
        case .downloadFailed(let modelID, let reason):
            return "\(Self.name(of: modelID)) didn't finish downloading. (\(reason))"
        case .downloadCancelled:
            return "Download cancelled."
        case .deletionFailed(let modelID):
            return "\(Self.name(of: modelID)) couldn't be deleted. Close Salk, open it again and retry."
        case .contextOverflow:
            return "This chat is full. Let Salk forget the oldest messages, or start a new chat."
        case .inferenceFailed(let reason):
            return "Salk had a problem while answering. (\(reason))"
        case .audioPermissionDenied:
            return "Salk can't hear you. Turn on the microphone for Salk in the Settings app."
        case .audioSessionFailed(let reason):
            return "The microphone couldn't start. (\(reason))"
        case .transcriptionFailed(let reason):
            return "Salk couldn't turn your voice into text. (\(reason))"
        case .synthesisFailed(let reason):
            return "Salk couldn't speak. (\(reason))"
        case .offlineDownloadUnavailable:
            return "You're offline. What's already on this iPhone keeps working, but downloads need a connection."
        case .cancelled:
            return "Stopped."
        }
    }

    private static func name(of modelID: String) -> String {
        ModelCatalog.model(id: modelID)?.friendlyName ?? "This model"
    }
}

// MARK: - LLM Runtime Types & Protocol

public struct LLMModelFitAssessment: Codable, Sendable, Hashable {
    public let fits: Bool
    public let recommendedContextSize: Int
    public let estimatedMemoryBytes: Int64
    public let availableMemoryBytes: Int64
    public let warningMessage: String?

    public init(
        fits: Bool,
        recommendedContextSize: Int,
        estimatedMemoryBytes: Int64,
        availableMemoryBytes: Int64,
        warningMessage: String? = nil
    ) {
        self.fits = fits
        self.recommendedContextSize = recommendedContextSize
        self.estimatedMemoryBytes = estimatedMemoryBytes
        self.availableMemoryBytes = availableMemoryBytes
        self.warningMessage = warningMessage
    }
}

public struct LLMLoadResult: Codable, Sendable, Hashable {
    public let modelID: String
    public let resolvedContextSize: Int
    public let appliedAttempt: KVCacheLoadAttempt
    public let backendDevice: String
    public let usedFallback: Bool
    public let isDiskAssistedMemory: Bool

    public init(
        modelID: String,
        resolvedContextSize: Int,
        appliedAttempt: KVCacheLoadAttempt,
        backendDevice: String,
        usedFallback: Bool,
        isDiskAssistedMemory: Bool = false
    ) {
        self.modelID = modelID
        self.resolvedContextSize = resolvedContextSize
        self.appliedAttempt = appliedAttempt
        self.backendDevice = backendDevice
        self.usedFallback = usedFallback
        self.isDiskAssistedMemory = isDiskAssistedMemory
    }
}

/// One live web search snippet returned by the strictly opt-in `web_search` tool.
public struct WebSearchResultItem: Codable, Sendable, Hashable {
    public let title: String
    public let url: String
    public let snippet: String

    public init(title: String, url: String, snippet: String) {
        self.title = title
        self.url = url
        self.snippet = snippet
    }
}

public struct WebSearchResponse: Codable, Sendable, Hashable {
    public let query: String
    public let results: [WebSearchResultItem]

    public init(query: String, results: [WebSearchResultItem] = []) {
        self.query = query
        self.results = results
    }
}

public enum WebSearchToolOutcome: Sendable, Hashable {
    case results(WebSearchResponse)
    case denied
    case offline
    case error(String)
}

public enum SaveMemoryToolOutcome: Sendable, Hashable {
    case saved(section: String, fact: String)
    case duplicate(section: String, fact: String)
    case disabled
    case error(String)
}

public protocol WebSearchRuntimeProtocol: Sendable {
    func search(query: String, maxResults: Int) async throws -> WebSearchResponse
}

public protocol KnowledgeRuntimeProtocol: Sendable {
    func listPacks() async -> [KnowledgePack]
    func listActivePacks() async -> [KnowledgePack]
    func chunksForPack(packId: String) async -> [KnowledgeChunk]
    func setPackEnabled(packId: String, enabled: Bool) async
    func deletePack(packId: String) async
    func search(query: String, packTitleFilter: String?, limit: Int) async -> KnowledgeSearchResponse
    func importText(title: String, rawText: String, sourceType: String, description: String) async throws -> KnowledgePack
    func exportPackToSalkPack(packId: String) async throws -> (filename: String, json: String)
}

public struct LLMGenerationRequest: Sendable {
    public let conversationID: UUID
    public let modelID: String
    public let messages: [ChatTurn]
    public let systemPrompt: String
    public let maxTokens: Int
    public let temperature: Double
    public let topP: Double
    public let captureThinking: Bool
    public let reasoningBudget: Int?
    public let contextSize: Int
    public let enableWebSearch: Bool
    public let webSearchHandler: (@Sendable (String) async -> WebSearchToolOutcome)?
    public let enableUserMemory: Bool
    public let saveMemoryHandler: (@Sendable (String, String) async -> SaveMemoryToolOutcome)?
    public let enableKnowledgeSearch: Bool
    public let knowledgeSearchHandler: (@Sendable (String, String?) async -> KnowledgeToolOutcome)?

    public init(
        conversationID: UUID,
        modelID: String,
        messages: [ChatTurn],
        systemPrompt: String,
        maxTokens: Int = 2048,
        temperature: Double = 0.7,
        topP: Double = 0.9,
        captureThinking: Bool = false,
        reasoningBudget: Int? = nil,
        contextSize: Int = ContextWindowPreset.standard8K.tokenCount,
        enableWebSearch: Bool = false,
        webSearchHandler: (@Sendable (String) async -> WebSearchToolOutcome)? = nil,
        enableUserMemory: Bool = false,
        saveMemoryHandler: (@Sendable (String, String) async -> SaveMemoryToolOutcome)? = nil,
        enableKnowledgeSearch: Bool = false,
        knowledgeSearchHandler: (@Sendable (String, String?) async -> KnowledgeToolOutcome)? = nil
    ) {
        self.conversationID = conversationID
        self.modelID = modelID
        self.messages = messages
        self.systemPrompt = systemPrompt
        self.maxTokens = maxTokens
        self.temperature = temperature
        self.topP = topP
        self.captureThinking = captureThinking
        self.reasoningBudget = reasoningBudget
        self.contextSize = contextSize
        self.enableWebSearch = enableWebSearch
        self.webSearchHandler = webSearchHandler
        self.enableUserMemory = enableUserMemory
        self.saveMemoryHandler = saveMemoryHandler
        self.enableKnowledgeSearch = enableKnowledgeSearch
        self.knowledgeSearchHandler = knowledgeSearchHandler
    }
}

public enum LLMStreamEvent: Sendable, Hashable {
    case thinkingDelta(String)
    case textDelta(String)
    case toolStatus(String?)
    case completed(GenerationStats)
}

public protocol LLMRuntimeProtocol: Sendable {
    func loadedChatModelID() async -> String?
    func activeKVCacheFormat() async -> String
    func backendDevice() async -> String
    func activeContextSize() async -> Int?
    func didContextFallback() async -> Bool
    func isDiskAssistedMemory() async -> Bool
    func setHardwareBackendMode(_ mode: HardwareBackendMode) async
    func assessModelFit(model: ModelDescriptor, contextSize: Int) async throws -> LLMModelFitAssessment
    func loadChatModel(_ model: ModelDescriptor, contextSize: Int, kvPolicy: KVCachePolicy) async throws -> LLMLoadResult
    func unloadChatModel() async
    func countTokens(modelID: String, messages: [ChatTurn], systemPrompt: String) async throws -> Int
    func streamCompletion(_ request: LLMGenerationRequest) async -> AsyncThrowingStream<LLMStreamEvent, Error>
    func cancelActiveGeneration() async
    func clearKVCache(conversationID: UUID) async
    func clearAllAutoKVCaches() async
}

public extension LLMRuntimeProtocol {
    func activeContextSize() async -> Int? { nil }
    func didContextFallback() async -> Bool { false }
    func isDiskAssistedMemory() async -> Bool { false }
    func setHardwareBackendMode(_ mode: HardwareBackendMode) async {}
}

// MARK: - STT Runtime Types & Protocol

public struct STTTranscriptionResult: Codable, Sendable, Hashable {
    public let text: String
    public let language: String
    public let durationMs: Double
    public let encoderUsedCoreML: Bool
    public let decoderUsedCoreML: Bool

    public init(
        text: String,
        language: String = "en",
        durationMs: Double = 0,
        encoderUsedCoreML: Bool = false,
        decoderUsedCoreML: Bool = false
    ) {
        self.text = text
        self.language = language
        self.durationMs = durationMs
        self.encoderUsedCoreML = encoderUsedCoreML
        self.decoderUsedCoreML = decoderUsedCoreML
    }
}

public enum STTStreamEvent: Sendable, Hashable {
    case speechStarted
    case partial(String)
    case speechEnded
    case final(STTTranscriptionResult)
}

public protocol STTStreamingSessionProtocol: Sendable {
    var events: AsyncThrowingStream<STTStreamEvent, Error> { get }
    func sendAudioChunk(_ pcm16kMonoInt16: Data) async throws
    func finishAudio() async throws
    func cancel() async
}

public protocol STTRuntimeProtocol: Sendable {
    func loadedSTTModelID() async -> String?
    func lastCoreMLDiagnostics() async -> (encoder: Bool?, decoder: Bool?)
    func loadSTTModel(_ model: ModelDescriptor) async throws
    func unloadSTTModel() async
    func transcribe(pcm16kMonoInt16: Data, language: String) async throws -> STTTranscriptionResult
    func transcribeAudioFile(at url: URL, language: String) async throws -> STTTranscriptionResult
    func startStreamingSession(language: String, endOfTurnSilenceMs: Int) async throws -> any STTStreamingSessionProtocol
}

// MARK: - TTS Runtime Types & Protocol

public struct TTSAudioChunk: Sendable, Hashable {
    /// Normalized mono Float32 PCM audio samples in `[-1.0, 1.0]`.
    public let samples: [Float]
    public let sampleRate: Int
    public let channels: Int
    public let isFinal: Bool

    public init(
        samples: [Float],
        sampleRate: Int = 24_000,
        channels: Int = 1,
        isFinal: Bool = false
    ) {
        self.samples = samples
        self.sampleRate = max(8_000, sampleRate)
        self.channels = max(1, channels)
        self.isFinal = isFinal
    }

    public init(
        doubleSamples: [Double],
        sampleRate: Int = 24_000,
        channels: Int = 1,
        isFinal: Bool = false
    ) {
        self.samples = doubleSamples.map { Float(max(-1.0, min(1.0, $0))) }
        self.sampleRate = max(8_000, sampleRate)
        self.channels = max(1, channels)
        self.isFinal = isFinal
    }

    public init(
        pcmInt16Data: Data,
        sampleRate: Int = 24_000,
        channels: Int = 1,
        isFinal: Bool = false
    ) {
        let count = pcmInt16Data.count / MemoryLayout<Int16>.size
        var floats: [Float] = []
        floats.reserveCapacity(count)
        pcmInt16Data.withUnsafeBytes { rawBuffer in
            let int16Buffer = rawBuffer.bindMemory(to: Int16.self)
            for i in 0..<count {
                let sample = Int16(littleEndian: int16Buffer[i])
                floats.append(Float(sample) / 32768.0)
            }
        }
        self.samples = floats
        self.sampleRate = max(8_000, sampleRate)
        self.channels = max(1, channels)
        self.isFinal = isFinal
    }

    public var durationSeconds: TimeInterval {
        guard sampleRate > 0, channels > 0 else { return 0 }
        return Double(samples.count) / Double(sampleRate * channels)
    }
}

public protocol TTSStreamingSessionProtocol: Sendable {
    var audioChunks: AsyncThrowingStream<TTSAudioChunk, Error> { get }
    func writeText(_ delta: String) async throws
    func finishText() async throws
    func cancel() async
}

public protocol TTSRuntimeProtocol: Sendable {
    func loadedTTSModelID() async -> String?
    func loadTTSModel(_ model: ModelDescriptor, voice: SupertonicVoice) async throws
    func unloadTTSModel() async
    func synthesize(text: String, voice: SupertonicVoice, speed: Double) async throws -> TTSAudioChunk
    func startStreamingSession(
        voice: SupertonicVoice,
        speed: Double,
        accumulateSentences: Bool
    ) async throws -> any TTSStreamingSessionProtocol
}

// MARK: - Model Download & Storage Runtime Types & Protocol

public struct ModelDownloadProgress: Codable, Sendable, Hashable {
    public let modelID: String
    public let bytesDownloaded: Int64
    public let totalBytes: Int64
    public let fractionCompleted: Double
    public let bytesPerSecond: Double
    public let isVerifying: Bool

    public init(
        modelID: String,
        bytesDownloaded: Int64,
        totalBytes: Int64,
        fractionCompleted: Double? = nil,
        bytesPerSecond: Double = 0,
        isVerifying: Bool = false
    ) {
        self.modelID = modelID
        self.bytesDownloaded = max(0, bytesDownloaded)
        self.totalBytes = max(0, totalBytes)
        if let fractionCompleted {
            self.fractionCompleted = min(1.0, max(0.0, fractionCompleted))
        } else if totalBytes > 0 {
            self.fractionCompleted = min(1.0, max(0.0, Double(bytesDownloaded) / Double(totalBytes)))
        } else {
            self.fractionCompleted = 0
        }
        self.bytesPerSecond = max(0, bytesPerSecond)
        self.isVerifying = isVerifying
    }
}

public struct InstalledModelRecord: Codable, Sendable, Hashable, Identifiable {
    public var id: String { modelID }
    public let modelID: String
    public let localPath: String?
    public let installedSizeBytes: Int64
    public let sha256Verified: Bool
    public let installedAt: Date
    /// Size of each downloaded file, by path inside the engine's folder.
    public let files: [String: Int64]?

    public init(
        modelID: String,
        localPath: String? = nil,
        installedSizeBytes: Int64,
        sha256Verified: Bool,
        installedAt: Date = Date(),
        files: [String: Int64]? = nil
    ) {
        self.modelID = modelID
        self.localPath = localPath
        self.installedSizeBytes = max(0, installedSizeBytes)
        self.sha256Verified = sha256Verified
        self.installedAt = installedAt
        self.files = files
    }
}

/// The list of downloaded models, kept on disk next to them and read again after every app update.
public struct InstalledModelManifest: Codable, Sendable, Hashable {
    public var version: Int
    public var records: [String: InstalledModelRecord]

    public init(version: Int = 1, records: [String: InstalledModelRecord] = [:]) {
        self.version = version
        self.records = records
    }

    /// Reads each model on its own: one entry this version can't understand
    /// must never make the app forget gigabytes of other downloads.
    public init(from decoder: Decoder) throws {
        struct Entry: Decodable {
            let record: InstalledModelRecord?
            init(from decoder: Decoder) { record = try? InstalledModelRecord(from: decoder) }
        }
        let values = try decoder.container(keyedBy: CodingKeys.self)
        version = (try? values.decode(Int.self, forKey: .version)) ?? 1
        records = try values.decode([String: Entry].self, forKey: .records).compactMapValues(\.record)
    }
}

public struct StorageSummary: Codable, Sendable, Hashable {
    public let modelsBytes: Int64
    public let kvCacheBytes: Int64
    public let freeDiskBytes: Int64
    public let perModelBytes: [String: Int64]

    public init(
        modelsBytes: Int64 = 0,
        kvCacheBytes: Int64 = 0,
        freeDiskBytes: Int64 = 0,
        perModelBytes: [String: Int64] = [:]
    ) {
        self.modelsBytes = max(0, modelsBytes)
        self.kvCacheBytes = max(0, kvCacheBytes)
        self.freeDiskBytes = max(0, freeDiskBytes)
        self.perModelBytes = perModelBytes
    }

    public var totalUsedBytes: Int64 {
        modelsBytes + kvCacheBytes
    }
}

public protocol ModelDownloadRuntimeProtocol: Sendable {
    func installedModels() async -> [String: InstalledModelRecord]
    func isInstalled(modelID: String) async -> Bool
    func download(_ model: ModelDescriptor) async -> AsyncThrowingStream<ModelDownloadProgress, Error>
    func pauseDownload(modelID: String) async
    func cancelDownload(modelID: String, clearPartialData: Bool) async
    func deleteModel(_ model: ModelDescriptor) async throws
    func clearCaches() async throws
    func storageSummary() async -> StorageSummary
}

// MARK: - Audio Pipeline Types & Protocol

public struct AudioCaptureChunk: Sendable, Hashable {
    public let pcm16kMonoInt16: Data
    public let rmsLevel: Float
    public let timestamp: TimeInterval

    public init(
        pcm16kMonoInt16: Data,
        rmsLevel: Float,
        timestamp: TimeInterval = 0
    ) {
        self.pcm16kMonoInt16 = pcm16kMonoInt16
        self.rmsLevel = min(1.0, max(0.0, rmsLevel))
        self.timestamp = timestamp
    }
}

public protocol AudioPipelineProtocol: Sendable {
    func requestMicrophonePermission() async -> Bool
    func startCapture() async throws -> AsyncThrowingStream<AudioCaptureChunk, Error>
    func stopCapture() async
    func enqueuePlayback(_ chunk: TTSAudioChunk) async throws
    func waitForPlaybackCompletion() async
    func stopPlaybackImmediately() async
    func setSpeakerMuted(_ muted: Bool) async
    func isSpeakerMuted() async -> Bool
    func deactivateSession() async
}

// MARK: - Runtime Lifecycle Protocol

public protocol RuntimeLifecycleProtocol: Sendable {
    func startIfNeeded() async throws
    func pauseForBackground() async
    func resumeFromBackground() async
    func shutdown() async
    func diagnostics() async -> RuntimeDiagnostics
    func handleMemoryPressure(level: MemoryPressureLevel) async -> [MemoryRecoveryAction]
}

// MARK: - Deterministic Mock Runtime for Tests & SwiftUI Previews

/// Lightweight streaming STT session backed by deterministic mock events.
public struct MockSTTStreamingSession: STTStreamingSessionProtocol, Sendable {
    public let events: AsyncThrowingStream<STTStreamEvent, Error>
    private let continuation: AsyncThrowingStream<STTStreamEvent, Error>.Continuation
    private let transcript: String
    private let encoderCoreML: Bool

    public init(transcript: String, encoderCoreML: Bool = true) {
        self.transcript = transcript
        self.encoderCoreML = encoderCoreML
        let (stream, continuation) = AsyncThrowingStream.makeStream(of: STTStreamEvent.self, throwing: Error.self)
        self.events = stream
        self.continuation = continuation
    }

    public func sendAudioChunk(_ pcm16kMonoInt16: Data) async throws {
        if !pcm16kMonoInt16.isEmpty {
            continuation.yield(.speechStarted)
            let words = transcript.split(separator: " ")
            if let first = words.first {
                continuation.yield(.partial(String(first)))
            }
        }
    }

    public func finishAudio() async throws {
        continuation.yield(.speechEnded)
        continuation.yield(
            .final(
                STTTranscriptionResult(
                    text: transcript,
                    language: "en",
                    durationMs: 140,
                    encoderUsedCoreML: encoderCoreML,
                    decoderUsedCoreML: false
                )
            )
        )
        continuation.finish()
    }

    public func cancel() async {
        continuation.finish()
    }
}

/// Lightweight streaming TTS session emitting deterministic PCM chunks on text deltas.
public struct MockTTSStreamingSession: TTSStreamingSessionProtocol, Sendable {
    public let audioChunks: AsyncThrowingStream<TTSAudioChunk, Error>
    private let continuation: AsyncThrowingStream<TTSAudioChunk, Error>.Continuation

    public init() {
        let (stream, continuation) = AsyncThrowingStream.makeStream(of: TTSAudioChunk.self, throwing: Error.self)
        self.audioChunks = stream
        self.continuation = continuation
    }

    public func writeText(_ delta: String) async throws {
        guard !delta.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        let sampleCount = 1200
        let samples = (0..<sampleCount).map { idx in
            Float(Foundation.sin(Double(idx) * 0.08)) * 0.15
        }
        continuation.yield(TTSAudioChunk(samples: samples, sampleRate: 24_000, channels: 1, isFinal: false))
    }

    public func finishText() async throws {
        continuation.yield(TTSAudioChunk(samples: [], sampleRate: 24_000, channels: 1, isFinal: true))
        continuation.finish()
    }

    public func cancel() async {
        continuation.finish()
    }
}

/// Full-featured deterministic mock conforming to all six Salk runtime protocols.
/// Ideal for SwiftUI Previews and fast unit/integration tests with zero native model weights.
public actor MockSalkRuntime:
    LLMRuntimeProtocol,
    STTRuntimeProtocol,
    TTSRuntimeProtocol,
    ModelDownloadRuntimeProtocol,
    AudioPipelineProtocol,
    RuntimeLifecycleProtocol
{
    public var scriptedReplyTokens: [String]
    public var scriptedThinkingTokens: [String]
    public var scriptedTranscript: String
    public var tokenDelayNanoseconds: UInt64
    public var downloadStepDelayNanoseconds: UInt64
    public var downloadSteps: Int
    /// How long the pretend speaker takes to finish what it was given.
    public var playbackNanoseconds: UInt64
    public var simulatedFreeDiskBytes: Int64
    public var simulatedPhysicalMemoryBytes: UInt64
    public var simulatedAvailableMemoryBytes: UInt64
    public var simulatedKVCacheBytes: Int64
    public var simulatedMicrophoneGranted: Bool
    public var simulateTurboQuantFallback: Bool
    public var simulatedFailureError: SalkRuntimeError?

    public private(set) var workerRunning = false
    public private(set) var workerPaused = false
    public private(set) var currentChatModelID: String?
    public private(set) var currentSTTModelID: String?
    public private(set) var currentTTSModelID: String?
    public private(set) var currentKVFormat: String = "Not Loaded"
    public private(set) var currentBackendDevice: String = "Metal (Mock)"
    public private(set) var speakerMuted = false
    public private(set) var generationCancelledCount = 0
    public private(set) var completionRequests: [LLMGenerationRequest] = []
    public private(set) var clearedConversationKVCaches: [UUID] = []
    public private(set) var autoKVCacheClearCount = 0
    public private(set) var playbackChunksReceived = 0
    public private(set) var playbackStopCount = 0
    public private(set) var sessionDeactivatedCount = 0
    public private(set) var pausedDownloadIDs: Set<String> = []
    public private(set) var cancelledDownloadIDs: Set<String> = []

    private var installed: [String: InstalledModelRecord]
    private var partialDownloadedBytes: [String: Int64] = [:]
    private var activeGenerationCancelled = false
    private var activeCaptureContinuation: AsyncThrowingStream<AudioCaptureChunk, Error>.Continuation?
    private var lastTokensPerSecond: Double?
    private var lastPromptTokens: Int?
    private var lastCachedTokens: Int?
    private var lastSTTCoreMLEncoder: Bool?
    private var lastSTTCoreMLDecoder: Bool?
    private var memoryPressureLevel: MemoryPressureLevel = .nominal

    public init(
        preinstalledModels: [ModelDescriptor] = [],
        scriptedReplyTokens: [String] = [
            "Hello from ", "**Salk**! ", "Everything runs ", "100% locally ", "on your device."
        ],
        scriptedThinkingTokens: [String] = [
            "Checking local context... ", "Formulating a concise offline answer."
        ],
        scriptedTranscript: String = "Explain how Jonas Salk made the polio vaccine free for everyone.",
        tokenDelayNanoseconds: UInt64 = 5_000_000,
        downloadStepDelayNanoseconds: UInt64 = 10_000_000,
        downloadSteps: Int = 5,
        playbackNanoseconds: UInt64 = 0,
        simulatedFreeDiskBytes: Int64 = 32_000_000_000,
        simulatedPhysicalMemoryBytes: UInt64 = 8_589_934_592,
        simulatedAvailableMemoryBytes: UInt64 = 5_400_000_000,
        simulatedKVCacheBytes: Int64 = 48_000_000,
        simulatedMicrophoneGranted: Bool = true,
        simulateTurboQuantFallback: Bool = true
    ) {
        self.scriptedReplyTokens = scriptedReplyTokens
        self.scriptedThinkingTokens = scriptedThinkingTokens
        self.scriptedTranscript = scriptedTranscript
        self.tokenDelayNanoseconds = tokenDelayNanoseconds
        self.downloadStepDelayNanoseconds = downloadStepDelayNanoseconds
        self.downloadSteps = max(1, downloadSteps)
        self.playbackNanoseconds = playbackNanoseconds
        self.simulatedFreeDiskBytes = simulatedFreeDiskBytes
        self.simulatedPhysicalMemoryBytes = simulatedPhysicalMemoryBytes
        self.simulatedAvailableMemoryBytes = simulatedAvailableMemoryBytes
        self.simulatedKVCacheBytes = simulatedKVCacheBytes
        self.simulatedMicrophoneGranted = simulatedMicrophoneGranted
        self.simulateTurboQuantFallback = simulateTurboQuantFallback

        var initialRecords: [String: InstalledModelRecord] = [:]
        for model in preinstalledModels {
            initialRecords[model.id] = InstalledModelRecord(
                modelID: model.id,
                localPath: "/mock/models/\(model.modelId)",
                installedSizeBytes: model.downloadSize,
                sha256Verified: true
            )
        }
        self.installed = initialRecords
    }

    // MARK: - Test Configuration Helpers

    public func setScriptedReply(_ tokens: [String]) {
        scriptedReplyTokens = tokens
    }

    public func setScriptedThinking(_ tokens: [String]) {
        scriptedThinkingTokens = tokens
    }

    public func setScriptedTranscript(_ transcript: String) {
        scriptedTranscript = transcript
    }

    public func setSimulatedFailure(_ error: SalkRuntimeError?) {
        simulatedFailureError = error
    }

    public func setSimulatedFreeDiskBytes(_ bytes: Int64) {
        simulatedFreeDiskBytes = bytes
    }

    public func installModelImmediately(_ model: ModelDescriptor, verified: Bool = true) {
        installed[model.id] = InstalledModelRecord(
            modelID: model.id,
            localPath: "/mock/models/\(model.modelId)",
            installedSizeBytes: model.downloadSize,
            sha256Verified: verified
        )
    }

    // MARK: - RuntimeLifecycleProtocol

    public func startIfNeeded() async throws {
        if let err = simulatedFailureError { throw err }
        workerRunning = true
        workerPaused = false
    }

    public func pauseForBackground() async {
        workerPaused = true
        await cancelActiveGeneration()
        await stopCapture()
        await stopPlaybackImmediately()
        await deactivateSession()
    }

    public func resumeFromBackground() async {
        if workerRunning {
            workerPaused = false
        }
    }

    public func shutdown() async {
        workerRunning = false
        workerPaused = false
        currentChatModelID = nil
        currentSTTModelID = nil
        currentTTSModelID = nil
        currentKVFormat = "Not Loaded"
    }

    public func diagnostics() async -> RuntimeDiagnostics {
        let profile = MemoryBudgetGuard.evaluateDeviceMemory(
            physicalMemoryBytes: simulatedPhysicalMemoryBytes,
            availableMemoryBytes: simulatedAvailableMemoryBytes,
            freeDiskSpaceBytes: simulatedFreeDiskBytes
        )
        let modelBytes = installed.values.reduce(Int64(0)) { $0 + $1.installedSizeBytes }
        let hasChatModel = ModelCatalog.chatModels.contains { installed[$0.id] != nil }

        return RuntimeDiagnostics(
            workerRunning: workerRunning,
            workerPaused: workerPaused,
            activeChatModelID: currentChatModelID,
            activeSTTModelID: currentSTTModelID,
            activeTTSModelID: currentTTSModelID,
            llmBackendDevice: currentChatModelID == nil ? "Not Loaded" : currentBackendDevice,
            activeKVCacheFormat: currentKVFormat,
            sttEncoderUsedCoreML: lastSTTCoreMLEncoder,
            sttDecoderUsedCoreML: lastSTTCoreMLDecoder,
            lastTokensPerSecond: lastTokensPerSecond,
            lastPromptTokens: lastPromptTokens,
            lastCachedTokens: lastCachedTokens,
            memoryProfile: profile,
            memoryPressureLevel: memoryPressureLevel,
            totalModelStorageBytes: modelBytes,
            totalCacheStorageBytes: simulatedKVCacheBytes,
            offlineCapable: hasChatModel,
            zeroCloudVerified: true
        )
    }

    public func handleMemoryPressure(level: MemoryPressureLevel) async -> [MemoryRecoveryAction] {
        memoryPressureLevel = level
        let actions = MemoryBudgetGuard.recoveryActions(
            for: level,
            hasLoadedVoiceModels: currentSTTModelID != nil || currentTTSModelID != nil,
            hasLoadedLLM: currentChatModelID != nil,
            availableMemoryBytes: simulatedAvailableMemoryBytes
        )

        for action in actions {
            switch action {
            case .unloadIdleVoice:
                await unloadSTTModel()
                await unloadTTSModel()
            case .clearAutoCaches:
                await clearAllAutoKVCaches()
            case .unloadLLM:
                await unloadChatModel()
            }
        }
        return actions
    }

    // MARK: - LLMRuntimeProtocol

    public func loadedChatModelID() async -> String? {
        currentChatModelID
    }

    public func activeKVCacheFormat() async -> String {
        currentKVFormat
    }

    public func backendDevice() async -> String {
        currentChatModelID == nil ? "Not Loaded" : currentBackendDevice
    }

    public func assessModelFit(model: ModelDescriptor, contextSize: Int) async throws -> LLMModelFitAssessment {
        if let err = simulatedFailureError { throw err }
        let fits = UInt64(model.estimatedActiveRAMBytes) <= simulatedAvailableMemoryBytes
        let safeCtx = ContextWindowPreset.maximumSafe(forPhysicalMemoryBytes: simulatedPhysicalMemoryBytes).tokenCount
        return LLMModelFitAssessment(
            fits: fits,
            recommendedContextSize: min(contextSize, safeCtx),
            estimatedMemoryBytes: model.estimatedActiveRAMBytes,
            availableMemoryBytes: Int64(min(simulatedAvailableMemoryBytes, UInt64(Int64.max))),
            warningMessage: fits ? nil : "Consider switching to Qwen 3.5 2B or a 4K context window."
        )
    }

    public func loadChatModel(
        _ model: ModelDescriptor,
        contextSize: Int,
        kvPolicy: KVCachePolicy
    ) async throws -> LLMLoadResult {
        if let err = simulatedFailureError { throw err }
        guard installed[model.id] != nil else {
            throw SalkRuntimeError.modelNotInstalled(modelID: model.id)
        }
        workerRunning = true
        let tight = MemoryBudgetGuard.isTightMemory(availableMemoryBytes: simulatedAvailableMemoryBytes)
        let attempts = kvPolicy.loadAttempts(tightMemory: tight)
        let chosen: KVCacheLoadAttempt
        let usedFallback: Bool

        if simulateTurboQuantFallback,
           let first = attempts.first,
           first.isTurboQuant,
           attempts.count > 1
        {
            chosen = attempts[1]
            usedFallback = true
        } else {
            chosen = attempts.first ?? .q8MetalFA
            usedFallback = false
        }

        currentChatModelID = model.id
        currentKVFormat = chosen.displayLabel
        return LLMLoadResult(
            modelID: model.id,
            resolvedContextSize: contextSize,
            appliedAttempt: chosen,
            backendDevice: currentBackendDevice,
            usedFallback: usedFallback
        )
    }

    public func unloadChatModel() async {
        currentChatModelID = nil
        currentKVFormat = "Not Loaded"
    }

    public func countTokens(modelID: String, messages: [ChatTurn], systemPrompt: String) async throws -> Int {
        if let err = simulatedFailureError { throw err }
        return MemoryBudgetGuard.estimateTokens(for: messages, systemPrompt: systemPrompt)
    }

    public func streamCompletion(_ request: LLMGenerationRequest) async -> AsyncThrowingStream<LLMStreamEvent, Error> {
        activeGenerationCancelled = false
        completionRequests.append(request)
        let tokens = scriptedReplyTokens
        let thinking = scriptedThinkingTokens
        let delay = tokenDelayNanoseconds
        let failure = simulatedFailureError
        let kvFormat = currentKVFormat
        let device = currentBackendDevice
        let promptTokens = MemoryBudgetGuard.estimateTokens(for: request.messages, systemPrompt: request.systemPrompt)

        return AsyncThrowingStream { continuation in
            let task = Task {
                if let failure {
                    continuation.finish(throwing: failure)
                    return
                }
                guard await self.loadedChatModelID() != nil else {
                    continuation.finish(throwing: SalkRuntimeError.modelNotInstalled(modelID: request.modelID))
                    return
                }

                if request.captureThinking {
                    for chunk in thinking {
                        if Task.isCancelled || self.isActiveGenerationCancelled() {
                            continuation.finish()
                            return
                        }
                        if delay > 0 { try? await Task.sleep(nanoseconds: delay) }
                        continuation.yield(.thinkingDelta(chunk))
                    }
                }

                var generatedCount = 0
                for chunk in tokens {
                    if Task.isCancelled || self.isActiveGenerationCancelled() {
                        continuation.finish()
                        return
                    }
                    if delay > 0 { try? await Task.sleep(nanoseconds: delay) }
                    generatedCount += max(1, MemoryBudgetGuard.estimateTokens(for: chunk))
                    continuation.yield(.textDelta(chunk))
                }

                let stats = GenerationStats(
                    promptTokens: promptTokens,
                    completionTokens: generatedCount,
                    cachedTokens: max(0, promptTokens / 2),
                    tokensPerSecond: 34.5,
                    promptEvalTokensPerSecond: 145.0,
                    timeToFirstTokenMs: 110.0,
                    totalDurationMs: 650.0,
                    backendDevice: device,
                    activeKVFormat: kvFormat
                )
                self.recordGenerationStats(stats)
                continuation.yield(.completed(stats))
                continuation.finish()
            }

            continuation.onTermination = { _ in
                task.cancel()
            }
        }
    }

    private func isActiveGenerationCancelled() -> Bool {
        activeGenerationCancelled
    }

    private func recordGenerationStats(_ stats: GenerationStats) {
        lastTokensPerSecond = stats.tokensPerSecond
        lastPromptTokens = stats.promptTokens
        lastCachedTokens = stats.cachedTokens
    }

    public func cancelActiveGeneration() async {
        activeGenerationCancelled = true
        generationCancelledCount += 1
    }

    public func clearKVCache(conversationID: UUID) async {
        clearedConversationKVCaches.append(conversationID)
    }

    public func clearAllAutoKVCaches() async {
        autoKVCacheClearCount += 1
        simulatedKVCacheBytes = 0
    }

    // MARK: - STTRuntimeProtocol

    public func loadedSTTModelID() async -> String? {
        currentSTTModelID
    }

    public func lastCoreMLDiagnostics() async -> (encoder: Bool?, decoder: Bool?) {
        (lastSTTCoreMLEncoder, lastSTTCoreMLDecoder)
    }

    public func loadSTTModel(_ model: ModelDescriptor) async throws {
        if let err = simulatedFailureError { throw err }
        guard installed[model.id] != nil else {
            throw SalkRuntimeError.modelNotInstalled(modelID: model.id)
        }
        workerRunning = true
        currentSTTModelID = model.id
        lastSTTCoreMLEncoder = model.supportsCoreMLANE
        lastSTTCoreMLDecoder = false
    }

    public func unloadSTTModel() async {
        currentSTTModelID = nil
    }

    public func transcribe(pcm16kMonoInt16: Data, language: String) async throws -> STTTranscriptionResult {
        if let err = simulatedFailureError { throw err }
        let encoderANE = lastSTTCoreMLEncoder ?? true
        return STTTranscriptionResult(
            text: scriptedTranscript,
            language: language,
            durationMs: 165,
            encoderUsedCoreML: encoderANE,
            decoderUsedCoreML: false
        )
    }

    public func transcribeAudioFile(at url: URL, language: String) async throws -> STTTranscriptionResult {
        try await transcribe(pcm16kMonoInt16: Data([0, 1]), language: language)
    }

    public func startStreamingSession(
        language: String,
        endOfTurnSilenceMs: Int
    ) async throws -> any STTStreamingSessionProtocol {
        if let err = simulatedFailureError { throw err }
        return MockSTTStreamingSession(
            transcript: scriptedTranscript,
            encoderCoreML: lastSTTCoreMLEncoder ?? true
        )
    }

    // MARK: - TTSRuntimeProtocol

    public func loadedTTSModelID() async -> String? {
        currentTTSModelID
    }

    public func loadTTSModel(_ model: ModelDescriptor, voice: SupertonicVoice) async throws {
        if let err = simulatedFailureError { throw err }
        guard installed[model.id] != nil else {
            throw SalkRuntimeError.modelNotInstalled(modelID: model.id)
        }
        workerRunning = true
        currentTTSModelID = model.id
    }

    public func unloadTTSModel() async {
        currentTTSModelID = nil
    }

    public func synthesize(text: String, voice: SupertonicVoice, speed: Double) async throws -> TTSAudioChunk {
        if let err = simulatedFailureError { throw err }
        let sampleCount = max(480, min(24_000, text.count * 120))
        let samples = (0..<sampleCount).map { idx in
            Float(Foundation.sin(Double(idx) * 0.06)) * 0.15
        }
        return TTSAudioChunk(samples: samples, sampleRate: 24_000, channels: 1, isFinal: true)
    }

    public func startStreamingSession(
        voice: SupertonicVoice,
        speed: Double,
        accumulateSentences: Bool
    ) async throws -> any TTSStreamingSessionProtocol {
        if let err = simulatedFailureError { throw err }
        return MockTTSStreamingSession()
    }

    // MARK: - ModelDownloadRuntimeProtocol

    public func installedModels() async -> [String: InstalledModelRecord] {
        installed
    }

    public func isInstalled(modelID: String) async -> Bool {
        installed[modelID] != nil
    }

    public func download(_ model: ModelDescriptor) async -> AsyncThrowingStream<ModelDownloadProgress, Error> {
        pausedDownloadIDs.remove(model.id)
        cancelledDownloadIDs.remove(model.id)
        let steps = downloadSteps
        let stepDelay = downloadStepDelayNanoseconds
        let startBytes = partialDownloadedBytes[model.id] ?? 0
        let freeDisk = simulatedFreeDiskBytes
        let failure = simulatedFailureError

        return AsyncThrowingStream { continuation in
            let task = Task {
                if let failure {
                    continuation.finish(throwing: failure)
                    return
                }
                let diskCheck = MemoryBudgetGuard.assessDiskSpace(for: model, availableFreeBytes: freeDisk)
                if !diskCheck.hasSufficientSpace {
                    continuation.finish(
                        throwing: SalkRuntimeError.insufficientDiskSpace(
                            requiredBytes: diskCheck.requiredFreeBytes,
                            availableBytes: diskCheck.availableFreeBytes
                        )
                    )
                    return
                }

                let remaining = max(0, model.downloadSize - startBytes)
                for step in 1...steps {
                    if Task.isCancelled || self.isDownloadPausedOrCancelled(modelID: model.id) {
                        continuation.finish()
                        return
                    }
                    if stepDelay > 0 { try? await Task.sleep(nanoseconds: stepDelay) }
                    let downloaded = min(model.downloadSize, startBytes + (remaining * Int64(step)) / Int64(steps))
                    self.recordPartialDownload(modelID: model.id, bytes: downloaded)
                    continuation.yield(
                        ModelDownloadProgress(
                            modelID: model.id,
                            bytesDownloaded: downloaded,
                            totalBytes: model.downloadSize,
                            bytesPerSecond: 45_000_000,
                            isVerifying: step == steps
                        )
                    )
                }

                self.finishMockDownload(model: model)
                continuation.finish()
            }

            continuation.onTermination = { _ in
                task.cancel()
            }
        }
    }

    private func isDownloadPausedOrCancelled(modelID: String) -> Bool {
        pausedDownloadIDs.contains(modelID) || cancelledDownloadIDs.contains(modelID)
    }

    private func recordPartialDownload(modelID: String, bytes: Int64) {
        partialDownloadedBytes[modelID] = bytes
    }

    private func finishMockDownload(model: ModelDescriptor) {
        partialDownloadedBytes.removeValue(forKey: model.id)
        installed[model.id] = InstalledModelRecord(
            modelID: model.id,
            localPath: "/mock/models/\(model.modelId)",
            installedSizeBytes: model.downloadSize,
            sha256Verified: true
        )
    }

    public func pauseDownload(modelID: String) async {
        pausedDownloadIDs.insert(modelID)
    }

    public func cancelDownload(modelID: String, clearPartialData: Bool) async {
        cancelledDownloadIDs.insert(modelID)
        if clearPartialData {
            partialDownloadedBytes.removeValue(forKey: modelID)
        }
    }

    public func deleteModel(_ model: ModelDescriptor) async throws {
        if let err = simulatedFailureError { throw err }
        installed.removeValue(forKey: model.id)
        partialDownloadedBytes.removeValue(forKey: model.id)
        if currentChatModelID == model.id { currentChatModelID = nil }
        if currentSTTModelID == model.id { currentSTTModelID = nil }
        if currentTTSModelID == model.id { currentTTSModelID = nil }
    }

    public func clearCaches() async throws {
        if let err = simulatedFailureError { throw err }
        await clearAllAutoKVCaches()
    }

    public func storageSummary() async -> StorageSummary {
        var perModel: [String: Int64] = [:]
        var totalModels: Int64 = 0
        for (id, record) in installed {
            perModel[id] = record.installedSizeBytes
            totalModels += record.installedSizeBytes
        }
        return StorageSummary(
            modelsBytes: totalModels,
            kvCacheBytes: simulatedKVCacheBytes,
            freeDiskBytes: simulatedFreeDiskBytes,
            perModelBytes: perModel
        )
    }

    // MARK: - AudioPipelineProtocol

    public func requestMicrophonePermission() async -> Bool {
        simulatedMicrophoneGranted
    }

    public func startCapture() async throws -> AsyncThrowingStream<AudioCaptureChunk, Error> {
        if let err = simulatedFailureError { throw err }
        guard simulatedMicrophoneGranted else {
            throw SalkRuntimeError.audioPermissionDenied
        }
        let (stream, continuation) = AsyncThrowingStream.makeStream(of: AudioCaptureChunk.self, throwing: Error.self)
        activeCaptureContinuation = continuation
        continuation.yield(AudioCaptureChunk(pcm16kMonoInt16: Data(repeating: 0, count: 640), rmsLevel: 0.25, timestamp: 0))
        return stream
    }

    public func stopCapture() async {
        activeCaptureContinuation?.finish()
        activeCaptureContinuation = nil
    }

    public func enqueuePlayback(_ chunk: TTSAudioChunk) async throws {
        if let err = simulatedFailureError { throw err }
        playbackChunksReceived += 1
    }

    public func waitForPlaybackCompletion() async {
        if playbackNanoseconds > 0 { try? await Task.sleep(nanoseconds: playbackNanoseconds) }
    }

    public func stopPlaybackImmediately() async {
        playbackStopCount += 1
    }

    public func setSpeakerMuted(_ muted: Bool) async {
        speakerMuted = muted
    }

    public func isSpeakerMuted() async -> Bool {
        speakerMuted
    }

    public func deactivateSession() async {
        sessionDeactivatedCount += 1
    }
}
