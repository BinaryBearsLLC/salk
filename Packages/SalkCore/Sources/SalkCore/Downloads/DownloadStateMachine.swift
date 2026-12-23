import Foundation
#if canImport(CryptoKit)
import CryptoKit
#endif

/// Lifecycle state for an individual on-device model asset download.
public enum DownloadState: Codable, Sendable, Hashable {
    case notInstalled
    case queued
    case downloading(bytesDownloaded: Int64, totalBytes: Int64, bytesPerSecond: Double)
    case paused(bytesDownloaded: Int64, totalBytes: Int64)
    case verifying(totalBytes: Int64)
    case installed(sizeBytes: Int64, sha256Verified: Bool, installedAt: Date)
    case failed(message: String, resumableBytes: Int64, totalBytes: Int64)

    public var isInstalled: Bool {
        if case .installed = self { return true }
        return false
    }

    public var isActive: Bool {
        switch self {
        case .queued, .downloading, .verifying:
            return true
        case .notInstalled, .paused, .installed, .failed:
            return false
        }
    }

    public var isPaused: Bool {
        if case .paused = self { return true }
        return false
    }

    public var canStart: Bool {
        switch self {
        case .notInstalled, .failed:
            return true
        case .queued, .downloading, .paused, .verifying, .installed:
            return false
        }
    }

    public var canPause: Bool {
        switch self {
        case .queued, .downloading:
            return true
        case .notInstalled, .paused, .verifying, .installed, .failed:
            return false
        }
    }

    public var canResume: Bool {
        switch self {
        case .paused:
            return true
        case .failed(_, let resumableBytes, _):
            return resumableBytes > 0
        case .notInstalled, .queued, .downloading, .verifying, .installed:
            return false
        }
    }

    public var canCancel: Bool {
        switch self {
        case .queued, .downloading, .paused:
            return true
        case .notInstalled, .verifying, .installed, .failed:
            return false
        }
    }

    public var canDelete: Bool {
        isInstalled
    }

    public var bytesDownloaded: Int64 {
        switch self {
        case .notInstalled, .queued:
            return 0
        case .downloading(let bytes, _, _), .paused(let bytes, _):
            return bytes
        case .verifying(let total):
            return total
        case .installed(let size, _, _):
            return size
        case .failed(_, let resumable, _):
            return resumable
        }
    }

    public var totalBytes: Int64 {
        switch self {
        case .notInstalled, .queued:
            return 0
        case .downloading(_, let total, _), .paused(_, let total), .verifying(let total):
            return total
        case .installed(let size, _, _):
            return size
        case .failed(_, _, let total):
            return total
        }
    }

    public var fractionCompleted: Double {
        switch self {
        case .notInstalled, .queued:
            return 0
        case .downloading(let downloaded, let total, _),
             .paused(let downloaded, let total),
             .failed(_, let downloaded, let total):
            guard total > 0 else { return 0 }
            return min(1.0, max(0.0, Double(downloaded) / Double(total)))
        case .verifying, .installed:
            return 1.0
        }
    }

    public var percentCompleted: Int {
        Int((fractionCompleted * 100.0).rounded())
    }

    public var bytesPerSecond: Double? {
        if case .downloading(_, _, let rate) = self, rate > 0 {
            return rate
        }
        return nil
    }

    public var formattedSpeed: String? {
        guard let rate = bytesPerSecond else { return nil }
        return ByteFormatting.formatRate(bytesPerSecond: rate)
    }

    public var estimatedSecondsRemaining: TimeInterval? {
        guard case .downloading(let downloaded, let total, let rate) = self,
              rate > 0,
              total > downloaded
        else {
            return nil
        }
        return Double(total - downloaded) / rate
    }

    public var formattedETA: String? {
        guard let remaining = estimatedSecondsRemaining else { return nil }
        return DownloadFormatting.formatETA(seconds: remaining)
    }

    public var formattedProgressSummary: String {
        switch self {
        case .notInstalled:
            return "Not Downloaded"
        case .queued:
            return "Queued…"
        case .downloading(let downloaded, let total, let rate):
            let bytesPart = total > 0
                ? "\(ByteFormatting.formatBytes(downloaded)) / \(ByteFormatting.formatBytes(total))"
                : ByteFormatting.formatBytes(downloaded)
            if rate > 0 {
                let speedPart = ByteFormatting.formatRate(bytesPerSecond: rate)
                if let eta = formattedETA {
                    return "\(bytesPart) · \(speedPart) · \(eta)"
                }
                return "\(bytesPart) · \(speedPart)"
            }
            return bytesPart
        case .paused(let downloaded, let total):
            if total > 0 {
                return "Paused · \(ByteFormatting.formatBytes(downloaded)) / \(ByteFormatting.formatBytes(total)) (\(percentCompleted)%)"
            }
            return "Paused"
        case .verifying:
            return "Verifying SHA-256…"
        case .installed(let size, let verified, _):
            let badge = verified ? "SHA-256 Verified" : "Installed"
            return "\(ByteFormatting.formatBytes(size)) · \(badge)"
        case .failed(let message, _, _):
            return message
        }
    }
}

/// Events driving `DownloadStateMachine`.
public enum DownloadEvent: Sendable, Hashable {
    case enqueue(totalBytes: Int64)
    case progress(ModelDownloadProgress)
    case pause
    case resume(totalBytes: Int64)
    case beginVerification(totalBytes: Int64)
    case complete(sizeBytes: Int64, sha256Verified: Bool, installedAt: Date = Date())
    case fail(message: String)
    case cancel(clearPartialData: Bool)
    case delete
    case hydrateInstalled(InstalledModelRecord)
}

/// Pure, deterministic state machine managing model download lifecycles across the catalog.
public struct DownloadStateMachine: Sendable, Hashable {
    public private(set) var states: [String: DownloadState]

    public init(initialStates: [String: DownloadState] = [:]) {
        self.states = initialStates
    }

    public func state(for modelID: String) -> DownloadState {
        states[modelID] ?? .notInstalled
    }

    @discardableResult
    public mutating func apply(_ event: DownloadEvent, for modelID: String) -> DownloadState {
        let current = state(for: modelID)
        let next = Self.reduce(state: current, event: event)
        states[modelID] = next
        return next
    }

    public mutating func syncInstalledRecords(_ records: [String: InstalledModelRecord]) {
        for (modelID, record) in records {
            let current = state(for: modelID)
            if !current.isActive {
                states[modelID] = .installed(
                    sizeBytes: record.installedSizeBytes,
                    sha256Verified: record.sha256Verified,
                    installedAt: record.installedAt
                )
            }
        }
        // Any previously installed model no longer in records resets to notInstalled unless actively downloading/paused.
        for (modelID, current) in states {
            if current.isInstalled, records[modelID] == nil {
                states[modelID] = .notInstalled
            }
        }
    }

    /// Pure reducer transitioning a single model's download state.
    public static func reduce(state: DownloadState, event: DownloadEvent) -> DownloadState {
        switch event {
        case .enqueue(let totalBytes):
            switch state {
            case .installed:
                return state
            case .paused(let downloaded, let existingTotal):
                return .downloading(
                    bytesDownloaded: downloaded,
                    totalBytes: max(existingTotal, totalBytes),
                    bytesPerSecond: 0
                )
            case .failed(_, let resumable, let existingTotal) where resumable > 0:
                return .downloading(
                    bytesDownloaded: resumable,
                    totalBytes: max(existingTotal, totalBytes),
                    bytesPerSecond: 0
                )
            default:
                return .queued
            }

        case .progress(let progress):
            if progress.isVerifying {
                return .verifying(totalBytes: max(progress.totalBytes, progress.bytesDownloaded))
            }
            return .downloading(
                bytesDownloaded: progress.bytesDownloaded,
                totalBytes: progress.totalBytes,
                bytesPerSecond: progress.bytesPerSecond
            )

        case .pause:
            switch state {
            case .queued:
                return .paused(bytesDownloaded: 0, totalBytes: 0)
            case .downloading(let downloaded, let total, _):
                return .paused(bytesDownloaded: downloaded, totalBytes: total)
            default:
                return state
            }

        case .resume(let totalBytes):
            switch state {
            case .paused(let downloaded, let existingTotal):
                return .downloading(
                    bytesDownloaded: downloaded,
                    totalBytes: max(existingTotal, totalBytes),
                    bytesPerSecond: 0
                )
            case .failed(_, let resumable, let existingTotal):
                return .downloading(
                    bytesDownloaded: resumable,
                    totalBytes: max(existingTotal, totalBytes),
                    bytesPerSecond: 0
                )
            case .notInstalled:
                return .queued
            default:
                return state
            }

        case .beginVerification(let totalBytes):
            return .verifying(totalBytes: max(totalBytes, state.totalBytes))

        case .complete(let sizeBytes, let sha256Verified, let installedAt):
            return .installed(
                sizeBytes: max(0, sizeBytes),
                sha256Verified: sha256Verified,
                installedAt: installedAt
            )

        case .fail(let message):
            let resumable: Int64
            let total: Int64
            switch state {
            case .downloading(let downloaded, let expected, _),
                 .paused(let downloaded, let expected):
                resumable = downloaded
                total = expected
            case .verifying(let expected):
                resumable = 0
                total = expected
            case .failed(_, let prevResumable, let prevTotal):
                resumable = prevResumable
                total = prevTotal
            default:
                resumable = 0
                total = 0
            }
            return .failed(message: message, resumableBytes: resumable, totalBytes: total)

        case .cancel(let clearPartialData):
            if clearPartialData {
                return .notInstalled
            }
            switch state {
            case .downloading(let downloaded, let total, _) where downloaded > 0:
                return .paused(bytesDownloaded: downloaded, totalBytes: total)
            case .paused:
                return state
            default:
                return .notInstalled
            }

        case .delete:
            return .notInstalled

        case .hydrateInstalled(let record):
            return .installed(
                sizeBytes: record.installedSizeBytes,
                sha256Verified: record.sha256Verified,
                installedAt: record.installedAt
            )
        }
    }
}

/// Exponential moving-average throughput estimator for smooth download speed and ETA readouts.
public struct DownloadSpeedEstimator: Sendable, Hashable {
    private var lastBytes: Int64?
    private var lastTimestamp: TimeInterval?
    public private(set) var smoothedBytesPerSecond: Double = 0
    private let alpha: Double

    public init(smoothingFactor: Double = 0.3) {
        self.alpha = min(1.0, max(0.05, smoothingFactor))
    }

    @discardableResult
    public mutating func record(bytesDownloaded: Int64, timestamp: TimeInterval) -> Double {
        defer {
            lastBytes = bytesDownloaded
            lastTimestamp = timestamp
        }
        guard let prevBytes = lastBytes, let prevTime = lastTimestamp else {
            return smoothedBytesPerSecond
        }
        let dt = timestamp - prevTime
        let dBytes = bytesDownloaded - prevBytes
        guard dt > 0.001, dBytes >= 0 else {
            return smoothedBytesPerSecond
        }
        let instantRate = Double(dBytes) / dt
        if smoothedBytesPerSecond <= 0 {
            smoothedBytesPerSecond = instantRate
        } else {
            smoothedBytesPerSecond = alpha * instantRate + (1.0 - alpha) * smoothedBytesPerSecond
        }
        return smoothedBytesPerSecond
    }

    public mutating func reset() {
        lastBytes = nil
        lastTimestamp = nil
        smoothedBytesPerSecond = 0
    }
}

/// Deterministic ETA formatting helpers for download progress views.
public enum DownloadFormatting: Sendable {
    public static func formatETA(seconds: TimeInterval) -> String {
        guard seconds.isFinite, seconds >= 0 else { return "Calculating…" }
        let total = Int(seconds.rounded())
        if total < 60 {
            return "\(max(1, total))s left"
        }
        let hours = total / 3600
        let minutes = (total % 3600) / 60
        let secs = total % 60
        if hours > 0 {
            return "\(hours)h \(minutes)m left"
        }
        if secs == 0 {
            return "\(minutes)m left"
        }
        return "\(minutes)m \(secs)s left"
    }
}

/// Pure local SHA-256 verification helper supporting Apple CryptoKit acceleration and a
/// zero-dependency FIPS 180-4 Swift fallback for cross-platform tests.
public enum SHA256Verifier: Sendable {
    public static func isValidSHA256Hex(_ value: String) -> Bool {
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count == 64 else { return false }
        return trimmed.unicodeScalars.allSatisfy { scalar in
            (scalar.value >= 48 && scalar.value <= 57) || // 0-9
            (scalar.value >= 65 && scalar.value <= 70) || // A-F
            (scalar.value >= 97 && scalar.value <= 102)   // a-f
        }
    }

    public static func hexDigest(of data: Data) -> String {
        #if canImport(CryptoKit)
        let digest = CryptoKit.SHA256.hash(data: data)
        return digest.map { String(format: "%02x", $0) }.joined()
        #else
        return pureSwiftHexDigest(of: data)
        #endif
    }

    public static func hexDigest(ofFileAt url: URL, chunkSize: Int = 1_048_576) throws -> String {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        let readSize = max(4_096, chunkSize)

        #if canImport(CryptoKit)
        var hasher = CryptoKit.SHA256()
        while let chunk = try handle.read(upToCount: readSize), !chunk.isEmpty {
            hasher.update(data: chunk)
        }
        let digest = hasher.finalize()
        return digest.map { String(format: "%02x", $0) }.joined()
        #else
        var hasher = PureSHA256Hasher()
        while let chunk = try handle.read(upToCount: readSize), !chunk.isEmpty {
            hasher.update(chunk)
        }
        return hasher.finalizeHex()
        #endif
    }

    public static func verify(data: Data, expectedHex: String) -> Bool {
        let normalizedExpected = expectedHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard isValidSHA256Hex(normalizedExpected) else { return false }
        return hexDigest(of: data) == normalizedExpected
    }

    public static func verify(fileAt url: URL, expectedHex: String) throws -> Bool {
        let normalizedExpected = expectedHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard isValidSHA256Hex(normalizedExpected) else { return false }
        return try hexDigest(ofFileAt: url) == normalizedExpected
    }

    /// Pure Swift FIPS 180-4 SHA-256 digest (exposed for deterministic cross-platform testing).
    public static func pureSwiftHexDigest(of data: Data) -> String {
        var hasher = PureSHA256Hasher()
        hasher.update(data)
        return hasher.finalizeHex()
    }
}

private struct PureSHA256Hasher {
    private static let k: [UInt32] = [
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
        0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
        0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
        0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
    ]

    private var h: [UInt32] = [
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
        0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
    ]
    private var buffer: [UInt8] = []
    private var totalByteCount: UInt64 = 0

    mutating func update(_ data: Data) {
        totalByteCount &+= UInt64(data.count)
        buffer.append(contentsOf: data)
        while buffer.count >= 64 {
            let block = Array(buffer.prefix(64))
            buffer.removeFirst(64)
            process(block: block)
        }
    }

    mutating func finalizeHex() -> String {
        let totalBits = totalByteCount &* 8
        buffer.append(0x80)
        while (buffer.count % 64) != 56 {
            buffer.append(0x00)
        }
        for shift in stride(from: 56, through: 0, by: -8) {
            buffer.append(UInt8((totalBits >> UInt64(shift)) & 0xff))
        }
        while buffer.count >= 64 {
            let block = Array(buffer.prefix(64))
            buffer.removeFirst(64)
            process(block: block)
        }

        let hexChars = Array("0123456789abcdef")
        var output = ""
        output.reserveCapacity(64)
        for word in h {
            for shift in stride(from: 28, through: 0, by: -4) {
                let nibble = Int((word >> UInt32(shift)) & 0xf)
                output.append(hexChars[nibble])
            }
        }
        return output
    }

    private mutating func process(block: [UInt8]) {
        var w = [UInt32](repeating: 0, count: 64)
        for i in 0..<16 {
            let base = i * 4
            w[i] = (UInt32(block[base]) << 24)
                | (UInt32(block[base + 1]) << 16)
                | (UInt32(block[base + 2]) << 8)
                | UInt32(block[base + 3])
        }
        for i in 16..<64 {
            let s0 = rightRotate(w[i - 15], by: 7) ^ rightRotate(w[i - 15], by: 18) ^ (w[i - 15] >> 3)
            let s1 = rightRotate(w[i - 2], by: 17) ^ rightRotate(w[i - 2], by: 19) ^ (w[i - 2] >> 10)
            w[i] = w[i - 16] &+ s0 &+ w[i - 7] &+ s1
        }

        var a = h[0], b = h[1], c = h[2], d = h[3]
        var e = h[4], f = h[5], g = h[6], hh = h[7]

        for i in 0..<64 {
            let s1 = rightRotate(e, by: 6) ^ rightRotate(e, by: 11) ^ rightRotate(e, by: 25)
            let ch = (e & f) ^ ((~e) & g)
            let temp1 = hh &+ s1 &+ ch &+ Self.k[i] &+ w[i]
            let s0 = rightRotate(a, by: 2) ^ rightRotate(a, by: 13) ^ rightRotate(a, by: 22)
            let maj = (a & b) ^ (a & c) ^ (b & c)
            let temp2 = s0 &+ maj

            hh = g
            g = f
            f = e
            e = d &+ temp1
            d = c
            c = b
            b = a
            a = temp1 &+ temp2
        }

        h[0] = h[0] &+ a
        h[1] = h[1] &+ b
        h[2] = h[2] &+ c
        h[3] = h[3] &+ d
        h[4] = h[4] &+ e
        h[5] = h[5] &+ f
        h[6] = h[6] &+ g
        h[7] = h[7] &+ hh
    }

    private func rightRotate(_ value: UInt32, by bits: UInt32) -> UInt32 {
        (value >> bits) | (value << (32 - bits))
    }
}
