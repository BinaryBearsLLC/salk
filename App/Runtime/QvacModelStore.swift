import Foundation
import QvacSDK
import SalkCore

enum ModelFetchEvent: Sendable {
    case progress(downloaded: Int64, total: Int64)
    /// The engine says that everything is downloaded and checked.
    case finished
}

/// What downloads need from the engine.
protocol ModelFetching: Sendable {
    /// Where the engine keeps everything.
    var homeDirectory: URL { get }
    var checkpointDirectory: URL { get }

    /// Downloads `model`, carrying on from what is already here.
    func fetch(_ model: ModelDescriptor, requestID: String) async throws -> AsyncThrowingStream<ModelFetchEvent, Error>
    func stopFetch(requestID: String, clearCache: Bool) async
    /// Drops the connections and opens new ones.
    func reconnect() async
    func removeFiles(of model: ModelDescriptor) async
    /// Removes every unfinished download at once: the engine can't pick one.
    func removeUnfinishedFiles() async
    func clearConversationCaches() async throws
}

/// Downloads models, pauses and carries on, deletes them, and knows which ones are really on this iPhone.
///
/// A model counts as installed only while its files are on the disk with their exact sizes. The list saved in
/// `salk-installed-models.json` only adds details, and is corrected whenever it disagrees with the disk.
public actor QvacModelStore: ModelDownloadRuntimeProtocol {
    private struct Download {
        let token = UUID()
        var requestID: String?
        var lastBytes: Int64 = -1
        var lastMoved = ContinuousClock.now
        /// Everything has arrived and is being checked, which takes a while without any progress to show.
        var isVerifying = false
    }

    private enum FetchResult { case finished, stalled }

    private static let maximumReconnections = 3

    private let engine: any ModelFetching
    private let memoryObserver: DeviceMemoryObserver
    private let manifestURL: URL
    private let disk: ModelFiles
    /// How long a download may stay still before its connections are replaced.
    private let stallTimeout: Duration

    private var records: [String: InstalledModelRecord]
    private var downloads: [String: Download] = [:]
    /// Models with some blocks already on disk: being downloaded, paused or interrupted.
    private var partialModelIDs: Set<String> = []
    private var beforeDeleteHandler: (@Sendable (ModelDescriptor) async -> Void)?
    private var customModelManager: CustomModelManager?

    public init(runtimeActor: QvacRuntimeActor, memoryObserver: DeviceMemoryObserver) {
        self.init(engine: runtimeActor, memoryObserver: memoryObserver)
    }

    init(engine: any ModelFetching, memoryObserver: DeviceMemoryObserver, stallTimeout: Duration = .seconds(40)) {
        self.engine = engine
        self.memoryObserver = memoryObserver
        self.stallTimeout = stallTimeout
        self.disk = ModelFiles(home: engine.homeDirectory)
        self.manifestURL = engine.homeDirectory.appendingPathComponent("salk-installed-models.json")
        self.records = Self.loadManifest(from: manifestURL)
    }

    public func attachCustomModelManager(_ manager: CustomModelManager) {
        customModelManager = manager
    }

    /// Registers a hook invoked before deleting a model from disk so loaded engines can unload it first.
    public func setBeforeDeleteHandler(_ handler: (@Sendable (ModelDescriptor) async -> Void)?) {
        beforeDeleteHandler = handler
    }

    // MARK: - What is installed

    public func installedModels() async -> [String: InstalledModelRecord] {
        checkDisk()
        var merged = records
        if let customModelManager {
            for (id, record) in await customModelManager.installedRecords() {
                merged[id] = record
            }
        }
        return merged
    }

    public func isInstalled(modelID: String) async -> Bool {
        checkDisk()
        if records[modelID] != nil { return true }
        if let customModelManager {
            return await customModelManager.descriptor(id: modelID) != nil
        }
        return false
    }

    /// Makes the list say what the disk says: forgets models whose files are missing or cut short,
    /// and recognises complete ones that nobody wrote down.
    private func checkDisk() {
        let before = records
        for model in ModelCatalog.all {
            if let record = records[model.id], !disk.hold(record, of: model) {
                records[model.id] = nil
            }
            if records[model.id] == nil, downloads[model.id] == nil, let files = disk.completeFiles(of: model) {
                records[model.id] = Self.record(for: model, files: files)
            }
        }
        if records != before { saveManifest() }
    }

    private static func record(for model: ModelDescriptor, files: [String: Int64]) -> InstalledModelRecord {
        InstalledModelRecord(
            modelID: model.id,
            installedSizeBytes: files.values.reduce(0, +),
            sha256Verified: !model.sha256Checksum.isEmpty,
            installedAt: Date(),
            files: files
        )
    }

    // MARK: - Downloading

    public func download(_ model: ModelDescriptor) async -> AsyncThrowingStream<ModelDownloadProgress, Error> {
        let room = MemoryBudgetGuard.assessDiskSpace(
            for: model, availableFreeBytes: memoryObserver.currentFreeDiskBytes()
        )
        guard room.hasSufficientSpace || disk.completeFiles(of: model) != nil else {
            return AsyncThrowingStream {
                $0.finish(
                    throwing: SalkRuntimeError.insufficientDiskSpace(
                        requiredBytes: room.requiredFreeBytes, availableBytes: room.availableFreeBytes
                    )
                )
            }
        }

        // From here on an older download of the same model, still winding down, no longer counts.
        let older = downloads[model.id]?.requestID
        let download = Download()
        downloads[model.id] = download
        partialModelIDs.insert(model.id)
        if let older { await engine.stopFetch(requestID: older, clearCache: false) }

        return AsyncThrowingStream { continuation in
            let task = Task {
                do {
                    try await self.run(model, token: download.token, continuation)
                    self.end(model, token: download.token)
                    continuation.finish()
                } catch {
                    self.end(model, token: download.token)
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    /// Returns only when the files of `model` are on the disk. Anything else is an error, a cancellation included.
    private func run(
        _ model: ModelDescriptor,
        token: UUID,
        _ continuation: AsyncThrowingStream<ModelDownloadProgress, Error>.Continuation
    ) async throws {
        var reconnections = 0
        while true {
            try checkIsCurrent(model, token)
            if let files = disk.completeFiles(of: model) {
                return install(model, files)
            }

            var problem: Error?
            do {
                if try await fetch(model, token: token, continuation) == .finished {
                    // The engine's word isn't enough.
                    if let files = disk.files(of: model) { return install(model, files) }
                }
            } catch let error as SalkRuntimeError {
                try checkIsCurrent(model, token)
                switch error {
                case .downloadFailed, .downloadCancelled, .cancelled: problem = error
                default: throw error
                }
            }

            try checkIsCurrent(model, token)
            reconnections += 1
            guard reconnections <= Self.maximumReconnections else {
                if case .downloadFailed? = problem as? SalkRuntimeError, let problem { throw problem }
                throw SalkRuntimeError.downloadFailed(modelID: model.id, reason: "Nothing is arriving. Check the connection.")
            }
            await engine.reconnect()
        }
    }

    private func fetch(
        _ model: ModelDescriptor,
        token: UUID,
        _ continuation: AsyncThrowingStream<ModelDownloadProgress, Error>.Continuation
    ) async throws -> FetchResult {
        let requestID = qvacRequestId()
        downloads[model.id]?.requestID = requestID
        let engine = engine
        do {
            let events = try await engine.fetch(model, requestID: requestID)
            try checkIsCurrent(model, token)
            downloads[model.id]?.lastMoved = .now
            downloads[model.id]?.isVerifying = false

            let result = try await withThrowingTaskGroup(of: FetchResult.self) { group in
                group.addTask { try await self.follow(events, of: model, token: token, continuation) }
                group.addTask { try await self.waitForStall(of: model, token: token) }
                defer { group.cancelAll() }
                return try await group.next() ?? .stalled
            }
            if result != .finished { await stop(requestID) }
            return result
        } catch {
            await stop(requestID)
            throw error
        }
    }

    /// Reports progress until the engine says that it has finished. A stream that just ends has finished nothing:
    /// that is what an interrupted download looks like.
    private func follow(
        _ events: AsyncThrowingStream<ModelFetchEvent, Error>,
        of model: ModelDescriptor,
        token: UUID,
        _ continuation: AsyncThrowingStream<ModelDownloadProgress, Error>.Continuation
    ) async throws -> FetchResult {
        var speed = DownloadSpeedEstimator()
        var lastReport = 0.0
        for try await event in events {
            try checkIsCurrent(model, token)
            guard case .progress(let downloaded, let engineTotal) = event else { return .finished }

            let isVerifying = engineTotal > 0 && downloaded >= engineTotal
            if downloaded != downloads[model.id]?.lastBytes {
                downloads[model.id]?.lastBytes = downloaded
                downloads[model.id]?.lastMoved = .now
            }
            downloads[model.id]?.isVerifying = isVerifying

            let now = Date().timeIntervalSinceReferenceDate
            guard isVerifying || now - lastReport >= 0.2 else { continue }
            lastReport = now
            let total = max(model.downloadSize, engineTotal)
            continuation.yield(
                ModelDownloadProgress(
                    modelID: model.id,
                    bytesDownloaded: min(downloaded, total),
                    totalBytes: total,
                    fractionCompleted: Double(min(downloaded, total)) / Double(max(1, total)),
                    bytesPerSecond: speed.record(bytesDownloaded: downloaded, timestamp: now),
                    isVerifying: isVerifying
                )
            )
        }
        try Task.checkCancellation()
        return .stalled
    }

    private func waitForStall(of model: ModelDescriptor, token: UUID) async throws -> FetchResult {
        while true {
            try await Task.sleep(for: stallTimeout / 8)
            try checkIsCurrent(model, token)
            guard let download = downloads[model.id] else { throw CancellationError() }
            // Checking a few gigabytes takes seconds, not minutes.
            let limit = download.isVerifying ? stallTimeout * 5 : stallTimeout
            if ContinuousClock.now - download.lastMoved > limit { return .stalled }
        }
    }

    private func checkIsCurrent(_ model: ModelDescriptor, _ token: UUID) throws {
        try Task.checkCancellation()
        guard downloads[model.id]?.token == token else { throw CancellationError() }
    }

    /// Reaches the engine even when the download that asks for it has been cancelled.
    private func stop(_ requestID: String) async {
        let engine = engine
        await Task { await engine.stopFetch(requestID: requestID, clearCache: false) }.value
    }

    private func install(_ model: ModelDescriptor, _ files: [String: Int64]) {
        records[model.id] = Self.record(for: model, files: files)
        partialModelIDs.remove(model.id)
        saveManifest()
    }

    private func end(_ model: ModelDescriptor, token: UUID) {
        if downloads[model.id]?.token == token { downloads[model.id] = nil }
    }

    /// Stops a download and keeps what has arrived: `download(_:)` carries on from there.
    public func pauseDownload(modelID: String) async {
        guard let requestID = downloads.removeValue(forKey: modelID)?.requestID else { return }
        await engine.stopFetch(requestID: requestID, clearCache: false)
    }

    public func cancelDownload(modelID: String, clearPartialData: Bool) async {
        if let requestID = downloads.removeValue(forKey: modelID)?.requestID {
            await engine.stopFetch(requestID: requestID, clearCache: clearPartialData)
        }
        if clearPartialData {
            partialModelIDs.remove(modelID)
            await removeLeftoverPartials()
        }
    }

    /// Waits until no other model still needs its blocks.
    private func removeLeftoverPartials() async {
        guard partialModelIDs.isEmpty else { return }
        await engine.removeUnfinishedFiles()
    }

    // MARK: - Deleting

    public func deleteModel(_ model: ModelDescriptor) async throws {
        // Unload active engine holds before removing model files from cache.
        if let beforeDeleteHandler {
            await beforeDeleteHandler(model)
        }
        if model.isCustom, let customModelManager {
            try await customModelManager.deleteCustomModel(id: model.id)
            return
        }
        await cancelDownload(modelID: model.id, clearPartialData: true)

        if disk.containAnything(of: model) {
            await engine.removeFiles(of: model)
            if disk.containAnything(of: model) { disk.remove(model) }
            guard !disk.containAnything(of: model) else {
                throw SalkRuntimeError.deletionFailed(modelID: model.id)
            }
        }
        records[model.id] = nil
        saveManifest()
    }

    public func clearCaches() async throws {
        try await engine.clearConversationCaches()
        await removeLeftoverPartials()
        clearCheckpointDirectory()
    }

    /// Reads only the disk, so it never wakes up the engine.
    public func storageSummary() async -> StorageSummary {
        checkDisk()
        let perModel = records.mapValues(\.installedSizeBytes)
        return StorageSummary(
            modelsBytes: perModel.values.reduce(0, +),
            kvCacheBytes: Self.directorySizeBytes(at: engine.checkpointDirectory),
            freeDiskBytes: memoryObserver.currentFreeDiskBytes(),
            perModelBytes: perModel
        )
    }

    // MARK: - Internal Helpers

    private func clearCheckpointDirectory() {
        guard let items = try? FileManager.default.contentsOfDirectory(
            at: engine.checkpointDirectory,
            includingPropertiesForKeys: nil
        ) else { return }
        for item in items {
            try? FileManager.default.removeItem(at: item)
        }
    }

    private func saveManifest() {
        let dir = manifestURL.deletingLastPathComponent()
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        encoder.dateEncodingStrategy = .iso8601
        if let data = try? encoder.encode(InstalledModelManifest(records: records)) {
            try? data.write(to: manifestURL, options: [.atomic])
        }
    }

    private static func loadManifest(from url: URL) -> [String: InstalledModelRecord] {
        guard let data = try? Data(contentsOf: url) else { return [:] }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        return (try? decoder.decode(InstalledModelManifest.self, from: data))?.records ?? [:]
    }

    private static func directorySizeBytes(at url: URL) -> Int64 {
        guard let enumerator = FileManager.default.enumerator(
            at: url,
            includingPropertiesForKeys: [.isRegularFileKey, .fileSizeKey],
            options: [.skipsHiddenFiles]
        ) else { return 0 }

        var total: Int64 = 0
        for case let fileURL as URL in enumerator {
            guard let values = try? fileURL.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey]),
                  values.isRegularFile == true,
                  let size = values.fileSize
            else { continue }
            total += Int64(size)
        }
        return total
    }
}
