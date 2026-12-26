import Foundation
import Metal
import SalkCore

/// Quick, strictly local on-device Phone Check benchmarking RAM, free disk, CPU cores, and Metal GPU.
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
        let freeDisk = memoryObserver.currentFreeDiskBytes()
        let cores = max(1, ProcessInfo.processInfo.processorCount)
        let accelerator = detectAcceleratorClass()

        return DeviceRecommender.evaluate(
            physicalMemoryBytes: physicalRAM,
            freeDiskSpaceBytes: freeDisk,
            cpuCores: cores,
            acceleratorClass: accelerator
        )
    }
}
