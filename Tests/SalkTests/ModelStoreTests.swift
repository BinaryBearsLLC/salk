import Foundation
import SalkCore
import SwiftUI
import XCTest
@testable import Salk

/// Pretends to be the engine, failures included, and leaves real files on the disk.
private actor FakeEngine: ModelFetching {
    enum Behaviour {
        case complete
        /// Some progress, then the stream just ends, as when a download is interrupted.
        case endSilently
        case claimFinishedWithoutFile
        case leaveShortFile
        /// Some progress, then nothing until it is told to stop.
        case freeze
        case fail(SalkRuntimeError)
    }

    nonisolated let homeDirectory: URL
    nonisolated var checkpointDirectory: URL { homeDirectory.appendingPathComponent("checkpoints") }
    private var script: [Behaviour]
    private var frozen: [String: AsyncThrowingStream<ModelFetchEvent, Error>.Continuation] = [:]
    private(set) var log: [String] = []
    private let deletes: Bool

    init(_ script: [Behaviour] = [], deletes: Bool = true) {
        homeDirectory = FileManager.default.temporaryDirectory.appendingPathComponent("engine-\(UUID().uuidString)")
        self.script = script
        self.deletes = deletes
    }

    func fetch(_ model: ModelDescriptor, requestID: String) async throws -> AsyncThrowingStream<ModelFetchEvent, Error> {
        log.append("fetch")
        let (stream, events) = AsyncThrowingStream<ModelFetchEvent, Error>.makeStream()
        events.yield(.progress(downloaded: 1_000, total: model.downloadSize))
        switch script.isEmpty ? .complete : script.removeFirst() {
        case .complete:
            try write(model)
            events.yield(.progress(downloaded: model.downloadSize, total: model.downloadSize))
            events.yield(.finished)
            events.finish()
        case .endSilently: events.finish()
        case .claimFinishedWithoutFile:
            events.yield(.finished)
            events.finish()
        case .leaveShortFile:
            try write(model, missingBytes: 1)
            events.yield(.finished)
            events.finish()
        case .freeze: frozen[requestID] = events
        case .fail(let error): events.finish(throwing: error)
        }
        return stream
    }

    func stopFetch(requestID: String, clearCache: Bool) async { frozen.removeValue(forKey: requestID)?.finish() }
    func reconnect() async { log.append("reconnect") }
    func removeUnfinishedFiles() async {}
    func clearConversationCaches() async throws {}
    func removeFiles(of model: ModelDescriptor) async {
        log.append("remove")
        if deletes { try? FileManager.default.removeItem(at: Self.mainFile(of: model, in: homeDirectory)) }
    }

    static func mainFile(of model: ModelDescriptor, in home: URL) -> URL {
        let models = home.appendingPathComponent(".qvac/models")
        return model.companionSize > 0
            ? models.appendingPathComponent("sets/ab12/\(model.modelId)")
            : models.appendingPathComponent("0123456789abcdef_\(model.modelId)")
    }

    /// Same names and sizes as the real files, but taking no room.
    nonisolated func write(_ model: ModelDescriptor, missingBytes: Int64 = 0, companions: Bool = true) throws {
        let main = Self.mainFile(of: model, in: homeDirectory)
        try Self.makeFile(main, size: model.expectedSize - missingBytes)
        if model.companionSize > 0, companions {
            try Self.makeFile(
                main.deletingLastPathComponent().appendingPathComponent("encoder.mlmodelc/weights/weight.bin"),
                size: model.companionSize
            )
        }
    }

    static func makeFile(_ url: URL, size: Int64) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        FileManager.default.createFile(atPath: url.path, contents: nil)
        let file = try FileHandle(forWritingTo: url)
        try file.truncate(atOffset: UInt64(size))
        try file.close()
    }
}

/// "Installed" must mean that the files are on the iPhone, whatever happens to a download.
final class ModelStoreTests: XCTestCase {
    private let model = ModelCatalog.qwen35_0_8B

    private func makeStore(_ engine: FakeEngine) -> QvacModelStore {
        addTeardownBlock { try? FileManager.default.removeItem(at: engine.homeDirectory) }
        return QvacModelStore(engine: engine, memoryObserver: DeviceMemoryObserver(), stallTimeout: .milliseconds(200))
    }

    private func download(_ model: ModelDescriptor, with store: QvacModelStore) async throws {
        for try await _ in await store.download(model) {}
    }

    func testCompletedDownloadIsInstalled() async throws {
        let store = makeStore(FakeEngine())
        try await download(model, with: store)
        let installed = await store.installedModels()
        XCTAssertEqual(installed[model.id]?.installedSizeBytes, model.expectedSize)
    }

    func testInterruptedOrFalseDownloadsAreNeverInstalled() async throws {
        for behaviour in [FakeEngine.Behaviour.endSilently, .claimFinishedWithoutFile, .leaveShortFile, .freeze] {
            let engine = FakeEngine(Array(repeating: behaviour, count: 10))
            let store = makeStore(engine)
            do {
                try await download(model, with: store)
                XCTFail("\(behaviour) must not look like a success")
            } catch {}
            let isInstalled = await store.isInstalled(modelID: model.id)
            XCTAssertFalse(isInstalled, "\(behaviour)")
        }
    }

    func testStalledDownloadReconnectsAndFinishes() async throws {
        let engine = FakeEngine([.freeze, .endSilently, .fail(.downloadFailed(modelID: "", reason: "peer left")), .complete])
        let store = makeStore(engine)
        try await download(model, with: store)
        let isInstalled = await store.isInstalled(modelID: model.id)
        let log = await engine.log
        XCTAssertTrue(isInstalled)
        XCTAssertEqual(log, ["fetch", "reconnect", "fetch", "reconnect", "fetch", "reconnect", "fetch"])
    }

    /// The bug found on a real iPhone: locked and unlocked, the interrupted download passed for a finished one.
    func testResumingRightAfterPausingDoesNotInstallAnything() async throws {
        let engine = FakeEngine([.freeze, .freeze])
        let store = makeStore(engine)
        for _ in 0..<2 {
            let stream = await store.download(model)
            let reader = Task { for try await _ in stream {} }
            try await Task.sleep(for: .milliseconds(30))
            await store.pauseDownload(modelID: model.id)
            reader.cancel()
        }
        let tooEarly = await store.isInstalled(modelID: model.id)
        XCTAssertFalse(tooEarly)

        try await download(model, with: store)
        let isInstalled = await store.isInstalled(modelID: model.id)
        XCTAssertTrue(isInstalled)
    }

    /// The list as it was on that iPhone: a voice model "installed and verified" with no file behind it.
    func testListWithModelsThatAreNotThereIsCorrected() async throws {
        let engine = FakeEngine()
        let list = engine.homeDirectory.appendingPathComponent("salk-installed-models.json")
        try FileManager.default.createDirectory(at: engine.homeDirectory, withIntermediateDirectories: true)
        try Data("""
        {"version": 1, "records": {
          "PARAKEET_TRANSCRIBEPSY_250M_EU_Q8_0": {"installedAt": "2026-12-24T03:29:49Z", "installedSizeBytes": 803623391,
            "modelID": "PARAKEET_TRANSCRIBEPSY_250M_EU_Q8_0", "sha256Verified": true},
          "TTS_MULTILINGUAL_SUPERTONIC3_Q8_0": {"installedAt": "2026-12-24T03:29:45Z", "installedSizeBytes": 126745792,
            "modelID": "TTS_MULTILINGUAL_SUPERTONIC3_Q8_0", "sha256Verified": true}
        }}
        """.utf8).write(to: list)
        try engine.write(ModelCatalog.supertonic3Q8)
        // An unfinished file is not a model.
        try FakeEngine.makeFile(
            engine.homeDirectory.appendingPathComponent(".qvac/models/0123_\(model.modelId).part"), size: model.expectedSize
        )

        let installed = await makeStore(engine).installedModels()
        XCTAssertEqual(Array(installed.keys), [ModelCatalog.supertonic3Q8.id])
        let saved = try String(contentsOf: list, encoding: .utf8)
        XCTAssertFalse(saved.contains("PARAKEET"))
    }

    func testFilesAlreadyHereAreRecognisedAndNotDownloadedAgain() async throws {
        let engine = FakeEngine()
        for model in ModelCatalog.fullPack { try engine.write(model) }
        let store = makeStore(engine)
        let installed = await store.installedModels()
        XCTAssertEqual(Set(installed.keys), Set(ModelCatalog.fullPack.map(\.id)))
        for model in ModelCatalog.fullPack { try await download(model, with: store) }
        let log = await engine.log
        XCTAssertEqual(log, [])
    }

    func testModelStopsBeingInstalledWhenAnyOfItsFilesIsDamaged() async throws {
        let voice = ModelCatalog.transcribePsyEU
        let engine = FakeEngine()
        let store = makeStore(engine)
        let note = FakeEngine.mainFile(of: voice, in: engine.homeDirectory).deletingLastPathComponent().appendingPathComponent("set.json")
        try FakeEngine.makeFile(note, size: 4_948)
        try await download(voice, with: store)
        try engine.write(voice, companions: false)
        let companion = FakeEngine.mainFile(of: voice, in: engine.homeDirectory)
            .deletingLastPathComponent().appendingPathComponent("encoder.mlmodelc/weights/weight.bin")

        let whole = await store.isInstalled(modelID: voice.id)
        XCTAssertTrue(whole)

        // The engine's own notes may change or go away.
        let recorded = await store.installedModels()[voice.id]?.files?.count
        XCTAssertEqual(recorded, 3)
        for size: Int64 in [4_000, 0] {
            try FakeEngine.makeFile(note, size: size)
            let stillThere = await store.isInstalled(modelID: voice.id)
            XCTAssertTrue(stillThere)
        }
        try FileManager.default.removeItem(at: note)
        let withoutNote = await store.isInstalled(modelID: voice.id)
        XCTAssertTrue(withoutNote)

        try FakeEngine.makeFile(companion, size: 5)
        let damaged = await store.isInstalled(modelID: voice.id)
        XCTAssertFalse(damaged)

        try await download(voice, with: store)
        let repaired = await store.isInstalled(modelID: voice.id)
        XCTAssertTrue(repaired)
    }

    func testDeletingLeavesNothingEvenIfTheEngineDoesNot() async throws {
        for deletes in [true, false] {
            for model in [model, ModelCatalog.transcribePsyEU] {
                let engine = FakeEngine(deletes: deletes)
                let store = makeStore(engine)
                try await download(model, with: store)
                try await store.deleteModel(model)
                let isInstalled = await store.isInstalled(modelID: model.id)
                XCTAssertFalse(isInstalled)
                XCTAssertFalse(FileManager.default.fileExists(atPath: FakeEngine.mainFile(of: model, in: engine.homeDirectory).path))
            }
        }
    }

    /// The whole path, from the screen being locked to the files.
    @MainActor
    func testLockingAndUnlockingAtAnyMomentEndsWithTheRealFile() async throws {
        for gap in [0, 1, 5, 20, 60] {
            let engine = FakeEngine([.freeze, .freeze])
            let store = QvacModelStore(engine: engine, memoryObserver: DeviceMemoryObserver(), stallTimeout: .seconds(2))
            let mock = MockSalkRuntime()
            let suite = "com.binarybears.salk.tests.\(UUID().uuidString)"
            let app = AppViewModel(
                llmRuntime: mock, sttRuntime: mock, ttsRuntime: mock, downloadRuntime: store, audioPipeline: mock,
                lifecycleRuntime: mock, modelContainer: try SalkModelContainerFactory.makeContainer(isStoredInMemoryOnly: true),
                preferencesStore: SalkPreferencesStore(userDefaults: try XCTUnwrap(UserDefaults(suiteName: suite))),
                startSystemObservers: false
            )
            defer {
                UserDefaults().removePersistentDomain(forName: suite)
                try? FileManager.default.removeItem(at: engine.homeDirectory)
            }
            let models = app.modelManagerViewModel
            await app.bootstrap()
            await models.requestDownloads([model])
            for _ in 0..<3 {
                try await Task.sleep(for: .milliseconds(gap))
                Task { await app.handleScenePhase(.inactive) }
                let locked = Task { await app.handleScenePhase(.background) }
                try await Task.sleep(for: .milliseconds(gap))
                if models.isInstalled(model) { XCTAssertNotNil(ModelFiles(home: engine.homeDirectory).files(of: model)) }
                Task { await app.handleScenePhase(.inactive) }
                await app.handleScenePhase(.active)
                await locked.value
            }
            for _ in 0..<300 where !models.isInstalled(model) { try await Task.sleep(for: .milliseconds(20)) }
            XCTAssertTrue(models.isInstalled(model), "gap \(gap) ms: \(models.state(for: model))")
            XCTAssertNotNil(ModelFiles(home: engine.homeDirectory).files(of: model))
            XCTAssertTrue(app.preferences.pendingDownloadIDs.isEmpty)
        }
    }

    @MainActor
    func testNothingDownloadsWhileLockedOrOffline() async throws {
        let harness = try SalkTestFactory.makeHarness()
        defer { harness.tearDown() }
        await harness.appViewModel.bootstrap()
        let models = harness.modelManagerViewModel

        await harness.appViewModel.handleScenePhase(.background)
        await models.requestDownloads([model])
        XCTAssertFalse(models.anyActiveDownload)
        await models.connectionChanged(isOffline: true, isOnMobileData: false)
        await harness.appViewModel.handleScenePhase(.active)
        XCTAssertFalse(models.anyActiveDownload)
        await models.connectionChanged(isOffline: false, isOnMobileData: false)
        await models.waitForActiveDownloads()
        XCTAssertTrue(models.isInstalled(model))
    }
}
