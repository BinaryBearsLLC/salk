import Foundation

/// Plain-language on-device accelerator tier for onboarding Phone Check & public benchmarks.
public enum AcceleratorClass: String, Codable, Sendable, Hashable {
    case aiChip = "AI_CHIP"
    case fastGpu = "FAST_GPU"
    case standardCpu = "STANDARD_CPU"

    public var displayName: String {
        switch self {
        case .aiChip: "Dedicated AI Chip"
        case .fastGpu: "Apple Metal GPU"
        case .standardCpu: "Standard Processor"
        }
    }
}

/// Overall hardware tier computed during Salk's quick on-device Phone Check.
public enum DeviceSpeedTier: String, Codable, Sendable, Hashable {
    case flagship = "FLAGSHIP"
    case smooth = "SMOOTH"
    case compact = "COMPACT"

    public var displayName: String {
        switch self {
        case .flagship: "Flagship Ready"
        case .smooth: "Smooth & Private"
        case .compact: "Compact Mode"
        }
    }
}

/// Result of Salk's privacy-safe on-device Phone Check benchmark.
public struct DeviceBenchmarkResult: Codable, Sendable, Hashable {
    public let ramGB: Double
    public let freeStorageGB: Double
    public let cpuCores: Int
    public let acceleratorClass: AcceleratorClass
    public let tier: DeviceSpeedTier
    public let recommendedModelID: String
    public let recommendedContextLabel: String
    public let summaryHeadline: String
    public let summaryBody: String
    public let measuredAt: Date

    public init(
        ramGB: Double,
        freeStorageGB: Double,
        cpuCores: Int,
        acceleratorClass: AcceleratorClass,
        tier: DeviceSpeedTier,
        recommendedModelID: String,
        recommendedContextLabel: String,
        summaryHeadline: String,
        summaryBody: String,
        measuredAt: Date = Date()
    ) {
        self.ramGB = ramGB
        self.freeStorageGB = freeStorageGB
        self.cpuCores = cpuCores
        self.acceleratorClass = acceleratorClass
        self.tier = tier
        self.recommendedModelID = recommendedModelID
        self.recommendedContextLabel = recommendedContextLabel
        self.summaryHeadline = summaryHeadline
        self.summaryBody = summaryBody
        self.measuredAt = measuredAt
    }

    public var recommendedModel: ModelDescriptor {
        ModelCatalog.model(id: recommendedModelID) ?? ModelCatalog.defaultChatModel
    }
}

/// Pure hardware tier recommender matching Android's `DeviceRecommender`.
public enum DeviceRecommender: Sendable {
    public static func evaluate(
        physicalMemoryBytes: UInt64,
        freeDiskSpaceBytes: Int64,
        cpuCores: Int,
        acceleratorClass: AcceleratorClass
    ) -> DeviceBenchmarkResult {
        let ramGB = Double(physicalMemoryBytes) / 1_073_741_824.0
        let freeGB = Double(max(0, freeDiskSpaceBytes)) / 1_073_741_824.0
        let recommendedModel = ModelCatalog.recommendedChatModel(forPhysicalMemoryBytes: physicalMemoryBytes)
        let recommendedCtx = ContextWindowPreset.recommended(forPhysicalMemoryBytes: physicalMemoryBytes)

        let tier: DeviceSpeedTier
        let headline: String
        let body: String

        if physicalMemoryBytes >= MemoryBudgetGuard.highMemoryTierThresholdBytes {
            tier = .flagship
            headline = "Great news — your iPhone is ready for full-speed offline AI."
            body = "With \(String(format: "%.0f", locale: Locale(identifier: "en_US_POSIX"), ramGB.rounded())) GB RAM and \(acceleratorClass.displayName), Salk runs \(recommendedModel.friendlyName) smoothly with \(recommendedCtx.displayName) context and instant local voice."
        } else if physicalMemoryBytes >= MemoryBudgetGuard.recommendedMinimumPhysicalRAMBytes {
            tier = .smooth
            headline = "Your iPhone is well matched for private on-device AI."
            body = "Salk recommends \(recommendedModel.friendlyName) with \(recommendedCtx.displayName) Fast RAM context and \(acceleratorClass.displayName) acceleration."
        } else {
            tier = .compact
            headline = "Compact offline mode recommended for smooth performance."
            body = "Salk recommends the lighter \(recommendedModel.friendlyName) model with \(recommendedCtx.displayName) context so replies stay quick without running low on memory."
        }

        return DeviceBenchmarkResult(
            ramGB: ramGB,
            freeStorageGB: freeGB,
            cpuCores: max(1, cpuCores),
            acceleratorClass: acceleratorClass,
            tier: tier,
            recommendedModelID: recommendedModel.id,
            recommendedContextLabel: recommendedCtx.displayName,
            summaryHeadline: headline,
            summaryBody: body
        )
    }
}
