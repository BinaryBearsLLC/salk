import Foundation

/// Persisted registry record for an experimental user-added GGUF model (matches KMP `CustomModelEntry`).
public struct CustomModelEntry: Identifiable, Codable, Sendable, Hashable {
    public let id: String
    public let displayName: String
    public let localFileName: String
    public let sourceUrl: String?
    public let fileSizeBytes: Int64
    public let quantization: String
    public let parameterEstimate: String
    public let addedAtEpochMs: Int64

    public init(
        id: String,
        displayName: String,
        localFileName: String,
        sourceUrl: String? = nil,
        fileSizeBytes: Int64,
        quantization: String = "GGUF",
        parameterEstimate: String = "Custom",
        addedAtEpochMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000.0)
    ) {
        self.id = id
        self.displayName = displayName
        self.localFileName = localFileName
        self.sourceUrl = sourceUrl
        self.fileSizeBytes = max(0, fileSizeBytes)
        self.quantization = quantization
        self.parameterEstimate = parameterEstimate
        self.addedAtEpochMs = addedAtEpochMs
    }

    public func toModelDescriptor(localFileURL: URL) -> ModelDescriptor {
        let estimatedRAM = Int64(Double(max(fileSizeBytes, 256_000_000)) * 1.35) + 600_000_000
        return ModelDescriptor(
            id: id,
            qvacConstantName: id,
            modelId: localFileName,
            src: localFileURL.path,
            registryPath: localFileName,
            registrySource: "local",
            expectedSize: fileSizeBytes,
            companionSize: 0,
            sha256Checksum: "",
            addon: "llm",
            engine: "llamacpp-completion",
            quantization: quantization,
            parameterCount: parameterEstimate,
            category: .chat,
            displayName: displayName,
            shortName: displayName,
            tagline: "Experimental custom GGUF model",
            summary: "User-added third-party GGUF model (\(quantization), \(ByteFormatting.formatShort(fileSizeBytes))).",
            isDefault: false,
            isRecommendedFor8GB: estimatedRAM <= 5_200_000_000,
            minimumRecommendedRAMBytes: estimatedRAM,
            estimatedActiveRAMBytes: estimatedRAM,
            supportsCoreMLANE: false,
            supportsThinking: true,
            supportsStreamingVoice: false,
            isCustom: true,
            customLocalPath: localFileURL.path,
            customSourceUrl: sourceUrl
        )
    }
}

public enum CustomModelCompatibility: String, Codable, Sendable, Hashable {
    case compatible = "COMPATIBLE"
    case tightWarning = "TIGHT_WARNING"
    case incompatible = "INCOMPATIBLE"

    public var displayLabel: String {
        switch self {
        case .compatible: "Compatible"
        case .tightWarning: "Tight — may be slow"
        case .incompatible: "Too large / Incompatible"
        }
    }
}

public struct CustomModelPrecheckResult: Codable, Sendable, Hashable {
    public let compatibility: CustomModelCompatibility
    public let normalizedUrl: String?
    public let suggestedName: String
    public let quantization: String
    public let parameterEstimate: String
    public let fileSizeBytes: Int64
    public let hasGgufHeader: Bool
    public let freeDiskOk: Bool
    public let ramSummary: String
    public let warnings: [String]
    public let blockingReasons: [String]

    public init(
        compatibility: CustomModelCompatibility,
        normalizedUrl: String? = nil,
        suggestedName: String,
        quantization: String,
        parameterEstimate: String,
        fileSizeBytes: Int64,
        hasGgufHeader: Bool,
        freeDiskOk: Bool,
        ramSummary: String,
        warnings: [String] = [],
        blockingReasons: [String] = []
    ) {
        self.compatibility = compatibility
        self.normalizedUrl = normalizedUrl
        self.suggestedName = suggestedName
        self.quantization = quantization
        self.parameterEstimate = parameterEstimate
        self.fileSizeBytes = fileSizeBytes
        self.hasGgufHeader = hasGgufHeader
        self.freeDiskOk = freeDiskOk
        self.ramSummary = ramSummary
        self.warnings = warnings
        self.blockingReasons = blockingReasons
    }

    public var canProceed: Bool {
        compatibility != .incompatible && blockingReasons.isEmpty
    }
}

/// Pure-Swift custom GGUF validator matching KMP `CustomModelValidator` (used as fallback when `SalkShared` isn't linked).
public enum CustomModelValidator: Sendable {
    private static let ggufMagic: [UInt8] = [0x47, 0x47, 0x55, 0x46] // "GGUF"

    public static func isGgufMagicHeader(_ bytes: Data) -> Bool {
        guard bytes.count >= 4 else { return false }
        return bytes.prefix(4).elementsEqual(ggufMagic)
    }

    public static func normalizeDownloadUrl(_ raw: String) -> String? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty,
              let url = URL(string: trimmed),
              url.scheme?.lowercased() == "https",
              let host = url.host, !host.isEmpty else {
            return nil
        }
        if host.lowercased().contains("huggingface.co"), trimmed.contains("/blob/") {
            return trimmed.replacingOccurrences(of: "/blob/", with: "/resolve/")
        }
        return trimmed
    }

    public static func inferQuantization(from filename: String) -> String {
        let upper = filename.uppercased()
        let patterns = [
            "IQ2_XXS", "IQ2_XS", "IQ2_S", "IQ2_M",
            "IQ3_XXS", "IQ3_XS", "IQ3_S", "IQ3_M",
            "IQ4_XS", "IQ4_NL",
            "Q2_K", "Q3_K_S", "Q3_K_M", "Q3_K_L",
            "Q4_0", "Q4_1", "Q4_K_S", "Q4_K_M",
            "Q5_0", "Q5_1", "Q5_K_S", "Q5_K_M",
            "Q6_K", "Q8_0", "F16", "BF16", "MXFP4",
        ]
        for token in patterns where upper.contains(token) {
            return token
        }
        return "GGUF"
    }

    public static func inferParameterCount(from filename: String) -> String {
        let regex = try! NSRegularExpression(pattern: #"(?i)(?:^|[-_\s.])(\d+(?:\.\d+)?[BM])(?:$|[-_\s.])"#)
        let ns = filename as NSString
        if let match = regex.firstMatch(in: filename, range: NSRange(location: 0, length: ns.length)),
           match.numberOfRanges > 1 {
            return ns.substring(with: match.range(at: 1)).uppercased()
        }
        return "Custom"
    }

    public static func suggestedDisplayName(from filename: String) -> String {
        let base = URL(fileURLWithPath: filename).deletingPathExtension().lastPathComponent
        let cleaned = base
            .replacingOccurrences(of: "_", with: " ")
            .replacingOccurrences(of: "-", with: " ")
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        return cleaned.isEmpty ? "Custom Model" : String(cleaned.prefix(48))
    }

    public static func evaluateCompatibility(
        filename: String,
        fileSizeBytes: Int64,
        hasGgufHeader: Bool,
        physicalRamBytes: UInt64,
        availableRamBytes: UInt64,
        freeDiskBytes: Int64,
        normalizedUrl: String? = nil
    ) -> CustomModelPrecheckResult {
        let quant = inferQuantization(from: filename)
        let params = inferParameterCount(from: filename)
        let name = suggestedDisplayName(from: filename)

        var warnings: [String] = []
        var blocking: [String] = []

        if !hasGgufHeader {
            blocking.append("File is not a valid GGUF model (missing GGUF magic header).")
        }
        if fileSizeBytes <= 0 {
            blocking.append("Model file size could not be verified or is empty.")
        }

        let requiredDisk = MemoryBudgetGuard.requiredDiskSpaceBytes(forExpectedModelSize: max(0, fileSizeBytes))
        let freeDiskOk = freeDiskBytes >= requiredDisk
        if !freeDiskOk {
            blocking.append(
                "Not enough free storage: needs \(ByteFormatting.formatShort(requiredDisk)), " +
                    "available \(ByteFormatting.formatShort(freeDiskBytes))."
            )
        }

        let estimatedActiveBytes = Double(max(0, fileSizeBytes)) * 1.35 + 600_000_000.0
        let physicalDouble = Double(max(1, physicalRamBytes))
        let ramFraction = estimatedActiveBytes / physicalDouble
        let ramGB = physicalDouble / 1_073_741_824.0
        let estGB = estimatedActiveBytes / 1_073_741_824.0
        let ramSummary = String(
            format: "~%.1f GB estimated active RAM on %.0f GB iPhone",
            locale: Locale(identifier: "en_US_POSIX"),
            estGB,
            ramGB.rounded()
        )

        if ramFraction > 0.78 {
            blocking.append("Estimated active memory (\(String(format: "%.1f GB", locale: Locale(identifier: "en_US_POSIX"), estGB))) exceeds safe iOS memory limits for this device.")
        } else if ramFraction > 0.58 || (availableRamBytes > 0 && estimatedActiveBytes > Double(availableRamBytes) * 0.95) {
            warnings.append("Tight RAM fit: responses may be slower and longer chats may need a smaller context window.")
        }

        if !filename.lowercased().hasSuffix(".gguf") {
            warnings.append("Filename does not end with .gguf, though the GGUF header was checked.")
        }

        let compatibility: CustomModelCompatibility
        if !blocking.isEmpty {
            compatibility = .incompatible
        } else if !warnings.isEmpty {
            compatibility = .tightWarning
        } else {
            compatibility = .compatible
        }

        return CustomModelPrecheckResult(
            compatibility: compatibility,
            normalizedUrl: normalizedUrl,
            suggestedName: name,
            quantization: quant,
            parameterEstimate: params,
            fileSizeBytes: fileSizeBytes,
            hasGgufHeader: hasGgufHeader,
            freeDiskOk: freeDiskOk,
            ramSummary: ramSummary,
            warnings: warnings,
            blockingReasons: blocking
        )
    }
}

public enum CustomModelRegistryCodec: Sendable {
    public static func encode(_ entries: [CustomModelEntry]) throws -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        let data = try encoder.encode(entries)
        return String(decoding: data, as: UTF8.self)
    }

    public static func decode(_ rawJson: String) -> [CustomModelEntry] {
        guard let data = rawJson.data(using: .utf8),
              let decoded = try? JSONDecoder().decode([CustomModelEntry].self, from: data) else {
            return []
        }
        return decoded
    }
}
