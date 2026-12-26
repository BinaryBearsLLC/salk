import AVFoundation
import Foundation
import PDFKit
import SalkCore
import UIKit
import XCTest
@testable import Salk

/// End-to-end live-hardware verification suite for physical iOS devices running real `QvacSDK`
/// (Apple Metal GPU + Core ML Apple Neural Engine) and KMP `SalkShared.xcframework`.
///
/// Stays completely skipped during normal CI / Simulator runs unless `SALK_LIVE_DEVICE_SUITE=1`
/// is provided via `TEST_RUNNER_SALK_LIVE_DEVICE_SUITE=1`.
///
/// Example:
/// ```bash
/// TEST_RUNNER_SALK_LIVE_DEVICE_SUITE=1 xcodebuild test \
///   -project Salk.xcodeproj -scheme Salk -destination 'id=<UDID>' \
///   -only-testing:SalkTests/LiveDeviceAllModelsTests
/// ```
@MainActor
final class LiveDeviceAllModelsTests: XCTestCase {

    private func requireLiveDeviceMode() throws {
        guard ProcessInfo.processInfo.environment["SALK_LIVE_DEVICE_SUITE"] == "1" else {
            throw XCTSkip("Live physical-device suite disabled (set SALK_LIVE_DEVICE_SUITE=1 to run).")
        }
    }

    private func ensureDownloaded(_ model: ModelDescriptor, runtime: SalkRuntimeContainer) async throws {
        if await runtime.modelStore.isInstalled(modelID: model.id) {
            print("[LIVE-IOS] Already installed: \(model.displayName) (\(model.shortSize))")
            return
        }
        print("[LIVE-IOS] Downloading \(model.displayName) (\(ByteFormatting.formatShort(model.downloadSize)))...")
        let start = Date()
        var lastLogPct = -10
        let stream = await runtime.modelStore.download(model)
        for try await progress in stream {
            let pct = Int((progress.fractionCompleted * 100.0).rounded())
            if pct >= lastLogPct + 20 || progress.isVerifying {
                lastLogPct = pct
                let rate = ByteFormatting.formatRate(bytesPerSecond: progress.bytesPerSecond)
                print("[LIVE-IOS]   \(model.shortName): \(pct)% (\(rate))\(progress.isVerifying ? " [verifying]" : "")")
            }
        }
        let installed = await runtime.modelStore.isInstalled(modelID: model.id)
        XCTAssertTrue(installed, "Model \(model.id) should be installed after download finished.")
        let elapsed = String(format: "%.1f", Date().timeIntervalSince(start))
        print("[LIVE-IOS] Downloaded & verified \(model.displayName) in \(elapsed)s")
    }

    private func generateSingleReply(
        runtime: SalkRuntimeContainer,
        model: ModelDescriptor,
        prompt: String,
        systemPrompt: String = AppPreferences.defaultSystemPrompt,
        maxTokens: Int = 96,
        captureThinking: Bool = false,
        enableMemory: Bool = false,
        saveMemoryHandler: (@Sendable (String, String) async -> SaveMemoryToolOutcome)? = nil,
        enableKnowledge: Bool = false,
        knowledgeSearchHandler: (@Sendable (String, String?) async -> KnowledgeToolOutcome)? = nil,
        enableWebSearch: Bool = false,
        webSearchHandler: (@Sendable (String) async -> WebSearchToolOutcome)? = nil
    ) async throws -> (text: String, stats: GenerationStats?) {
        let convID = UUID()
        let request = LLMGenerationRequest(
            conversationID: convID,
            modelID: model.id,
            messages: [ChatTurn(role: .user, content: prompt)],
            systemPrompt: systemPrompt,
            maxTokens: maxTokens,
            temperature: 0.2,
            topP: 0.9,
            captureThinking: captureThinking,
            reasoningBudget: captureThinking ? 256 : nil,
            contextSize: 4096,
            enableWebSearch: enableWebSearch,
            webSearchHandler: webSearchHandler,
            enableUserMemory: enableMemory,
            saveMemoryHandler: saveMemoryHandler,
            enableKnowledgeSearch: enableKnowledge,
            knowledgeSearchHandler: knowledgeSearchHandler
        )
        var text = ""
        var stats: GenerationStats?
        let stream = await runtime.llmService.streamCompletion(request)
        for try await event in stream {
            switch event {
            case .textDelta(let delta):
                text += delta
            case .completed(let s):
                stats = s
            case .thinkingDelta, .toolStatus:
                break
            }
        }
        await runtime.llmService.clearKVCache(conversationID: convID)
        return (text.trimmingCharacters(in: .whitespacesAndNewlines), stats)
    }

    private func createSyntheticSurvivalPDF(at url: URL) throws {
        let bounds = CGRect(x: 0, y: 0, width: 612, height: 792)
        let renderer = UIGraphicsPDFRenderer(bounds: bounds)
        let titleAttrs: [NSAttributedString.Key: Any] = [
            .font: UIFont.boldSystemFont(ofSize: 18)
        ]
        let bodyAttrs: [NSAttributedString.Key: Any] = [
            .font: UIFont.systemFont(ofSize: 13)
        ]
        try renderer.writePDF(to: url) { context in
            context.beginPage()
            "Mountain Survival Field Handbook".draw(at: CGPoint(x: 48, y: 48), withAttributes: titleAttrs)
            let page1 = """
            Section 1: Emergency Radio Protocol
            Emergency alpine relay is called Relay Bravo-4 on 146.520 MHz, monitored daily at 08:00 and 20:00 UTC.
            Report exact elevation, weather, and party size when calling Relay Bravo-4.
            """
            page1.draw(in: CGRect(x: 48, y: 92, width: 516, height: 600), withAttributes: bodyAttrs)

            context.beginPage()
            "Section 2: Hypothermia Field Care".draw(at: CGPoint(x: 48, y: 48), withAttributes: titleAttrs)
            let page2 = """
            Warm the core first using insulated dry layers and warm sweet drinks if the person is alert.
            Never rub frozen extremities or apply direct boiling heat.
            """
            page2.draw(in: CGRect(x: 48, y: 92, width: 516, height: 600), withAttributes: bodyAttrs)
        }
    }

    private func resampleFloatToInt16PCM16k(samples: [Float], fromSampleRate: Int) -> Data {
        guard !samples.isEmpty, fromSampleRate > 0 else { return Data() }
        let ratio = Double(fromSampleRate) / 16_000.0
        let outputCount = max(1, Int(Double(samples.count) / ratio))
        var pcm = Data(capacity: outputCount * 2)
        for i in 0..<outputCount {
            let srcPos = Double(i) * ratio
            let idx0 = min(samples.count - 1, Int(srcPos))
            let idx1 = min(samples.count - 1, idx0 + 1)
            let frac = Float(srcPos - Double(idx0))
            let interpolated = samples[idx0] * (1.0 - frac) + samples[idx1] * frac
            let clamped = max(-1.0, min(1.0, interpolated))
            var int16Val = Int16((clamped * 32767.0).rounded()).littleEndian
            withUnsafeBytes(of: &int16Val) { pcm.append(contentsOf: $0) }
        }
        return pcm
    }

    // MARK: - 1. KMP Bridge + PDFKit + .salkpack + Device Benchmark

    @MainActor
    func test01_KMPBridgePDFKitSalkPackAndBenchmark() async throws {
        try requireLiveDeviceMode()

        let ramGB = Double(ProcessInfo.processInfo.physicalMemory) / 1_073_741_824.0
        print(String(format: "[LIVE-IOS] Hardware: RAM=%.2f GB, CPUs=%d, iOS=%@",
                     ramGB, ProcessInfo.processInfo.processorCount, UIDevice.current.systemVersion))

        // Verify KMP SalkShared.xcframework (ios-arm64) live calls
        XCTAssertTrue(SalkSharedAdapter.isKmpLinked, "SalkShared.xcframework must be linked on ios-arm64!")
        XCTAssertEqual(SalkSharedAdapter.evalSuiteVersion(), "1.0.0")
        XCTAssertEqual(SalkSharedAdapter.evalCases().count, 28)
        XCTAssertGreaterThanOrEqual(SalkSharedAdapter.starterPrompts().count, 100)
        XCTAssertEqual(SalkSharedAdapter.suggestedSalkPackFilename(title: "Alpine Guide"), "alpine-guide.salkpack")
        print("[LIVE-IOS] KMP SalkShared.xcframework (ios-arm64) verified: isKmpLinked=true, 120 prompts, 28 eval cases, pack filename ok")

        // Verify DeviceBenchmarkService
        let observer = DeviceMemoryObserver()
        let freeDiskGB = Double(observer.currentFreeDiskBytes()) / 1_073_741_824.0
        let benchmark = DeviceBenchmarkService(memoryObserver: observer)
        let profile = await benchmark.runBenchmark()
        print(String(format: "[LIVE-IOS] Benchmark: tier=%@ accel=%@ freeDisk=%.2f GB",
                     profile.tier.rawValue, profile.acceleratorClass.rawValue, freeDiskGB))
        XCTAssertGreaterThan(freeDiskGB, 6.0, "Need at least 6 GB free disk space for All-Models test.")

        // Verify PDFKit import + SQLite FTS5 + .salkpack export/re-import + toggle OFF isolation
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("salk-live-kb-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let pdfURL = tempDir.appendingPathComponent("mountain_survival_handbook.pdf")
        try createSyntheticSurvivalPDF(at: pdfURL)

        let store = SqliteKnowledgeStore(databaseURL: tempDir.appendingPathComponent("live_kb.sqlite"))
        let service = KnowledgeService(store: store)
        let pdfPack = try await service.importFileURL(pdfURL)
        XCTAssertEqual(pdfPack.sourceType, "pdf")
        XCTAssertGreaterThanOrEqual(pdfPack.chunkCount, 2)

        let search1 = await service.search(query: "Relay Bravo-4 146.520 MHz", packTitleFilter: nil, limit: 3)
        XCTAssertFalse(search1.hits.isEmpty)
        XCTAssertTrue(search1.hits[0].excerpt.contains("146.520 MHz"))

        let salkpackURL = try await service.exportPackToTempFileURL(packId: pdfPack.id)
        defer { try? FileManager.default.removeItem(at: salkpackURL) }
        XCTAssertTrue(salkpackURL.lastPathComponent.hasSuffix(".salkpack"))

        await service.deletePack(packId: pdfPack.id)
        let reimported = try await service.importFileURL(salkpackURL)
        XCTAssertEqual(reimported.sourceType, "salkpack")
        XCTAssertEqual(reimported.chunkCount, pdfPack.chunkCount)

        let search2 = await service.search(query: "Relay Bravo-4", packTitleFilter: nil, limit: 3)
        XCTAssertFalse(search2.hits.isEmpty)

        await service.setPackEnabled(packId: reimported.id, enabled: false)
        let searchDisabled = await service.search(query: "Relay Bravo-4", packTitleFilter: nil, limit: 3)
        XCTAssertTrue(searchDisabled.hits.isEmpty)
        print("[LIVE-IOS] PDFKit + SQLite FTS5 + .salkpack export/re-import + toggle OFF isolation PASSED!")
    }

    // MARK: - 2. Audio Models: Supertonic 3 TTS (3 Speeds) -> Parakeet STT Core ML ANE Round-Trip

    @MainActor
    func test02_AllAudioModelsLiveTTSAndParakeetCoreML() async throws {
        try requireLiveDeviceMode()

        let runtime = SalkRuntimeContainer(startMemoryMonitoring: false)
        defer {
            Task { await runtime.shutdown() }
        }
        try await runtime.startIfNeeded()

        try await ensureDownloaded(ModelCatalog.supertonic3Q8, runtime: runtime)
        try await ensureDownloaded(ModelCatalog.transcribePsyEU, runtime: runtime)

        let phrase = "Hello from Salk running privately offline on this phone."
        var durationsByPreset: [VoicePacePreset: Double] = [:]
        var normalChunk: TTSAudioChunk?

        for preset in VoicePacePreset.allCases {
            try await runtime.ttsService.loadTTSModel(
                ModelCatalog.supertonic3Q8,
                voice: .f1,
                speed: preset.speedMultiplier
            )
            let synthStart = Date()
            let chunk = try await runtime.ttsService.synthesize(
                text: phrase,
                voice: .f1,
                speed: preset.speedMultiplier
            )
            let synthMs = Date().timeIntervalSince(synthStart) * 1000.0
            XCTAssertFalse(chunk.samples.isEmpty, "TTS samples empty for \(preset.rawValue)")
            let peak = chunk.samples.map { abs($0) }.max() ?? 0
            let rms = sqrt(chunk.samples.reduce(0.0) { $0 + Double($1 * $1) } / Double(max(1, chunk.samples.count)))
            let audioSec = Double(chunk.samples.count) / Double(max(1, chunk.sampleRate))
            durationsByPreset[preset] = audioSec
            XCTAssertGreaterThan(peak, 0.05, "TTS waveform peak too low for \(preset.rawValue)")
            XCTAssertGreaterThan(rms, 0.01, "TTS waveform RMS too low for \(preset.rawValue)")
            if preset == .normal { normalChunk = chunk }
            print(String(format: "[LIVE-IOS] TTS Supertonic3 [%@ %.2fx]: rate=%dHz audio=%.2fs synth=%.0fms peak=%.3f rms=%.3f",
                         preset.rawValue, preset.speedMultiplier, chunk.sampleRate, audioSec, synthMs, peak, rms))
        }

        // Also test a second voice (M1) cleanly
        let m1Chunk = try await runtime.ttsService.synthesize(text: "Voice preview ready.", voice: .m1, speed: 1.0)
        XCTAssertFalse(m1Chunk.samples.isEmpty)
        await runtime.ttsService.unloadTTSModel()

        // Feed real synthesized speech directly into Parakeet STT (Core ML ANE) for full round-trip check!
        let speechChunk = try XCTUnwrap(normalChunk)
        let pcm16k = resampleFloatToInt16PCM16k(samples: speechChunk.samples, fromSampleRate: speechChunk.sampleRate)
        try await runtime.sttService.loadSTTModel(ModelCatalog.transcribePsyEU)
        let sttResult = try await runtime.sttService.transcribe(pcm16kMonoInt16: pcm16k, language: "en")
        print(String(format: "[LIVE-IOS] STT Parakeet CoreML round-trip: text=\"%@\" duration=%.0fms encoderCoreML=%@ decoderCoreML=%@",
                     sttResult.text, sttResult.durationMs,
                     sttResult.encoderUsedCoreML ? "true" : "false",
                     sttResult.decoderUsedCoreML ? "true" : "false"))
        XCTAssertFalse(sttResult.text.isEmpty, "Parakeet STT returned empty transcript for synthesized English speech")
        let lowerText = sttResult.text.lowercased()
        XCTAssertTrue(
            lowerText.contains("hello") || lowerText.contains("offline") || lowerText.contains("phone"),
            "Expected recognizable speech keywords in Parakeet transcript, got: \(sttResult.text)"
        )

        // Verify streaming STT session accepts all Listening Pause tolerances (Quick/Balanced/Patient)
        for pause in VoicePauseTolerance.allCases {
            let session = try await runtime.sttService.startStreamingSession(
                language: "en",
                endOfTurnSilenceMs: pause.silenceMs
            )
            await session.cancel()
            print("[LIVE-IOS] STT Streaming session verified with Listening pause \(pause.rawValue) (\(pause.silenceMs)ms)")
        }

        await runtime.sttService.unloadSTTModel()
        await runtime.shutdown()
    }

    // MARK: - 3. All Built-In Chat LLMs (0.8B / 2B / 4B) + Experimental Custom GGUF + Live Tools on Apple Metal

    @MainActor
    func test03_AllBuiltInChatLLMsCustomGgufAndToolsOnAppleMetal() async throws {
        try requireLiveDeviceMode()

        let runtime = SalkRuntimeContainer(startMemoryMonitoring: false)
        defer {
            Task { await runtime.shutdown() }
        }
        try await runtime.startIfNeeded()

        // A. Qwen3.5-0.8B on Apple Metal
        try await ensureDownloaded(ModelCatalog.qwen35_0_8B, runtime: runtime)
        let load08Start = Date()
        let res08 = try await runtime.llmService.loadChatModel(ModelCatalog.qwen35_0_8B, contextSize: 4096, kvPolicy: .default)
        let load08Ms = Int(Date().timeIntervalSince(load08Start) * 1000.0)
        let reply08 = try await generateSingleReply(
            runtime: runtime,
            model: ModelCatalog.qwen35_0_8B,
            prompt: "In one short sentence, what is the capital of France?"
        )
        XCTAssertTrue(reply08.text.localizedCaseInsensitiveContains("Paris"), "0.8B reply: \(reply08.text)")
        print(String(format: "[LIVE-IOS] LLM Qwen3.5-0.8B: backend=%@ kv=%@ loadMs=%d decode=%.1f tok/s prefill=%.1f tok/s ttft=%.0fms reply=\"%@\"",
                     res08.backendDevice, res08.appliedAttempt.displayLabel, load08Ms,
                     reply08.stats?.tokensPerSecond ?? 0, reply08.stats?.promptEvalTokensPerSecond ?? 0,
                     reply08.stats?.timeToFirstTokenMs ?? 0, String(reply08.text.prefix(80))))

        // B. Experimental Custom GGUF (negative URL + real local 0.8B .gguf pre-check, import, live Metal generation, delete)
        let badPrecheck = await runtime.customModelManager.precheckCustomModelURL("https://example.com/not-a-model.gguf")
        XCTAssertEqual(badPrecheck.compatibility, .incompatible)
        XCTAssertFalse(badPrecheck.hasGgufHeader)
        XCTAssertFalse(badPrecheck.canProceed)
        print("[LIVE-IOS] Custom GGUF negative URL pre-check cleanly rejected: \(badPrecheck.blockingReasons.joined(separator: "; "))")

        let qvacHome = await runtime.runtimeActor.homeDirectory
        let modelFiles = ModelFiles(home: qvacHome)
        let found08 = try XCTUnwrap(modelFiles.completeFiles(of: ModelCatalog.qwen35_0_8B))
        let main08Rel = try XCTUnwrap(found08.first { $0.value == ModelCatalog.qwen35_0_8B.expectedSize }?.key)
        let main08URL = qvacHome.appendingPathComponent(main08Rel)

        let customTempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("salk-custom-src-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: customTempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: customTempDir) }

        let customSourceURL = customTempDir.appendingPathComponent("Custom-Qwen35-0.8B-Q4_K_M.gguf")
        try FileManager.default.copyItem(at: main08URL, to: customSourceURL)

        let goodPrecheck = await runtime.customModelManager.precheckCustomModelFile(url: customSourceURL)
        XCTAssertTrue(goodPrecheck.hasGgufHeader)
        XCTAssertTrue(goodPrecheck.canProceed)
        print("[LIVE-IOS] Custom GGUF local pre-check: verdict=\(goodPrecheck.compatibility.rawValue) quant=\(goodPrecheck.quantization) params=\(goodPrecheck.parameterEstimate) ram=\(goodPrecheck.ramSummary)")

        let customDescriptor = try await runtime.customModelManager.importCustomModelFile(
            url: customSourceURL,
            customDisplayName: "Custom Qwen 0.8B Test"
        )
        let loadCustomStart = Date()
        let resCustom = try await runtime.llmService.loadChatModel(customDescriptor, contextSize: 4096, kvPolicy: .default)
        let loadCustomMs = Int(Date().timeIntervalSince(loadCustomStart) * 1000.0)
        let replyCustom = try await generateSingleReply(
            runtime: runtime,
            model: customDescriptor,
            prompt: "Say hello from my custom model in one short sentence."
        )
        XCTAssertFalse(replyCustom.text.isEmpty)
        print(String(format: "[LIVE-IOS] Custom GGUF LIVE Metal: backend=%@ loadMs=%d decode=%.1f tok/s ttft=%.0fms reply=\"%@\"",
                     resCustom.backendDevice, loadCustomMs,
                     replyCustom.stats?.tokensPerSecond ?? 0, replyCustom.stats?.timeToFirstTokenMs ?? 0,
                     String(replyCustom.text.prefix(80))))

        try await runtime.modelStore.deleteModel(customDescriptor)
        let remainingCustom = await runtime.customModelManager.listCustomDescriptors()
        XCTAssertTrue(remainingCustom.isEmpty)
        try await runtime.modelStore.deleteModel(ModelCatalog.qwen35_0_8B)
        print("[LIVE-IOS] Custom GGUF + temporary 0.8B cleanly deleted!")

        // C. Qwen3.5-2B on Apple Metal
        try await ensureDownloaded(ModelCatalog.qwen35_2B, runtime: runtime)
        let load2Start = Date()
        let res2 = try await runtime.llmService.loadChatModel(ModelCatalog.qwen35_2B, contextSize: 4096, kvPolicy: .default)
        let load2Ms = Int(Date().timeIntervalSince(load2Start) * 1000.0)
        let reply2 = try await generateSingleReply(
            runtime: runtime,
            model: ModelCatalog.qwen35_2B,
            prompt: "In one short sentence, what is the capital of Japan?"
        )
        XCTAssertTrue(reply2.text.localizedCaseInsensitiveContains("Tokyo"), "2B reply: \(reply2.text)")
        print(String(format: "[LIVE-IOS] LLM Qwen3.5-2B: backend=%@ kv=%@ loadMs=%d decode=%.1f tok/s prefill=%.1f tok/s ttft=%.0fms reply=\"%@\"",
                     res2.backendDevice, res2.appliedAttempt.displayLabel, load2Ms,
                     reply2.stats?.tokensPerSecond ?? 0, reply2.stats?.promptEvalTokensPerSecond ?? 0,
                     reply2.stats?.timeToFirstTokenMs ?? 0, String(reply2.text.prefix(80))))

        // D. Switch directly from 2B -> Qwen3.5-4B on Apple Metal (verifies zero-OOM model switching!)
        try await ensureDownloaded(ModelCatalog.qwen35_4B, runtime: runtime)
        let load4Start = Date()
        let res4 = try await runtime.llmService.loadChatModel(ModelCatalog.qwen35_4B, contextSize: 8192, kvPolicy: .default)
        let load4Ms = Int(Date().timeIntervalSince(load4Start) * 1000.0)
        let reply4 = try await generateSingleReply(
            runtime: runtime,
            model: ModelCatalog.qwen35_4B,
            prompt: "In one short sentence, what is the capital of Italy?"
        )
        XCTAssertTrue(reply4.text.localizedCaseInsensitiveContains("Rome"), "4B reply: \(reply4.text)")
        print(String(format: "[LIVE-IOS] LLM Qwen3.5-4B (switched from 2B, 0 OOM): backend=%@ kv=%@ ctx=%d loadMs=%d decode=%.1f tok/s prefill=%.1f tok/s ttft=%.0fms reply=\"%@\"",
                     res4.backendDevice, res4.appliedAttempt.displayLabel, res4.resolvedContextSize, load4Ms,
                     reply4.stats?.tokensPerSecond ?? 0, reply4.stats?.promptEvalTokensPerSecond ?? 0,
                     reply4.stats?.timeToFirstTokenMs ?? 0, String(reply4.text.prefix(80))))

        // Delete temporary 2B now that 2B -> 4B switch passed (keep 4B installed for user!)
        try await runtime.modelStore.deleteModel(ModelCatalog.qwen35_2B)

        // E. Live Tool Calling on Qwen3.5-4B (Personal Memory + Offline PDF RAG + Live Web Search)
        let memContainer = try SalkModelContainerFactory.makeContainer(isStoredInMemoryOnly: true)
        let convStore = LocalConversationStore(container: memContainer)
        let memSystemPrompt = AppPreferences.defaultSystemPrompt + "\n\nYou have a strictly local on-device `remember_fact` tool. When the user explicitly asks you to remember something, call `remember_fact` with a short `section` title and concise `fact`."
        let memReply = try await generateSingleReply(
            runtime: runtime,
            model: ModelCatalog.qwen35_4B,
            prompt: "Please remember that I drink green tea every morning.",
            systemPrompt: memSystemPrompt,
            maxTokens: 128,
            enableMemory: true,
            saveMemoryHandler: { section, fact in
                await MainActor.run {
                    (try? convStore.upsertMemoryItem(section: section, fact: fact)) ?? .error("store failure")
                }
            }
        )
        let savedMemory = try convStore.fetchMemoryItems()
        print("[LIVE-IOS] Live remember_fact saved \(savedMemory.count) item(s): \(savedMemory.map { "\($0.section): \($0.fact)" }) | reply=\"\(memReply.text.prefix(80))\"")
        XCTAssertFalse(savedMemory.isEmpty, "Expected Qwen3.5-4B to invoke remember_fact")

        // Live RAG with real PDFKit pack
        let ragTempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("salk-live-rag-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: ragTempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: ragTempDir) }
        let ragPdfURL = ragTempDir.appendingPathComponent("mountain_survival_handbook.pdf")
        try createSyntheticSurvivalPDF(at: ragPdfURL)
        let ragStore = SqliteKnowledgeStore(databaseURL: ragTempDir.appendingPathComponent("rag.sqlite"))
        let ragService = KnowledgeService(store: ragStore)
        _ = try await ragService.importFileURL(ragPdfURL)
        let ragSystemPrompt = AppPreferences.defaultSystemPrompt + "\n\nActive offline Knowledge Packs on this iPhone:\n- mountain_survival_handbook\nYou have a strictly local `search_knowledge` tool. Always search active Knowledge Packs when asked about their topics and cite inline."
        let ragReply = try await generateSingleReply(
            runtime: runtime,
            model: ModelCatalog.qwen35_4B,
            prompt: "Check my mountain survival handbook: what is the emergency relay name and radio frequency?",
            systemPrompt: ragSystemPrompt,
            maxTokens: 160,
            enableKnowledge: true,
            knowledgeSearchHandler: { query, pack in
                .results(await ragService.search(query: query, packTitleFilter: pack, limit: 3))
            }
        )
        print("[LIVE-IOS] Live PDFKit RAG reply: \"\(ragReply.text.prefix(140))\"")
        XCTAssertTrue(ragReply.text.contains("Bravo-4") || ragReply.text.contains("146.520"), "Expected RAG citation in reply: \(ragReply.text)")

        // Live Opt-In Web Search
        let webResults = try await runtime.webSearchService.search(query: "Swift programming language", maxResults: 3)
        print("[LIVE-IOS] Live WebSearchService returned \(webResults.results.count) result(s) (first: \(webResults.results.first?.title ?? "none"))")
        XCTAssertFalse(webResults.results.isEmpty, "Expected live WebSearchService to return results over Wi-Fi")

        await runtime.shutdown()
    }

    // MARK: - 4. Full Live Salk Eval Suite v1.0.0 (28 Cases) on Apple Metal GPU

    @MainActor
    func test04_LiveSalkEvalSuite28CasesOnAppleMetal() async throws {
        try requireLiveDeviceMode()

        let runtime = SalkRuntimeContainer(startMemoryMonitoring: false)
        defer {
            Task { await runtime.shutdown() }
        }
        try await runtime.startIfNeeded()
        try await ensureDownloaded(ModelCatalog.qwen35_4B, runtime: runtime)

        var prefs = AppPreferences()
        prefs.selectedChatModelID = ModelCatalog.qwen35_4B.id
        prefs.hardwareBackendMode = .auto

        let controller = SalkEvalController(
            llmRuntime: runtime.llmService,
            downloadRuntime: runtime.modelStore,
            preferencesProvider: { prefs },
            resolvedContextTokensProvider: { 8192 },
            acceleratorClassProvider: { AcceleratorClass.fastGpu.rawValue }
        )

        print("[LIVE-IOS] Starting Salk Eval Suite v1.0.0 (28 cases) on Qwen3.5-4B Apple Metal GPU...")
        controller.startEval(engineOverride: .auto)

        var lastCompleted = -1
        let deadline = Date().addingTimeInterval(900)
        while Date() < deadline {
            switch controller.uiState {
            case .running(_, let total, let title, _, let passed, let completed):
                if completed != lastCompleted {
                    lastCompleted = completed
                    print("[LIVE-IOS] Eval progress: \(completed)/\(total) (passed=\(passed)) — running: \(title)")
                }
            case .completed(let report, let jsonURL, let mdURL):
                print(String(format: "[LIVE-IOS] EVAL COMPLETE: %.1f%% (%d/%d) | decode=%.1f tok/s | prefill=%.1f tok/s | ttft=%.1fms | loadMs=%lld | total=%llds",
                             report.overallScorePercent, report.passedCases, report.totalCases,
                             report.speed.avgDecodeTokPerSec, report.speed.avgPrefillTokPerSec,
                             report.speed.avgTtftMs, report.speed.modelLoadMs,
                             report.speed.totalEvalDurationMs / 1000))
                for cat in report.categories {
                    print(String(format: "[LIVE-IOS]   %@: %d/%d (%.1f%%)",
                                 cat.category.rawValue, cat.passed, cat.total, cat.scorePercent))
                }
                for item in report.cases where !item.passed {
                    print("[LIVE-IOS]   FAIL \(item.caseId): \(item.failureReasons.joined(separator: "; ")) | excerpt=\"\(item.responseExcerpt.prefix(100))\"")
                }
                print("[LIVE-IOS] Saved eval artifacts: json=\(jsonURL?.lastPathComponent ?? "nil") md=\(mdURL?.lastPathComponent ?? "nil")")
                XCTAssertEqual(report.totalCases, 28)
                XCTAssertGreaterThanOrEqual(report.passedCases, 20, "Eval score unexpectedly low on Apple Metal")
                await runtime.shutdown()
                return
            case .failed(let message):
                XCTFail("Salk Eval Suite failed: \(message)")
                await runtime.shutdown()
                return
            case .idle:
                break
            }
            try await Task.sleep(for: .milliseconds(500))
        }

        XCTFail("Salk Eval Suite timed out after 15 minutes.")
        await runtime.shutdown()
    }

    // MARK: - 5. Live iOS KV Cache + Extended SSD Context Audit + Empirical reasoningBudget / maxTokens Sweep

    private func generateDetailedTurn(
        runtime: SalkRuntimeContainer,
        model: ModelDescriptor,
        conversationID: UUID,
        messages: [ChatTurn],
        maxTokens: Int,
        captureThinking: Bool,
        reasoningBudget: Int?,
        contextSize: Int
    ) async throws -> (text: String, thinking: String, stats: GenerationStats?, wallMs: Int) {
        let request = LLMGenerationRequest(
            conversationID: conversationID,
            modelID: model.id,
            messages: messages,
            systemPrompt: AppPreferences.defaultSystemPrompt,
            maxTokens: maxTokens,
            temperature: 0.2,
            topP: 0.9,
            captureThinking: captureThinking,
            reasoningBudget: captureThinking ? reasoningBudget : nil,
            contextSize: contextSize
        )
        let start = Date()
        var text = ""
        var thinking = ""
        var stats: GenerationStats?
        let stream = await runtime.llmService.streamCompletion(request)
        for try await event in stream {
            switch event {
            case .textDelta(let d): text += d
            case .thinkingDelta(let d): thinking += d
            case .completed(let s): stats = s
            case .toolStatus: break
            }
        }
        let wallMs = Int(Date().timeIntervalSince(start) * 1000.0)
        return (
            text.trimmingCharacters(in: .whitespacesAndNewlines),
            thinking.trimmingCharacters(in: .whitespacesAndNewlines),
            stats,
            wallMs
        )
    }

    func test05_EmpiricalBudgetSweepAndKVCacheSSDAudit() async throws {
        try requireLiveDeviceMode()

        let runtime = SalkRuntimeContainer(startMemoryMonitoring: false)
        defer {
            Task { await runtime.shutdown() }
        }
        try await runtime.startIfNeeded()
        try await ensureDownloaded(ModelCatalog.qwen35_4B, runtime: runtime)

        // 0. Verify KMP Phone Check Auto-Calibration on real 8 GB iPhone
        let bench = await runtime.deviceBenchmarkService.runBenchmark()
        print("[LIVE-IOS-KV] KMP Phone Check calibration: tier=\(bench.tier.rawValue) accel=\(bench.acceleratorClass.rawValue) recBudget=\(bench.recommendedReasoningBudget) recMaxTok=\(bench.recommendedMaxResponseTokens) reason=\"\(bench.budgetCalibrationReason)\"")

        // 1. Standard 8K KV Cache Format + Multi-Turn Prefix Reuse (cachedTokens > 0) + Chat Switch + Disk Cleanup
        let load8K = try await runtime.llmService.loadChatModel(
            ModelCatalog.qwen35_4B,
            contextSize: 8192,
            kvPolicy: .default
        )
        print("[LIVE-IOS-KV] 8K Load: backend=\(load8K.backendDevice) kv=\(load8K.appliedAttempt.displayLabel) ctx=\(load8K.resolvedContextSize) diskAssisted=\(load8K.isDiskAssistedMemory)")
        XCTAssertEqual(load8K.resolvedContextSize, 8192)
        XCTAssertFalse(load8K.isDiskAssistedMemory)

        let convA = UUID()
        let convB = UUID()
        let turn1User = ChatTurn(role: .user, content: "My project codename is Horizon-9 and the launch date is October 14. Reply in one short sentence confirming both.")
        let turn1 = try await generateDetailedTurn(
            runtime: runtime, model: ModelCatalog.qwen35_4B, conversationID: convA,
            messages: [turn1User], maxTokens: 64, captureThinking: false, reasoningBudget: nil, contextSize: 8192
        )
        print(String(format: "[LIVE-IOS-KV] ConvA Turn1: prompt=%d cached=%d comp=%d tps=%.1f ttft=%.0fms reply=\"%@\"",
                     turn1.stats?.promptTokens ?? 0, turn1.stats?.cachedTokens ?? 0,
                     turn1.stats?.completionTokens ?? 0, turn1.stats?.tokensPerSecond ?? 0,
                     turn1.stats?.timeToFirstTokenMs ?? 0, String(turn1.text.prefix(80))))

        let turn2History = [
            turn1User,
            ChatTurn(role: .assistant, content: turn1.text),
            ChatTurn(role: .user, content: "What was my project codename? One short sentence.")
        ]
        let turn2 = try await generateDetailedTurn(
            runtime: runtime, model: ModelCatalog.qwen35_4B, conversationID: convA,
            messages: turn2History, maxTokens: 48, captureThinking: false, reasoningBudget: nil, contextSize: 8192
        )
        print(String(format: "[LIVE-IOS-KV] ConvA Turn2 (KV prefix reuse): prompt=%d cached=%d comp=%d tps=%.1f ttft=%.0fms reply=\"%@\"",
                     turn2.stats?.promptTokens ?? 0, turn2.stats?.cachedTokens ?? 0,
                     turn2.stats?.completionTokens ?? 0, turn2.stats?.tokensPerSecond ?? 0,
                     turn2.stats?.timeToFirstTokenMs ?? 0, String(turn2.text.prefix(80))))
        XCTAssertTrue(turn2.text.localizedCaseInsensitiveContains("Horizon-9"), "Turn 2 lost context: \(turn2.text)")

        // Switch to ConvB then back to ConvA to verify per-conversation KV checkpoint save & restore
        let turnB = try await generateDetailedTurn(
            runtime: runtime, model: ModelCatalog.qwen35_4B, conversationID: convB,
            messages: [ChatTurn(role: .user, content: "What is 9 multiplied by 8? Answer in one short sentence.")],
            maxTokens: 32, captureThinking: false, reasoningBudget: nil, contextSize: 8192
        )
        print(String(format: "[LIVE-IOS-KV] ConvB Turn1 (switched chat): prompt=%d cached=%d ttft=%.0fms reply=\"%@\"",
                     turnB.stats?.promptTokens ?? 0, turnB.stats?.cachedTokens ?? 0,
                     turnB.stats?.timeToFirstTokenMs ?? 0, String(turnB.text.prefix(60))))

        let turn3History = turn2History + [
            ChatTurn(role: .assistant, content: turn2.text),
            ChatTurn(role: .user, content: "And what was the launch date? One short sentence.")
        ]
        let turn3 = try await generateDetailedTurn(
            runtime: runtime, model: ModelCatalog.qwen35_4B, conversationID: convA,
            messages: turn3History, maxTokens: 48, captureThinking: false, reasoningBudget: nil, contextSize: 8192
        )
        print(String(format: "[LIVE-IOS-KV] ConvA Turn3 (restored after ConvB): prompt=%d cached=%d ttft=%.0fms reply=\"%@\"",
                     turn3.stats?.promptTokens ?? 0, turn3.stats?.cachedTokens ?? 0,
                     turn3.stats?.timeToFirstTokenMs ?? 0, String(turn3.text.prefix(80))))
        XCTAssertTrue(turn3.text.localizedCaseInsensitiveContains("October 14"), "Turn 3 lost launch date: \(turn3.text)")

        let ckptDir = await runtime.runtimeActor.checkpointDirectory
        let ckptFilesBefore = (try? FileManager.default.contentsOfDirectory(atPath: ckptDir.path)) ?? []
        await runtime.llmService.clearKVCache(conversationID: convA)
        await runtime.llmService.clearKVCache(conversationID: convB)
        await runtime.llmService.clearAllAutoKVCaches()
        let ckptFilesAfter = (try? FileManager.default.contentsOfDirectory(atPath: ckptDir.path)) ?? []
        print("[LIVE-IOS-KV] Checkpoint dir cleanup: before=\(ckptFilesBefore.count) files, after=\(ckptFilesAfter.count) files")

        // 2. Extended (SSD) Context (16384 tokens, diskExtended checkpoints) LIVE on 8 GB iPhone!
        let ssdPolicy = KVCachePolicy(mode: .auto, checkpointConfig: .diskExtended)
        let loadSSDStart = Date()
        let loadSSD = try await runtime.llmService.loadChatModel(
            ModelCatalog.qwen35_4B,
            contextSize: ContextWindowPreset.extended16K.tokenCount,
            kvPolicy: ssdPolicy
        )
        let loadSSDMs = Int(Date().timeIntervalSince(loadSSDStart) * 1000.0)
        let diagDiskAssisted = await runtime.llmService.isDiskAssistedMemory()
        print("[LIVE-IOS-KV] Extended SSD 16K Load: backend=\(loadSSD.backendDevice) kv=\(loadSSD.appliedAttempt.displayLabel) ctx=\(loadSSD.resolvedContextSize) diskAssisted=\(loadSSD.isDiskAssistedMemory) diagDisk=\(diagDiskAssisted) loadMs=\(loadSSDMs) fallback=\(loadSSD.usedFallback)")
        XCTAssertTrue(loadSSD.isDiskAssistedMemory, "Expected isDiskAssistedMemory == true for Extended SSD")
        XCTAssertTrue(diagDiskAssisted, "Expected llmService.isDiskAssistedMemory() == true")

        let convSSD = UUID()
        let ssdU1 = ChatTurn(role: .user, content: "In this conversation, the temporary test code is Delta-77. Reply in one short sentence confirming Delta-77.")
        let ssdT1 = try await generateDetailedTurn(
            runtime: runtime, model: ModelCatalog.qwen35_4B, conversationID: convSSD,
            messages: [ssdU1], maxTokens: 48, captureThinking: false, reasoningBudget: nil, contextSize: loadSSD.resolvedContextSize
        )
        let ssdT2 = try await generateDetailedTurn(
            runtime: runtime, model: ModelCatalog.qwen35_4B, conversationID: convSSD,
            messages: [ssdU1, ChatTurn(role: .assistant, content: ssdT1.text), ChatTurn(role: .user, content: "What was the temporary test code I gave you earlier in this chat?")],
            maxTokens: 32, captureThinking: false, reasoningBudget: nil, contextSize: loadSSD.resolvedContextSize
        )
        print(String(format: "[LIVE-IOS-KV] Extended SSD 2-turn: T1(tps=%.1f ttft=%.0fms) T2(prompt=%d cached=%d tps=%.1f ttft=%.0fms reply=\"%@\")",
                     ssdT1.stats?.tokensPerSecond ?? 0, ssdT1.stats?.timeToFirstTokenMs ?? 0,
                     ssdT2.stats?.promptTokens ?? 0, ssdT2.stats?.cachedTokens ?? 0,
                     ssdT2.stats?.tokensPerSecond ?? 0, ssdT2.stats?.timeToFirstTokenMs ?? 0,
                     String(ssdT2.text.prefix(60))))
        XCTAssertTrue(ssdT2.text.localizedCaseInsensitiveContains("Delta-77"), "SSD Turn 2 failed: \(ssdT2.text)")
        await runtime.llmService.clearKVCache(conversationID: convSSD)

        // Recover cleanly back to Standard 8K (0 OOM!)
        let back8K = try await runtime.llmService.loadChatModel(
            ModelCatalog.qwen35_4B,
            contextSize: 8192,
            kvPolicy: .default
        )
        XCTAssertEqual(back8K.resolvedContextSize, 8192)
        XCTAssertFalse(back8K.isDiskAssistedMemory)
        print("[LIVE-IOS-KV] Recovered cleanly from Extended SSD 16K -> Standard 8K (0 OOM)!")

        // 3. Empirical Sweep on Apple Metal: reasoningBudget (512 / 1024 / 1536 / 2048) & maxTokens (1024 / 2048 / 3072)
        let promptMath = "Three hikers start at 08:00. Alice walks at 4 km/h, Bob starts 30 minutes later at 6 km/h on the same trail, and Carol bikes from a cabin 24 km ahead at 12 km/h starting at 09:00 toward them. At what exact times does Bob catch Alice, and when does Carol meet Bob? Show brief step-by-step verification."
        let promptTech = "Explain how KV-cache quantization (FP16 vs Q8_0 vs Q4_0 vs TurboQuant) and Flash Attention work together in modern on-device LLM inference. Cover memory math, accuracy tradeoffs, prefill vs decode bottlenecks, and give a concise comparison table plus practical tuning tips for 8 GB vs 12 GB phones."

        for budget in [512, 1024, 1536, 2048] {
            let cid = UUID()
            let res = try await generateDetailedTurn(
                runtime: runtime, model: ModelCatalog.qwen35_4B, conversationID: cid,
                messages: [ChatTurn(role: .user, content: promptMath)],
                maxTokens: 1024, captureThinking: true, reasoningBudget: budget, contextSize: 8192
            )
            await runtime.llmService.clearKVCache(conversationID: cid)
            let thinkEstTok = Int(Double(res.thinking.count) / 3.8)
            let ansEstTok = Int(Double(res.text.count) / 3.8)
            let hit0930 = res.text.contains("9:30") || res.text.contains("09:30")
            let hit1010 = res.text.contains("10:10")
            let thinkTrunc = !res.thinking.isEmpty && thinkEstTok >= Int(Double(budget) * 0.88)
            let cleanEnd = res.text.last.map { ".!?\"'`)*|".contains($0) } ?? false
            print(String(format: "[LIVE-IOS-SWEEP] MATH rb=%d maxTok=1024 | wall=%.1fs tps=%.1f compTok=%d | think~%dt(trunc=%@) ans~%dt(clean=%@) | 09:30=%@ 10:10=%@",
                         budget, Double(res.wallMs) / 1000.0, res.stats?.tokensPerSecond ?? 0,
                         res.stats?.completionTokens ?? 0, thinkEstTok, thinkTrunc ? "true" : "false",
                         ansEstTok, cleanEnd ? "true" : "false", hit0930 ? "PASS" : "FAIL", hit1010 ? "PASS" : "FAIL"))
        }

        for mt in [1024, 2048, 3072] {
            let cid = UUID()
            let res = try await generateDetailedTurn(
                runtime: runtime, model: ModelCatalog.qwen35_4B, conversationID: cid,
                messages: [ChatTurn(role: .user, content: promptTech)],
                maxTokens: mt, captureThinking: false, reasoningBudget: nil, contextSize: 8192
            )
            await runtime.llmService.clearKVCache(conversationID: cid)
            let ansEstTok = Int(Double(res.text.count) / 3.8)
            let cleanEnd = res.text.last.map { ".!?\"'`)*|".contains($0) } ?? false
            print(String(format: "[LIVE-IOS-SWEEP] TECH noThink maxTok=%d | wall=%.1fs tps=%.1f compTok=%d ans~%dt cleanEnd=%@",
                         mt, Double(res.wallMs) / 1000.0, res.stats?.tokensPerSecond ?? 0,
                         res.stats?.completionTokens ?? 0, ansEstTok, cleanEnd ? "true" : "false"))
        }

        await runtime.shutdown()
    }

    // MARK: - 6. Focused Live KV Cache + Extended SSD 16K Audit (No Heavy Thermal Sweep)

    func test06_LiveKVCacheAndExtendedSSD16KOnly() async throws {
        try requireLiveDeviceMode()

        let runtime = SalkRuntimeContainer(startMemoryMonitoring: false)
        defer {
            Task { await runtime.shutdown() }
        }
        try await runtime.startIfNeeded()
        try await ensureDownloaded(ModelCatalog.qwen35_4B, runtime: runtime)

        let bench = await runtime.deviceBenchmarkService.runBenchmark()
        print("[LIVE-IOS-KV] KMP Phone Check calibration: tier=\(bench.tier.rawValue) accel=\(bench.acceleratorClass.rawValue) recBudget=\(bench.recommendedReasoningBudget) recMaxTok=\(bench.recommendedMaxResponseTokens) reason=\"\(bench.budgetCalibrationReason)\"")

        // 1. Standard 8K KV Cache + Multi-Turn Prefix Reuse + Chat Switch + Disk Cleanup
        let load8K = try await runtime.llmService.loadChatModel(
            ModelCatalog.qwen35_4B,
            contextSize: 8192,
            kvPolicy: .default
        )
        print("[LIVE-IOS-KV] 8K Load: backend=\(load8K.backendDevice) kv=\(load8K.appliedAttempt.displayLabel) ctx=\(load8K.resolvedContextSize) diskAssisted=\(load8K.isDiskAssistedMemory)")
        XCTAssertEqual(load8K.resolvedContextSize, 8192)
        XCTAssertFalse(load8K.isDiskAssistedMemory)

        let convA = UUID()
        let convB = UUID()
        let turn1User = ChatTurn(role: .user, content: "My project codename is Horizon-9 and the launch date is October 14. Reply in one short sentence confirming both.")
        let turn1 = try await generateDetailedTurn(
            runtime: runtime, model: ModelCatalog.qwen35_4B, conversationID: convA,
            messages: [turn1User], maxTokens: 64, captureThinking: false, reasoningBudget: nil, contextSize: 8192
        )
        print(String(format: "[LIVE-IOS-KV] ConvA Turn1: prompt=%d cached=%d comp=%d tps=%.1f ttft=%.0fms reply=\"%@\"",
                     turn1.stats?.promptTokens ?? 0, turn1.stats?.cachedTokens ?? 0,
                     turn1.stats?.completionTokens ?? 0, turn1.stats?.tokensPerSecond ?? 0,
                     turn1.stats?.timeToFirstTokenMs ?? 0, String(turn1.text.prefix(80))))

        let turn2History = [
            turn1User,
            ChatTurn(role: .assistant, content: turn1.text),
            ChatTurn(role: .user, content: "What was my project codename? One short sentence.")
        ]
        let turn2 = try await generateDetailedTurn(
            runtime: runtime, model: ModelCatalog.qwen35_4B, conversationID: convA,
            messages: turn2History, maxTokens: 48, captureThinking: false, reasoningBudget: nil, contextSize: 8192
        )
        print(String(format: "[LIVE-IOS-KV] ConvA Turn2 (KV prefix reuse): prompt=%d cached=%d comp=%d tps=%.1f ttft=%.0fms reply=\"%@\"",
                     turn2.stats?.promptTokens ?? 0, turn2.stats?.cachedTokens ?? 0,
                     turn2.stats?.completionTokens ?? 0, turn2.stats?.tokensPerSecond ?? 0,
                     turn2.stats?.timeToFirstTokenMs ?? 0, String(turn2.text.prefix(80))))
        XCTAssertTrue(turn2.text.localizedCaseInsensitiveContains("Horizon-9"), "Turn 2 lost context: \(turn2.text)")

        let turnB = try await generateDetailedTurn(
            runtime: runtime, model: ModelCatalog.qwen35_4B, conversationID: convB,
            messages: [ChatTurn(role: .user, content: "What is 9 multiplied by 8? Answer in one short sentence.")],
            maxTokens: 32, captureThinking: false, reasoningBudget: nil, contextSize: 8192
        )
        print(String(format: "[LIVE-IOS-KV] ConvB Turn1 (switched chat): prompt=%d cached=%d ttft=%.0fms reply=\"%@\"",
                     turnB.stats?.promptTokens ?? 0, turnB.stats?.cachedTokens ?? 0,
                     turnB.stats?.timeToFirstTokenMs ?? 0, String(turnB.text.prefix(60))))

        let turn3History = turn2History + [
            ChatTurn(role: .assistant, content: turn2.text),
            ChatTurn(role: .user, content: "And what was the launch date? One short sentence.")
        ]
        let turn3 = try await generateDetailedTurn(
            runtime: runtime, model: ModelCatalog.qwen35_4B, conversationID: convA,
            messages: turn3History, maxTokens: 48, captureThinking: false, reasoningBudget: nil, contextSize: 8192
        )
        print(String(format: "[LIVE-IOS-KV] ConvA Turn3 (restored after ConvB): prompt=%d cached=%d ttft=%.0fms reply=\"%@\"",
                     turn3.stats?.promptTokens ?? 0, turn3.stats?.cachedTokens ?? 0,
                     turn3.stats?.timeToFirstTokenMs ?? 0, String(turn3.text.prefix(80))))
        XCTAssertTrue(turn3.text.localizedCaseInsensitiveContains("October 14"), "Turn 3 lost launch date: \(turn3.text)")

        let ckptDir = await runtime.runtimeActor.checkpointDirectory
        let ckptFilesBefore = (try? FileManager.default.contentsOfDirectory(atPath: ckptDir.path)) ?? []
        await runtime.llmService.clearKVCache(conversationID: convA)
        await runtime.llmService.clearKVCache(conversationID: convB)
        await runtime.llmService.clearAllAutoKVCaches()
        let ckptFilesAfter = (try? FileManager.default.contentsOfDirectory(atPath: ckptDir.path)) ?? []
        print("[LIVE-IOS-KV] Checkpoint dir cleanup: before=\(ckptFilesBefore.count) files, after=\(ckptFilesAfter.count) files")

        // 2. Extended (SSD) Context (16384 tokens) LIVE
        let ssdPolicy = KVCachePolicy(mode: .auto, checkpointConfig: .diskExtended)
        let loadSSDStart = Date()
        let loadSSD = try await runtime.llmService.loadChatModel(
            ModelCatalog.qwen35_4B,
            contextSize: ContextWindowPreset.extended16K.tokenCount,
            kvPolicy: ssdPolicy
        )
        let loadSSDMs = Int(Date().timeIntervalSince(loadSSDStart) * 1000.0)
        let diagDiskAssisted = await runtime.llmService.isDiskAssistedMemory()
        print("[LIVE-IOS-KV] Extended SSD 16K Load: backend=\(loadSSD.backendDevice) kv=\(loadSSD.appliedAttempt.displayLabel) ctx=\(loadSSD.resolvedContextSize) diskAssisted=\(loadSSD.isDiskAssistedMemory) diagDisk=\(diagDiskAssisted) loadMs=\(loadSSDMs) fallback=\(loadSSD.usedFallback)")
        XCTAssertTrue(loadSSD.isDiskAssistedMemory, "Expected isDiskAssistedMemory == true for Extended SSD")
        XCTAssertTrue(diagDiskAssisted, "Expected llmService.isDiskAssistedMemory() == true")

        let convSSD = UUID()
        let ssdU1 = ChatTurn(role: .user, content: "In this conversation, the temporary test code is Delta-77. Reply in one short sentence confirming Delta-77.")
        let ssdT1 = try await generateDetailedTurn(
            runtime: runtime, model: ModelCatalog.qwen35_4B, conversationID: convSSD,
            messages: [ssdU1], maxTokens: 48, captureThinking: false, reasoningBudget: nil, contextSize: loadSSD.resolvedContextSize
        )
        let ssdT2 = try await generateDetailedTurn(
            runtime: runtime, model: ModelCatalog.qwen35_4B, conversationID: convSSD,
            messages: [ssdU1, ChatTurn(role: .assistant, content: ssdT1.text), ChatTurn(role: .user, content: "What was the temporary test code I gave you earlier in this chat?")],
            maxTokens: 32, captureThinking: false, reasoningBudget: nil, contextSize: loadSSD.resolvedContextSize
        )
        print(String(format: "[LIVE-IOS-KV] Extended SSD 2-turn: T1(tps=%.1f ttft=%.0fms) T2(prompt=%d cached=%d tps=%.1f ttft=%.0fms reply=\"%@\")",
                     ssdT1.stats?.tokensPerSecond ?? 0, ssdT1.stats?.timeToFirstTokenMs ?? 0,
                     ssdT2.stats?.promptTokens ?? 0, ssdT2.stats?.cachedTokens ?? 0,
                     ssdT2.stats?.tokensPerSecond ?? 0, ssdT2.stats?.timeToFirstTokenMs ?? 0,
                     String(ssdT2.text.prefix(80))))
        XCTAssertTrue(ssdT2.text.localizedCaseInsensitiveContains("Delta-77"), "SSD Turn 2 failed: \(ssdT2.text)")
        await runtime.llmService.clearKVCache(conversationID: convSSD)

        let back8K = try await runtime.llmService.loadChatModel(
            ModelCatalog.qwen35_4B,
            contextSize: 8192,
            kvPolicy: .default
        )
        XCTAssertEqual(back8K.resolvedContextSize, 8192)
        XCTAssertFalse(back8K.isDiskAssistedMemory)
        print("[LIVE-IOS-KV] Recovered cleanly from Extended SSD 16K -> Standard 8K (0 OOM)!")

        await runtime.shutdown()
    }

    // MARK: - 7. Live Physical-iPhone Voice Loop + Read Aloud + Voice Preview (Exact Crash-Regression Test!)

    func test07_LiveVoiceLoopReadAloudAndVoicePreviewAcoustic() async throws {
        try requireLiveDeviceMode()

        func availMB(_ label: String) {
            #if os(iOS) && !targetEnvironment(simulator)
            let mb = Double(os_proc_available_memory()) / 1_048_576.0
            print(String(format: "[LIVE-IOS-MEM] %@: available=%.0f MB", label, mb))
            #endif
        }

        availMB("start")
        let runtime = SalkRuntimeContainer(startMemoryMonitoring: false)
        defer {
            Task { await runtime.shutdown() }
        }
        try await runtime.startIfNeeded()
        try await ensureDownloaded(ModelCatalog.qwen35_4B, runtime: runtime)
        try await ensureDownloaded(ModelCatalog.transcribePsyEU, runtime: runtime)
        try await ensureDownloaded(ModelCatalog.supertonic3Q8, runtime: runtime)

        // 1. Voice Preview (2 voices, 2 speeds) played LIVE through AudioPipelineService (AVAudioPlayerNode)
        print("[LIVE-IOS-VOICE] 1/4 Testing Voice Preview (F1 Normal + M1 Brisk) through real AVAudioEngine...")
        let f1Start = Date()
        let previewF1 = try await runtime.ttsService.synthesize(text: "Voice preview ready.", voice: .f1, speed: VoicePacePreset.normal.speedMultiplier)
        let f1Ms = Int(Date().timeIntervalSince(f1Start) * 1000.0)
        XCTAssertFalse(previewF1.samples.isEmpty)
        try await runtime.audioPipeline.enqueuePlayback(previewF1)
        let activeOutputs = AVAudioSession.sharedInstance().currentRoute.outputs.map(\.portType.rawValue).joined(separator: ",")
        print("[LIVE-IOS-VOICE] Active audio route outputs: [\(activeOutputs)]")
        await runtime.audioPipeline.waitForPlaybackCompletion()

        let m1Start = Date()
        let previewM1 = try await runtime.ttsService.synthesize(text: "Switching to a faster voice.", voice: .m1, speed: VoicePacePreset.brisk.speedMultiplier)
        let m1Ms = Int(Date().timeIntervalSince(m1Start) * 1000.0)
        XCTAssertFalse(previewM1.samples.isEmpty)
        try await runtime.audioPipeline.enqueuePlayback(previewM1)
        await runtime.audioPipeline.waitForPlaybackCompletion()
        print("[LIVE-IOS-VOICE] Voice Preview playback PASSED (0 crash, rate=\(previewF1.sampleRate)Hz, F1=\(f1Ms)ms, M1=\(m1Ms)ms)!")
        availMB("after-voice-preview")

        // 2. Read Aloud + immediate barge-in stopPlaybackImmediately() + follow-up playback
        print("[LIVE-IOS-VOICE] 2/4 Testing Read Aloud + barge-in interrupt + recovery...")
        let readChunk = try await runtime.ttsService.synthesize(text: "This is a live Read Aloud test on iPhone to confirm clean speaker playback and instant interruption.", voice: .f1, speed: 1.0)
        try await runtime.audioPipeline.enqueuePlayback(readChunk)
        try await Task.sleep(for: .milliseconds(350))
        await runtime.audioPipeline.stopPlaybackImmediately()
        try await runtime.audioPipeline.enqueuePlayback(previewF1)
        await runtime.audioPipeline.waitForPlaybackCompletion()
        await runtime.audioPipeline.deactivateSession()
        print("[LIVE-IOS-VOICE] Read Aloud + barge-in PASSED!")
        availMB("after-read-aloud")

        // 3. EXACT REPRO OF VOICE LOOP CRASH: 2 full back-to-back cycles of
        //    startCapture() -> real AVAudioEngine mic tap -> stopCapture() -> Parakeet streaming STT ->
        //    8 GB low-memory unload STT -> Qwen3.5-4B -> Supertonic 3 startStreamingSession() ->
        //    AudioPipelineService.enqueuePlayback() (LIVE out loud!) -> waitForPlaybackCompletion() ->
        //    unload TTS -> Turn 2 capture + playback!
        print("[LIVE-IOS-VOICE] 3/4 Testing full 2-turn Voice Loop with REAL AudioPipelineService + QvacSTT + Qwen3.5-4B + QvacTTS streaming...")
        await runtime.ttsService.unloadTTSModel()
        _ = try await runtime.llmService.loadChatModel(ModelCatalog.qwen35_4B, contextSize: 4096, kvPolicy: .default)
        availMB("after-llm-load")

        for turn in 1...2 {
            // Unload TTS before loading STT (exact 8 GB Jetsam guard!)
            await runtime.ttsService.unloadTTSModel()
            try await runtime.sttService.loadSTTModel(ModelCatalog.transcribePsyEU)
            availMB("turn-\(turn)-after-stt-load")

            let sttSession = try await runtime.sttService.startStreamingSession(
                language: "en",
                endOfTurnSilenceMs: VoicePauseTolerance.balanced.silenceMs
            )

            // Capture real live microphone audio via AudioPipelineService (installTap + engine.start!)
            let micStream = try await runtime.audioPipeline.startCapture()
            var capturedChunks = 0
            var capturedBytes = 0
            var maxRMS: Float = 0
            let captureDeadline = Date().addingTimeInterval(2.5)
            for try await chunk in micStream {
                capturedChunks += 1
                capturedBytes += chunk.pcm16kMonoInt16.count
                maxRMS = max(maxRMS, chunk.rmsLevel)
                try await sttSession.sendAudioChunk(chunk.pcm16kMonoInt16)
                if Date() >= captureDeadline {
                    break
                }
            }
            await runtime.audioPipeline.stopCapture()
            try await sttSession.finishAudio()
            var sttFinalText = ""
            var sttCoreML = false
            for try await ev in sttSession.events {
                if case .final(let res) = ev {
                    sttFinalText = res.text
                    sttCoreML = res.encoderUsedCoreML
                }
            }
            print(String(format: "[LIVE-IOS-VOICE] Turn %d Mic Capture + Parakeet Stream: chunks=%d bytes=%d maxRMS=%.3f coreML=%@ transcript=\"%@\"",
                         turn, capturedChunks, capturedBytes, maxRMS, sttCoreML ? "true" : "false", sttFinalText))
            XCTAssertGreaterThan(capturedChunks, 5, "Real microphone capture should yield audio chunks")
            XCTAssertGreaterThan(capturedBytes, 16_000, "Real microphone capture should yield >= 0.5s of 16 kHz PCM")

            // Unload Parakeet STT BEFORE loading Supertonic 3 TTS (exact 8 GB Jetsam guard!)
            await runtime.sttService.unloadSTTModel()
            availMB("turn-\(turn)-after-stt-unload")

            // Run real Qwen3.5-4B reply + stream sentences into real QvacTTSService.startStreamingSession + AudioPipelineService.enqueuePlayback!
            let userPrompt = !sttFinalText.isEmpty ? sttFinalText : (turn == 1 ? "Say hello in one very short sentence." : "Name one ocean in one very short sentence.")
            let ttsSession = try await runtime.ttsService.startStreamingSession(
                voice: .f1,
                speed: VoicePacePreset.normal.speedMultiplier,
                accumulateSentences: true
            )
            availMB("turn-\(turn)-after-tts-load")

            let playbackTask = Task { () throws -> (chunks: Int, samples: Int, sampleRate: Int) in
                var chunks = 0
                var totalSamples = 0
                var rate = 0
                for try await audioChunk in ttsSession.audioChunks {
                    guard !audioChunk.samples.isEmpty else { continue }
                    chunks += 1
                    totalSamples += audioChunk.samples.count
                    rate = audioChunk.sampleRate
                    print("[LIVE-IOS-VOICE] Turn \(turn) enqueuing TTS chunk #\(chunks) (\(audioChunk.samples.count) samples @ \(rate)Hz)...")
                    try await runtime.audioPipeline.enqueuePlayback(audioChunk)
                }
                print("[LIVE-IOS-VOICE] Turn \(turn) TTS audioChunks finished (\(chunks) chunks); waiting for playback completion...")
                await runtime.audioPipeline.waitForPlaybackCompletion()
                print("[LIVE-IOS-VOICE] Turn \(turn) waitForPlaybackCompletion returned!")
                return (chunks, totalSamples, rate)
            }

            let convID = UUID()
            print("[LIVE-IOS-VOICE] Turn \(turn) starting LLM streamCompletion for prompt=\"\(userPrompt)\"...")
            let llmStream = await runtime.llmService.streamCompletion(
                LLMGenerationRequest(
                    conversationID: convID,
                    modelID: ModelCatalog.qwen35_4B.id,
                    messages: [ChatTurn(role: .user, content: userPrompt, isVoiceOrigin: true)],
                    systemPrompt: AppPreferences.defaultVoiceSystemPrompt,
                    maxTokens: 48,
                    temperature: 0.2,
                    topP: 0.9,
                    captureThinking: false,
                    contextSize: 4096
                )
            )
            var replyText = ""
            for try await event in llmStream {
                if case .textDelta(let delta) = event, !delta.isEmpty {
                    replyText += delta
                    try await ttsSession.writeText(delta)
                }
            }
            print("[LIVE-IOS-VOICE] Turn \(turn) LLM finished (\(replyText.count) chars); calling ttsSession.finishText()...")
            try await ttsSession.finishText()
            let playStats = try await playbackTask.value
            await runtime.llmService.clearKVCache(conversationID: convID)
            availMB("turn-\(turn)-done")

            print("[LIVE-IOS-VOICE] Turn \(turn) LLM->StreamingTTS->AVAudioPlayerNode PASSED: reply=\"\(replyText.trimmingCharacters(in: .whitespacesAndNewlines))\" audioChunks=\(playStats.chunks) totalSamples=\(playStats.samples) rate=\(playStats.sampleRate)Hz")
            XCTAssertFalse(replyText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            XCTAssertGreaterThan(playStats.samples, 4000, "Streaming Supertonic 3 TTS must emit real playable PCM samples")
        }

        // 4. Clean teardown & session deactivation
        await runtime.ttsService.unloadTTSModel()
        await runtime.audioPipeline.deactivateSession()
        await runtime.shutdown()
        availMB("end")
        print("[LIVE-IOS-VOICE] 4/4 ALL LIVE VOICE LOOP + READ ALOUD + VOICE PREVIEW TESTS PASSED WITH 0 CRASHES & 0 JETSAM!")
    }
}
