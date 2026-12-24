import Foundation
import SalkCore
import SwiftUI
import XCTest
@testable import Salk

/// Downloads real files with the real engine, so it needs a network and stays out of the normal run.
/// Run it whenever the engine is updated, since `ModelFiles` relies on how it names its files. The value is a model's id:
/// `TEST_RUNNER_SALK_REAL_DOWNLOADS=TTS_MULTILINGUAL_SUPERTONIC3_Q4_0 xcodebuild test -only-testing:SalkTests/RealDownloadTests ...`
final class RealDownloadTests: XCTestCase {

    @MainActor
    func testDownloadSurvivesLockingTheScreen() async throws {
        guard let id = ProcessInfo.processInfo.environment["SALK_REAL_DOWNLOADS"] else { throw XCTSkip("Needs a network") }
        let model = try XCTUnwrap(ModelCatalog.model(id: id))
        let home = FileManager.default.temporaryDirectory.appendingPathComponent("salk-real-\(UUID().uuidString)")
        let suite = "com.binarybears.salk.tests.real.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        let runtime = SalkRuntimeContainer(
            homeDirectory: home, checkpointDirectory: home.appendingPathComponent("checkpoints"),
            startMemoryMonitoring: false
        )
        let app = AppViewModel(
            llmRuntime: runtime.llm, sttRuntime: runtime.stt, ttsRuntime: runtime.tts,
            downloadRuntime: runtime.downloads, audioPipeline: runtime.audio, lifecycleRuntime: runtime.lifecycle,
            modelContainer: try SalkModelContainerFactory.makeContainer(isStoredInMemoryOnly: true),
            preferencesStore: SalkPreferencesStore(userDefaults: defaults), startSystemObservers: false
        )
        let models = app.modelManagerViewModel
        let start = Date()
        @MainActor func log(_ text: String) {
            let files = ModelFiles(home: home).files(of: model).map { "\($0.count) files" } ?? "no file"
            print("SALK \(String(format: "%5.1f", Date().timeIntervalSince(start))) \(text) | \(models.state(for: model)) | \(files)")
        }
        await app.bootstrap()
        await models.requestDownloads([model])
        for (name, gap) in [("slow lock", 4000), ("quick lock", 30), ("instant lock", 0)] {
            let from = models.state(for: model).bytesDownloaded
            while models.state(for: model).isActive, models.state(for: model).bytesDownloaded < from + 8_000_000,
                  Date().timeIntervalSince(start) < 600 {
                try await Task.sleep(for: .milliseconds(200))
            }
            log("\(name): downloading")
            // Exactly what the app does: one unstructured task for each change of phase.
            Task { await app.handleScenePhase(.inactive) }
            Task { await app.handleScenePhase(.background) }
            try await Task.sleep(for: .milliseconds(gap))
            log("\(name): locked, engine asleep: \(await runtime.runtimeActor.isPaused())")
            Task { await app.handleScenePhase(.inactive) }
            await app.handleScenePhase(.active)
            log("\(name): unlocked")
            XCTAssertEqual(models.isInstalled(model), ModelFiles(home: home).files(of: model) != nil)
        }
        var ticks = 0
        while !models.isInstalled(model), Date().timeIntervalSince(start) < 900 {
            try await Task.sleep(for: .milliseconds(500))
            ticks += 1
            if ticks % 10 == 0 { log("waiting") }
        }
        log("end")
        let files = try XCTUnwrap(ModelFiles(home: home).completeFiles(of: model), "Still missing after all this time")
        // The engine may add small notes of its own.
        XCTAssertEqual(files.values.reduce(0, +) / 1_000_000, model.downloadSize / 1_000_000)
        let main = try XCTUnwrap(files.first { $0.value == model.expectedSize }?.key)
        XCTAssertTrue(try SHA256Verifier.verify(fileAt: home.appendingPathComponent(main), expectedHex: model.sha256Checksum))
        try await runtime.modelStore.deleteModel(model)
        XCTAssertFalse(ModelFiles(home: home).containAnything(of: model))

        await models.cancelDownload(model)
        await runtime.shutdown()
        defaults.removePersistentDomain(forName: suite)
        try? FileManager.default.removeItem(at: home)
    }
}
