import Foundation
import QvacSDK
import SalkCore

/// On-device chat LLM service backed by QVAC `llamacpp-completion` (Metal + Flash Attention).
///
/// Implements resilient `KVCachePolicy` fallback loading (`tbq4_0`/`pq4_0` -> `q8_0` -> `q4_0` -> `f16`),
/// disk-backed checkpoints for Qwen3.5's hybrid Gated DeltaNet architecture, `assessModelFit` preflight,
/// exact tokenizer counting via `client.calcTokens`, and caller-managed per-conversation KV caching.
public actor QvacLLMService: LLMRuntimeProtocol {
    private let runtimeActor: QvacRuntimeActor
    private let modelStore: QvacModelStore
    private let memoryObserver: DeviceMemoryObserver

    private var loadedCatalogModelID: String?
    private var loadedRuntimeModelID: String?
    private var currentKVFormat: String = "Not Loaded"
    private var currentBackendDevice: String = "Not Loaded"
    private var currentContextSize: Int = ContextWindowPreset.standard8K.tokenCount
    private var requestedContextSize: Int = ContextWindowPreset.standard8K.tokenCount
    private var currentKVPolicy: KVCachePolicy = .default
    private var currentDiskAssisted: Bool = false
    private var hardwareBackendMode: HardwareBackendMode = .auto
    private var loadedBackendMode: HardwareBackendMode = .auto
    private var lastLoadResult: LLMLoadResult?

    private var activeRun: QvacCompletionRun?
    private var activeGenerationID: UUID?
    private var activeGenerationTask: Task<Void, Never>?
    private var lastStats: GenerationStats?

    public init(
        runtimeActor: QvacRuntimeActor,
        modelStore: QvacModelStore,
        memoryObserver: DeviceMemoryObserver
    ) {
        self.runtimeActor = runtimeActor
        self.modelStore = modelStore
        self.memoryObserver = memoryObserver
    }

    // MARK: - Runtime Metrics Accessors

    public func lastGenerationStats() -> GenerationStats? {
        lastStats
    }

    // MARK: - LLMRuntimeProtocol

    public func loadedChatModelID() async -> String? {
        loadedCatalogModelID
    }

    public func activeKVCacheFormat() async -> String {
        currentKVFormat
    }

    public func backendDevice() async -> String {
        loadedCatalogModelID == nil ? "Not Loaded" : currentBackendDevice
    }

    public func activeContextSize() async -> Int? {
        loadedRuntimeModelID == nil ? nil : currentContextSize
    }

    public func didContextFallback() async -> Bool {
        loadedRuntimeModelID != nil && currentContextSize < requestedContextSize
    }

    public func isDiskAssistedMemory() async -> Bool {
        loadedRuntimeModelID != nil && currentDiskAssisted
    }

    public func setHardwareBackendMode(_ mode: HardwareBackendMode) async {
        hardwareBackendMode = mode
    }

    public func assessModelFit(model: ModelDescriptor, contextSize: Int) async throws -> LLMModelFitAssessment {
        let physicalMemory = memoryObserver.currentPhysicalMemoryBytes()
        let availableMemory = memoryObserver.currentAvailableMemoryBytes()
        let clampedContext = ContextWindowPreset.maximumSafe(forPhysicalMemoryBytes: physicalMemory).tokenCount
        let targetContext = max(2048, min(contextSize, clampedContext))

        do {
            let client = try await runtimeActor.ensureClient()
            let fitItem = AssessModelFitRequestModelsItem(
                modelSrc: .variant1(model.src),
                modelType: .llamacppCompletion,
                modelConfig: [
                    "ctxSize": .number(Double(targetContext)),
                    "backend": .array([.string("metal"), .string("auto")]),
                    "flashAttention": .string("on"),
                    "fit": .bool(true),
                    "fitCtx": .number(Double(min(4096, targetContext))),
                    "cacheCheckpointStorage": .string("disk"),
                    "cacheCheckpoints": .number(1),
                    "cacheRamMib": .number(0),
                ]
            )
            let response = try await client.models.assessFit(AssessModelFitRequest(models: [fitItem]))

            let pool = response.pools.first
            let estimatedBytes: Int64
            if let used = pool?.usedBytes, used > 0 {
                estimatedBytes = Int64(used.rounded())
            } else {
                estimatedBytes = model.estimatedActiveRAMBytes
            }

            let reportedAvailable: Int64
            if let free = pool?.freeBytes, free > 0 {
                reportedAvailable = Int64(free.rounded())
            } else {
                reportedAvailable = Int64(min(availableMemory, UInt64(Int64.max)))
            }

            var recommendedCtx = targetContext
            if let firstModel = response.models.first,
               case .llamaFitStats(let llamaStats) = firstModel.stats,
               llamaStats.ctxSize > 0
            {
                recommendedCtx = min(targetContext, llamaStats.ctxSize)
            }

            let fits: Bool
            let warning: String?
            switch response.verdict {
            case .fits:
                fits = true
                warning = nil
            case .doesNotFit:
                fits = false
                warning = response.models.first?.reason
                    ?? "Model exceeds available memory at \(targetContext) context. Try a smaller context or Qwen 3.5 2B."
            case .unknown:
                fits = UInt64(model.estimatedActiveRAMBytes) <= max(availableMemory, model.minimumRecommendedRAMBytes > 0 ? physicalMemory / 2 : 0)
                warning = fits ? nil : "Unable to confirm memory fit; consider lowering context window."
            }

            return LLMModelFitAssessment(
                fits: fits,
                recommendedContextSize: recommendedCtx,
                estimatedMemoryBytes: estimatedBytes,
                availableMemoryBytes: reportedAvailable,
                warningMessage: warning
            )
        } catch {
            // Fall back to deterministic device memory assessment when worker fit probe is unavailable.
            let fits = UInt64(model.estimatedActiveRAMBytes) <= availableMemory
            return LLMModelFitAssessment(
                fits: fits,
                recommendedContextSize: targetContext,
                estimatedMemoryBytes: model.estimatedActiveRAMBytes,
                availableMemoryBytes: Int64(min(availableMemory, UInt64(Int64.max))),
                warningMessage: fits ? nil : "Available RAM is tight. Consider using 4K context or Qwen 3.5 2B."
            )
        }
    }

    public func loadChatModel(
        _ model: ModelDescriptor,
        contextSize: Int,
        kvPolicy: KVCachePolicy
    ) async throws -> LLMLoadResult {
        let isCustomAvailable = model.isCustom && (model.customLocalPath.map { FileManager.default.fileExists(atPath: $0) } ?? false)
        let isAvailable: Bool
        if isCustomAvailable {
            isAvailable = true
        } else {
            isAvailable = await modelStore.isInstalled(modelID: model.id)
        }
        guard isAvailable else {
            throw SalkRuntimeError.modelNotInstalled(modelID: model.id)
        }

        let physicalMemory = memoryObserver.currentPhysicalMemoryBytes()
        let availableMemory = memoryObserver.currentAvailableMemoryBytes()
        let freeDisk = memoryObserver.currentFreeDiskBytes()
        let allowDiskExt = kvPolicy.checkpointConfig.cacheCheckpoints > 1
        let contextLadder = MemoryBudgetGuard.contextFallbackLadder(
            requestedTokens: contextSize,
            physicalMemoryBytes: physicalMemory,
            availableMemoryBytes: availableMemory,
            model: model,
            kvCacheMode: kvPolicy.mode,
            allowDiskExtension: allowDiskExt,
            freeDiskSpaceBytes: freeDisk
        )
        let targetContext = contextLadder.first ?? max(2048, contextSize)

        if loadedCatalogModelID == model.id,
           loadedRuntimeModelID != nil,
           currentContextSize == targetContext,
           currentKVPolicy == kvPolicy,
           loadedBackendMode == hardwareBackendMode,
           let cached = lastLoadResult
        {
            return cached
        }

        // Unload any previously loaded LLM first to stay inside 8 GB iOS Jetsam limits.
        if loadedRuntimeModelID != nil {
            await unloadChatModel()
        }

        let client = try await runtimeActor.ensureClient()
        let checkpointDir = runtimeActor.checkpointDirectory
        try? FileManager.default.createDirectory(at: checkpointDir, withIntermediateDirectories: true)

        let tightMemory = MemoryBudgetGuard.isTightMemory(availableMemoryBytes: availableMemory)
            || (allowDiskExt && physicalMemory < MemoryBudgetGuard.highMemoryTierThresholdBytes)
        let attempts = kvPolicy.loadAttempts(tightMemory: tightMemory)
        let checkpointStorage: LoadModelSrcRequestLlamacppCompletionModelConfigCacheCheckpointStorage =
            kvPolicy.checkpointConfig.cacheCheckpointStorage == "memory" ? .memory : .disk

        let isCpuMode = hardwareBackendMode == .cpu
        let backendSelection: [LoadModelSrcRequestLlamacppCompletionModelConfigBackendItem] =
            isCpuMode ? [.auto] : [.metal, .auto]
        let gpuLayersValue: Double = isCpuMode ? 0.0 : 999.0
        let kvOffloadValue: Bool = !isCpuMode

        var lastFailure: Error?

        for (ctxIndex, candidateCtx) in contextLadder.enumerated() {
            let useDiskAssisted = allowDiskExt || (candidateCtx >= 16384 && checkpointStorage == .disk)
            for (attemptIndex, attempt) in attempts.enumerated() {
                let flashAttn: LoadModelSrcRequestLlamacppCompletionModelConfigFlashAttention
                switch attempt.flashAttention.lowercased() {
                case "on":
                    flashAttn = .on
                case "off":
                    flashAttn = .off
                default:
                    flashAttn = .auto
                }

                let config = LoadModelSrcRequestLlamacppCompletionModelConfig(
                    backend: backendSelection,
                    ctxSize: Double(candidateCtx),
                    gpuLayers: gpuLayersValue,
                    loadMode: .mmap,
                    tools: true,
                    cacheCheckpoints: kvPolicy.checkpointConfig.cacheCheckpoints,
                    cacheCheckpointsMaxBytes: kvPolicy.checkpointConfig.cacheCheckpointsMaxBytes,
                    cacheCheckpointStorage: checkpointStorage,
                    cacheCheckpointDir: checkpointDir.path,
                    cacheRamMib: kvPolicy.checkpointConfig.cacheRamMib,
                    cacheTypeK: attempt.cacheTypeK,
                    cacheTypeV: attempt.cacheTypeV,
                    flashAttention: flashAttn,
                    kvOffload: kvOffloadValue,
                    fit: kvPolicy.checkpointConfig.fit,
                    fitCtx: min(kvPolicy.checkpointConfig.fitCtx, candidateCtx)
                )

                let resolvedModelSrc = model.isCustom ? (model.customLocalPath ?? model.src) : model.src
                let loadRequest = LoadModelRequest.loadModelSrcRequest(
                    .llamacppCompletion(
                        LoadModelSrcRequestLlamacppCompletion(
                            modelSrc: resolvedModelSrc,
                            modelName: model.isCustom ? nil : model.qvacConstantName,
                            sha256Checksum: (model.isCustom || model.sha256Checksum.isEmpty) ? nil : model.sha256Checksum,
                            requireSecureTransport: !model.isCustom,
                            modelFitPolicy: .log,
                            modelConfig: config
                        )
                    )
                )

                do {
                    let runtimeModelID = try await client.models.load(loadRequest)
                    loadedCatalogModelID = model.id
                    loadedRuntimeModelID = runtimeModelID
                    currentKVFormat = attempt.displayLabel
                    currentBackendDevice = isCpuMode ? "CPU" : "Metal (GPU)"
                    requestedContextSize = contextSize
                    currentContextSize = candidateCtx
                    currentKVPolicy = kvPolicy
                    currentDiskAssisted = useDiskAssisted
                    loadedBackendMode = hardwareBackendMode
                    await runtimeActor.recordError(nil)

                    let result = LLMLoadResult(
                        modelID: model.id,
                        resolvedContextSize: candidateCtx,
                        appliedAttempt: attempt,
                        backendDevice: currentBackendDevice,
                        usedFallback: ctxIndex > 0 || attemptIndex > 0 || candidateCtx < contextSize,
                        isDiskAssistedMemory: useDiskAssisted
                    )
                    lastLoadResult = result
                    return result
                } catch {
                    lastFailure = error
                    // Continue through KV-cache ladder, then step down context window if needed.
                }
            }
        }

        let mapped = lastFailure.map {
            QvacErrorMapper.map($0, context: .modelLoad(modelID: model.id))
        } ?? SalkRuntimeError.modelLoadFailed(modelID: model.id, reason: "All KV-cache configurations failed.")
        await runtimeActor.recordError(mapped.localizedDescription)
        throw mapped
    }

    public func unloadChatModel() async {
        await cancelActiveGeneration()
        guard let runtimeModelID = loadedRuntimeModelID else {
            loadedCatalogModelID = nil
            currentKVFormat = "Not Loaded"
            currentBackendDevice = "Not Loaded"
            lastLoadResult = nil
            return
        }

        loadedCatalogModelID = nil
        loadedRuntimeModelID = nil
        currentKVFormat = "Not Loaded"
        currentBackendDevice = "Not Loaded"
        currentDiskAssisted = false
        lastLoadResult = nil

        if let client = await runtimeActor.currentClientIfRunning() {
            _ = try? await client.models.unload(runtimeModelID)
        }
    }

    public func countTokens(modelID: String, messages: [ChatTurn], systemPrompt: String) async throws -> Int {
        guard let runtimeModelID = loadedRuntimeModelID,
              loadedCatalogModelID == modelID || loadedCatalogModelID != nil,
              let client = await runtimeActor.currentClientIfRunning()
        else {
            return MemoryBudgetGuard.estimateTokens(for: messages, systemPrompt: systemPrompt)
        }

        let history = Self.buildCalcTokensHistory(messages: messages, systemPrompt: systemPrompt)
        do {
            let response = try await client.calcTokens(
                CalcTokensRequest(modelId: runtimeModelID, history: history)
            )
            return max(0, response.tokens)
        } catch {
            return MemoryBudgetGuard.estimateTokens(for: messages, systemPrompt: systemPrompt)
        }
    }

    public func streamCompletion(_ request: LLMGenerationRequest) async -> AsyncThrowingStream<LLMStreamEvent, Error> {
        await cancelActiveGeneration()

        let generationID = UUID()
        let (stream, continuation) = AsyncThrowingStream.makeStream(
            of: LLMStreamEvent.self,
            throwing: Error.self
        )

        let task = Task { [weak self] in
            guard let self else {
                continuation.finish()
                return
            }
            await self.runCompletion(
                generationID: generationID,
                request: request,
                continuation: continuation
            )
        }

        activeGenerationID = generationID
        activeGenerationTask = task

        continuation.onTermination = { [weak self] _ in
            task.cancel()
            Task {
                await self?.cancelGeneration(id: generationID)
            }
        }

        return stream
    }

    public func cancelActiveGeneration() async {
        let runToCancel = activeRun
        activeRun = nil
        activeGenerationID = nil
        activeGenerationTask?.cancel()
        activeGenerationTask = nil

        if let runToCancel {
            _ = try? await runToCancel.cancel(clearCache: false)
        }
    }

    private func cancelGeneration(id: UUID) async {
        guard activeGenerationID == id else { return }
        await cancelActiveGeneration()
    }

    public func clearKVCache(conversationID: UUID) async {
        guard await runtimeActor.isRunning() else { return }
        try? await runtimeActor.deleteCache(
            .kvEntry(key: conversationID.uuidString, modelId: loadedRuntimeModelID)
        )
    }

    public func clearAllAutoKVCaches() async {
        if await runtimeActor.isRunning() {
            try? await runtimeActor.deleteCache(.auto)
        }
        // Also reclaim any stale disk checkpoints stored under checkpointDirectory.
        let dir = runtimeActor.checkpointDirectory
        if let files = try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil) {
            for file in files {
                try? FileManager.default.removeItem(at: file)
            }
        }
    }

    // MARK: - Streaming Execution

    private func runCompletion(
        generationID: UUID,
        request: LLMGenerationRequest,
        continuation: AsyncThrowingStream<LLMStreamEvent, Error>.Continuation
    ) async {
        defer {
            if activeGenerationID == generationID {
                activeGenerationID = nil
                activeGenerationTask = nil
            }
        }
        do {
            // Ensure requested chat model is loaded (auto-loading with default policy if needed).
            if loadedRuntimeModelID == nil || loadedCatalogModelID != request.modelID {
                guard let descriptor = ModelCatalog.model(id: request.modelID) else {
                    throw SalkRuntimeError.modelNotInstalled(modelID: request.modelID)
                }
                _ = try await loadChatModel(
                    descriptor,
                    contextSize: request.contextSize,
                    kvPolicy: currentKVPolicy
                )
            }

            guard let runtimeModelID = loadedRuntimeModelID else {
                throw SalkRuntimeError.modelNotInstalled(modelID: request.modelID)
            }

            let client = try await runtimeActor.ensureClient()
            let history = Self.buildQvacHistory(messages: request.messages, systemPrompt: request.systemPrompt)

            let effectiveReasoningBudget = request.captureThinking ? request.reasoningBudget : 0
            let effectivePredict: Int
            if request.maxTokens > 0 {
                // Ensure thinking tokens never starve the final answer when captureThinking is enabled.
                let thinkingRoom = request.captureThinking ? max(0, request.reasoningBudget ?? 0) : 0
                effectivePredict = request.maxTokens + thinkingRoom
            } else {
                effectivePredict = -1
            }

            let generationOptions = QvacGenerationOptions(
                temperature: request.temperature,
                topP: request.topP,
                predict: effectivePredict,
                reasoningBudget: effectiveReasoningBudget
            )

            let options = QvacCompletionOptions(
                generation: generationOptions,
                stream: true,
                kvCache: .key(request.conversationID.uuidString),
                captureThinking: request.captureThinking,
                requestId: qvacRequestId()
            )

            let tools = Self.buildTools(request: request, continuation: continuation)
            let run: QvacCompletionRun
            if tools.isEmpty {
                run = try client.completion.run(
                    modelId: runtimeModelID,
                    history: history,
                    options: options
                )
            } else {
                run = try client.completion.orchestrate(
                    modelId: runtimeModelID,
                    history: history,
                    tools: tools,
                    maxToolTurns: 4,
                    options: options
                )
            }
            activeRun = run
            defer {
                if activeRun?.requestId == run.requestId {
                    activeRun = nil
                }
            }

            let startTime = Date()
            var firstTokenTime: Date?
            var latestQvacStats: QvacCompletionStats?
            var emittedThinking = false
            var emittedContent = false

            for try await event in run.events {
                if Task.isCancelled {
                    _ = try? await run.cancel(clearCache: false)
                    continuation.finish()
                    return
                }

                switch event {
                case .thinkingDelta(_, let delta):
                    if !delta.isEmpty {
                        if firstTokenTime == nil { firstTokenTime = Date() }
                        emittedThinking = true
                        continuation.yield(.thinkingDelta(delta))
                    }
                case .contentDelta(_, let delta):
                    if !delta.isEmpty {
                        if firstTokenTime == nil { firstTokenTime = Date() }
                        emittedContent = true
                        continuation.yield(.textDelta(delta))
                    }
                case .stats(_, let stats):
                    latestQvacStats = stats
                case .done(_, let stopReason, let error, _):
                    if let error {
                        throw SalkRuntimeError.inferenceFailed(reason: error)
                    }
                    if stopReason == "cancelled" {
                        continuation.finish()
                        return
                    }
                case .rawDelta, .toolCall, .toolError, .unknown:
                    break
                }
            }

            let finalResult: QvacCompletionFinal
            do {
                finalResult = try await run.final
            } catch is QvacCompletionCancelledError {
                continuation.finish()
                return
            }

            if !emittedThinking, let thinking = finalResult.thinking, !thinking.isEmpty {
                continuation.yield(.thinkingDelta(thinking))
            }
            if !emittedContent, !finalResult.text.isEmpty {
                continuation.yield(.textDelta(finalResult.text))
            }

            let endTime = Date()
            let totalDurationMs = max(1.0, endTime.timeIntervalSince(startTime) * 1000.0)
            let measuredTTFTMs = firstTokenTime.map { $0.timeIntervalSince(startTime) * 1000.0 } ?? totalDurationMs

            let statsSource = finalResult.stats ?? latestQvacStats
            let deviceLabel = Self.normalizeBackendDevice(statsSource?.backendDevice) ?? currentBackendDevice
            currentBackendDevice = deviceLabel

            let promptTokens = Int((statsSource?.promptTokens ?? 0).rounded())
            let completionTokens = Int((statsSource?.generatedTokens ?? statsSource?.emittedTokens ?? 0).rounded())
            let cachedTokens = Int((statsSource?.cacheTokens ?? 0).rounded())
            let tokensPerSecond: Double
            if let reportedTps = statsSource?.tokensPerSecond, reportedTps > 0 {
                tokensPerSecond = reportedTps
            } else if completionTokens > 0 {
                tokensPerSecond = Double(completionTokens) / max(0.001, totalDurationMs / 1000.0)
            } else {
                tokensPerSecond = 0
            }

            let ttftMs: Double
            if let reportedTTFT = statsSource?.timeToFirstToken, reportedTTFT > 0 {
                // Normalize if runtime reports TTFT in seconds vs milliseconds.
                ttftMs = reportedTTFT < 30.0 && measuredTTFTMs > 50.0 ? reportedTTFT * 1000.0 : reportedTTFT
            } else {
                ttftMs = measuredTTFTMs
            }

            let promptEvalTps: Double
            if promptTokens > 0, ttftMs > 0 {
                promptEvalTps = Double(promptTokens) / (ttftMs / 1000.0)
            } else {
                promptEvalTps = 0
            }

            let generationStats = GenerationStats(
                promptTokens: promptTokens,
                completionTokens: completionTokens,
                cachedTokens: cachedTokens,
                tokensPerSecond: tokensPerSecond,
                promptEvalTokensPerSecond: promptEvalTps,
                timeToFirstTokenMs: ttftMs,
                totalDurationMs: totalDurationMs,
                backendDevice: deviceLabel,
                activeKVFormat: currentKVFormat
            )
            lastStats = generationStats
            await runtimeActor.recordError(nil)

            continuation.yield(.completed(generationStats))
            continuation.finish()
        } catch is CancellationError {
            continuation.finish()
        } catch is QvacCompletionCancelledError {
            continuation.finish()
        } catch {
            var mapped = QvacErrorMapper.map(error, context: .inference)
            if case .contextOverflow(let used, let maxCtx) = mapped, maxCtx == 0 {
                let estimatedUsed = used > 0
                    ? used
                    : MemoryBudgetGuard.estimateTokens(for: request.messages, systemPrompt: request.systemPrompt)
                mapped = .contextOverflow(usedTokens: estimatedUsed, maxTokens: currentContextSize)
            }
            if case .cancelled = mapped {
                continuation.finish()
            } else {
                await runtimeActor.recordError(mapped.localizedDescription)
                continuation.finish(throwing: mapped)
            }
        }
    }

    // MARK: - Tool Orchestration Builders

    private static func buildTools(
        request: LLMGenerationRequest,
        continuation: AsyncThrowingStream<LLMStreamEvent, Error>.Continuation
    ) -> [QvacTool] {
        var tools: [QvacTool] = []

        if request.enableWebSearch, let handler = request.webSearchHandler {
            tools.append(
                QvacTool(
                    name: "web_search",
                    description: "Search the live internet for current real-time facts, news, weather, or recent events.",
                    parameters: [
                        "query": QvacToolParameter(.string, description: "Focused web search query")
                    ],
                    required: ["query"],
                    handler: { args in
                        let query = args["query"]?.stringValue?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                        guard !query.isEmpty else {
                            return .object(["status": .string("error"), "error": .string("Search query must not be empty.")])
                        }
                        continuation.yield(.toolStatus("Searching the web…"))
                        let outcome = await handler(query)
                        continuation.yield(.toolStatus(nil))
                        return encodeWebSearchOutcome(query: query, outcome: outcome)
                    }
                )
            )
        }

        if request.enableUserMemory, let handler = request.saveMemoryHandler {
            tools.append(
                QvacTool(
                    name: "remember_fact",
                    description: "Save a durable personal fact, preference, or ongoing project strictly on this device.",
                    parameters: [
                        "section": QvacToolParameter(.string, description: "Short section title such as Profile, Preferences, Work, Projects, Interests, Goals"),
                        "fact": QvacToolParameter(.string, description: "Concise durable fact to remember"),
                    ],
                    required: ["section", "fact"],
                    handler: { args in
                        let section = args["section"]?.stringValue?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "General"
                        let fact = args["fact"]?.stringValue?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                        guard !fact.isEmpty else {
                            return .object(["status": .string("error"), "error": .string("Fact must not be empty.")])
                        }
                        continuation.yield(.toolStatus("Saving to memory…"))
                        let outcome = await handler(section.isEmpty ? "General" : section, fact)
                        continuation.yield(.toolStatus(nil))
                        return encodeSaveMemoryOutcome(outcome)
                    }
                )
            )
        }

        if request.enableKnowledgeSearch, let handler = request.knowledgeSearchHandler {
            tools.append(
                QvacTool(
                    name: "search_knowledge",
                    description: "Search the user's active offline Knowledge Packs (PDFs, manuals, guides) on this iPhone.",
                    parameters: [
                        "query": QvacToolParameter(.string, description: "Focused search keywords"),
                        "pack": QvacToolParameter(.string, description: "Optional Knowledge Pack title filter"),
                    ],
                    required: ["query"],
                    handler: { args in
                        let query = args["query"]?.stringValue?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                        let pack = args["pack"]?.stringValue?.trimmingCharacters(in: .whitespacesAndNewlines)
                        guard !query.isEmpty else {
                            return .object(["status": .string("error"), "error": .string("Query must not be empty.")])
                        }
                        continuation.yield(.toolStatus("Searching knowledge packs…"))
                        let outcome = await handler(query, pack?.isEmpty == true ? nil : pack)
                        continuation.yield(.toolStatus(nil))
                        return encodeKnowledgeOutcome(query: query, outcome: outcome)
                    }
                )
            )
        }

        return tools
    }

    private static func encodeWebSearchOutcome(query: String, outcome: WebSearchToolOutcome) -> JSONValue {
        switch outcome {
        case .results(let response):
            let items: [JSONValue] = response.results.map { item in
                .object([
                    "title": .string(item.title),
                    "url": .string(item.url),
                    "snippet": .string(item.snippet),
                ])
            }
            return .object([
                "status": .string("ok"),
                "query": .string(query),
                "results": .array(items),
                "instruction": .string("Synthesize a clear, direct, accurate answer grounded in these results."),
            ])
        case .denied:
            return .object(["status": .string("denied"), "message": .string("The user declined live web search. Answer offline or state clearly that live data is unavailable.")])
        case .offline:
            return .object(["status": .string("offline"), "message": .string("This iPhone is offline. State clearly that live internet data is unavailable.")])
        case .error(let msg):
            return .object(["status": .string("error"), "message": .string(msg)])
        }
    }

    private static func encodeSaveMemoryOutcome(_ outcome: SaveMemoryToolOutcome) -> JSONValue {
        switch outcome {
        case .saved(let section, let fact):
            return .object(["status": .string("saved"), "section": .string(section), "fact": .string(fact)])
        case .duplicate(let section, let fact):
            return .object(["status": .string("already_saved"), "section": .string(section), "fact": .string(fact)])
        case .disabled:
            return .object(["status": .string("disabled"), "message": .string("Personal memory is turned off.")])
        case .error(let msg):
            return .object(["status": .string("error"), "message": .string(msg)])
        }
    }

    private static func encodeKnowledgeOutcome(query: String, outcome: KnowledgeToolOutcome) -> JSONValue {
        switch outcome {
        case .results(let response):
            let hits: [JSONValue] = response.hits.map { hit in
                var obj: [String: JSONValue] = [
                    "pack": .string(hit.packTitle),
                    "section": .string(hit.sectionTitle),
                    "excerpt": .string(hit.excerpt),
                ]
                if let page = hit.pageNumber {
                    obj["page"] = .number(Double(page))
                }
                return .object(obj)
            }
            return .object([
                "status": .string(hits.isEmpty ? "no_matches" : "ok"),
                "query": .string(query),
                "results": .array(hits),
                "instruction": .string("Cite matching passages inline as [Pack · Section]. Add appropriate safety caution on medical or foraging topics."),
            ])
        case .noPacksEnabled:
            return .object(["status": .string("no_packs_enabled"), "message": .string("No offline Knowledge Packs are currently enabled.")])
        case .error(let msg):
            return .object(["status": .string("error"), "message": .string(msg)])
        }
    }

    // MARK: - Conversion Helpers

    private static func buildQvacHistory(messages: [ChatTurn], systemPrompt: String) -> [QvacMessage] {
        var result: [QvacMessage] = []
        let trimmedSystem = systemPrompt.trimmingCharacters(in: .whitespacesAndNewlines)
        let hasLeadingSystem = messages.first?.role == .system
        if !trimmedSystem.isEmpty, !hasLeadingSystem {
            result.append(.system(trimmedSystem))
        }

        for turn in messages {
            switch turn.role {
            case .system:
                result.append(.system(turn.content))
            case .user:
                result.append(.user(turn.content))
            case .assistant:
                result.append(.assistant(turn.content, reasoning: turn.thinkingContent))
            }
        }
        return result
    }

    private static func buildCalcTokensHistory(
        messages: [ChatTurn],
        systemPrompt: String
    ) -> [CalcTokensHistoryMessage] {
        var result: [CalcTokensHistoryMessage] = []
        let trimmedSystem = systemPrompt.trimmingCharacters(in: .whitespacesAndNewlines)
        let hasLeadingSystem = messages.first?.role == .system
        if !trimmedSystem.isEmpty, !hasLeadingSystem {
            result.append(CalcTokensHistoryMessage(role: "system", content: .variant1(trimmedSystem)))
        }

        for turn in messages {
            result.append(
                CalcTokensHistoryMessage(
                    role: turn.role.rawValue,
                    content: .variant1(turn.content),
                    reasoning: turn.role == .assistant ? turn.thinkingContent : nil
                )
            )
        }
        return result
    }

    private static func normalizeBackendDevice(_ raw: String?) -> String? {
        guard let raw, !raw.isEmpty else { return nil }
        switch raw.lowercased() {
        case "gpu", "metal":
            return "Metal (GPU)"
        case "cpu":
            return "CPU"
        case "ane", "coreml":
            return "Core ML (ANE)"
        default:
            return raw
        }
    }
}
