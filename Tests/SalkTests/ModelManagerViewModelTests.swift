import Foundation
import SalkCore
import XCTest
@testable import Salk

final class ModelManagerViewModelTests: XCTestCase {

    @MainActor
    func testDownloadCompletesVerifiedAndUpdatesStorageSummary() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: [],
            downloadStepDelayNanoseconds: 5_000_000,
            downloadSteps: 4
        )
        defer { harness.tearDown() }

        let vm = harness.modelManagerViewModel
        await vm.refresh()
        XCTAssertFalse(vm.isInstalled(ModelCatalog.qwen35_4B))

        await vm.startDownload(ModelCatalog.qwen35_4B)
        await vm.waitForDownload(modelID: ModelCatalog.qwen35_4B.id)

        XCTAssertTrue(vm.isInstalled(ModelCatalog.qwen35_4B))
        XCTAssertTrue(vm.hasInstalledChatModel)

        if case .installed(let sizeBytes, let sha256Verified, _) = vm.state(for: ModelCatalog.qwen35_4B) {
            XCTAssertEqual(sizeBytes, ModelCatalog.qwen35_4B.expectedSize)
            XCTAssertTrue(sha256Verified)
        } else {
            XCTFail("Expected installed state, got \(vm.state(for: ModelCatalog.qwen35_4B))")
        }

        XCTAssertEqual(vm.storageSummary.modelsBytes, ModelCatalog.qwen35_4B.expectedSize)
    }

    @MainActor
    func testPauseAndResumeDownloadCompletesCleanly() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: [],
            downloadStepDelayNanoseconds: 35_000_000,
            downloadSteps: 14
        )
        defer { harness.tearDown() }

        let vm = harness.modelManagerViewModel
        await vm.refresh()

        await vm.startDownload(ModelCatalog.qwen35_2B)

        await SalkTestFactory.waitUntil(
            timeoutSeconds: 4.0,
            description: "download to report partial progress before pause"
        ) {
            let state = vm.state(for: ModelCatalog.qwen35_2B)
            if case .downloading(let downloaded, _, _) = state {
                return downloaded > 0
            }
            return false
        }

        await vm.pauseDownload(ModelCatalog.qwen35_2B)
        XCTAssertTrue(vm.state(for: ModelCatalog.qwen35_2B).isPaused)

        let pausedIDs = await harness.runtime.pausedDownloadIDs
        XCTAssertTrue(pausedIDs.contains(ModelCatalog.qwen35_2B.id))

        await vm.resumeDownload(ModelCatalog.qwen35_2B)
        await vm.waitForDownload(modelID: ModelCatalog.qwen35_2B.id)

        XCTAssertTrue(vm.isInstalled(ModelCatalog.qwen35_2B))
        if case .installed(_, let verified, _) = vm.state(for: ModelCatalog.qwen35_2B) {
            XCTAssertTrue(verified)
        } else {
            XCTFail("Expected installed state after resume, got \(vm.state(for: ModelCatalog.qwen35_2B))")
        }
    }

    @MainActor
    func testCancelDownloadResetsStateToNotInstalled() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: [],
            downloadStepDelayNanoseconds: 35_000_000,
            downloadSteps: 14
        )
        defer { harness.tearDown() }

        let vm = harness.modelManagerViewModel
        await vm.refresh()
        await vm.startDownload(ModelCatalog.supertonic3Q8)

        await SalkTestFactory.waitUntil(
            timeoutSeconds: 4.0,
            description: "download to report partial progress before cancel"
        ) {
            if case .downloading(let downloaded, _, _) = vm.state(for: ModelCatalog.supertonic3Q8) {
                return downloaded > 0
            }
            return false
        }

        await vm.cancelDownload(ModelCatalog.supertonic3Q8, clearPartialData: true)

        XCTAssertEqual(vm.state(for: ModelCatalog.supertonic3Q8), .notInstalled)
        let cancelledIDs = await harness.runtime.cancelledDownloadIDs
        XCTAssertTrue(cancelledIDs.contains(ModelCatalog.supertonic3Q8.id))
    }

    @MainActor
    func testDeleteModelUnloadsLoadedModelAndReclaimsStorage() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: [ModelCatalog.qwen35_4B, ModelCatalog.transcribePsyEU]
        )
        defer { harness.tearDown() }

        let vm = harness.modelManagerViewModel
        await vm.refresh()

        _ = try await harness.runtime.loadChatModel(
            ModelCatalog.qwen35_4B,
            contextSize: ContextWindowPreset.standard8K.tokenCount,
            kvPolicy: .default
        )
        await vm.refresh()
        XCTAssertTrue(vm.isLoadedInMemory(ModelCatalog.qwen35_4B))

        await vm.deleteModel(ModelCatalog.qwen35_4B)

        XCTAssertFalse(vm.isInstalled(ModelCatalog.qwen35_4B))
        XCTAssertEqual(vm.state(for: ModelCatalog.qwen35_4B), .notInstalled)
        XCTAssertFalse(vm.isLoadedInMemory(ModelCatalog.qwen35_4B))

        let loadedChat = await harness.runtime.loadedChatModelID()
        XCTAssertNil(loadedChat)
        XCTAssertTrue(vm.isInstalled(ModelCatalog.transcribePsyEU))
    }

    @MainActor
    func testOfflineModeAndInsufficientDiskGuardPreventDownload() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: [],
            simulatedFreeDiskBytes: 200_000_000 // 200 MB free — far below Qwen3.5-4B headroom
        )
        defer { harness.tearDown() }

        let vm = harness.modelManagerViewModel
        await vm.refresh()

        // 1. Offline guard blocks download cleanly.
        vm.isOffline = true
        await vm.startDownload(ModelCatalog.qwen35_4B)
        XCTAssertNotNil(vm.errorMessage)
        XCTAssertFalse(vm.isInstalled(ModelCatalog.qwen35_4B))

        // 2. Online but low free disk space blocks download with disk warning.
        vm.isOffline = false
        vm.dismissMessages()
        await vm.startDownload(ModelCatalog.qwen35_4B)

        XCTAssertNotNil(vm.diskWarningMessage)
        XCTAssertFalse(vm.isInstalled(ModelCatalog.qwen35_4B))
        if case .failed = vm.state(for: ModelCatalog.qwen35_4B) {
            // Expected
        } else {
            XCTFail("Expected failed state on insufficient disk space, got \(vm.state(for: ModelCatalog.qwen35_4B))")
        }
    }

    @MainActor
    func testSelectingAlternativeModelAndClearingCaches() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: [ModelCatalog.qwen35_4B, ModelCatalog.qwen35_2B]
        )
        defer { harness.tearDown() }

        await harness.appViewModel.bootstrap()
        let vm = harness.modelManagerViewModel

        _ = try await harness.runtime.loadChatModel(
            ModelCatalog.qwen35_4B,
            contextSize: ContextWindowPreset.standard8K.tokenCount,
            kvPolicy: .default
        )

        await vm.selectModel(ModelCatalog.qwen35_2B)
        XCTAssertTrue(vm.isSelected(ModelCatalog.qwen35_2B))
        XCTAssertEqual(harness.appViewModel.preferences.selectedChatModelID, ModelCatalog.qwen35_2B.id)
        let loadedAfterSwitch = await harness.runtime.loadedChatModelID()
        XCTAssertNil(loadedAfterSwitch)

        XCTAssertGreaterThan(vm.storageSummary.kvCacheBytes, 0)
        await vm.clearCaches()
        XCTAssertEqual(vm.storageSummary.kvCacheBytes, 0)
    }
}
