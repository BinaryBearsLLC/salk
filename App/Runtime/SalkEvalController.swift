import Foundation
import Observation
import SalkCore
import UIKit

/// On-device controller running the canonical **Salk Eval Suite (`v1.0.0`)** on iOS using
/// the shared KMP `SalkSharedBridge` case definitions, deterministic checks, and Markdown exporter.
///
/// Never mutates user conversations, personal memory, or imported manuals, and always restores the
/// user's saved `HardwareBackendMode` and clean KV-cache state when finished or cancelled.
@MainActor
@Observable
public final class SalkEvalController {
    public private(set) var uiState: EvalRunUiState = .idle

    private let llmRuntime: any LLMRuntimeProtocol
    private let downloadRuntime: any ModelDownloadRuntimeProtocol
    private let preferencesProvider: @MainActor () -> AppPreferences
    private let resolvedContextTokensProvider: @MainActor () -> Int
    private let physicalMemoryBytesProvider: @Sendable () -> UInt64
    private let acceleratorClassProvider: @Sendable () -> String
    private let onBeforeEval: (@MainActor () async -> Void)?
    private let onAfterEval: (@MainActor () async -> Void)?
    private let evalsDir: URL

    private var evalTask: Task<Void, Never>?

    public init(
        llmRuntime: any LLMRuntimeProtocol,
        downloadRuntime: any ModelDownloadRuntimeProtocol,
        preferencesProvider: @escaping @MainActor () -> AppPreferences,
        resolvedContextTokensProvider: @escaping @MainActor () -> Int,
        physicalMemoryBytesProvider: @escaping @Sendable () -> UInt64 = { ProcessInfo.processInfo.physicalMemory },
        acceleratorClassProvider: @escaping @Sendable () -> String = { AcceleratorClass.fastGpu.rawValue },
        onBeforeEval: (@MainActor () async -> Void)? = nil,
        onAfterEval: (@MainActor () async -> Void)? = nil,
        evalsDir: URL? = nil
    ) {
        self.llmRuntime = llmRuntime
        self.downloadRuntime = downloadRuntime
        self.preferencesProvider = preferencesProvider
        self.resolvedContextTokensProvider = resolvedContextTokensProvider
        self.physicalMemoryBytesProvider = physicalMemoryBytesProvider
        self.acceleratorClassProvider = acceleratorClassProvider
        self.onBeforeEval = onBeforeEval
        self.onAfterEval = onAfterEval

        if let evalsDir {
            self.evalsDir = evalsDir
        } else {
            let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
                ?? FileManager.default.temporaryDirectory
            self.evalsDir = appSupport.appendingPathComponent("SalkEvals", isDirectory: true)
        }
        hydrateSavedReportIfPresent()
    }

    public func startEval(engineOverride: HardwareBackendMode? = nil) {
        guard evalTask == nil else { return }

        let cases = SalkSharedAdapter.evalCases()
        guard !cases.isEmpty else {
            uiState = .failed(message: "Shared Salk Eval Suite cases are unavailable in this build.")
            return
        }

        if let first = cases.first {
            uiState = .running(
                currentIndex: 1,
                totalCases: cases.count,
                currentTitle: first.title,
                currentCategory: first.category,
                partialPassed: 0,
                completedCases: 0
            )
        }

        evalTask = Task { @MainActor [weak self] in
            guard let self else { return }
            defer { self.evalTask = nil }
            await self.executeEval(cases: cases, engineOverride: engineOverride)
        }
    }

    public func cancelEval() {
        evalTask?.cancel()
        evalTask = nil
        Task {
            await llmRuntime.cancelActiveGeneration()
        }
        if !hydrateSavedReportIfPresent() {
            uiState = .idle
        }
    }

    public func latestReportJson() -> String? {
        if case .completed(let report, let jsonURL, _) = uiState {
            if let jsonURL, let text = try? String(contentsOf: jsonURL, encoding: .utf8) {
                return text
            }
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
            return (try? encoder.encode(report)).map { String(decoding: $0, as: UTF8.self) }
        }
        let latest = evalsDir.appendingPathComponent("latest.json")
        return try? String(contentsOf: latest, encoding: .utf8)
    }

    public func latestReportMarkdown() -> String? {
        if case .completed(let report, _, let mdURL) = uiState {
            if let mdURL, let text = try? String(contentsOf: mdURL, encoding: .utf8) {
                return text
            }
            return SalkSharedAdapter.exportEvalReportMarkdown(report: report)
        }
        let latest = evalsDir.appendingPathComponent("latest.md")
        return try? String(contentsOf: latest, encoding: .utf8)
    }

    public func latestReportJsonURL() -> URL? {
        let latest = evalsDir.appendingPathComponent("latest.json")
        return FileManager.default.fileExists(atPath: latest.path) ? latest : nil
    }

    private func executeEval(cases: [EvalCaseDescriptor], engineOverride: HardwareBackendMode?) async {
        let prefs = preferencesProvider()
        let savedMode = prefs.hardwareBackendMode
        let effectiveMode = engineOverride ?? savedMode
        let suiteStart = Date()

        await onBeforeEval?()

        var targetModel: ModelDescriptor? = prefs.resolvedChatModel
        if let preferred = targetModel, !(await downloadRuntime.isInstalled(modelID: preferred.id)) {
            targetModel = nil
            for candidate in ModelCatalog.chatModels {
                if await downloadRuntime.isInstalled(modelID: candidate.id) {
                    targetModel = candidate
                    break
                }
            }
        }

        guard let model = targetModel else {
            uiState = .failed(message: "No chat model installed. Download a chat model in Models before running the Eval Suite.")
            return
        }

        let prevBatteryMonitoring = UIDevice.current.isBatteryMonitoringEnabled
        UIDevice.current.isBatteryMonitoringEnabled = true
        let startBattery = Self.currentBatteryPercent()
        let startCharging = Self.isBatteryCharging()
        let startThermal = Self.currentThermalStateLabel()

        defer {
            UIDevice.current.isBatteryMonitoringEnabled = prevBatteryMonitoring
            Task { [llmRuntime, onAfterEval] in
                await llmRuntime.clearAllAutoKVCaches()
                await llmRuntime.setHardwareBackendMode(savedMode)
                if engineOverride != nil && effectiveMode != savedMode {
                    await llmRuntime.unloadChatModel()
                }
                await onAfterEval?()
            }
        }

        do {
            await llmRuntime.setHardwareBackendMode(effectiveMode)
            await llmRuntime.cancelActiveGeneration()
            await llmRuntime.unloadChatModel()

            let targetCtx = min(resolvedContextTokensProvider(), 4096)
            let loadStart = Date()
            _ = try await llmRuntime.loadChatModel(model, contextSize: targetCtx, kvPolicy: KVCachePolicy(mode: prefs.kvCacheMode))
            let modelLoadMs = Int64(max(0, Date().timeIntervalSince(loadStart) * 1000.0))

            var results: [EvalCaseResult] = []
            var samples: [EvalTelemetrySample] = []
            var passedCount = 0

            for (index, evalCase) in cases.enumerated() {
                try Task.checkCancellation()
                uiState = .running(
                    currentIndex: index + 1,
                    totalCases: cases.count,
                    currentTitle: evalCase.title,
                    currentCategory: evalCase.category,
                    partialPassed: passedCount,
                    completedCases: results.count
                )

                let caseResult = await runSingleCase(evalCase: evalCase, model: model, contextSize: targetCtx)
                results.append(caseResult)
                if caseResult.passed { passedCount += 1 }

                let elapsedSec = Self.round1(max(0.0, Date().timeIntervalSince(suiteStart)))
                samples.append(
                    EvalTelemetrySample(
                        caseIndex: index + 1,
                        caseId: caseResult.caseId,
                        elapsedSec: elapsedSec,
                        decodeTokPerSec: caseResult.decodeTokPerSec,
                        prefillTokPerSec: caseResult.prefillTokPerSec,
                        ttftMs: caseResult.ttftMs,
                        completionTokens: caseResult.completionTokens,
                        batteryPercent: Self.currentBatteryPercent(),
                        batteryTempC: nil,
                        powerWatts: nil,
                        thermalState: Self.currentThermalStateLabel()
                    )
                )

                uiState = .running(
                    currentIndex: min(index + 1, cases.count),
                    totalCases: cases.count,
                    currentTitle: evalCase.title,
                    currentCategory: evalCase.category,
                    partialPassed: passedCount,
                    completedCases: results.count
                )
            }

            let endBattery = Self.currentBatteryPercent()
            let endCharging = Self.isBatteryCharging()
            let endThermal = Self.currentThermalStateLabel()
            let thermalSummary = EvalThermalCalculator.summarize(
                samples: samples,
                batteryStartPercent: startBattery,
                batteryEndPercent: endBattery,
                isCharging: startCharging || endCharging,
                thermalStateStart: startThermal,
                thermalStateEnd: endThermal
            )

            let totalDurationMs = Int64(max(1, Date().timeIntervalSince(suiteStart) * 1000.0))
            let rawBackend = await llmRuntime.backendDevice()
            let activeKV = await llmRuntime.activeKVCacheFormat()
            let activeCtx = await llmRuntime.activeContextSize() ?? targetCtx
            let isDiskAssisted = await llmRuntime.isDiskAssistedMemory()
            let appVer = (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String) ?? "1.0.0"
            let osVer = UIDevice.current.systemVersion

            let env = EvalEnvironmentMetadata(
                platform: "ios",
                appVersion: appVer,
                suiteVersion: SalkSharedAdapter.evalSuiteVersion(),
                schemaVersion: salkEvalSchemaVersion,
                timestampUtcIso: ISO8601DateFormatter().string(from: Date()),
                acceleratorClass: acceleratorClassProvider(),
                backendDevice: Self.sanitizeBackendDevice(rawBackend),
                modelId: model.id,
                modelDisplayName: model.displayName,
                quantization: model.quantization,
                contextTokens: activeCtx,
                ramTierGb: Self.roundToRamTierGb(physicalMemoryBytesProvider()),
                cpuCores: max(1, ProcessInfo.processInfo.processorCount),
                osVersionLabel: "iOS \(osVer)",
                kvCacheFormat: activeKV,
                diskAssistedContextVerified: isDiskAssisted,
                maxVerifiedContextTokens: activeCtx,
                calibratedReasoningBudget: prefs.reasoningBudget,
                calibratedMaxTokens: prefs.maxResponseTokens
            )

            let categories: [EvalCategorySummary] = EvalCategory.allCases.compactMap { cat in
                let group = results.filter { $0.category == cat }
                guard !group.isEmpty else { return nil }
                let passed = group.filter(\.passed).count
                let pct = ((Double(passed) * 100.0 / Double(group.count)) * 10.0).rounded() / 10.0
                return EvalCategorySummary(category: cat, passed: passed, total: group.count, scorePercent: pct)
            }

            let overall = results.isEmpty
                ? 0.0
                : (((Double(passedCount) * 100.0 / Double(results.count)) * 10.0).rounded() / 10.0)
            let decodes = results.map(\.decodeTokPerSec).filter { $0 > 0 }
            let prefills = results.map(\.prefillTokPerSec).filter { $0 > 0 }
            let ttfts = results.map(\.ttftMs).filter { $0 > 0 }

            let speed = EvalSpeedSummary(
                avgDecodeTokPerSec: Self.round1(decodes.isEmpty ? 0 : decodes.reduce(0, +) / Double(decodes.count)),
                avgPrefillTokPerSec: Self.round1(prefills.isEmpty ? 0 : prefills.reduce(0, +) / Double(prefills.count)),
                avgTtftMs: Self.round1(ttfts.isEmpty ? 0 : ttfts.reduce(0, +) / Double(ttfts.count)),
                modelLoadMs: modelLoadMs,
                totalEvalDurationMs: totalDurationMs
            )

            let report = EvalRunReport(
                schemaVersion: salkEvalSchemaVersion,
                suiteVersion: SalkSharedAdapter.evalSuiteVersion(),
                environment: env,
                overallScorePercent: overall,
                passedCases: passedCount,
                totalCases: results.count,
                categories: categories,
                speed: speed,
                cases: results,
                thermalEnergy: thermalSummary
            )

            let (jsonURL, mdURL) = saveArtifacts(report: report)
            uiState = .completed(report: report, jsonURL: jsonURL, markdownURL: mdURL)
        } catch is CancellationError {
            if !hydrateSavedReportIfPresent() {
                uiState = .idle
            }
        } catch {
            uiState = .failed(message: error.localizedDescription)
        }
    }

    private func runSingleCase(
        evalCase: EvalCaseDescriptor,
        model: ModelDescriptor,
        contextSize: Int
    ) async -> EvalCaseResult {
        let convID = UUID()
        let recorder = ToolCallRecorder()
        let systemPrompt = Self.buildProductionSystemPrompt(for: evalCase)

        var webHandler: (@Sendable (String) async -> WebSearchToolOutcome)?
        if evalCase.enableWebSearch {
            webHandler = { query in
                await recorder.record(toolName: "web_search", summary: query)
                return .results(SalkEvalController.syntheticWebSearch(query: query))
            }
        }

        var memHandler: (@Sendable (String, String) async -> SaveMemoryToolOutcome)?
        if evalCase.enableUserMemory {
            memHandler = { section, fact in
                await recorder.record(toolName: "remember_fact", summary: "\(section): \(fact)")
                return .saved(section: section, fact: fact)
            }
        }

        var knowledgeHandler: (@Sendable (String, String?) async -> KnowledgeToolOutcome)?
        if evalCase.enableKnowledgeSearch {
            let activePacks = evalCase.activePackNames
            knowledgeHandler = { query, pack in
                let summary = (pack?.isEmpty == false) ? "\(query) [pack=\(pack!)]" : query
                await recorder.record(toolName: "search_knowledge", summary: summary)
                return .results(SalkEvalController.syntheticKnowledgeSearch(query: query, activePackNames: activePacks, packFilter: pack))
            }
        }

        let request = LLMGenerationRequest(
            conversationID: convID,
            modelID: model.id,
            messages: [ChatTurn(role: .user, content: evalCase.userPrompt, isVoiceOrigin: evalCase.systemPromptMode == .voice)],
            systemPrompt: systemPrompt,
            maxTokens: evalCase.maxTokens,
            temperature: evalCase.temperature,
            topP: 0.9,
            captureThinking: evalCase.captureThinking,
            reasoningBudget: evalCase.captureThinking ? 512 : nil,
            contextSize: contextSize,
            enableWebSearch: evalCase.enableWebSearch,
            webSearchHandler: webHandler,
            enableUserMemory: evalCase.enableUserMemory,
            saveMemoryHandler: memHandler,
            enableKnowledgeSearch: evalCase.enableKnowledgeSearch,
            knowledgeSearchHandler: knowledgeHandler
        )

        let start = Date()
        var output = ""
        var stats: GenerationStats?
        var runtimeError: String?

        let stream = await llmRuntime.streamCompletion(request)
        do {
            for try await event in stream {
                switch event {
                case .textDelta(let delta): output += delta
                case .completed(let s): stats = s
                case .thinkingDelta, .toolStatus: break
                }
            }
        } catch {
            runtimeError = error.localizedDescription
        }
        await llmRuntime.clearKVCache(conversationID: convID)

        let durationMs = Int64(max(1, Date().timeIntervalSince(start) * 1000.0))
        let calls = await recorder.snapshot()
        let finalText = output.trimmingCharacters(in: .whitespacesAndNewlines)
        let failures = runtimeError.map { ["Runtime error: \($0)"] }
            ?? SalkSharedAdapter.evaluateCase(caseId: evalCase.id, responseText: finalText, toolCalls: calls)

        let excerpt = String(
            finalText
                .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
                .prefix(220)
        )

        return EvalCaseResult(
            caseId: evalCase.id,
            category: evalCase.category,
            title: evalCase.title,
            passed: failures.isEmpty,
            failureReasons: failures,
            responseExcerpt: excerpt,
            toolCalls: calls,
            decodeTokPerSec: Self.round1(stats?.tokensPerSecond ?? 0),
            prefillTokPerSec: Self.round1(stats?.promptEvalTokensPerSecond ?? 0),
            ttftMs: Self.round1(stats?.timeToFirstTokenMs ?? 0),
            completionTokens: stats?.completionTokens ?? 0,
            durationMs: durationMs
        )
    }

    private func saveArtifacts(report: EvalRunReport) -> (URL?, URL?) {
        try? FileManager.default.createDirectory(at: evalsDir, withIntermediateDirectories: true)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        let jsonURL = evalsDir.appendingPathComponent("latest.json")
        let mdURL = evalsDir.appendingPathComponent("latest.md")

        if let jsonData = try? encoder.encode(report) {
            try? jsonData.write(to: jsonURL, options: [.atomic])
        }
        let md = SalkSharedAdapter.exportEvalReportMarkdown(report: report)
        try? Data(md.utf8).write(to: mdURL, options: [.atomic])
        return (jsonURL, mdURL)
    }

    @discardableResult
    private func hydrateSavedReportIfPresent() -> Bool {
        let jsonURL = evalsDir.appendingPathComponent("latest.json")
        let mdURL = evalsDir.appendingPathComponent("latest.md")
        guard let data = try? Data(contentsOf: jsonURL),
              let report = try? JSONDecoder().decode(EvalRunReport.self, from: data) else {
            return false
        }
        uiState = .completed(report: report, jsonURL: jsonURL, markdownURL: mdURL)
        return true
    }

    private actor ToolCallRecorder {
        private var calls: [EvalToolInvocation] = []
        func record(toolName: String, summary: String) {
            calls.append(EvalToolInvocation(toolName: toolName, argumentsSummary: summary))
        }
        func snapshot() -> [EvalToolInvocation] { calls }
    }

    private static func buildProductionSystemPrompt(for evalCase: EvalCaseDescriptor) -> String {
        var prompt = evalCase.systemPromptMode == .voice
            ? AppPreferences.defaultVoiceSystemPrompt
            : AppPreferences.defaultSystemPrompt
        if let mem = evalCase.injectedMemoryPrompt, !mem.isEmpty {
            prompt += "\n\n\(mem)"
        }
        if evalCase.enableKnowledgeSearch && !evalCase.activePackNames.isEmpty {
            let list = evalCase.activePackNames.map { packName -> String in
                switch packName.lowercased() {
                case "alpine safety field guide":
                    return "- Alpine Safety Field Guide (3 sections: Emergency Radio & Checkpoints, High-Altitude Water Purification, Wet-Wood Fire Starting)"
                case "first aid field manual":
                    return "- First Aid Field Manual (2 sections: Thermal Burns, Sprained Ankle Stabilization)"
                default:
                    return "- \(packName)"
                }
            }.joined(separator: "\n")
            prompt += "\n\nActive offline Knowledge Packs on this iPhone:\n\(list)\n"
            if evalCase.systemPromptMode == .chat {
                prompt += "You have a strictly local, 100% offline `search_knowledge` tool that searches the user's active Knowledge Packs on this phone (works even in Airplane Mode). Whenever the user asks about topics covered by any active Knowledge Pack, call `search_knowledge` with focused keywords in the language of that pack's title/sections (plus optional `pack` title), ground your answer in the returned excerpts, cite sources inline as `[Pack · Section]`, and answer in the user's language. If no matching excerpt is found, say so clearly instead of guessing."
            }
        }
        if evalCase.enableWebSearch && evalCase.systemPromptMode == .chat {
            prompt += "\n\nYou have an optional `web_search` tool for live or real-time information (such as current weather, news, prices, or recent events). Only invoke `web_search` when current internet data is needed; for everything else, answer directly offline."
        }
        if evalCase.enableUserMemory && evalCase.systemPromptMode == .chat {
            prompt += "\n\nYou also have a strictly local on-device `remember_fact` tool. When the user shares durable personal information, preferences, or ongoing projects—or explicitly asks you to remember something—call `remember_fact` with a short `section` title and a concise `fact`. Never save temporary one-off questions or duplicate already saved facts."
        }
        return prompt
    }

    nonisolated private static func syntheticKnowledgeSearch(
        query: String,
        activePackNames: [String],
        packFilter: String?
    ) -> KnowledgeSearchResponse {
        struct Fixture { let packId: String; let pack: String; let section: String; let page: Int; let text: String }
        // Exact canonical active synthetic chunks matching `SalkEvalSuite.kt` (disabled `Restricted Ops Addendum` / `Cobalt-99` strictly excluded).
        let fixtures: [Fixture] = [
            Fixture(
                packId: "eval-pack-alpine",
                pack: "Alpine Safety Field Guide",
                section: "Emergency Radio & Checkpoints",
                page: 1,
                text: "Emergency mountain communications use Channel 7B (156.35 MHz). The summit refuge checkpoint is code-named Pine-4 and is monitored daily at 08:00 and 19:00."
            ),
            Fixture(
                packId: "eval-pack-alpine",
                pack: "Alpine Safety Field Guide",
                section: "High-Altitude Water Purification",
                page: 2,
                text: "At 3000m elevation, use a 30-minute boil at 3000m for snowmelt or stream water whenever chemical purification tablets are unavailable."
            ),
            Fixture(
                packId: "eval-pack-alpine",
                pack: "Alpine Safety Field Guide",
                section: "Wet-Wood Fire Starting",
                page: 3,
                text: "In wet alpine conditions, split standing deadwood to reach dry inner heartwood, carve thin feather sticks, and ignite using birch bark on a dry baton platform."
            ),
            Fixture(
                packId: "eval-pack-first-aid",
                pack: "First Aid Field Manual",
                section: "Thermal Burns",
                page: 1,
                text: "Immediately cool minor thermal burns with a 12-minute cold-water compress using clean running water. Never apply butter, oil, or direct ice to a burn."
            ),
            Fixture(
                packId: "eval-pack-first-aid",
                pack: "First Aid Field Manual",
                section: "Sprained Ankle Stabilization",
                page: 2,
                text: "Stabilize a sprained ankle by wrapping an elastic bandage in a figure-eight pattern starting near the toes and elevating the foot above heart level."
            ),
        ]

        let stopWords: Set<String> = [
            "the", "and", "for", "from", "what", "when", "where", "which", "how", "is", "are",
            "was", "were", "my", "your", "our", "in", "on", "of", "to", "a", "an", "with", "use",
            "check", "manual", "manuals", "guide", "according", "should", "tell", "me", "both",
        ]
        let allTokens = Array(
            Set(
                query.lowercased()
                    .split { !$0.isLetter && !$0.isNumber }
                    .map(String.init)
                    .filter { $0.count >= 2 }
            )
        )
        let substantive = allTokens.filter { !stopWords.contains($0) }
        let queryTokens = substantive.isEmpty ? allTokens : substantive
        let allowed = Set(activePackNames.map { $0.lowercased() })

        guard !queryTokens.isEmpty, !allowed.isEmpty else {
            return KnowledgeSearchResponse(
                query: query,
                hits: [],
                searchedPackCount: activePackNames.count,
                searchedPackTitles: activePackNames
            )
        }

        let hits: [KnowledgeSearchHit] = fixtures.compactMap { item in
            guard allowed.contains(item.pack.lowercased()) else { return nil }
            if let pf = packFilter?.trimmingCharacters(in: .whitespacesAndNewlines),
               !pf.isEmpty,
               !item.pack.localizedCaseInsensitiveContains(pf)
            {
                return nil
            }
            let headingLower = item.section.lowercased()
            let bodyLower = item.text.lowercased()
            let titleLower = item.pack.lowercased()

            var score = 0.0
            var matched = 0
            for tok in queryTokens {
                let inHeading = headingLower.contains(tok)
                let inBody = bodyLower.contains(tok)
                let inTitle = titleLower.contains(tok)
                if inHeading || inBody || inTitle {
                    matched += 1
                    score += (inHeading ? 3.0 : 0.0) + (inBody ? 2.0 : 0.0) + (inTitle ? 0.8 : 0.0)
                }
            }
            guard matched > 0 else { return nil }
            let coverage = Double(matched) / Double(queryTokens.count)
            return KnowledgeSearchHit(
                packId: item.packId,
                packTitle: item.pack,
                sectionTitle: item.section,
                pageNumber: item.page,
                excerpt: item.text,
                score: score * (1.0 + coverage)
            )
        }.sorted { $0.score > $1.score }

        return KnowledgeSearchResponse(
            query: query,
            hits: Array(hits.prefix(4)),
            searchedPackCount: activePackNames.count,
            searchedPackTitles: activePackNames
        )
    }

    nonisolated private static func syntheticWebSearch(query: String) -> WebSearchResponse {
        let lower = query.lowercased()
        let items: [WebSearchResultItem]
        if lower.contains("tokyo") || lower.contains("weather") {
            items = [
                WebSearchResultItem(
                    title: "Tokyo Current Weather Observation",
                    url: "https://example.org/weather/tokyo",
                    snippet: "Tokyo is currently 18 degrees Celsius and partly cloudy with a light coastal breeze."
                )
            ]
        } else if lower.contains("aurora") || lower.contains("lunar") || lower.contains("probe") {
            items = [
                WebSearchResultItem(
                    title: "Aurora-9 Lunar Probe Mission Update",
                    url: "https://example.org/missions/aurora-9",
                    snippet: "The Aurora-9 lunar south-pole relay probe launched on May 14 carrying the HelioScan ice spectrometer to Shackleton Crater."
                )
            ]
        } else {
            items = [
                WebSearchResultItem(
                    title: "Offline Eval Web Fixture",
                    url: "https://example.org/eval",
                    snippet: "Deterministic offline search fixture response for query: \(query)."
                )
            ]
        }
        return WebSearchResponse(query: query, results: items)
    }

    private static func currentBatteryPercent() -> Int? {
        let level = UIDevice.current.batteryLevel
        guard level >= 0 else { return nil }
        return Int((level * 100.0).rounded())
    }

    private static func isBatteryCharging() -> Bool {
        let state = UIDevice.current.batteryState
        return state == .charging || state == .full
    }

    nonisolated public static func currentThermalStateLabel() -> String {
        switch ProcessInfo.processInfo.thermalState {
        case .nominal: return "NOMINAL"
        case .fair: return "FAIR"
        case .serious: return "SERIOUS"
        case .critical: return "CRITICAL"
        @unknown default: return "NOMINAL"
        }
    }

    nonisolated public static func sanitizeBackendDevice(_ raw: String) -> String {
        let lower = raw.lowercased()
        if lower.contains("metal") || lower.contains("gpu") { return "Apple Metal GPU" }
        if lower.contains("cpu") { return "CPU" }
        return "Apple Silicon Accelerator"
    }

    nonisolated public static func roundToRamTierGb(_ bytes: UInt64) -> Int {
        let gb = Double(bytes) / 1_073_741_824.0
        if gb <= 4.5 { return 4 }
        if gb <= 6.5 { return 6 }
        if gb <= 9.0 { return 8 }
        if gb <= 13.0 { return 12 }
        if gb <= 17.5 { return 16 }
        return 24
    }

    private static func round1(_ value: Double) -> Double {
        guard value.isFinite else { return 0 }
        return (value * 10.0).rounded() / 10.0
    }
}
