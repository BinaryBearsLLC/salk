import Foundation
import SalkCore

public enum CustomModelError: Error, LocalizedError, Sendable {
    case invalidURL
    case incompatible(String)
    case invalidGgufHeader
    case downloadFailed(String)
    case cancelled

    public var errorDescription: String? {
        switch self {
        case .invalidURL:
            return "Please enter a valid HTTPS link to a .gguf model file."
        case .incompatible(let reason):
            return reason
        case .invalidGgufHeader:
            return "The downloaded file does not start with a valid GGUF header and was removed."
        case .downloadFailed(let reason):
            return "Custom model download failed: \(reason)"
        case .cancelled:
            return "Download cancelled."
        }
    }
}

/// Manages experimental third-party GGUF models on iOS: URL/file pre-check (`HEAD` + `Range: bytes=0-3`
/// GGUF magic header verification), streaming download with live progress & cancellation, local file
/// import, `custom_models.json` persistence, and deletion.
public actor CustomModelManager {
    private let customDir: URL
    private let registryURL: URL
    private let memoryObserver: DeviceMemoryObserver
    private let session: URLSession

    private var entries: [CustomModelEntry]
    private var activeDownloadTask: Task<Void, Never>?
    private var isDownloadCancelled = false

    public init(
        homeDirectory: URL,
        memoryObserver: DeviceMemoryObserver,
        session: URLSession = .shared
    ) {
        self.customDir = homeDirectory.appendingPathComponent("custom", isDirectory: true)
        self.registryURL = customDir.appendingPathComponent("custom_models.json")
        self.memoryObserver = memoryObserver
        self.session = session
        self.entries = Self.loadEntries(from: registryURL, customDir: customDir)
    }

    public func listCustomEntries() -> [CustomModelEntry] {
        pruneMissingFiles()
        return entries
    }

    public func listCustomDescriptors() -> [ModelDescriptor] {
        listCustomEntries().map { entry in
            entry.toModelDescriptor(localFileURL: customDir.appendingPathComponent(entry.localFileName))
        }
    }

    public func descriptor(id: String) -> ModelDescriptor? {
        listCustomDescriptors().first { $0.id == id }
    }

    public func installedRecords() -> [String: InstalledModelRecord] {
        var result: [String: InstalledModelRecord] = [:]
        for entry in listCustomEntries() {
            let fileURL = customDir.appendingPathComponent(entry.localFileName)
            result[entry.id] = InstalledModelRecord(
                modelID: entry.id,
                localPath: fileURL.path,
                installedSizeBytes: entry.fileSizeBytes,
                sha256Verified: false,
                installedAt: Date(timeIntervalSince1970: Double(entry.addedAtEpochMs) / 1000.0)
            )
        }
        return result
    }

    // MARK: - Pre-Check (BEFORE downloading or copying!)

    public func precheckCustomModelURL(_ rawUrl: String) async -> CustomModelPrecheckResult {
        let physicalRAM = memoryObserver.currentPhysicalMemoryBytes()
        let availableRAM = memoryObserver.currentAvailableMemoryBytes()
        let freeDisk = memoryObserver.currentFreeDiskBytes()

        guard let normalized = SalkSharedAdapter.normalizeCustomModelURL(rawUrl),
              let url = URL(string: normalized) else {
            return CustomModelPrecheckResult(
                compatibility: .incompatible,
                normalizedUrl: nil,
                suggestedName: "Invalid Link",
                quantization: "Unknown",
                parameterEstimate: "Unknown",
                fileSizeBytes: 0,
                hasGgufHeader: false,
                freeDiskOk: false,
                ramSummary: "Enter an https:// link to a .gguf file.",
                warnings: [],
                blockingReasons: ["Only valid HTTPS links are supported (e.g. Hugging Face .gguf URLs)."]
            )
        }

        let filename = url.lastPathComponent.isEmpty ? "custom-model.gguf" : url.lastPathComponent
        var fileSize: Int64 = 0
        var hasMagic = false

        // 1. Probe Content-Length via HEAD.
        var headReq = URLRequest(url: url)
        headReq.httpMethod = "HEAD"
        headReq.timeoutInterval = 15
        if let (_, headResp) = try? await session.data(for: headReq),
           let http = headResp as? HTTPURLResponse,
           (200...399).contains(http.statusCode)
        {
            let expected = http.expectedContentLength
            if expected > 0 {
                fileSize = expected
            } else if let rawLen = http.value(forHTTPHeaderField: "Content-Length"),
                      let parsed = Int64(rawLen), parsed > 0 {
                fileSize = parsed
            }
        }

        // 2. Read ONLY the first 4 bytes via HTTP Range to verify "GGUF" magic header!
        var rangeReq = URLRequest(url: url)
        rangeReq.httpMethod = "GET"
        rangeReq.setValue("bytes=0-3", forHTTPHeaderField: "Range")
        rangeReq.timeoutInterval = 15
        if let (headerData, rangeResp) = try? await session.data(for: rangeReq),
           let http = rangeResp as? HTTPURLResponse,
           (200...299).contains(http.statusCode)
        {
            hasMagic = SalkSharedAdapter.isGgufMagicHeader(headerData)
            if fileSize <= 0,
               let contentRange = http.value(forHTTPHeaderField: "Content-Range"),
               let slashIdx = contentRange.lastIndex(of: "/")
            {
                let totalStr = String(contentRange[contentRange.index(after: slashIdx)...])
                if let parsed = Int64(totalStr), parsed > 0 {
                    fileSize = parsed
                }
            }
        }

        return SalkSharedAdapter.evaluateCustomModelCompatibility(
            filename: filename,
            fileSizeBytes: fileSize,
            hasGgufHeader: hasMagic,
            physicalRamBytes: physicalRAM,
            availableRamBytes: availableRAM,
            freeDiskBytes: freeDisk,
            normalizedUrl: normalized
        )
    }

    public func precheckCustomModelFile(url: URL) async -> CustomModelPrecheckResult {
        let physicalRAM = memoryObserver.currentPhysicalMemoryBytes()
        let availableRAM = memoryObserver.currentAvailableMemoryBytes()
        let freeDisk = memoryObserver.currentFreeDiskBytes()

        let didAccess = url.startAccessingSecurityScopedResource()
        defer {
            if didAccess { url.stopAccessingSecurityScopedResource() }
        }

        let filename = url.lastPathComponent
        let fileSize = ((try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.int64Value) ?? 0
        var hasMagic = false
        if let handle = try? FileHandle(forReadingFrom: url) {
            defer { try? handle.close() }
            if let prefix = try? handle.read(upToCount: 4) {
                hasMagic = SalkSharedAdapter.isGgufMagicHeader(prefix)
            }
        }

        return SalkSharedAdapter.evaluateCustomModelCompatibility(
            filename: filename,
            fileSizeBytes: fileSize,
            hasGgufHeader: hasMagic,
            physicalRamBytes: physicalRAM,
            availableRamBytes: availableRAM,
            freeDiskBytes: freeDisk,
            normalizedUrl: nil,
            isLocalImport: true
        )
    }

    // MARK: - Download / Import / Delete

    public func cancelDownload() {
        isDownloadCancelled = true
        activeDownloadTask?.cancel()
        activeDownloadTask = nil
    }

    public func downloadCustomModel(
        precheck: CustomModelPrecheckResult,
        customDisplayName: String? = nil,
        onProgress: @Sendable @escaping (Double, Int64, Int64) -> Void = { _, _, _ in }
    ) async throws -> ModelDescriptor {
        guard precheck.canProceed else {
            throw CustomModelError.incompatible(precheck.blockingReasons.first ?? "Model is incompatible with this iPhone.")
        }
        guard let normalizedUrl = precheck.normalizedUrl, let url = URL(string: normalizedUrl) else {
            throw CustomModelError.invalidURL
        }

        try FileManager.default.createDirectory(at: customDir, withIntermediateDirectories: true)
        let id = "custom_\(UUID().uuidString.prefix(8).lowercased())"
        let fileName = "\(id).gguf"
        let destURL = customDir.appendingPathComponent(fileName)
        let tempURL = customDir.appendingPathComponent("\(id).gguf.part")
        try? FileManager.default.removeItem(at: tempURL)

        isDownloadCancelled = false
        let request = URLRequest(url: url)
        let (asyncBytes, response) = try await session.bytes(for: request)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            throw CustomModelError.downloadFailed("Server returned an unexpected HTTP status.")
        }

        let expectedTotal = http.expectedContentLength > 0 ? http.expectedContentLength : precheck.fileSizeBytes
        FileManager.default.createFile(atPath: tempURL.path, contents: nil)
        let writer = try FileHandle(forWritingTo: tempURL)
        defer { try? writer.close() }

        var writtenBytes: Int64 = 0
        var buffer = Data()
        buffer.reserveCapacity(262_144)
        var lastReportedBytes: Int64 = 0

        do {
            for try await byte in asyncBytes {
                if isDownloadCancelled || Task.isCancelled {
                    try? FileManager.default.removeItem(at: tempURL)
                    throw CustomModelError.cancelled
                }
                buffer.append(byte)
                if buffer.count >= 131_072 {
                    try writer.write(contentsOf: buffer)
                    writtenBytes += Int64(buffer.count)
                    buffer.removeAll(keepingCapacity: true)
                    if writtenBytes - lastReportedBytes >= 524_288 {
                        lastReportedBytes = writtenBytes
                        let fraction = expectedTotal > 0 ? min(1.0, Double(writtenBytes) / Double(expectedTotal)) : 0.0
                        onProgress(fraction, writtenBytes, expectedTotal)
                    }
                }
            }
            if !buffer.isEmpty {
                try writer.write(contentsOf: buffer)
                writtenBytes += Int64(buffer.count)
            }
            try writer.synchronize()
        } catch {
            try? FileManager.default.removeItem(at: tempURL)
            if error is CancellationError || isDownloadCancelled {
                throw CustomModelError.cancelled
            }
            throw error
        }

        // Re-verify GGUF magic header on disk before registering.
        guard Self.verifyGgufFileOnDisk(at: tempURL) else {
            try? FileManager.default.removeItem(at: tempURL)
            throw CustomModelError.invalidGgufHeader
        }

        try? FileManager.default.removeItem(at: destURL)
        try FileManager.default.moveItem(at: tempURL, to: destURL)
        onProgress(1.0, writtenBytes, max(writtenBytes, expectedTotal))

        let finalName = customDisplayName?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false
            ? String(customDisplayName!.trimmingCharacters(in: .whitespacesAndNewlines).prefix(48))
            : precheck.suggestedName
        let entry = CustomModelEntry(
            id: id,
            displayName: finalName,
            localFileName: fileName,
            sourceUrl: normalizedUrl,
            fileSizeBytes: writtenBytes,
            quantization: precheck.quantization,
            parameterEstimate: precheck.parameterEstimate
        )
        entries.insert(entry, at: 0)
        saveEntries()
        return entry.toModelDescriptor(localFileURL: destURL)
    }

    public func importCustomModelFile(
        url: URL,
        customDisplayName: String? = nil
    ) async throws -> ModelDescriptor {
        let precheck = await precheckCustomModelFile(url: url)
        guard precheck.canProceed else {
            throw CustomModelError.incompatible(precheck.blockingReasons.first ?? "File is incompatible with this iPhone.")
        }

        let didAccess = url.startAccessingSecurityScopedResource()
        defer {
            if didAccess { url.stopAccessingSecurityScopedResource() }
        }

        try FileManager.default.createDirectory(at: customDir, withIntermediateDirectories: true)
        let id = "custom_\(UUID().uuidString.prefix(8).lowercased())"
        let fileName = "\(id).gguf"
        let destURL = customDir.appendingPathComponent(fileName)
        try? FileManager.default.removeItem(at: destURL)
        try FileManager.default.copyItem(at: url, to: destURL)

        guard Self.verifyGgufFileOnDisk(at: destURL) else {
            try? FileManager.default.removeItem(at: destURL)
            throw CustomModelError.invalidGgufHeader
        }

        let size = ((try? FileManager.default.attributesOfItem(atPath: destURL.path)[.size] as? NSNumber)?.int64Value)
            ?? precheck.fileSizeBytes
        let finalName = customDisplayName?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false
            ? String(customDisplayName!.trimmingCharacters(in: .whitespacesAndNewlines).prefix(48))
            : precheck.suggestedName
        let entry = CustomModelEntry(
            id: id,
            displayName: finalName,
            localFileName: fileName,
            sourceUrl: nil,
            fileSizeBytes: size,
            quantization: precheck.quantization,
            parameterEstimate: precheck.parameterEstimate
        )
        entries.insert(entry, at: 0)
        saveEntries()
        return entry.toModelDescriptor(localFileURL: destURL)
    }

    public func deleteCustomModel(id: String) async throws {
        if let entry = entries.first(where: { $0.id == id }) {
            let fileURL = customDir.appendingPathComponent(entry.localFileName)
            try? FileManager.default.removeItem(at: fileURL)
        }
        entries.removeAll { $0.id == id }
        saveEntries()
    }

    // MARK: - Persistence Helpers

    private func pruneMissingFiles() {
        let before = entries.count
        entries.removeAll { entry in
            !FileManager.default.fileExists(atPath: customDir.appendingPathComponent(entry.localFileName).path)
        }
        if entries.count != before {
            saveEntries()
        }
    }

    private func saveEntries() {
        try? FileManager.default.createDirectory(at: customDir, withIntermediateDirectories: true)
        if let json = try? CustomModelRegistryCodec.encode(entries) {
            try? Data(json.utf8).write(to: registryURL, options: [.atomic])
        }
    }

    private static func loadEntries(from url: URL, customDir: URL) -> [CustomModelEntry] {
        guard let raw = try? String(contentsOf: url, encoding: .utf8) else { return [] }
        return CustomModelRegistryCodec.decode(raw).filter { entry in
            FileManager.default.fileExists(atPath: customDir.appendingPathComponent(entry.localFileName).path)
        }
    }

    private static func verifyGgufFileOnDisk(at url: URL) -> Bool {
        guard let handle = try? FileHandle(forReadingFrom: url) else { return false }
        defer { try? handle.close() }
        guard let prefix = try? handle.read(upToCount: 4) else { return false }
        return CustomModelValidator.isGgufMagicHeader(prefix)
    }
}
