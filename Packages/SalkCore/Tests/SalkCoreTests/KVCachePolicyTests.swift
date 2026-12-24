import Foundation
import XCTest
@testable import SalkCore

final class KVCachePolicyTests: XCTestCase {
    func testAutoModeOrderedFallbackChain() {
        let policy = KVCachePolicy(mode: .auto)
        let attempts = policy.loadAttempts(tightMemory: false)

        XCTAssertEqual(attempts.count, 4)
        XCTAssertEqual(attempts[0], .turboQuant)
        XCTAssertEqual(attempts[0].cacheTypeK, "tbq4_0")
        XCTAssertEqual(attempts[0].cacheTypeV, "pq4_0")
        XCTAssertEqual(attempts[0].flashAttention, "on")
        XCTAssertTrue(attempts[0].isTurboQuant)

        XCTAssertEqual(attempts[1], .q8MetalFA)
        XCTAssertEqual(attempts[1].cacheTypeK, "q8_0")
        XCTAssertEqual(attempts[1].cacheTypeV, "q8_0")
        XCTAssertEqual(attempts[1].flashAttention, "on")

        XCTAssertEqual(attempts[2], .q4MetalFA)
        XCTAssertEqual(attempts[2].cacheTypeK, "q4_0")
        XCTAssertEqual(attempts[2].cacheTypeV, "q4_0")
        XCTAssertEqual(attempts[2].flashAttention, "on")

        XCTAssertEqual(attempts[3], .f16Auto)
    }

    func testAutoModeTightMemoryPrioritizesQ4AheadOfQ8() {
        let policy = KVCachePolicy(mode: .auto)
        let attempts = policy.loadAttempts(tightMemory: true)

        XCTAssertEqual(attempts.map(\.cacheTypeK), ["tbq4_0", "q4_0", "q8_0", "f16"])
    }

    func testExplicitModesProduceExpectedFallbackAttempts() {
        XCTAssertEqual(
            KVCachePolicy(mode: .turboQuant).loadAttempts(),
            [.turboQuant, .q8MetalFA, .q4MetalFA]
        )
        XCTAssertEqual(
            KVCachePolicy(mode: .q8_0).loadAttempts(),
            [.q8MetalFA, .q4MetalFA, .f16Auto]
        )
        XCTAssertEqual(
            KVCachePolicy(mode: .q4_0).loadAttempts(),
            [.q4MetalFA, .q8MetalFA, .f16Auto]
        )
        XCTAssertEqual(
            KVCachePolicy(mode: .f16).loadAttempts(),
            [.f16MetalFA, .f16Auto]
        )
    }

    func testDiskBackedHybridCheckpointDefaultsForQwen35() {
        let cfg = KVCachePolicy.default.checkpointConfig
        XCTAssertEqual(cfg.cacheCheckpointStorage, "disk")
        XCTAssertEqual(cfg.cacheRamMib, 0)
        XCTAssertEqual(cfg.cacheCheckpoints, 1)
        XCTAssertTrue(cfg.fit)
        XCTAssertEqual(cfg.fitCtx, 4096)
        XCTAssertGreaterThan(cfg.cacheCheckpointsMaxBytes, 0)
    }

    func testContextWindowPresetScalingFor8GBAnd12GBDevices() {
        let ram6GB: UInt64 = 6_000_000_000
        let ram8GB: UInt64 = 8_000_000_000
        let ram12GB: UInt64 = 12_000_000_000

        XCTAssertEqual(ContextWindowPreset.recommended(forPhysicalMemoryBytes: ram6GB), .compact4K)
        XCTAssertEqual(ContextWindowPreset.recommended(forPhysicalMemoryBytes: ram8GB), .standard8K)
        XCTAssertEqual(ContextWindowPreset.recommended(forPhysicalMemoryBytes: ram12GB), .extended16K)

        XCTAssertEqual(ContextWindowPreset.large32K.clamped(forPhysicalMemoryBytes: ram6GB), .standard8K)
        XCTAssertEqual(ContextWindowPreset.large32K.clamped(forPhysicalMemoryBytes: ram8GB), .extended16K)
        XCTAssertEqual(ContextWindowPreset.large32K.clamped(forPhysicalMemoryBytes: ram12GB), .large32K)

        XCTAssertEqual(ContextWindowPreset.safePresets(forPhysicalMemoryBytes: ram8GB), [.compact4K, .standard8K, .extended16K])
        XCTAssertEqual(ContextWindowPreset.safePresets(forPhysicalMemoryBytes: ram12GB), [.compact4K, .standard8K, .extended16K, .large32K])
    }
}
