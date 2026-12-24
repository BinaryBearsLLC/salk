import Foundation
import XCTest
@testable import SalkCore

final class DownloadStateMachineTests: XCTestCase {
    func testFullLifecyclePauseResumeVerifyAndDelete() {
        var machine = DownloadStateMachine()
        let model = ModelCatalog.qwen35_4B

        XCTAssertEqual(machine.state(for: model.id), .notInstalled)
        XCTAssertTrue(machine.state(for: model.id).canStart)

        let queued = machine.apply(.enqueue(totalBytes: model.expectedSize), for: model.id)
        XCTAssertEqual(queued, .queued)
        XCTAssertTrue(queued.isActive)
        XCTAssertTrue(queued.canPause)

        let halfway = machine.apply(
            .progress(
                ModelDownloadProgress(
                    modelID: model.id,
                    bytesDownloaded: 1_370_468_944,
                    totalBytes: model.expectedSize,
                    bytesPerSecond: 50_000_000
                )
            ),
            for: model.id
        )
        XCTAssertEqual(halfway.percentCompleted, 50)
        XCTAssertEqual(halfway.formattedSpeed, "50.0 MB/s")
        XCTAssertNotNil(halfway.formattedETA)

        // Pause preserves downloaded bytes
        let paused = machine.apply(.pause, for: model.id)
        XCTAssertEqual(paused, .paused(bytesDownloaded: 1_370_468_944, totalBytes: model.expectedSize))
        XCTAssertTrue(paused.canResume)
        XCTAssertFalse(paused.isActive)

        // Resume restores downloading from partial offset
        let resumed = machine.apply(.resume(totalBytes: model.expectedSize), for: model.id)
        XCTAssertEqual(
            resumed,
            .downloading(bytesDownloaded: 1_370_468_944, totalBytes: model.expectedSize, bytesPerSecond: 0)
        )

        // Verification stage
        let verifying = machine.apply(
            .progress(
                ModelDownloadProgress(
                    modelID: model.id,
                    bytesDownloaded: model.expectedSize,
                    totalBytes: model.expectedSize,
                    bytesPerSecond: 50_000_000,
                    isVerifying: true
                )
            ),
            for: model.id
        )
        XCTAssertEqual(verifying, .verifying(totalBytes: model.expectedSize))
        XCTAssertEqual(verifying.fractionCompleted, 1.0)

        // Installed
        let installedAt = Date(timeIntervalSince1970: 1_766_500_000)
        let installed = machine.apply(
            .complete(sizeBytes: model.expectedSize, sha256Verified: true, installedAt: installedAt),
            for: model.id
        )
        XCTAssertTrue(installed.isInstalled)
        XCTAssertTrue(installed.canDelete)
        XCTAssertTrue(installed.formattedProgressSummary.contains("SHA-256 Verified"))

        // Delete
        let deleted = machine.apply(.delete, for: model.id)
        XCTAssertEqual(deleted, .notInstalled)
    }

    func testCancelAndFailurePreserveOrClearPartialBytes() {
        var machine = DownloadStateMachine()
        let id = ModelCatalog.transcribePsyEU.id
        let total = ModelCatalog.transcribePsyEU.expectedSize

        machine.apply(
            .progress(ModelDownloadProgress(modelID: id, bytesDownloaded: 100_000_000, totalBytes: total, bytesPerSecond: 10_000_000)),
            for: id
        )

        // Cancel keeping partial bytes moves to paused
        let softCancel = machine.apply(.cancel(clearPartialData: false), for: id)
        XCTAssertEqual(softCancel, .paused(bytesDownloaded: 100_000_000, totalBytes: total))

        // Failure retains resumable bytes
        let failed = machine.apply(.fail(message: "Offline"), for: id)
        XCTAssertEqual(failed, .failed(message: "Offline", resumableBytes: 100_000_000, totalBytes: total))
        XCTAssertTrue(failed.canResume)

        // Hard cancel clears everything
        machine.apply(.resume(totalBytes: total), for: id)
        let hardCancel = machine.apply(.cancel(clearPartialData: true), for: id)
        XCTAssertEqual(hardCancel, .notInstalled)
    }

    func testSpeedEstimatorAndETAFormatting() {
        var estimator = DownloadSpeedEstimator(smoothingFactor: 0.5)
        XCTAssertEqual(estimator.record(bytesDownloaded: 0, timestamp: 10.0), 0)
        let first = estimator.record(bytesDownloaded: 10_000_000, timestamp: 11.0)
        XCTAssertEqual(first, 10_000_000, accuracy: 1.0)
        let second = estimator.record(bytesDownloaded: 30_000_000, timestamp: 12.0)
        XCTAssertEqual(second, 15_000_000, accuracy: 1.0)

        XCTAssertEqual(DownloadFormatting.formatETA(seconds: 42), "42s left")
        XCTAssertEqual(DownloadFormatting.formatETA(seconds: 125), "2m 5s left")
        XCTAssertEqual(DownloadFormatting.formatETA(seconds: 3_720), "1h 2m left")
    }

    func testSHA256VerifierMatchesFIPS180_4VectorsAndFiles() throws {
        // Known FIPS 180-4 SHA-256 test vectors
        let emptyHash = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        let abcHash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        let multiBlockInput = "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"
        let multiBlockHash = "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1"

        XCTAssertEqual(SHA256Verifier.pureSwiftHexDigest(of: Data()), emptyHash)
        XCTAssertEqual(SHA256Verifier.hexDigest(of: Data()), emptyHash)

        XCTAssertEqual(SHA256Verifier.pureSwiftHexDigest(of: Data("abc".utf8)), abcHash)
        XCTAssertEqual(SHA256Verifier.hexDigest(of: Data("abc".utf8)), abcHash)

        XCTAssertEqual(SHA256Verifier.pureSwiftHexDigest(of: Data(multiBlockInput.utf8)), multiBlockHash)
        XCTAssertEqual(SHA256Verifier.hexDigest(of: Data(multiBlockInput.utf8)), multiBlockHash)

        XCTAssertTrue(SHA256Verifier.verify(data: Data("abc".utf8), expectedHex: abcHash.uppercased()))
        XCTAssertFalse(SHA256Verifier.verify(data: Data("abd".utf8), expectedHex: abcHash))
        XCTAssertFalse(SHA256Verifier.verify(data: Data("abc".utf8), expectedHex: "not-a-valid-hash"))

        // Streaming file verification
        let tempURL = FileManager.default.temporaryDirectory
            .appendingPathComponent("salk-sha256-test-\(UUID().uuidString).bin")
        try Data(multiBlockInput.utf8).write(to: tempURL)
        defer { try? FileManager.default.removeItem(at: tempURL) }

        XCTAssertTrue(try SHA256Verifier.verify(fileAt: tempURL, expectedHex: multiBlockHash))
        XCTAssertFalse(try SHA256Verifier.verify(fileAt: tempURL, expectedHex: abcHash))
    }
}
