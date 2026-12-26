import Foundation

/// Coarse hardware memory tier used to tailor default models and context limits.
public enum MemoryTier: String, Codable, Sendable, Hashable {
    case constrainedUnder8GB
    case standard8GB
    case high12GBPlus

    public var displayName: String {
        switch self {
        case .constrainedUnder8GB: "Under 8 GB"
        case .standard8GB: "8 GB Class"
        case .high12GBPlus: "12 GB+ Class"
        }
    }
}

/// Device memory pressure classification mapped from system warnings and dispatch pressure sources.
public enum MemoryPressureLevel: String, Codable, Sendable, Hashable, Comparable {
    case nominal
    case warning
    case critical

    private var severity: Int {
        switch self {
        case .nominal: 0
        case .warning: 1
        case .critical: 2
        }
    }

    public static func < (lhs: MemoryPressureLevel, rhs: MemoryPressureLevel) -> Bool {
        lhs.severity < rhs.severity
    }
}

/// Ordered recovery actions executed by the runtime under memory pressure.
public enum MemoryRecoveryAction: String, Codable, Sendable, Hashable, CaseIterable {
    case unloadIdleVoice
    case clearAutoCaches
    case unloadLLM
}

/// Classification of current conversation token usage relative to the active context window.
public enum ContextUsageLevel: String, Codable, Sendable, Hashable {
    case normal
    case warning
    case critical
    case overflow
}

/// Snapshot of prompt/context budget utilization for the composer meter and trim guard.
public struct ContextBudgetStatus: Codable, Sendable, Hashable {
    public let usedTokens: Int
    public let maxTokens: Int
    public let reservedResponseTokens: Int
    public let effectivePromptLimit: Int
    public let fractionUsed: Double
    public let percentUsed: Int
    public let level: ContextUsageLevel
    public let shouldOfferTrim: Bool

    public init(
        usedTokens: Int,
        maxTokens: Int,
        reservedResponseTokens: Int,
        effectivePromptLimit: Int,
        fractionUsed: Double,
        percentUsed: Int,
        level: ContextUsageLevel,
        shouldOfferTrim: Bool
    ) {
        self.usedTokens = usedTokens
        self.maxTokens = maxTokens
        self.reservedResponseTokens = reservedResponseTokens
        self.effectivePromptLimit = effectivePromptLimit
        self.fractionUsed = fractionUsed
        self.percentUsed = percentUsed
        self.level = level
        self.shouldOfferTrim = shouldOfferTrim
    }
}

/// Result of pre-download free-storage verification.
public struct DiskSpaceAssessment: Codable, Sendable, Hashable {
    public let expectedModelBytes: Int64
    public let requiredFreeBytes: Int64
    public let availableFreeBytes: Int64
    public let hasSufficientSpace: Bool
    public let shortfallBytes: Int64

    public init(
        expectedModelBytes: Int64,
        requiredFreeBytes: Int64,
        availableFreeBytes: Int64,
        hasSufficientSpace: Bool,
        shortfallBytes: Int64
    ) {
        self.expectedModelBytes = expectedModelBytes
        self.requiredFreeBytes = requiredFreeBytes
        self.availableFreeBytes = availableFreeBytes
        self.hasSufficientSpace = hasSufficientSpace
        self.shortfallBytes = shortfallBytes
    }
}

/// Output of sliding-window history trimming when approaching context limits.
public struct HistoryTrimResult: Sendable, Hashable {
    public let keptTurns: [ChatTurn]
    public let droppedTurnCount: Int
    public let estimatedTokensBefore: Int
    public let estimatedTokensAfter: Int

    public init(
        keptTurns: [ChatTurn],
        droppedTurnCount: Int,
        estimatedTokensBefore: Int,
        estimatedTokensAfter: Int
    ) {
        self.keptTurns = keptTurns
        self.droppedTurnCount = droppedTurnCount
        self.estimatedTokensBefore = estimatedTokensBefore
        self.estimatedTokensAfter = estimatedTokensAfter
    }

    public var didTrim: Bool { droppedTurnCount > 0 }
}

/// Pure, deterministic memory, disk, and context-window guardrails for offline iOS inference.
public enum MemoryBudgetGuard: Sendable {
    /// Physical RAM floor for optimal 4B + Voice operation (~7.5 GB accommodates 8 GB iPhones).
    public static let recommendedMinimumPhysicalRAMBytes: UInt64 = 7_500_000_000
    /// Physical RAM threshold for 12 GB+ Apple Silicon iPhones.
    public static let highMemoryTierThresholdBytes: UInt64 = 11_000_000_000
    /// Multiplier applied to expected model size for download staging and extraction headroom.
    public static let diskHeadroomMultiplier: Double = 1.25
    /// Fixed minimum free-space buffer kept on disk in bytes (500 MB).
    public static let diskSafetyFloorBytes: Int64 = 500_000_000
    /// Fraction of effective context budget at which a warning badge appears.
    public static let contextWarningThreshold: Double = 0.80
    /// Fraction of effective context budget at which proactive trimming is recommended.
    public static let contextCriticalThreshold: Double = 0.90
    /// Available memory threshold below which tight-memory KV fallback is preferred (2.0 GB).
    public static let tightAvailableRAMThresholdBytes: UInt64 = 2_000_000_000
    /// Available memory threshold below which idle voice models should be proactively unloaded (1.2 GB).
    public static let lowAvailableRAMUnloadThresholdBytes: UInt64 = 1_200_000_000

    // MARK: - Device RAM Classification

    public static func isBelowRecommendedRAM(physicalMemoryBytes: UInt64) -> Bool {
        physicalMemoryBytes < recommendedMinimumPhysicalRAMBytes
    }

    public static func memoryTier(forPhysicalMemoryBytes bytes: UInt64) -> MemoryTier {
        if bytes >= highMemoryTierThresholdBytes {
            return .high12GBPlus
        } else if bytes >= recommendedMinimumPhysicalRAMBytes {
            return .standard8GB
        } else {
            return .constrainedUnder8GB
        }
    }

    public static func isTightMemory(availableMemoryBytes: UInt64) -> Bool {
        availableMemoryBytes > 0 && availableMemoryBytes < tightAvailableRAMThresholdBytes
    }

    /// Picks the largest safe context window automatically given physical RAM, live free RAM,
    /// and optional SSD disk extension.
    public static func optimalContextWindow(
        physicalMemoryBytes: UInt64,
        availableMemoryBytes: UInt64,
        model: ModelDescriptor,
        kvCacheMode: KVCacheCompressionMode = .auto,
        modelAlreadyLoaded: Bool = false,
        allowDiskExtension: Bool = false,
        freeDiskSpaceBytes: Int64 = 0
    ) -> ContextWindowPreset {
        let ceiling = ContextWindowPreset.maximumSafe(
            forPhysicalMemoryBytes: physicalMemoryBytes,
            allowDiskExtension: allowDiskExtension,
            freeDiskSpaceBytes: freeDiskSpaceBytes
        )
        if allowDiskExtension && freeDiskSpaceBytes >= 6_000_000_000 {
            if physicalMemoryBytes >= highMemoryTierThresholdBytes {
                return min(.large32K, ceiling)
            } else if physicalMemoryBytes >= recommendedMinimumPhysicalRAMBytes {
                return min(.extended16K, ceiling)
            }
        }
        if isTightMemory(availableMemoryBytes: availableMemoryBytes) && !modelAlreadyLoaded {
            return .compact4K
        }
        let recommended = ContextWindowPreset.recommended(forPhysicalMemoryBytes: physicalMemoryBytes)
        if kvCacheMode == .f16 && physicalMemoryBytes < highMemoryTierThresholdBytes {
            return min(.compact4K, ceiling)
        }
        if model.estimatedActiveRAMBytes > Int64(physicalMemoryBytes / 2) && !allowDiskExtension {
            return min(.standard8K, ceiling)
        }
        return min(recommended, ceiling)
    }

    /// Ordered descending context sizes to try when loading an LLM so tight RAM or Jetsam limits
    /// fall back gracefully instead of failing hard.
    public static func contextFallbackLadder(
        requestedTokens: Int,
        physicalMemoryBytes: UInt64,
        availableMemoryBytes: UInt64,
        model: ModelDescriptor,
        kvCacheMode: KVCacheCompressionMode = .auto,
        allowDiskExtension: Bool = false,
        freeDiskSpaceBytes: Int64 = 0
    ) -> [Int] {
        let ceiling = ContextWindowPreset.maximumSafe(
            forPhysicalMemoryBytes: physicalMemoryBytes,
            allowDiskExtension: allowDiskExtension,
            freeDiskSpaceBytes: freeDiskSpaceBytes
        ).tokenCount
        let clampedStart = max(2048, min(requestedTokens, ceiling))
        let standardSteps = [65536, 32768, 16384, 8192, 4096, 2048]
        var ladder: [Int] = [clampedStart]
        for step in standardSteps where step < clampedStart {
            if !ladder.contains(step) {
                ladder.append(step)
            }
        }
        return ladder
    }

    public static func evaluateDeviceMemory(
        physicalMemoryBytes: UInt64,
        availableMemoryBytes: UInt64,
        freeDiskSpaceBytes: Int64
    ) -> DeviceMemoryProfile {
        let tier = memoryTier(forPhysicalMemoryBytes: physicalMemoryBytes)
        let belowMin = isBelowRecommendedRAM(physicalMemoryBytes: physicalMemoryBytes)
        let maxCtx = ContextWindowPreset.maximumSafe(forPhysicalMemoryBytes: physicalMemoryBytes)
        let recommendedModel = ModelCatalog.recommendedChatModel(forPhysicalMemoryBytes: physicalMemoryBytes)

        return DeviceMemoryProfile(
            physicalMemoryBytes: physicalMemoryBytes,
            availableMemoryBytes: availableMemoryBytes,
            freeDiskSpaceBytes: max(0, freeDiskSpaceBytes),
            memoryTier: tier,
            isBelowRecommendedRAM: belowMin,
            recommendedMaxContext: maxCtx,
            recommendedChatModelID: recommendedModel.id
        )
    }

    // MARK: - Disk Space Guard

    /// Computes required free disk space: `ceil(expectedSize * 1.25) + 500 MB`.
    public static func requiredDiskSpaceBytes(forExpectedModelSize expectedSize: Int64) -> Int64 {
        let clamped = max(0, expectedSize)
        let scaled = Int64(ceil(Double(clamped) * diskHeadroomMultiplier))
        return scaled + diskSafetyFloorBytes
    }

    public static func assessDiskSpace(
        for model: ModelDescriptor,
        availableFreeBytes: Int64
    ) -> DiskSpaceAssessment {
        assessDiskSpace(expectedBytes: model.downloadSize, availableFreeBytes: availableFreeBytes)
    }

    public static func assessDiskSpace(
        expectedBytes: Int64,
        availableFreeBytes: Int64
    ) -> DiskSpaceAssessment {
        let clampedAvailable = max(0, availableFreeBytes)
        let required = requiredDiskSpaceBytes(forExpectedModelSize: expectedBytes)
        let sufficient = clampedAvailable >= required
        let shortfall = sufficient ? 0 : (required - clampedAvailable)
        return DiskSpaceAssessment(
            expectedModelBytes: max(0, expectedBytes),
            requiredFreeBytes: required,
            availableFreeBytes: clampedAvailable,
            hasSufficientSpace: sufficient,
            shortfallBytes: shortfall
        )
    }

    // MARK: - Context Budget & History Trimming

    public static func evaluateContextBudget(
        usedTokens: Int,
        maxContextTokens: Int,
        reservedResponseTokens: Int = 512
    ) -> ContextBudgetStatus {
        let safeMax = max(1, maxContextTokens)
        let safeReserve = min(max(0, reservedResponseTokens), max(0, safeMax - 256))
        let effectiveLimit = max(1, safeMax - safeReserve)
        let clampedUsed = max(0, usedTokens)
        let rawFraction = Double(clampedUsed) / Double(effectiveLimit)
        let displayPercent = min(999, Int((rawFraction * 100.0).rounded()))

        let level: ContextUsageLevel
        if clampedUsed > effectiveLimit {
            level = .overflow
        } else if rawFraction >= contextCriticalThreshold {
            level = .critical
        } else if rawFraction >= contextWarningThreshold {
            level = .warning
        } else {
            level = .normal
        }

        return ContextBudgetStatus(
            usedTokens: clampedUsed,
            maxTokens: safeMax,
            reservedResponseTokens: safeReserve,
            effectivePromptLimit: effectiveLimit,
            fractionUsed: rawFraction,
            percentUsed: displayPercent,
            level: level,
            shouldOfferTrim: level == .warning || level == .critical || level == .overflow
        )
    }

    /// Lightweight character-based token estimator used when exact tokenizer counts are unavailable.
    public static func estimateTokens(for text: String) -> Int {
        guard !text.isEmpty else { return 0 }
        return max(1, Int(ceil(Double(text.count) / 3.8)))
    }

    /// Estimates prompt tokens for a message history plus system prompt, including chat template framing.
    public static func estimateTokens(
        for turns: [ChatTurn],
        systemPrompt: String,
        tokenCounter: ((String) -> Int)? = nil
    ) -> Int {
        let counter = tokenCounter ?? estimateTokens(for:)
        let perTurnOverhead = 6
        var total = systemPrompt.isEmpty ? 0 : (counter(systemPrompt) + perTurnOverhead)
        for turn in turns {
            total += counter(turn.content) + perTurnOverhead
        }
        return total
    }

    /// Sliding-window history trimmer that preserves any system messages and the most recent turns
    /// while dropping the oldest conversational turns until the prompt fits `maxPromptTokens`.
    public static func trimHistory(
        _ turns: [ChatTurn],
        systemPrompt: String,
        maxPromptTokens: Int,
        minimumRecentTurns: Int = 2,
        tokenCounter: ((String) -> Int)? = nil
    ) -> HistoryTrimResult {
        let counter = tokenCounter ?? estimateTokens(for:)
        let perTurnOverhead = 6
        let budget = max(1, maxPromptTokens)
        let systemTokens = systemPrompt.isEmpty ? 0 : (counter(systemPrompt) + perTurnOverhead)

        let estimatedBefore = estimateTokens(for: turns, systemPrompt: systemPrompt, tokenCounter: counter)
        if estimatedBefore <= budget {
            return HistoryTrimResult(
                keptTurns: turns,
                droppedTurnCount: 0,
                estimatedTokensBefore: estimatedBefore,
                estimatedTokensAfter: estimatedBefore
            )
        }

        let embeddedSystemTurns = turns.filter { $0.role == .system }
        let conversationalTurns = turns.filter { $0.role != .system }

        let embeddedSystemTokens = embeddedSystemTurns.reduce(0) { $0 + counter($1.content) + perTurnOverhead }
        var runningTokens = systemTokens + embeddedSystemTokens

        let requiredTailCount = min(max(1, minimumRecentTurns), conversationalTurns.count)
        var keptConversational: [ChatTurn] = []
        keptConversational.reserveCapacity(conversationalTurns.count)

        for (reverseOffset, turn) in conversationalTurns.reversed().enumerated() {
            let turnCost = counter(turn.content) + perTurnOverhead
            let isMandatoryRecent = reverseOffset < requiredTailCount
            if isMandatoryRecent || (runningTokens + turnCost <= budget) {
                keptConversational.append(turn)
                runningTokens += turnCost
            } else {
                // Stop scanning older turns once the contiguous sliding window exceeds budget.
                break
            }
        }

        keptConversational.reverse()

        // Avoid starting trimmed history with an orphaned assistant reply when a later user turn exists.
        while keptConversational.count > 1,
              keptConversational.first?.role == .assistant,
              keptConversational.contains(where: { $0.role == .user })
        {
            let removed = keptConversational.removeFirst()
            runningTokens -= (counter(removed.content) + perTurnOverhead)
        }

        let kept = embeddedSystemTurns + keptConversational
        let dropped = max(0, turns.count - kept.count)

        return HistoryTrimResult(
            keptTurns: kept,
            droppedTurnCount: dropped,
            estimatedTokensBefore: estimatedBefore,
            estimatedTokensAfter: max(0, runningTokens)
        )
    }

    // MARK: - Memory Pressure Recovery Ladder

    /// Full canonical recovery ladder for a given memory pressure severity.
    public static func recoveryLadder(for pressure: MemoryPressureLevel) -> [MemoryRecoveryAction] {
        switch pressure {
        case .nominal:
            return []
        case .warning:
            return [.unloadIdleVoice, .clearAutoCaches]
        case .critical:
            return [.unloadIdleVoice, .clearAutoCaches, .unloadLLM]
        }
    }

    /// Context-aware recovery actions filtered to currently loaded components and available RAM.
    public static func recoveryActions(
        for pressure: MemoryPressureLevel,
        hasLoadedVoiceModels: Bool,
        hasLoadedLLM: Bool,
        availableMemoryBytes: UInt64? = nil
    ) -> [MemoryRecoveryAction] {
        var effectivePressure = pressure
        if let available = availableMemoryBytes, available > 0, available < lowAvailableRAMUnloadThresholdBytes {
            effectivePressure = max(effectivePressure, .warning)
        }

        return recoveryLadder(for: effectivePressure).filter { action in
            switch action {
            case .unloadIdleVoice:
                return hasLoadedVoiceModels
            case .clearAutoCaches:
                return true
            case .unloadLLM:
                return hasLoadedLLM
            }
        }
    }
}
