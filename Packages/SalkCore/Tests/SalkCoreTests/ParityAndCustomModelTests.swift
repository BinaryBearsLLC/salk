import Foundation
import XCTest
@testable import SalkCore

final class ParityAndCustomModelTests: XCTestCase {

    func testSalkPackCodecRoundTripPreservesSectionsPagesAndImageRefs() throws {
        let pack = KnowledgePack(
            id: "pack-1",
            title: "Alpine Safety Field Guide",
            sourceType: "pdf",
            description: "High-altitude protocols",
            chunkCount: 2,
            totalChars: 140
        )
        let chunks = [
            KnowledgeChunk(
                packId: pack.id,
                packTitle: pack.title,
                sectionTitle: "Emergency Radio",
                pageNumber: 4,
                content: "Use Channel 7B (156.35 MHz) with callsign Pine-4.",
                orderIndex: 0,
                imageRefs: ["fig-radio.png"]
            ),
            KnowledgeChunk(
                packId: pack.id,
                packTitle: pack.title,
                sectionTitle: "Water Purification",
                pageNumber: 9,
                content: "Boil glacial meltwater for 30 minutes at 3000m.",
                orderIndex: 1
            ),
        ]

        let json = try SalkPackCodec.encode(pack: pack, chunks: chunks)
        let decoded = try SalkPackCodec.decode(json)

        XCTAssertEqual(decoded.formatVersion, 1)
        XCTAssertEqual(decoded.title, "Alpine Safety Field Guide")
        XCTAssertEqual(decoded.sections.count, 2)
        XCTAssertEqual(decoded.sections[0].heading, "Emergency Radio")
        XCTAssertEqual(decoded.sections[0].pageNumber, 4)
        XCTAssertEqual(decoded.sections[0].imageRefs, ["fig-radio.png"])

        let restored = SalkPackCodec.toChunks(packId: "pack-2", bundle: decoded)
        XCTAssertEqual(restored.count, 2)
        XCTAssertEqual(restored[1].pageNumber, 9)
        XCTAssertEqual(SalkPackCodec.suggestedFilename(title: pack.title), "alpine-safety-field-guide.salkpack")
    }

    func testCustomModelValidatorNormalizesHuggingFaceAndVerifiesGgufHeader() {
        let hfBlob = "https://huggingface.co/owner/repo/blob/main/Qwen3.5-4B-Q4_K_M.gguf"
        XCTAssertEqual(
            CustomModelValidator.normalizeDownloadUrl(hfBlob),
            "https://huggingface.co/owner/repo/resolve/main/Qwen3.5-4B-Q4_K_M.gguf"
        )
        XCTAssertNil(CustomModelValidator.normalizeDownloadUrl("http://insecure.example.com/model.gguf"))
        XCTAssertTrue(CustomModelValidator.isGgufMagicHeader(Data([0x47, 0x47, 0x55, 0x46, 0x03])))
        XCTAssertFalse(CustomModelValidator.isGgufMagicHeader(Data("<html>".utf8)))
        XCTAssertEqual(CustomModelValidator.inferQuantization(from: "Llama-3.2-3B-Q4_K_M.gguf"), "Q4_K_M")
        XCTAssertEqual(CustomModelValidator.inferParameterCount(from: "Llama-3.2-3B-Q4_K_M.gguf"), "3B")

        let compatible = CustomModelValidator.evaluateCompatibility(
            filename: "TinyModel-1.5B-Q4_K_M.gguf",
            fileSizeBytes: 1_100_000_000,
            hasGgufHeader: true,
            physicalRamBytes: 8_589_934_592,
            availableRamBytes: 5_000_000_000,
            freeDiskBytes: 20_000_000_000
        )
        XCTAssertEqual(compatible.compatibility, .compatible)
        XCTAssertTrue(compatible.canProceed)

        let badMagic = CustomModelValidator.evaluateCompatibility(
            filename: "not-a-model.gguf",
            fileSizeBytes: 500_000_000,
            hasGgufHeader: false,
            physicalRamBytes: 8_589_934_592,
            availableRamBytes: 5_000_000_000,
            freeDiskBytes: 20_000_000_000
        )
        XCTAssertEqual(badMagic.compatibility, .incompatible)
        XCTAssertFalse(badMagic.canProceed)

        let tooLarge = CustomModelValidator.evaluateCompatibility(
            filename: "HugeModel-70B-Q4_K_M.gguf",
            fileSizeBytes: 40_000_000_000,
            hasGgufHeader: true,
            physicalRamBytes: 8_589_934_592,
            availableRamBytes: 4_000_000_000,
            freeDiskBytes: 100_000_000_000
        )
        XCTAssertEqual(tooLarge.compatibility, .incompatible)
        XCTAssertFalse(tooLarge.canProceed)
    }

    func testAllCatalogModelsHaveValidMetadataAndRoundTripInMockRuntime() async throws {
        let runtime = MockSalkRuntime(preinstalledModels: ModelCatalog.all)
        for chatModel in ModelCatalog.chatModels {
            let loaded = try await runtime.loadChatModel(
                chatModel,
                contextSize: ContextWindowPreset.standard8K.tokenCount,
                kvPolicy: .default
            )
            XCTAssertEqual(loaded.modelID, chatModel.id)
            let loadedID = await runtime.loadedChatModelID()
            XCTAssertEqual(loadedID, chatModel.id)
        }
        for sttModel in ModelCatalog.sttModels {
            try await runtime.loadSTTModel(sttModel)
            let loadedID = await runtime.loadedSTTModelID()
            XCTAssertEqual(loadedID, sttModel.id)
        }
        for ttsModel in ModelCatalog.ttsModels {
            try await runtime.loadTTSModel(ttsModel, voice: .f1)
            let loadedID = await runtime.loadedTTSModelID()
            XCTAssertEqual(loadedID, ttsModel.id)
        }
    }

    func testUserMemoryFormatterGroupsAndFormatsPromptCleanly() {
        let items = [
            UserMemoryItem(section: "Pets", fact: "Dog named Atlas"),
            UserMemoryItem(section: "Preferences", fact: "Prefers matcha green tea"),
        ]
        let sections = UserMemoryFormatter.groupBySection(items)
        XCTAssertEqual(sections.count, 2)
        let prompt = UserMemoryFormatter.formatForSystemPrompt(items)
        XCTAssertNotNil(prompt)
        XCTAssertTrue(prompt!.contains("Atlas"))
        XCTAssertTrue(prompt!.contains("matcha green tea"))
    }

    func testVoicePaceAndPausePresetsHaveExpectedParityValues() {
        XCTAssertEqual(VoicePacePreset.relaxed.speedMultiplier, 0.88, accuracy: 0.001)
        XCTAssertEqual(VoicePacePreset.normal.speedMultiplier, 1.0, accuracy: 0.001)
        XCTAssertEqual(VoicePacePreset.brisk.speedMultiplier, 1.15, accuracy: 0.001)
        XCTAssertEqual(VoicePauseTolerance.quick.silenceMs, 750)
        XCTAssertEqual(VoicePauseTolerance.balanced.silenceMs, 1150)
        XCTAssertEqual(VoicePauseTolerance.patient.silenceMs, 1750)
    }
}
