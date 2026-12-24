import Foundation
import SalkCore
import os

#if canImport(UIKit)
import UIKit
#endif

/// Monitors physical RAM, per-process Jetsam headroom (`os_proc_available_memory`),
/// free disk space, `UIApplication.didReceiveMemoryWarningNotification`, and kernel
/// `DispatchSourceMemoryPressure` events to feed `MemoryBudgetGuard`.
public final class DeviceMemoryObserver: @unchecked Sendable {
    private struct State: Sendable {
        var pressureLevel: MemoryPressureLevel = .nominal
        var isMonitoring = false
        var continuations: [UUID: AsyncStream<MemoryPressureLevel>.Continuation] = [:]
        var onPressure: (@Sendable (MemoryPressureLevel) async -> Void)?
    }

    private let stateLock = OSAllocatedUnfairLock(initialState: State())
    private let resourceLock = NSLock()
    private let pressureQueue = DispatchQueue(label: "com.binarybears.salk.memory-pressure", qos: .utility)

    private var memoryPressureSource: DispatchSourceMemoryPressure?
    private var memoryWarningToken: NSObjectProtocol?
    private let storageProbeURL: URL

    public init(storageProbeURL: URL? = nil) {
        if let storageProbeURL {
            self.storageProbeURL = storageProbeURL
        } else if let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first {
            self.storageProbeURL = appSupport
        } else {
            self.storageProbeURL = URL(fileURLWithPath: NSHomeDirectory(), isDirectory: true)
        }
    }

    deinit {
        stopMonitoring()
    }

    // MARK: - Live Device Metrics

    public func currentPhysicalMemoryBytes() -> UInt64 {
        ProcessInfo.processInfo.physicalMemory
    }

    /// Returns the remaining bytes this app process can safely allocate before Jetsam termination.
    public func currentAvailableMemoryBytes() -> UInt64 {
        #if os(iOS) && !targetEnvironment(simulator)
        let available = os_proc_available_memory()
        return UInt64(max(0, available))
        #else
        // On iOS Simulator / macOS, `os_proc_available_memory()` is unavailable or returns 0.
        // Estimate a conservative foreground headroom budget proportional to physical RAM.
        let physical = ProcessInfo.processInfo.physicalMemory
        return min(physical, max(4_500_000_000, UInt64(Double(physical) * 0.65)))
        #endif
    }

    /// Queries available free disk bytes suitable for storing large local model weights.
    public func currentFreeDiskBytes() -> Int64 {
        let probePath = storageProbeURL.path
        let probeURL: URL
        if FileManager.default.fileExists(atPath: probePath) {
            probeURL = storageProbeURL
        } else {
            probeURL = URL(fileURLWithPath: NSHomeDirectory(), isDirectory: true)
        }

        if let values = try? probeURL.resourceValues(forKeys: [
            .volumeAvailableCapacityForImportantUsageKey,
            .volumeAvailableCapacityKey,
        ]) {
            if let important = values.volumeAvailableCapacityForImportantUsage, important > 0 {
                return important
            }
            if let standard = values.volumeAvailableCapacity, standard > 0 {
                return Int64(standard)
            }
        }

        if let attributes = try? FileManager.default.attributesOfFileSystem(forPath: probeURL.path),
           let freeSize = attributes[.systemFreeSize] as? NSNumber {
            return freeSize.int64Value
        }

        return 0
    }

    public func currentPressureLevel() -> MemoryPressureLevel {
        stateLock.withLock { $0.pressureLevel }
    }

    public func currentMemoryProfile() -> DeviceMemoryProfile {
        MemoryBudgetGuard.evaluateDeviceMemory(
            physicalMemoryBytes: currentPhysicalMemoryBytes(),
            availableMemoryBytes: currentAvailableMemoryBytes(),
            freeDiskSpaceBytes: currentFreeDiskBytes()
        )
    }

    // MARK: - Pressure Observation

    /// Subscribes to live memory pressure transitions for diagnostics or recovery hooks.
    public func pressureEvents() -> AsyncStream<MemoryPressureLevel> {
        let id = UUID()
        return AsyncStream { continuation in
            let current = stateLock.withLock { state -> MemoryPressureLevel in
                state.continuations[id] = continuation
                return state.pressureLevel
            }
            continuation.yield(current)
            continuation.onTermination = { [weak self] _ in
                self?.stateLock.withLock { state in
                    _ = state.continuations.removeValue(forKey: id)
                }
            }
        }
    }

    /// Starts observing kernel `DispatchSourceMemoryPressure` and UIKit memory warnings.
    public func startMonitoring(onPressure: (@Sendable (MemoryPressureLevel) async -> Void)? = nil) {
        resourceLock.lock()
        defer { resourceLock.unlock() }

        let shouldStart = stateLock.withLock { state -> Bool in
            if let onPressure {
                state.onPressure = onPressure
            }
            guard !state.isMonitoring else { return false }
            state.isMonitoring = true
            return true
        }
        guard shouldStart else { return }

        let source = DispatchSource.makeMemoryPressureSource(
            eventMask: [.normal, .warning, .critical],
            queue: pressureQueue
        )
        source.setEventHandler { [weak self] in
            guard let self else { return }
            let event = source.data
            let mapped: MemoryPressureLevel
            if event.contains(.critical) {
                mapped = .critical
            } else if event.contains(.warning) {
                mapped = .warning
            } else {
                mapped = .nominal
            }
            self.emitPressure(mapped)
        }
        source.resume()
        memoryPressureSource = source

        #if canImport(UIKit)
        memoryWarningToken = NotificationCenter.default.addObserver(
            forName: UIApplication.didReceiveMemoryWarningNotification,
            object: nil,
            queue: nil
        ) { [weak self] _ in
            guard let self else { return }
            let available = self.currentAvailableMemoryBytes()
            let level: MemoryPressureLevel =
                available > 0 && available < (MemoryBudgetGuard.lowAvailableRAMUnloadThresholdBytes / 2)
                ? .critical
                : .warning
            self.emitPressure(level)
        }
        #endif
    }

    /// Stops observing memory pressure sources and removes notification observers.
    public func stopMonitoring() {
        resourceLock.lock()
        let source = memoryPressureSource
        memoryPressureSource = nil
        let token = memoryWarningToken
        memoryWarningToken = nil
        resourceLock.unlock()

        source?.cancel()
        if let token {
            NotificationCenter.default.removeObserver(token)
        }

        let activeContinuations = stateLock.withLock { state -> [AsyncStream<MemoryPressureLevel>.Continuation] in
            state.isMonitoring = false
            state.onPressure = nil
            let all = Array(state.continuations.values)
            state.continuations.removeAll()
            return all
        }
        for continuation in activeContinuations {
            continuation.finish()
        }
    }

    private func emitPressure(_ level: MemoryPressureLevel) {
        let (subscribers, handler) = stateLock.withLock { state -> (
            [AsyncStream<MemoryPressureLevel>.Continuation],
            (@Sendable (MemoryPressureLevel) async -> Void)?
        ) in
            state.pressureLevel = level
            return (Array(state.continuations.values), state.onPressure)
        }

        for continuation in subscribers {
            continuation.yield(level)
        }

        if let handler, level != .nominal {
            Task {
                await handler(level)
            }
        }
    }
}
