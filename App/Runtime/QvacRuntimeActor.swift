import Foundation
import QvacBareKit
import QvacSDK
import SalkCore

/// Actor owning Salk's single in-process QVAC BareKit worklet (`QvacWorkerAll`).
///
/// All inference, downloads, cache operations, and lifecycle transitions share this
/// single `QvacClient` instance to keep memory overhead minimal on 8 GB+ iPhones and
/// guarantee 100% local execution with zero cloud inference or external tracking.
public actor QvacRuntimeActor {
    public let homeDirectory: URL
    public let checkpointDirectory: URL

    private var client: QvacClient?
    private var startupTask: Task<QvacClient, Error>?
    private var paused = false
    private var lastErrorMessage: String?

    public init(
        homeDirectory: URL? = nil,
        checkpointDirectory: URL? = nil
    ) {
        let resolvedHome: URL
        if let homeDirectory {
            resolvedHome = homeDirectory
        } else if let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first {
            resolvedHome = appSupport.appendingPathComponent("qvac", isDirectory: true)
        } else {
            resolvedHome = QvacClient.defaultHomeDirectory
        }

        let resolvedCheckpoints: URL
        if let checkpointDirectory {
            resolvedCheckpoints = checkpointDirectory
        } else if let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first {
            resolvedCheckpoints = caches.appendingPathComponent("qvac-checkpoints", isDirectory: true)
        } else {
            resolvedCheckpoints = resolvedHome.appendingPathComponent("checkpoints", isDirectory: true)
        }

        self.homeDirectory = resolvedHome
        self.checkpointDirectory = resolvedCheckpoints
    }

    // MARK: - Worker Lifecycle

    /// Starts the in-process QVAC `.allInOne` worker if it is not already running.
    /// Concurrent callers coalesce onto the same startup task.
    public func startIfNeeded() async throws {
        _ = try await ensureClient()
    }

    /// Returns the active `QvacClient`, launching the BareKit worklet lazily if needed
    /// and resuming it automatically if previously paused for backgrounding.
    public func ensureClient() async throws -> QvacClient {
        if let existing = client {
            if paused {
                await resume()
            }
            return existing
        }

        if let pending = startupTask {
            return try await pending.value
        }

        let homeDir = homeDirectory
        let checkpointDir = checkpointDirectory

        let task = Task<QvacClient, Error> {
            try FileManager.default.createDirectory(at: homeDir, withIntermediateDirectories: true)
            try FileManager.default.createDirectory(at: checkpointDir, withIntermediateDirectories: true)
            return try await QvacClient.start(
                profile: .allInOne,
                homeDirectory: homeDir
            )
        }
        startupTask = task

        do {
            let startedClient = try await task.value
            client = startedClient
            startupTask = nil
            paused = false
            lastErrorMessage = nil
            return startedClient
        } catch {
            startupTask = nil
            let mapped = QvacErrorMapper.map(error, context: .workerStartup)
            lastErrorMessage = mapped.localizedDescription
            throw mapped
        }
    }

    /// Returns the live client only if already started, without launching the worklet.
    public func currentClientIfRunning() -> QvacClient? {
        client
    }

    public func isRunning() -> Bool {
        client != nil
    }

    public func isPaused() -> Bool {
        paused
    }

    public func recentErrorMessage() -> String? {
        lastErrorMessage
    }

    public func recordError(_ message: String?) {
        lastErrorMessage = message
    }

    /// Suspends the BareKit worklet cleanly when the app moves to the background.
    public func pause() async {
        guard let client, !paused else { return }
        do {
            _ = try await client.system.pause()
            paused = true
        } catch {
            lastErrorMessage = QvacErrorMapper.map(error, context: .inference).localizedDescription
        }
    }

    /// Resumes a previously suspended BareKit worklet when the app returns to foreground.
    public func resume() async {
        guard let client, paused else { return }
        do {
            _ = try await client.system.resume()
            paused = false
        } catch {
            lastErrorMessage = QvacErrorMapper.map(error, context: .inference).localizedDescription
        }
    }

    /// Cleanly terminates the BareKit worklet and releases the client.
    public func close() async {
        startupTask?.cancel()
        startupTask = nil
        guard let activeClient = client else {
            paused = false
            return
        }
        client = nil
        paused = false
        await activeClient.close()
    }

    // MARK: - System, Storage & Cancellation Operations

    public func systemResources(includeUsageSnapshot: Bool = false) async throws -> GetSystemResourcesResponse {
        let activeClient = try await ensureClient()
        do {
            return try await activeClient.system.resources(includeUsageSnapshot: includeUsageSnapshot)
        } catch {
            throw QvacErrorMapper.map(error, context: .inference)
        }
    }

    public func workerState() async throws -> StateResponseState {
        let activeClient = try await ensureClient()
        do {
            return try await activeClient.system.state().state
        } catch {
            throw QvacErrorMapper.map(error, context: .inference)
        }
    }

    public func deleteCache(_ target: QvacCacheTarget) async throws {
        let activeClient = try await ensureClient()
        do {
            try await activeClient.system.deleteCache(target)
        } catch {
            throw QvacErrorMapper.map(error, context: .storage)
        }
    }

    public func cleanupStorage(_ request: CleanupStorageRequest) async throws -> CleanupStorageResponse {
        let activeClient = try await ensureClient()
        do {
            return try await activeClient.cleanupStorage(request)
        } catch {
            throw QvacErrorMapper.map(error, context: .storage)
        }
    }

    @discardableResult
    public func cancel(requestId: String, clearCache: Bool = false) async throws -> Bool {
        guard let activeClient = client else { return false }
        do {
            return try await activeClient.cancel(requestId: requestId, clearCache: clearCache)
        } catch {
            throw QvacErrorMapper.map(error, context: .inference)
        }
    }

    @discardableResult
    public func cancel(modelId: String, kind: CancelRequestBroadKind? = nil) async throws -> Int {
        guard let activeClient = client else { return 0 }
        do {
            return try await activeClient.cancel(modelId: modelId, kind: kind)
        } catch {
            throw QvacErrorMapper.map(error, context: .inference)
        }
    }
}

// MARK: - Unified QVAC Error Mapping

enum QvacOperationContext: Sendable {
    case workerStartup
    case modelLoad(modelID: String)
    case download(modelID: String, expectedChecksum: String)
    case inference
    case transcription
    case synthesis
    case storage
}

enum QvacErrorMapper {
    static func map(_ error: Error, context: QvacOperationContext) -> SalkRuntimeError {
        if let runtimeError = error as? SalkRuntimeError {
            return runtimeError
        }
        if error is CancellationError || error is QvacCompletionCancelledError {
            if case .download(let modelID, _) = context {
                return .downloadCancelled(modelID: modelID)
            }
            return .cancelled
        }

        if let qvacError = error as? QvacError {
            return mapQvacError(qvacError, context: context)
        }

        if let featureError = error as? QvacFeatureError {
            return fallbackError(message: featureError.message, context: context)
        }

        if let workerError = error as? QvacWorkerError {
            return fallbackError(message: "\(workerError.code): \(workerError.message)", context: context)
        }

        if let urlError = error as? URLError {
            switch urlError.code {
            case .notConnectedToInternet, .networkConnectionLost, .cannotFindHost, .cannotConnectToHost, .dataNotAllowed:
                if case .download = context {
                    return .offlineDownloadUnavailable
                }
            default:
                break
            }
        }

        return fallbackError(message: error.localizedDescription, context: context)
    }

    private static func mapQvacError(_ error: QvacError, context: QvacOperationContext) -> SalkRuntimeError {
        let message = error.message
        guard let kind = error.kind else {
            return fallbackError(message: message, context: context)
        }
        switch kind {
        case .serverContextOverflow:
            return .contextOverflow(usedTokens: 0, maxTokens: 0)
        case .serverDownloadCancelled:
            if case .download(let modelID, _) = context {
                return .downloadCancelled(modelID: modelID)
            }
            return .cancelled
        case .serverInferenceCancelled:
            return .cancelled
        case .serverChecksumValidationFailed, .serverChecksumConflict, .serverChecksumInvalid:
            if case .download(let modelID, let expected) = context {
                return .checksumMismatch(modelID: modelID, expected: expected, actual: "mismatch")
            }
            return fallbackError(message: message, context: context)
        case .serverPartialDownloadOffline:
            return .offlineDownloadUnavailable
        case .serverModelFitRefused, .serverModelFitRejected:
            return .insufficientMemory(reason: message)
        case .registryStorageFull:
            return .insufficientDiskSpace(requiredBytes: 0, availableBytes: 0)
        case .serverModelNotFound, .serverModelFileNotFound, .serverModelFileNotFoundInDir:
            if case .modelLoad(let modelID) = context {
                return .modelNotInstalled(modelID: modelID)
            }
            return fallbackError(message: message, context: context)
        case .serverModelLoadFailed:
            if case .modelLoad(let modelID) = context {
                return .modelLoadFailed(modelID: modelID, reason: message)
            }
            return fallbackError(message: message, context: context)
        case .serverHttpError, .serverRegistryDownloadFailed, .serverHyperdriveDownloadFailed, .registryFailedToConnect:
            if case .download(let modelID, _) = context {
                let lowered = message.lowercased()
                if lowered.contains("offline") || lowered.contains("network") || lowered.contains("enotfound") || lowered.contains("eai_again") {
                    return .offlineDownloadUnavailable
                }
                return .downloadFailed(modelID: modelID, reason: message)
            }
            return fallbackError(message: message, context: context)
        default:
            return fallbackError(message: message, context: context)
        }
    }

    private static func fallbackError(message: String, context: QvacOperationContext) -> SalkRuntimeError {
        switch context {
        case .workerStartup:
            return .inferenceFailed(reason: "Local AI worker failed to start: \(message)")
        case .modelLoad(let modelID):
            return .modelLoadFailed(modelID: modelID, reason: message)
        case .download(let modelID, _):
            let lowered = message.lowercased()
            if lowered.contains("offline") || lowered.contains("not connected") || lowered.contains("network is unreachable") {
                return .offlineDownloadUnavailable
            }
            return .downloadFailed(modelID: modelID, reason: message)
        case .inference:
            return .inferenceFailed(reason: message)
        case .transcription:
            return .transcriptionFailed(reason: message)
        case .synthesis:
            return .synthesisFailed(reason: message)
        case .storage:
            return .inferenceFailed(reason: "Local storage operation failed: \(message)")
        }
    }
}
