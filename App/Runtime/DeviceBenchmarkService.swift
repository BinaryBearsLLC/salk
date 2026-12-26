import Foundation
import Metal
import SalkCore

/// Quick, strictly local on-device Phone Check benchmarking RAM, free disk, CPU cores, Metal GPU,
/// and KMP-calibrated reasoning / response token budgets via `SalkSharedBridge`.
public struct DeviceBenchmarkService: Sendable {
    private let memoryObserver: DeviceMemoryObserver

    public init(memoryObserver: DeviceMemoryObserver) {
        self.memoryObserver = memoryObserver
    }

    public func detectAcceleratorClass() -> AcceleratorClass {
        if MTLCreateSystemDefaultDevice() != nil {
            return .fastGpu
        }
        return .standardCpu
    }

    public func runBenchmark() async -> DeviceBenchmarkResult {
        let physicalRAM = memoryObserver.currentPhysicalMemoryBytes()
        let availableRAM = memoryObserver.currentAvailableMemoryBytes()
        let freeDisk = memoryObserver.currentFreeDiskBytes()
        let cores = max(1, ProcessInfo.processInfo.processorCount)
        let accelerator = detectAcceleratorClass()

        let computeStart = ContinuousClock.now
        var acc: Double = 0
        for i in 1...120_000 {
            acc += sin(Double(i) * 0.001) * cos(Double(i) * 0.002)
        }
        _ = acc
        let computeMs = max(1, Int64(computeStart.duration(to: .now).components.attoseconds / 1_000_000_000_000_000))

        let memStart = ContinuousClock.now
        let buffer = [UInt8](repeating: 0x5A, count: 4_194_304)
        var checksum = 0
        for idx in stride(from: 0, to: buffer.count, by: 64) {
            checksum &+= Int(buffer[idx])
        }
        _ = checksum
        let memoryMs = max(1, Int64(memStart.duration(to: .now).components.attoseconds / 1_000_000_000_000_000))

        let base = DeviceRecommender.evaluate(
            physicalMemoryBytes: physicalRAM,
            freeDiskSpaceBytes: freeDisk,
            cpuCores: cores,
            acceleratorClass: accelerator
        )

        if let shared = SalkSharedAdapter.deviceBenchmarkCalibration(
            acceleratorRaw: accelerator.rawValue,
            computeScoreMs: computeMs,
            memoryScoreMs: memoryMs,
            physicalRamBytes: physicalRAM,
            availableRamBytes: availableRAM,
            freeStorageBytes: freeDisk
        ) {
            return DeviceBenchmarkResult(
                ramGB: base.ramGB,
                freeStorageGB: base.freeStorageGB,
                cpuCores: base.cpuCores,
                acceleratorClass: base.acceleratorClass,
                tier: base.tier,
                recommendedModelID: shared.recommendedChatModelID,
                recommendedContextLabel: base.recommendedContextLabel,
                summaryHeadline: base.summaryHeadline,
                summaryBody: base.summaryBody,
                recommendedReasoningBudget: shared.recommendedReasoningBudget,
                recommendedMaxResponseTokens: shared.recommendedMaxResponseTokens,
                budgetCalibrationReason: shared.budgetCalibrationReason,
                recommendedPreloadVoiceOnLaunch: shared.recommendedPreloadVoiceOnLaunch
            )
        }

        return base
    }
}
