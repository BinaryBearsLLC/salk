import Foundation
import SalkCore
import XCTest
@testable import Salk

/// Deleting, downloading again, updating the app and carrying on after an interruption.
final class ModelLifecycleTests: XCTestCase {

    /// iOS may move the app's folder during an update, so nothing may depend on where it was.
    func testDownloadedModelsAreRecognisedAfterAnAppUpdate() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let before = root.appendingPathComponent("before"), after = root.appendingPathComponent("after")
        defer { try? FileManager.default.removeItem(at: root) }
        let models = before.appendingPathComponent(".qvac/models")
        try FileManager.default.createDirectory(at: models, withIntermediateDirectories: true)
        let weights = models.appendingPathComponent("0123456789abcdef_\(ModelCatalog.qwen35_4B.modelId)")
        FileManager.default.createFile(atPath: weights.path, contents: nil)
        let file = try FileHandle(forWritingTo: weights)
        try file.truncate(atOffset: UInt64(ModelCatalog.qwen35_4B.expectedSize))
        try file.close()
        // Exactly what version 1.0.0 writes, plus an entry from a version this one doesn't know.
        let saved = """
        {"version": 1, "records": {
          "\(ModelCatalog.qwen35_4B.id)": {
            "installedAt": "2026-12-24T10:00:00Z", "installedSizeBytes": 2740937888,
            "localPath": "\(before.path)/.qvac/models/x_Qwen3.5-4B-Q4_K_M.gguf",
            "modelID": "\(ModelCatalog.qwen35_4B.id)", "sha256Verified": true
          },
          "FROM_ANOTHER_VERSION": {"modelID": "FROM_ANOTHER_VERSION"}
        }}
        """
        try Data(saved.utf8).write(to: before.appendingPathComponent("salk-installed-models.json"))
        try FileManager.default.moveItem(at: before, to: after)

        let store = QvacModelStore(
            runtimeActor: QvacRuntimeActor(homeDirectory: after), memoryObserver: DeviceMemoryObserver()
        )
        let installed = await store.installedModels()
        XCTAssertEqual(Array(installed.keys), [ModelCatalog.qwen35_4B.id])
    }

    @MainActor
    func testModelInUseThatLeftTheCatalogIsReplacedByOneAlreadyDownloaded() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: [ModelCatalog.qwen35_2B], selectedChatModelID: "A_MODEL_FROM_AN_OLDER_VERSION"
        )
        defer { harness.tearDown() }
        await harness.appViewModel.bootstrap()

        XCTAssertEqual(harness.appViewModel.preferences.selectedChatModelID, ModelCatalog.qwen35_2B.id)
        XCTAssertFalse(harness.appViewModel.showOnboarding)
        await harness.chatViewModel.sendMessage("Hi")
        XCTAssertNil(harness.chatViewModel.errorBannerMessage)
        XCTAssertTrue(harness.modelManagerViewModel.pendingDownloadIDs.isEmpty, "Nothing to download again")
    }

    @MainActor
    func testDeletedModelCanBeDownloadedAndUsedAgain() async throws {
        let harness = try SalkTestFactory.makeHarness(preinstalledModels: [ModelCatalog.qwen35_4B])
        defer { harness.tearDown() }
        await harness.appViewModel.bootstrap()
        let models = harness.modelManagerViewModel
        await harness.chatViewModel.sendMessage("Hi")

        await models.deleteModel(ModelCatalog.qwen35_4B)
        XCTAssertFalse(models.hasInstalledChatModel)
        XCTAssertNil(models.errorMessage)
        XCTAssertEqual(harness.chatViewModel.messages.count, 2, "Chats outlive models")
        let answer = harness.chatViewModel.messages.last?.content
        await harness.chatViewModel.regenerateLastResponse()
        XCTAssertEqual(harness.chatViewModel.messages.last?.content, answer, "Nothing can replace this answer")

        await models.requestDownloads([ModelCatalog.qwen35_4B])
        await models.waitForActiveDownloads()
        XCTAssertTrue(models.isInstalled(ModelCatalog.qwen35_4B))
        XCTAssertTrue(models.isSelected(ModelCatalog.qwen35_4B))
        XCTAssertTrue(models.pendingDownloadIDs.isEmpty)

        await harness.chatViewModel.sendMessage("Hi again")
        XCTAssertEqual(harness.chatViewModel.messages.count, 4)
        XCTAssertNil(harness.chatViewModel.errorBannerMessage)
    }

    @MainActor
    func testDeletingTheModelInUseSwitchesToAnotherOne() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: [ModelCatalog.qwen35_4B, ModelCatalog.qwen35_2B]
        )
        defer { harness.tearDown() }
        await harness.appViewModel.bootstrap()

        await harness.modelManagerViewModel.deleteModel(ModelCatalog.qwen35_4B)

        XCTAssertTrue(harness.modelManagerViewModel.isSelected(ModelCatalog.qwen35_2B))
        XCTAssertEqual(harness.appViewModel.preferences.selectedChatModelID, ModelCatalog.qwen35_2B.id)
        await harness.chatViewModel.sendMessage("Hi")
        XCTAssertNil(harness.chatViewModel.errorBannerMessage)
    }

    @MainActor
    func testFailedDeletionIsReportedAndTheModelStays() async throws {
        let harness = try SalkTestFactory.makeHarness(preinstalledModels: [ModelCatalog.qwen35_4B])
        defer { harness.tearDown() }
        await harness.appViewModel.bootstrap()
        await harness.runtime.setSimulatedFailure(.deletionFailed(modelID: ModelCatalog.qwen35_4B.id))

        await harness.modelManagerViewModel.deleteModel(ModelCatalog.qwen35_4B)

        XCTAssertNotNil(harness.modelManagerViewModel.errorMessage)
        XCTAssertTrue(harness.modelManagerViewModel.isInstalled(ModelCatalog.qwen35_4B))
    }

    @MainActor
    func testDeletingEverythingStopsAnAnswerInProgress() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: ModelCatalog.fullPack,
            scriptedReplyTokens: (1...80).map { "word\($0) " },
            tokenDelayNanoseconds: 25_000_000
        )
        defer { harness.tearDown() }
        await harness.appViewModel.bootstrap()
        let chatVM = harness.chatViewModel
        let sending = Task { @MainActor in await chatVM.sendMessage("Talk a lot") }
        await SalkTestFactory.waitUntil(description: "the answer to start") {
            chatVM.messages.last?.content.isEmpty == false && chatVM.isGenerating
        }

        await harness.modelManagerViewModel.deleteAllModels()
        await sending.value

        XCTAssertTrue(harness.modelManagerViewModel.installedModels.isEmpty)
        XCTAssertFalse(chatVM.isGenerating)
        let loaded = await harness.runtime.loadedChatModelID()
        XCTAssertNil(loaded)
    }

    @MainActor
    func testDownloadCarriesOnAfterTheScreenLocks() async throws {
        let harness = try SalkTestFactory.makeHarness(downloadStepDelayNanoseconds: 25_000_000, downloadSteps: 14)
        defer { harness.tearDown() }
        await harness.appViewModel.bootstrap()
        let models = harness.modelManagerViewModel
        let model = ModelCatalog.qwen35_2B
        await models.requestDownloads([model])
        await SalkTestFactory.waitUntil(description: "some progress") { models.state(for: model).bytesDownloaded > 0 }

        await harness.appViewModel.handleScenePhase(.background)
        XCTAssertFalse(models.anyActiveDownload)
        XCTAssertEqual(models.pendingDownloadIDs, [model.id])
        XCTAssertEqual(harness.preferencesStore.load().pendingDownloadIDs, [model.id])
        XCTAssertGreaterThan(models.progress(of: [model]).downloadedBytes, 0)

        await harness.appViewModel.handleScenePhase(.active)
        await models.waitForActiveDownloads()
        XCTAssertTrue(models.isInstalled(model))
        XCTAssertTrue(harness.preferencesStore.load().pendingDownloadIDs.isEmpty)
    }

    @MainActor
    func testPausedByHandStaysPaused() async throws {
        let harness = try SalkTestFactory.makeHarness(downloadStepDelayNanoseconds: 25_000_000, downloadSteps: 14)
        defer { harness.tearDown() }
        await harness.appViewModel.bootstrap()
        let models = harness.modelManagerViewModel
        await models.requestDownloads([ModelCatalog.qwen35_2B])
        await SalkTestFactory.waitUntil(description: "some progress") { models.anyActiveDownload }

        await models.pauseDownload(ModelCatalog.qwen35_2B)
        await harness.appViewModel.handleScenePhase(.active)
        XCTAssertFalse(models.anyActiveDownload)
    }

    @MainActor
    func testMobileDataWaitsForWiFiUnlessAllowed() async throws {
        let harness = try SalkTestFactory.makeHarness()
        defer { harness.tearDown() }
        await harness.appViewModel.bootstrap()
        let models = harness.modelManagerViewModel
        await models.connectionChanged(isOffline: false, isOnMobileData: true)

        await models.requestDownloads([ModelCatalog.supertonic3Q8])
        XCTAssertTrue(models.isWaitingForWiFi)
        XCTAssertFalse(models.anyActiveDownload)

        await models.connectionChanged(isOffline: false, isOnMobileData: false)
        await models.waitForActiveDownloads()
        XCTAssertTrue(models.isInstalled(ModelCatalog.supertonic3Q8))

        await models.connectionChanged(isOffline: false, isOnMobileData: true)
        await models.requestDownloads([ModelCatalog.transcribePsyEU], allowMobileData: true)
        await models.waitForActiveDownloads()
        XCTAssertTrue(models.isInstalled(ModelCatalog.transcribePsyEU))
    }

    @MainActor
    func testRoomIsCheckedForTheWholeDownload() async throws {
        let harness = try SalkTestFactory.makeHarness(simulatedFreeDiskBytes: 4_000_000_000)
        defer { harness.tearDown() }
        await harness.modelManagerViewModel.refresh()
        let models = harness.modelManagerViewModel
        XCTAssertFalse(models.hasRoom(for: [ModelCatalog.qwen35_4B] + ModelCatalog.voicePack))
        XCTAssertTrue(models.hasRoom(for: [ModelCatalog.qwen35_2B] + ModelCatalog.voicePack))
    }

    @MainActor
    func testOnboardingSendsTheFirstQuestion() async throws {
        let harness = try SalkTestFactory.makeHarness(
            preinstalledModels: ModelCatalog.fullPack, completeOnboarding: false
        )
        defer { harness.tearDown() }
        await harness.appViewModel.bootstrap()
        XCTAssertTrue(harness.appViewModel.showOnboarding)

        harness.appViewModel.completeOnboarding(firstQuestion: "What can I cook?")
        await SalkTestFactory.waitUntil(description: "the first answer") {
            harness.chatViewModel.messages.count == 2 && !harness.chatViewModel.isGenerating
        }
        XCTAssertFalse(harness.appViewModel.showOnboarding)
        XCTAssertEqual(harness.chatViewModel.messages.first?.content, "What can I cook?")
    }

    @MainActor
    func testReasoningSplitsAtTheSentenceBeingWritten() {
        let parts = LiveReasoningView.split("They want a raise. Timing matters! A number is easi")
        XCTAssertEqual(parts.past, "They want a raise. Timing matters!")
        XCTAssertEqual(parts.current, " A number is easi")
        XCTAssertEqual(LiveReasoningView.split("").past, "")
        XCTAssertEqual(LiveReasoningView.split("Costs 3.5 euros").past, "")
        XCTAssertEqual(LiveReasoningView.split("Done. ").current, "Done. ")
        XCTAssertLessThanOrEqual(LiveReasoningView.split(String(repeating: "word ", count: 5000)).current.count, 900)
        XCTAssertEqual(ThoughtSummaryView.title(1.2), "Thought for 1 second")
        XCTAssertEqual(ThoughtSummaryView.title(125), "Thought for 2 minutes")
    }

    func testChatsAreGroupedByDay() {
        let calendar = Calendar(identifier: .gregorian)
        let now = Date(timeIntervalSince1970: 1_766_570_400)
        func title(daysAgo: Int) -> String {
            ChatDay.title(for: calendar.date(byAdding: .day, value: -daysAgo, to: now)!, now: now, calendar: calendar)
        }
        XCTAssertEqual([0, 1, 5, 20, 90].map(title), ["Today", "Yesterday", "Last week", "Last month", "Older"])
    }
}
