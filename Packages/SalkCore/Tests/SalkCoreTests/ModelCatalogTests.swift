import Foundation
import XCTest
@testable import SalkCore

final class ModelCatalogTests: XCTestCase {
    /// If this fails, an app update would make people download gigabytes they already have.
    /// Don't edit a line here to make it pass: add the new file to the catalog as a new model, and pin it too.
    func testShippedModelsKeepTheirFiles() {
        let shipped: [String: (src: String, sha256: String)] = [
            "QWEN3_5_4B_MULTIMODAL_Q4_K_M": (
                "registry://hf/unsloth/Qwen3.5-4B-GGUF/resolve/e87f176479d0855a907a41277aca2f8ee7a09523/Qwen3.5-4B-Q4_K_M.gguf",
                "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4"
            ),
            "QWEN3_5_2B_MULTIMODAL_Q4_K_M": (
                "registry://hf/unsloth/Qwen3.5-2B-GGUF/resolve/f6d5376be1edb4d416d56da11e5397a961aca8ae/Qwen3.5-2B-Q4_K_M.gguf",
                "aaf42c8b7c3cab2bf3d69c355048d4a0ee9973d48f16c731c0520ee914699223"
            ),
            "QWEN3_5_0_8B_MULTIMODAL_Q4_K_M": (
                "registry://hf/unsloth/Qwen3.5-0.8B-GGUF/resolve/6ab461498e2023f6e3c1baea90a8f0fe38ab64d0/Qwen3.5-0.8B-Q4_K_M.gguf",
                "bd258782e35f7f458f8aced1adc053e6e92e89bc735ba3be89d38a06121dc517"
            ),
            "PARAKEET_TRANSCRIBEPSY_250M_EU_Q8_0": (
                "registry://s3/qvac_models_compiled/ggml/transcribepsy/2026-11-09/transcribepsy-250m-eu.gguf",
                "1b81d33c96d687b00b4d98068b58e038d5dee909e11f74bada343bb6bedce3b2"
            ),
            "PARAKEET_TRANSCRIBEPSY2_250M_Q8_0": (
                "registry://hf/qvac/TranscribePsy2-250M-EU-sub-ggufs/resolve/f1e93df6b578d31f9f48a74b588f3de6c7206cab/transcribepsy2-250m-eu-sub-q8_0.gguf",
                "83192e316b0049561715e7793ae457454b271c4aa768ac374200a357bfcea15f"
            ),
            "TTS_MULTILINGUAL_SUPERTONIC3_Q8_0": (
                "registry://s3/qvac_models_compiled/ggml/supertonic/2026-06-15/supertonic3-q8_0.gguf",
                "139ba4f76ff1c703cd072030b4e28fa009593162dc686aa2b3ce588991179899"
            ),
            "TTS_MULTILINGUAL_SUPERTONIC3_Q4_0": (
                "registry://s3/qvac_models_compiled/ggml/supertonic/2026-06-24/supertonic3-q4_0.gguf",
                "e3f3edc816b3fb4d8dae0067b2cc7e3dbeaac1e78e21293c803bd57011425fb7"
            ),
        ]
        for (id, file) in shipped {
            let model = ModelCatalog.model(id: id)
            XCTAssertEqual(model?.src, file.src, "\(id) moved or left the catalog")
            XCTAssertEqual(model?.sha256Checksum, file.sha256, "\(id) is a different file now")
        }
        XCTAssertEqual(Set(ModelCatalog.all.map(\.id)), Set(shipped.keys), "Pin every model that ships")
    }

    func testManifestSurvivesEntriesItCannotRead() throws {
        let json = """
        {"version": 7, "addedLater": true, "records": {
          "GOOD": {"modelID": "GOOD", "installedSizeBytes": 10, "sha256Verified": true, "installedAt": 0, "addedLater": 1},
          "BAD": {"modelID": "BAD", "size": "unknown"}
        }}
        """
        let manifest = try JSONDecoder().decode(InstalledModelManifest.self, from: Data(json.utf8))
        XCTAssertEqual(Array(manifest.records.keys), ["GOOD"])
        XCTAssertEqual(try JSONDecoder().decode(InstalledModelManifest.self, from: JSONEncoder().encode(manifest)), manifest)
    }

    func testCatalogContainsAllSevenCuratedModelsWithExactQvacConstants() {
        XCTAssertEqual(ModelCatalog.all.count, 7)
        XCTAssertEqual(ModelCatalog.chatModels.count, 3)
        XCTAssertEqual(ModelCatalog.sttModels.count, 2)
        XCTAssertEqual(ModelCatalog.ttsModels.count, 2)

        // Default Chat: Qwen3.5-4B
        let chat = ModelCatalog.defaultChatModel
        XCTAssertEqual(chat.id, "QWEN3_5_4B_MULTIMODAL_Q4_K_M")
        XCTAssertEqual(chat.modelId, "Qwen3.5-4B-Q4_K_M.gguf")
        XCTAssertEqual(chat.expectedSize, 2_740_937_888)
        XCTAssertEqual(chat.sha256Checksum, "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4")
        XCTAssertEqual(chat.engine, "llamacpp-completion")
        XCTAssertEqual(
            chat.src,
            "registry://hf/unsloth/Qwen3.5-4B-GGUF/resolve/e87f176479d0855a907a41277aca2f8ee7a09523/Qwen3.5-4B-Q4_K_M.gguf"
        )

        // Optional Chat: Qwen3.5-2B & 0.8B
        XCTAssertEqual(ModelCatalog.qwen35_2B.expectedSize, 1_280_835_840)
        XCTAssertEqual(
            ModelCatalog.qwen35_2B.sha256Checksum,
            "aaf42c8b7c3cab2bf3d69c355048d4a0ee9973d48f16c731c0520ee914699223"
        )
        XCTAssertEqual(ModelCatalog.qwen35_0_8B.expectedSize, 532_517_120)
        XCTAssertEqual(
            ModelCatalog.qwen35_0_8B.sha256Checksum,
            "bd258782e35f7f458f8aced1adc053e6e92e89bc735ba3be89d38a06121dc517"
        )

        // Default STT: TranscribePsy 250M EU (Core ML ANE)
        let stt = ModelCatalog.defaultSTTModel
        XCTAssertEqual(stt.id, "PARAKEET_TRANSCRIBEPSY_250M_EU_Q8_0")
        XCTAssertEqual(stt.modelId, "transcribepsy-250m-eu.gguf")
        XCTAssertEqual(stt.expectedSize, 307_402_624)
        XCTAssertEqual(stt.sha256Checksum, "1b81d33c96d687b00b4d98068b58e038d5dee909e11f74bada343bb6bedce3b2")
        XCTAssertEqual(stt.engine, "parakeet-transcription")
        XCTAssertTrue(stt.supportsCoreMLANE)

        // Optional STT: TranscribePsy2 250M
        XCTAssertEqual(ModelCatalog.transcribePsy2.id, "PARAKEET_TRANSCRIBEPSY2_250M_Q8_0")
        XCTAssertEqual(ModelCatalog.transcribePsy2.modelId, "transcribepsy2-250m-eu-sub-q8_0.gguf")
        XCTAssertEqual(ModelCatalog.transcribePsy2.expectedSize, 304_893_824)
        XCTAssertEqual(
            ModelCatalog.transcribePsy2.sha256Checksum,
            "83192e316b0049561715e7793ae457454b271c4aa768ac374200a357bfcea15f"
        )

        // Default TTS: Supertonic 3 Q8_0
        let tts = ModelCatalog.defaultTTSModel
        XCTAssertEqual(tts.id, "TTS_MULTILINGUAL_SUPERTONIC3_Q8_0")
        XCTAssertEqual(tts.modelId, "supertonic3-q8_0.gguf")
        XCTAssertEqual(tts.expectedSize, 126_745_792)
        XCTAssertEqual(tts.sha256Checksum, "139ba4f76ff1c703cd072030b4e28fa009593162dc686aa2b3ce588991179899")
        XCTAssertEqual(tts.engine, "tts-ggml")
        XCTAssertEqual(tts.ttsEngine, "supertonic")

        // Optional TTS: Supertonic 3 Q4_0
        XCTAssertEqual(ModelCatalog.supertonic3Q4.id, "TTS_MULTILINGUAL_SUPERTONIC3_Q4_0")
        XCTAssertEqual(ModelCatalog.supertonic3Q4.modelId, "supertonic3-q4_0.gguf")
        XCTAssertEqual(ModelCatalog.supertonic3Q4.expectedSize, 84_658_368)
        XCTAssertEqual(
            ModelCatalog.supertonic3Q4.sha256Checksum,
            "e3f3edc816b3fb4d8dae0067b2cc7e3dbeaac1e78e21293c803bd57011425fb7"
        )
    }

    func testCatalogIntegrityInvariants() {
        let ids = Set(ModelCatalog.all.map(\.id))
        let modelIds = Set(ModelCatalog.all.map(\.modelId))
        let sources = Set(ModelCatalog.all.map(\.src))
        let hashes = Set(ModelCatalog.all.map(\.sha256Checksum))

        XCTAssertEqual(ids.count, ModelCatalog.all.count)
        XCTAssertEqual(modelIds.count, ModelCatalog.all.count)
        XCTAssertEqual(sources.count, ModelCatalog.all.count)
        XCTAssertEqual(hashes.count, ModelCatalog.all.count)

        for model in ModelCatalog.all {
            XCTAssertTrue(SHA256Verifier.isValidSHA256Hex(model.sha256Checksum), "Invalid SHA-256 on \(model.id)")
            XCTAssertEqual(model.sha256Checksum, model.sha256Checksum.lowercased())
            XCTAssertTrue(model.src.hasPrefix("registry://"))
            XCTAssertGreaterThan(model.expectedSize, 0)
            XCTAssertEqual(ModelCatalog.model(id: model.id), model)
            XCTAssertEqual(ModelCatalog.model(forModelId: model.modelId), model)
            XCTAssertEqual(ModelCatalog.model(forSource: model.src), model)
        }

        for category in ModelCategory.allCases {
            let defaults = ModelCatalog.models(in: category).filter(\.isDefault)
            XCTAssertEqual(defaults.count, 1, "Expected exactly 1 default model in \(category)")
            XCTAssertEqual(defaults.first, ModelCatalog.defaultModel(for: category))
        }
    }

    func testRecommendedChatModelScalesWithRAM() {
        XCTAssertEqual(ModelCatalog.recommendedChatModel(forPhysicalMemoryBytes: 12_884_901_888), ModelCatalog.qwen35_4B)
        XCTAssertEqual(ModelCatalog.recommendedChatModel(forPhysicalMemoryBytes: 8_000_000_000), ModelCatalog.qwen35_4B)
        XCTAssertEqual(ModelCatalog.recommendedChatModel(forPhysicalMemoryBytes: 6_000_000_000), ModelCatalog.qwen35_2B)
        XCTAssertEqual(ModelCatalog.recommendedChatModel(forPhysicalMemoryBytes: 4_000_000_000), ModelCatalog.qwen35_0_8B)
    }

    func testByteFormattingAndPreferencesCodableRoundTrip() throws {
        XCTAssertEqual(ByteFormatting.formatBytes(Int64(2_740_937_888)), "2.74 GB")
        XCTAssertEqual(ByteFormatting.formatBytes(Int64(307_402_624)), "307.4 MB")
        XCTAssertEqual(ByteFormatting.formatBytes(Int64(12_500)), "12.5 KB")
        XCTAssertEqual(ByteFormatting.formatBytes(Int64(512)), "512 B")
        XCTAssertEqual(ByteFormatting.formatBytes(UInt64(8_000_000_000)), "8.00 GB")
        XCTAssertEqual(ByteFormatting.formatRate(bytesPerSecond: 42_500_000), "42.5 MB/s")

        let prefs = AppPreferences(
            selectedChatModelID: ModelCatalog.qwen35_2B.id,
            contextWindow: .extended16K,
            kvCacheMode: .q8_0,
            enableThinking: true,
            selectedVoice: .m1,
            lowMemoryVoiceMode: true
        )
        let data = try JSONEncoder().encode(prefs)
        let decoded = try JSONDecoder().decode(AppPreferences.self, from: data)
        XCTAssertEqual(decoded, prefs)
        XCTAssertEqual(decoded.resolvedChatModel, ModelCatalog.qwen35_2B)
        XCTAssertEqual(decoded.selectedVoice.voiceCode, "M1")
    }
}
