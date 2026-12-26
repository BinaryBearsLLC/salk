import Foundation

/// User-selectable KV-cache quantization strategy for local LLM loading.
public enum KVCacheCompressionMode: String, Codable, Sendable, CaseIterable, Hashable, Identifiable {
    case auto
    case turboQuant
    case q8_0
    case q4_0
    case f16

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .auto: "Auto (TurboQuant → Metal Q8/Q4)"
        case .turboQuant: "TurboQuant (TBQ4 / PQ4)"
        case .q8_0: "Q8_0 (Metal Flash Attention)"
        case .q4_0: "Q4_0 (Compact Metal FA)"
        case .f16: "FP16 (Uncompressed)"
        }
    }

    public var shortName: String {
        switch self {
        case .auto: "Auto"
        case .turboQuant: "TurboQuant"
        case .q8_0: "Q8_0"
        case .q4_0: "Q4_0"
        case .f16: "FP16"
        }
    }

    public var summary: String {
        switch self {
        case .auto:
            "Tries TurboQuant when supported by the runtime and gracefully falls back to Metal Flash Attention Q8_0 / Q4_0."
        case .turboQuant:
            "Requests TBQ4_0 / PQ4_0 quantized KV cache with automatic fallback to Metal Q8_0 if unavailable on the GPU backend."
        case .q8_0:
            "8-bit quantized KV cache with Metal Flash Attention. High quality with ~50% lower KV RAM than FP16."
        case .q4_0:
            "4-bit quantized KV cache with Metal Flash Attention. Best fit for longer contexts on 8 GB iPhones."
        case .f16:
            "Full 16-bit floating-point KV cache. Highest memory footprint; recommended only for 12 GB+ devices or short contexts."
        }
    }
}

/// Safe context window presets scaled for 8 GB and 12 GB+ Apple Silicon iPhones.
public enum ContextWindowPreset: Int, Codable, Sendable, CaseIterable, Hashable, Identifiable, Comparable {
    case compact4K = 4096
    case standard8K = 8192
    case extended16K = 16384
    case large32K = 32768
    case ultra64K = 65536

    public var id: Int { rawValue }

    public var tokenCount: Int { rawValue }

    public var displayName: String {
        switch self {
        case .compact4K: "4K"
        case .standard8K: "8K"
        case .extended16K: "16K"
        case .large32K: "32K"
        case .ultra64K: "64K"
        }
    }

    public var subtitle: String {
        switch self {
        case .compact4K: "Lowest RAM · Snappy & light"
        case .standard8K: "Balanced default for 8 GB iPhones"
        case .extended16K: "Longer chats · Best with Q8/Q4 KV cache"
        case .large32K: "Extended context · Recommended for 12 GB+ RAM"
        case .ultra64K: "Ultra-long context · Requires Extended SSD mode"
        }
    }

    public var recommendedMinimumRAMGB: Int {
        switch self {
        case .compact4K: 6
        case .standard8K: 8
        case .extended16K: 8
        case .large32K: 12
        case .ultra64K: 12
        }
    }

    public static func < (lhs: ContextWindowPreset, rhs: ContextWindowPreset) -> Bool {
        lhs.rawValue < rhs.rawValue
    }

    /// Recommended default context window for the given physical RAM.
    public static func recommended(forPhysicalMemoryBytes bytes: UInt64) -> ContextWindowPreset {
        if bytes >= MemoryBudgetGuard.highMemoryTierThresholdBytes {
            return .extended16K
        } else if bytes >= MemoryBudgetGuard.recommendedMinimumPhysicalRAMBytes {
            return .standard8K
        } else {
            return .compact4K
        }
    }

    /// Maximum safe context window preset for the given physical RAM (and optional SSD disk extension).
    /// Caps 8 GB iOS devices at 16K even with Extended SSD to guarantee Jetsam safety alongside Qwen 3.5 4B.
    public static func maximumSafe(
        forPhysicalMemoryBytes bytes: UInt64,
        allowDiskExtension: Bool = false,
        freeDiskSpaceBytes: Int64 = 0
    ) -> ContextWindowPreset {
        let ssdUnlocked = allowDiskExtension && freeDiskSpaceBytes >= 6_000_000_000
        if bytes >= MemoryBudgetGuard.highMemoryTierThresholdBytes {
            return ssdUnlocked ? .ultra64K : .large32K
        } else if bytes >= MemoryBudgetGuard.recommendedMinimumPhysicalRAMBytes {
            return .extended16K
        } else {
            return ssdUnlocked ? .extended16K : .standard8K
        }
    }

    /// Returns all context presets safe to expose for the device's physical memory.
    public static func safePresets(
        forPhysicalMemoryBytes bytes: UInt64,
        allowDiskExtension: Bool = false,
        freeDiskSpaceBytes: Int64 = 0
    ) -> [ContextWindowPreset] {
        let ceiling = maximumSafe(
            forPhysicalMemoryBytes: bytes,
            allowDiskExtension: allowDiskExtension,
            freeDiskSpaceBytes: freeDiskSpaceBytes
        )
        return allCases.filter { $0 <= ceiling }
    }

    /// Clamps this preset so it does not exceed the safe ceiling for the device's physical RAM.
    public func clamped(
        forPhysicalMemoryBytes bytes: UInt64,
        allowDiskExtension: Bool = false,
        freeDiskSpaceBytes: Int64 = 0
    ) -> ContextWindowPreset {
        min(
            self,
            Self.maximumSafe(
                forPhysicalMemoryBytes: bytes,
                allowDiskExtension: allowDiskExtension,
                freeDiskSpaceBytes: freeDiskSpaceBytes
            )
        )
    }
}

/// One concrete KV-cache and Flash Attention configuration attempted when loading an LLM.
public struct KVCacheLoadAttempt: Codable, Sendable, Hashable {
    public let cacheTypeK: String
    public let cacheTypeV: String
    public let flashAttention: String
    public let displayLabel: String

    public init(
        cacheTypeK: String,
        cacheTypeV: String,
        flashAttention: String,
        displayLabel: String
    ) {
        self.cacheTypeK = cacheTypeK
        self.cacheTypeV = cacheTypeV
        self.flashAttention = flashAttention
        self.displayLabel = displayLabel
    }

    public var isTurboQuant: Bool {
        cacheTypeK == "tbq4_0" || cacheTypeV == "pq4_0"
    }

    public static let turboQuant = KVCacheLoadAttempt(
        cacheTypeK: "tbq4_0",
        cacheTypeV: "pq4_0",
        flashAttention: "on",
        displayLabel: "TurboQuant TBQ4/PQ4 (FA)"
    )

    public static let q8MetalFA = KVCacheLoadAttempt(
        cacheTypeK: "q8_0",
        cacheTypeV: "q8_0",
        flashAttention: "on",
        displayLabel: "Q8_0 (Metal FA)"
    )

    public static let q4MetalFA = KVCacheLoadAttempt(
        cacheTypeK: "q4_0",
        cacheTypeV: "q4_0",
        flashAttention: "on",
        displayLabel: "Q4_0 (Metal FA)"
    )

    public static let f16MetalFA = KVCacheLoadAttempt(
        cacheTypeK: "f16",
        cacheTypeV: "f16",
        flashAttention: "on",
        displayLabel: "FP16 (Metal FA)"
    )

    public static let f16Auto = KVCacheLoadAttempt(
        cacheTypeK: "f16",
        cacheTypeV: "f16",
        flashAttention: "auto",
        displayLabel: "FP16 (Auto)"
    )
}

/// Disk-backed checkpoint settings required for Qwen3.5's 3:1 hybrid Gated DeltaNet architecture
/// so checkpoint buffers stay off host RAM on mobile devices.
public struct HybridCheckpointConfig: Codable, Sendable, Hashable {
    public let cacheCheckpointStorage: String
    public let cacheCheckpoints: Int
    public let cacheRamMib: Int
    public let cacheCheckpointsMaxBytes: Int
    public let fit: Bool
    public let fitCtx: Int

    public init(
        cacheCheckpointStorage: String = "disk",
        cacheCheckpoints: Int = 1,
        cacheRamMib: Int = 0,
        cacheCheckpointsMaxBytes: Int = 536_870_912,
        fit: Bool = true,
        fitCtx: Int = 4096
    ) {
        self.cacheCheckpointStorage = cacheCheckpointStorage
        self.cacheCheckpoints = cacheCheckpoints
        self.cacheRamMib = cacheRamMib
        self.cacheCheckpointsMaxBytes = cacheCheckpointsMaxBytes
        self.fit = fit
        self.fitCtx = fitCtx
    }

    public static let diskBackedDefault = HybridCheckpointConfig()

    public static let diskExtended = HybridCheckpointConfig(
        cacheCheckpointStorage: "disk",
        cacheCheckpoints: 3,
        cacheRamMib: 0,
        cacheCheckpointsMaxBytes: 1_073_741_824,
        fit: true,
        fitCtx: 4096
    )
}

/// Resilient KV-cache loading policy producing an ordered fallback ladder and Qwen3.5 checkpoint config.
public struct KVCachePolicy: Codable, Sendable, Hashable {
    public let mode: KVCacheCompressionMode
    public let checkpointConfig: HybridCheckpointConfig

    public init(
        mode: KVCacheCompressionMode = .auto,
        checkpointConfig: HybridCheckpointConfig = .diskBackedDefault
    ) {
        self.mode = mode
        self.checkpointConfig = checkpointConfig
    }

    public static let `default` = KVCachePolicy()

    /// Produces the ordered list of KV-cache configurations to attempt until model loading succeeds.
    /// - Parameter tightMemory: When true (e.g., low available RAM or large context on 8 GB device),
    ///   prioritizes `q4_0` ahead of `q8_0` in `.auto` mode to minimize Jetsam pressure.
    public func loadAttempts(tightMemory: Bool = false) -> [KVCacheLoadAttempt] {
        switch mode {
        case .auto:
            if tightMemory {
                return [.turboQuant, .q4MetalFA, .q8MetalFA, .f16Auto]
            } else {
                return [.turboQuant, .q8MetalFA, .q4MetalFA, .f16Auto]
            }
        case .turboQuant:
            return [.turboQuant, .q8MetalFA, .q4MetalFA]
        case .q8_0:
            return [.q8MetalFA, .q4MetalFA, .f16Auto]
        case .q4_0:
            return [.q4MetalFA, .q8MetalFA, .f16Auto]
        case .f16:
            return [.f16MetalFA, .f16Auto]
        }
    }

    /// Resolves a requested context window safely against the device's physical memory ceiling.
    public func resolvedContextWindow(
        requested: ContextWindowPreset,
        physicalMemoryBytes: UInt64
    ) -> ContextWindowPreset {
        requested.clamped(forPhysicalMemoryBytes: physicalMemoryBytes)
    }
}
