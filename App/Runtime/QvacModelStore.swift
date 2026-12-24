import Foundation
import QvacSDK
import SalkCore

/// Manages local model downloads, pause/resume, SHA-256 verification metadata,
/// offline Airplane Mode cold-start manifest, and storage cleanup via `QvacRuntimeActor`.
public actor QvacModelStore: ModelDownloadRuntimeProtocol {
    private struct ManifestPayload: Codable, Sendable {
        var version: Int = 1
        var records: [String: InstalledModelRecord]
    }

    private let runtimeActor: QvacRuntimeActor
    private let memoryObserver: DeviceMemoryObserver
    private let manifestURL: URL

    private var installedRecords: [String: InstalledModelRecord]
    private var activeRequestIDs: [String: String] = [:]
    private var pausedModelIDs: Set<String> = []
    private var cancelledModelIDs: Set<String> = []
    private var beforeDeleteHandler: (@Sendable (ModelDescriptor) async -> Void)?

    public init(
        runtimeActor: QvacRuntimeActor,
        memoryObserver: DeviceMemoryObserver,
        manifestURL: URL? = nil
    ) {
        self.runtimeActor = runtimeActor
        self.memoryObserver = memoryObserver
        self.manifestURL = manifestURL
            ?? runtimeActor.homeDirectory.appendingPathComponent("salk-installed-models.json")
        self.installedRecords = Self.loadManifest(from: self.manifestURL)
    }

    /// Registers a hook invoked before deleting a model from disk so loaded engines can unload it first.
    public func setBeforeDeleteHandler(_ handler: (@Sendable (ModelDescriptor) async -> Void)?) {
        beforeDeleteHandler = handler
    }

    // MARK: - ModelDownloadRuntimeProtocol

    public func installedModels() async -> [String: InstalledModelRecord] {
        installedRecords
    }

    public func isInstalled(modelID: String) async -> Bool {
        installedRecords[modelID] != nil
    }

    public func download(_ model: ModelDescriptor) async -> AsyncThrowingStream<ModelDownloadProgress, Error> {
        pausedModelIDs.remove(model.id)
        cancelledModelIDs.remove(model.id)

        let freeDiskBytes = memoryObserver.currentFreeDiskBytes()
        let diskAssessment = MemoryBudgetGuard.assessDiskSpace(for: model, availableFreeBytes: freeDiskBytes)

        guard diskAssessment.hasSufficientSpace else {
            return AsyncThrowingStream { continuation in
                continuation.finish(
                    throwing: SalkRuntimeError.insufficientDiskSpace(
                        requiredBytes: diskAssessment.requiredFreeBytes,
                        availableBytes: diskAssessment.availableFreeBytes
                    )
                )
            }
        }

        let requestId = qvacRequestId()
        activeRequestIDs[model.id] = requestId

        let runtime = runtimeActor
        let expectedSize = model.expectedSize

        return AsyncThrowingStream { continuation in
            let task = Task { [weak self] in
                guard let self else {
                    continuation.finish()
                    return
                }
                defer {
                    Task {
                        await self.clearActiveRequest(modelID: model.id, requestId: requestId)
                    }
                }

                do {
                    let client = try await runtime.ensureClient()
                    let checksum = model.sha256Checksum.isEmpty ? nil : model.sha256Checksum
                    let request = DownloadAssetRequest(
                        assetSrc: model.src,
                        withProgress: true,
                        sha256Checksum: checksum,
                        requireSecureTransport: true,
                        requestId: requestId
                    )

                    var lastTimestamp = Date()
                    var lastDownloadedBytes: Int64 = 0
                    var smoothedBytesPerSecond: Double = 0
                    var observedTotalBytes: Int64 = expectedSize
                    var completedAssetPath: String?

                    for try await event in client.downloadAssetWithProgress(request) {
                        if Task.isCancelled {
                            _ = try? await runtime.cancel(requestId: requestId, clearCache: false)
                            continuation.finish()
                            return
                        }

                        switch event {
                        case .progress(let progress):
                            let rawDownloaded: Double
                            let rawTotal: Double
                            let rawPercent: Double

                            if let fileSet = progress.fileSetInfo, fileSet.overallTotal > 0 {
                                rawDownloaded = fileSet.overallDownloaded
                                rawTotal = fileSet.overallTotal
                                rawPercent = fileSet.overallPercentage
                            } else {
                                rawDownloaded = progress.downloaded
                                rawTotal = progress.total > 0 ? progress.total : Double(expectedSize)
                                rawPercent = progress.percentage
                            }

                            let downloadedBytes = Int64(max(0, rawDownloaded.rounded()))
                            let totalBytes = max(expectedSize, Int64(max(0, rawTotal.rounded())))
                            observedTotalBytes = totalBytes

                            let now = Date()
                            let elapsed = now.timeIntervalSince(lastTimestamp)
                            if elapsed >= 0.2 {
                                let deltaBytes = max(0, downloadedBytes - lastDownloadedBytes)
                                let instantRate = Double(deltaBytes) / elapsed
                                smoothedBytesPerSecond = smoothedBytesPerSecond > 0
                                    ? (smoothedBytesPerSecond * 0.65) + (instantRate * 0.35)
                                    : instantRate
                                lastTimestamp = now
                                lastDownloadedBytes = downloadedBytes
                            }

                            let fraction = rawPercent > 1.0
                                ? min(1.0, max(0.0, rawPercent / 100.0))
                                : (totalBytes > 0 ? Double(downloadedBytes) / Double(totalBytes) : max(0.0, rawPercent))
                            let verifying = downloadedBytes >= totalBytes && totalBytes > 0

                            continuation.yield(
                                ModelDownloadProgress(
                                    modelID: model.id,
                                    bytesDownloaded: downloadedBytes,
                                    totalBytes: totalBytes,
                                    fractionCompleted: fraction,
                                    bytesPerSecond: smoothedBytesPerSecond,
                                    isVerifying: verifying
                                )
                            )

                        case .result(let response):
                            guard response.success else {
                                throw SalkRuntimeError.downloadFailed(
                                    modelID: model.id,
                                    reason: response.error ?? "Asset download failed."
                                )
                            }
                            completedAssetPath = response.assetId
                        }
                    }

                    if await self.wasPausedOrCancelled(modelID: model.id) {
                        continuation.finish()
                        return
                    }

                    let finalBytes = max(expectedSize, observedTotalBytes)
                    continuation.yield(
                        ModelDownloadProgress(
                            modelID: model.id,
                            bytesDownloaded: finalBytes,
                            totalBytes: finalBytes,
                            fractionCompleted: 1.0,
                            bytesPerSecond: smoothedBytesPerSecond,
                            isVerifying: true
                        )
                    )

                    await self.recordInstalledModel(
                        InstalledModelRecord(
                            modelID: model.id,
                            localPath: completedAssetPath,
                            installedSizeBytes: finalBytes,
                            sha256Verified: !model.sha256Checksum.isEmpty,
                            installedAt: Date()
                        )
                    )
                    continuation.finish()
                } catch {
                    if await self.wasPausedOrCancelled(modelID: model.id) {
                        continuation.finish()
                        return
                    }
                    let mapped = QvacErrorMapper.map(
                        error,
                        context: .download(modelID: model.id, expectedChecksum: model.sha256Checksum)
                    )
                    if case .downloadCancelled = mapped {
                        continuation.finish()
                    } else {
                        continuation.finish(throwing: mapped)
                    }
                }
            }

            continuation.onTermination = { [weak self] _ in
                task.cancel()
                Task {
                    await self?.cancelIfStillActive(modelID: model.id, requestId: requestId)
                }
            }
        }
    }

    /// Pauses an active download while preserving partial blocks on disk (`clearCache: false`).
    /// Calling `download(_:)` again seamlessly resumes from the cached blocks.
    public func pauseDownload(modelID: String) async {
        pausedModelIDs.insert(modelID)
        guard let requestId = activeRequestIDs[modelID] else { return }
        _ = try? await runtimeActor.cancel(requestId: requestId, clearCache: false)
    }

    public func cancelDownload(modelID: String, clearPartialData: Bool) async {
        cancelledModelIDs.insert(modelID)
        if let requestId = activeRequestIDs.removeValue(forKey: modelID) {
            _ = try? await runtimeActor.cancel(requestId: requestId, clearCache: clearPartialData)
        }
        if clearPartialData, await runtimeActor.isRunning() {
            _ = try? await runtimeActor.cleanupStorage(
                .cleanupStorageRemovePartialsRequest(CleanupStorageRemovePartialsRequest())
            )
        }
    }

    public func deleteModel(_ model: ModelDescriptor) async throws {
        // Unload active engine holds before removing model files from cache.
        if let beforeDeleteHandler {
            await beforeDeleteHandler(model)
        }

        await cancelDownload(modelID: model.id, clearPartialData: true)

        do {
            try await runtimeActor.deleteCache(.model(source: model.src))
        } catch let error as SalkRuntimeError {
            // If the cache entry was already removed on disk, still clean up local manifest.
            if case .modelNotInstalled = error {
                // Tolerated
            } else {
                // Best-effort secondary cleanup via cleanupStorage removeModel before propagating if needed.
                _ = try? await runtimeActor.cleanupStorage(
                    .cleanupStorageRemoveModelRequest(
                        CleanupStorageRemoveModelRequest(model: model.modelId, force: true)
                    )
                )
            }
        } catch {
            _ = try? await runtimeActor.cleanupStorage(
                .cleanupStorageRemoveModelRequest(
                    CleanupStorageRemoveModelRequest(model: model.modelId, force: true)
                )
            )
        }

        installedRecords.removeValue(forKey: model.id)
        persistManifest()
    }

    public func clearCaches() async throws {
        if await runtimeActor.isRunning() {
            try await runtimeActor.deleteCache(.auto)
            _ = try? await runtimeActor.cleanupStorage(
                .cleanupStorageRemovePartialsRequest(CleanupStorageRemovePartialsRequest())
            )
        } else {
            // Even before worker launch, clear disk-backed hybrid checkpoints cleanly.
            clearCheckpointDirectory()
            return
        }
        clearCheckpointDirectory()
    }

    public func storageSummary() async -> StorageSummary {
        var perModel: [String: Int64] = [:]
        var totalModels: Int64 = 0

        for (id, record) in installedRecords {
            perModel[id] = record.installedSizeBytes
            totalModels += record.installedSizeBytes
        }

        // Refine installed sizes from QVAC storage accounting when worker is active.
        if await runtimeActor.isRunning(),
           let response = try? await runtimeActor.cleanupStorage(
               .cleanupStorageListRequest(CleanupStorageListRequest())
           ),
           response.success,
           let apps = response.apps
        {
            var reportedByModelFilename: [String: Int64] = [:]
            for app in apps {
                for entry in app.models {
                    reportedByModelFilename[entry.model] = max(
                        reportedByModelFilename[entry.model] ?? 0,
                        Int64(entry.bytes)
                    )
                }
            }

            if !reportedByModelFilename.isEmpty {
                var recalculatedTotal: Int64 = 0
                for (id, record) in installedRecords {
                    if let descriptor = ModelCatalog.model(id: id),
                       let actualBytes = reportedByModelFilename[descriptor.modelId],
                       actualBytes > 0
                    {
                        perModel[id] = actualBytes
                        recalculatedTotal += actualBytes
                    } else {
                        recalculatedTotal += record.installedSizeBytes
                    }
                }
                totalModels = recalculatedTotal
            }
        }

        let kvCacheBytes = Self.directorySizeBytes(at: runtimeActor.checkpointDirectory)
        let freeDiskBytes = memoryObserver.currentFreeDiskBytes()

        return StorageSummary(
            modelsBytes: totalModels,
            kvCacheBytes: kvCacheBytes,
            freeDiskBytes: freeDiskBytes,
            perModelBytes: perModel
        )
    }

    // MARK: - Internal Helpers

    private func wasPausedOrCancelled(modelID: String) -> Bool {
        pausedModelIDs.contains(modelID) || cancelledModelIDs.contains(modelID)
    }

    private func clearActiveRequest(modelID: String, requestId: String) {
        if activeRequestIDs[modelID] == requestId {
            activeRequestIDs.removeValue(forKey: modelID)
        }
    }

    private func cancelIfStillActive(modelID: String, requestId: String) async {
        guard activeRequestIDs[modelID] == requestId else { return }
        activeRequestIDs.removeValue(forKey: modelID)
        let clearPartial = cancelledModelIDs.contains(modelID)
        _ = try? await runtimeActor.cancel(requestId: requestId, clearCache: clearPartial)
    }

    private func recordInstalledModel(_ record: InstalledModelRecord) {
        installedRecords[record.modelID] = record
        persistManifest()
    }

    private func clearCheckpointDirectory() {
        let dir = runtimeActor.checkpointDirectory
        guard let items = try? FileManager.default.contentsOfDirectory(
            at: dir,
            includingPropertiesForKeys: nil
        ) else { return }
        for item in items {
            try? FileManager.default.removeItem(at: item)
        }
    }

    private func persistManifest() {
        let dir = manifestURL.deletingLastPathComponent()
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let payload = ManifestPayload(records: installedRecords)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        encoder.dateEncodingStrategy = .iso8601
        if let data = try? encoder.encode(payload) {
            try? data.write(to: manifestURL, options: [.atomic])
        }
    }

    private static func loadManifest(from url: URL) -> [String: InstalledModelRecord] {
        guard let data = try? Data(contentsOf: url) else { return [:] }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        if let payload = try? decoder.decode(ManifestPayload.self, from: data) {
            return payload.records
        }
        return [:]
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
