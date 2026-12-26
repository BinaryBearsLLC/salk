import Foundation
import SalkCore
import XCTest
@testable import Salk

@MainActor
final class AllModelsAndParityTests: XCTestCase {

    func testAllBuiltInCatalogModelsLoadAndGenerateCleanly() async throws {
        let container = try SalkModelContainerFactory.makeContainer(isStoredInMemoryOnly: true)
        let runtime = MockSalkRuntime(preinstalledModels: ModelCatalog.all, tokenDelayNanoseconds: 1_000_000)
        let appVM = AppViewModel(runtime: runtime, modelContainer: container, startSystemObservers: false)
        await appVM.bootstrap()

        // Verify ALL chat models: 0.8B, 2B, 4B
        XCTAssertGreaterThanOrEqual(ModelCatalog.chatModels.count, 3)
        for model in ModelCatalog.chatModels {
            appVM.preferences.selectedChatModelID = model.id
            let convo = appVM.chatViewModel.createNewConversation()
            XCTAssertNotNil(convo)
            await appVM.chatViewModel.sendMessage("Hello from \(model.shortName)")
            XCTAssertEqual(appVM.chatViewModel.messages.last?.role, .assistant)
            XCTAssertFalse(appVM.chatViewModel.messages.last?.content.isEmpty ?? true)
        }

        // Verify ALL STT models (Parakeet)
        for sttModel in ModelCatalog.sttModels {
            try await runtime.loadSTTModel(sttModel)
            let loaded = await runtime.loadedSTTModelID()
            XCTAssertEqual(loaded, sttModel.id)
        }

        // Verify ALL TTS models (Supertonic 3 Q8_0 + Q4_0) & pace presets
        for ttsModel in ModelCatalog.ttsModels {
            try await runtime.loadTTSModel(ttsModel, voice: .f1)
            let chunk = try await runtime.synthesize(text: "Offline voice ready.", voice: .f1, speed: VoicePacePreset.brisk.speedMultiplier)
            XCTAssertFalse(chunk.samples.isEmpty)
        }
    }

    func testCustomGgufModelPrecheckImportSelectAndDelete() async throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("salk-custom-model-test-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let observer = DeviceMemoryObserver(storageProbeURL: tempDir)
        let customManager = CustomModelManager(homeDirectory: tempDir, memoryObserver: observer)

        // 1. Reject non-GGUF file cleanly
        let badFile = tempDir.appendingPathComponent("bad.gguf")
        try Data("NOT_A_GGUF_FILE".utf8).write(to: badFile)
        let badCheck = await customManager.precheckCustomModelFile(url: badFile)
        XCTAssertEqual(badCheck.compatibility, .incompatible)
        XCTAssertFalse(badCheck.hasGgufHeader)

        // 2. Accept valid GGUF header file, import, register, and delete
        let goodFile = tempDir.appendingPathComponent("Sample-1.5B-Q4_K_M.gguf")
        var ggufData = Data([0x47, 0x47, 0x55, 0x46, 0x03, 0x00, 0x00, 0x00])
        ggufData.append(Data(repeating: 0x01, count: 4096))
        try ggufData.write(to: goodFile)

        let goodCheck = await customManager.precheckCustomModelFile(url: goodFile)
        XCTAssertTrue(goodCheck.hasGgufHeader)
        XCTAssertEqual(goodCheck.quantization, "Q4_K_M")
        XCTAssertTrue(goodCheck.canProceed)

        let imported = try await customManager.importCustomModelFile(url: goodFile, customDisplayName: "Sample 1.5B")
        XCTAssertTrue(imported.isCustom)
        XCTAssertEqual(imported.displayName, "Sample 1.5B")

        let listed = await customManager.listCustomDescriptors()
        XCTAssertEqual(listed.count, 1)

        try await customManager.deleteCustomModel(id: imported.id)
        let afterDelete = await customManager.listCustomDescriptors()
        XCTAssertTrue(afterDelete.isEmpty)
    }

    func testOfflineSqliteKnowledgeStoreSearchAndSalkPackRoundTrip() async throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("salk-kb-test-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let store = SqliteKnowledgeStore(databaseURL: tempDir.appendingPathComponent("kb.sqlite"))
        let service = KnowledgeService(store: store)

        let imported = try await service.importText(
            title: "Alpine Safety Guide",
            rawText: "## Emergency Radio\nUse Channel 7B (156.35 MHz) and callsign Pine-4.\n\n## Water\nBoil for 30 minutes at 3000m.",
            sourceType: "md",
            description: "Field reference"
        )
        XCTAssertEqual(imported.title, "Alpine Safety Guide")

        let search = await service.search(query: "Channel 7B Pine-4", packTitleFilter: nil, limit: 3)
        XCTAssertFalse(search.hits.isEmpty)
        XCTAssertTrue(search.hits[0].excerpt.contains("156.35 MHz"))

        // Export to portable .salkpack and re-import cleanly
        let exportedURL = try await service.exportPackToTempFileURL(packId: imported.id)
        XCTAssertTrue(exportedURL.lastPathComponent.hasSuffix(".salkpack"))

        let reimported = try await service.importFileURL(exportedURL)
        XCTAssertEqual(reimported.sourceType, "salkpack")
        XCTAssertEqual(reimported.title, "Alpine Safety Guide")

        // Verify disabled packs stay isolated
        await service.setPackEnabled(packId: imported.id, enabled: false)
        await service.setPackEnabled(packId: reimported.id, enabled: false)
        let afterDisable = await service.search(query: "Pine-4", packTitleFilter: nil, limit: 3)
        XCTAssertTrue(afterDisable.hits.isEmpty)
    }

    func testPersonalMemoryAndChatOrganizationPersistence() async throws {
        let container = try SalkModelContainerFactory.makeContainer(isStoredInMemoryOnly: true)
        let store = LocalConversationStore(container: container)

        let convo = try store.createConversation(title: "Trail Plan")
        try store.updateOrganization(conversation: convo, projectName: "Backcountry", tagColor: .sage, tagIcon: .star)
        let fetched = try store.fetchConversation(id: convo.id)
        XCTAssertEqual(fetched?.projectName, "Backcountry")
        XCTAssertEqual(fetched?.tagColor, .sage)
        XCTAssertEqual(fetched?.tagIcon, .star)

        let saveOutcome = try store.upsertMemoryItem(section: "Pets", fact: "Dog named Atlas")
        if case .saved(let sec, let fact) = saveOutcome {
            XCTAssertEqual(sec, "Pets")
            XCTAssertEqual(fact, "Dog named Atlas")
        } else {
            XCTFail("Expected .saved outcome")
        }
        let dupOutcome = try store.upsertMemoryItem(section: "pets", fact: "dog named atlas")
        if case .duplicate = dupOutcome {
            // expected
        } else {
            XCTFail("Expected .duplicate outcome")
        }

        let items = try store.fetchMemoryItems()
        XCTAssertEqual(items.count, 1)
        try store.deleteMemorySection(title: "Pets")
        XCTAssertTrue(try store.fetchMemoryItems().isEmpty)
    }

    func testSalkEvalSuiteVersionAndPrivacySafeMetadata() {
        XCTAssertEqual(SalkSharedAdapter.evalSuiteVersion(), "1.0.0")
        XCTAssertEqual(salkEvalSchemaVersion, "1.2")
        XCTAssertEqual(SalkEvalController.sanitizeBackendDevice("Apple M4 Metal GPU"), "Apple Metal GPU")
        XCTAssertEqual(SalkEvalController.sanitizeBackendDevice("CPU"), "CPU")
        XCTAssertEqual(SalkEvalController.roundToRamTierGb(8_589_934_592), 8)
        XCTAssertEqual(SalkEvalController.roundToRamTierGb(12_884_901_888), 12)
    }

    func testPhoneCheckAutoAppliesCalibratedBudgetsAndRespectsManualOverride() async throws {
        let container = try SalkModelContainerFactory.makeContainer(isStoredInMemoryOnly: true)
        let runtime = MockSalkRuntime(preinstalledModels: ModelCatalog.all, tokenDelayNanoseconds: 1_000_000)
        let customBenchmark = DeviceBenchmarkResult(
            ramGB: 12.0,
            freeStorageGB: 64.0,
            cpuCores: 8,
            acceleratorClass: .fastGpu,
            tier: .flagship,
            recommendedModelID: ModelCatalog.defaultChatModel.id,
            recommendedContextLabel: "16K",
            summaryHeadline: "Flagship Ready",
            summaryBody: "Ready",
            recommendedReasoningBudget: 1536,
            recommendedMaxResponseTokens: 2560,
            budgetCalibrationReason: "Balanced flagship budgets"
        )
        let appVM = AppViewModel(
            llmRuntime: runtime,
            sttRuntime: runtime,
            ttsRuntime: runtime,
            downloadRuntime: runtime,
            audioPipeline: runtime,
            lifecycleRuntime: runtime,
            deviceBenchmarkRunner: { customBenchmark },
            modelContainer: container,
            startSystemObservers: false
        )

        await appVM.runDeviceCheck()
        XCTAssertEqual(appVM.preferences.reasoningBudget, 1536)
        XCTAssertEqual(appVM.preferences.maxResponseTokens, 2560)
        XCTAssertFalse(appVM.preferences.hasUserCustomizedBudgets)

        // Manual override sticks across future Phone Checks until reset.
        appVM.setCustomReasoningBudget(768)
        appVM.setCustomMaxResponseTokens(1536)
        XCTAssertTrue(appVM.preferences.hasUserCustomizedBudgets)

        await appVM.runDeviceCheck()
        XCTAssertEqual(appVM.preferences.reasoningBudget, 768)
        XCTAssertEqual(appVM.preferences.maxResponseTokens, 1536)

        // Explicit reset restores Phone Check defaults.
        appVM.resetBudgetsToPhoneCheckDefaults()
        XCTAssertFalse(appVM.preferences.hasUserCustomizedBudgets)
        XCTAssertEqual(appVM.preferences.reasoningBudget, 1536)
        XCTAssertEqual(appVM.preferences.maxResponseTokens, 2560)
    }
}
