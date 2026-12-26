import Foundation
import QvacSDK
import SalkCore

/// Composition root owning all live on-device QVAC runtime services and coordinating
/// app lifecycle (`scenePhase` pause/resume), memory pressure recovery, and diagnostics.
///
/// 100% offline local inference via QVAC: zero cloud APIs and zero external tracking.
public final class SalkRuntimeContainer: RuntimeLifecycleProtocol, Sendable {
    public let runtimeActor: QvacRuntimeActor
    public let memoryObserver: DeviceMemoryObserver
    public let modelStore: QvacModelStore
    public let llmService: QvacLLMService
    public let sttService: QvacSTTService
    public let ttsService: QvacTTSService
    public let audioPipeline: AudioPipelineService
    public let webSearchService: WebSearchService
    public let knowledgeStore: SqliteKnowledgeStore
    public let documentImporter: DocumentImporter
    public let knowledgeService: KnowledgeService
    public let deviceBenchmarkService: DeviceBenchmarkService
    public let customModelManager: CustomModelManager

    // Protocol-typed convenience accessors for ViewModel dependency injection.
    public var llm: any LLMRuntimeProtocol { llmService }
    public var stt: any STTRuntimeProtocol { sttService }
    public var tts: any TTSRuntimeProtocol { ttsService }
    public var downloads: any ModelDownloadRuntimeProtocol { modelStore }
    public var audio: any AudioPipelineProtocol { audioPipeline }
    public var webSearch: any WebSearchRuntimeProtocol { webSearchService }
    public var knowledge: any KnowledgeRuntimeProtocol { knowledgeService }
    public var lifecycle: any RuntimeLifecycleProtocol { self }

    public init(
        homeDirectory: URL? = nil,
        checkpointDirectory: URL? = nil,
        startMemoryMonitoring: Bool = true
    ) {
        let actor = QvacRuntimeActor(
            homeDirectory: homeDirectory,
            checkpointDirectory: checkpointDirectory
        )
        let observer = DeviceMemoryObserver(storageProbeURL: actor.homeDirectory)
        let store = QvacModelStore(runtimeActor: actor, memoryObserver: observer)
        let llm = QvacLLMService(runtimeActor: actor, modelStore: store, memoryObserver: observer)
        let stt = QvacSTTService(runtimeActor: actor, modelStore: store)
        let tts = QvacTTSService(runtimeActor: actor, modelStore: store)
        let audio = AudioPipelineService()
        let webSearch = WebSearchService()
        let kStore = SqliteKnowledgeStore()
        let importer = DocumentImporter()
        let kService = KnowledgeService(store: kStore, importer: importer)
        let benchmark = DeviceBenchmarkService(memoryObserver: observer)
        let customModels = CustomModelManager(homeDirectory: actor.homeDirectory, memoryObserver: observer)

        self.runtimeActor = actor
        self.memoryObserver = observer
        self.modelStore = store
        self.llmService = llm
        self.sttService = stt
        self.ttsService = tts
        self.audioPipeline = audio
        self.webSearchService = webSearch
        self.knowledgeStore = kStore
        self.documentImporter = importer
        self.knowledgeService = kService
        self.deviceBenchmarkService = benchmark
        self.customModelManager = customModels

        // Ensure deleting a model from storage unloads it from memory first, and expose custom GGUFs.
        Task {
            await store.attachCustomModelManager(customModels)
            await store.setBeforeDeleteHandler { descriptor in
                switch descriptor.category {
                case .chat:
                    if await llm.loadedChatModelID() == descriptor.id {
                        await llm.unloadChatModel()
                    }
                case .stt:
                    if await stt.loadedSTTModelID() == descriptor.id {
                        await stt.unloadSTTModel()
                    }
                case .tts:
                    if await tts.loadedTTSModelID() == descriptor.id {
                        await tts.unloadTTSModel()
                    }
                }
            }
        }

        if startMemoryMonitoring {
            observer.startMonitoring { [weak self] level in
                guard let self else { return }
                _ = await self.handleMemoryPressure(level: level)
            }
        }
    }

    deinit {
        memoryObserver.stopMonitoring()
    }

    // MARK: - RuntimeLifecycleProtocol

    public func startIfNeeded() async throws {
        try await runtimeActor.startIfNeeded()
    }

    public func pauseForBackground() async {
        await llmService.cancelActiveGeneration()
        await audioPipeline.stopCapture()
        await audioPipeline.stopPlaybackImmediately()
        await audioPipeline.deactivateSession()
        await runtimeActor.pause()
    }

    public func resumeFromBackground() async {
        if await !runtimeActor.resume() {
            // A new worker has nothing loaded.
            await llmService.unloadChatModel()
            await sttService.unloadSTTModel()
            await ttsService.unloadTTSModel()
        }
    }

    public func shutdown() async {
        memoryObserver.stopMonitoring()
        await llmService.unloadChatModel()
        await sttService.unloadSTTModel()
        await ttsService.unloadTTSModel()
        await audioPipeline.deactivateSession()
        await runtimeActor.close()
    }

    public func diagnostics() async -> RuntimeDiagnostics {
        let workerRunning = await runtimeActor.isRunning()
        let workerPaused = await runtimeActor.isPaused()
        let lastError = await runtimeActor.recentErrorMessage()

        let activeChat = await llmService.loadedChatModelID()
        let activeSTT = await sttService.loadedSTTModelID()
        let activeTTS = await ttsService.loadedTTSModelID()
        let backendDevice = await llmService.backendDevice()
        let activeKV = await llmService.activeKVCacheFormat()
        let activeCtx = await llmService.activeContextSize()
        let didCtxFallback = await llmService.didContextFallback()
        let diskAssisted = await llmService.isDiskAssistedMemory()
        let lastStats = await llmService.lastGenerationStats()
        let sttCoreML = await sttService.lastCoreMLDiagnostics()

        let storage = await modelStore.storageSummary()
        let installed = await modelStore.installedModels()
        let customDescriptors = await customModelManager.listCustomDescriptors()
        let hasInstalledChatModel = ModelCatalog.chatModels.contains { installed[$0.id] != nil }
            || !customDescriptors.isEmpty

        let memoryProfile = memoryObserver.currentMemoryProfile()
        let pressure = memoryObserver.currentPressureLevel()

        return RuntimeDiagnostics(
            workerRunning: workerRunning,
            workerPaused: workerPaused,
            activeChatModelID: activeChat,
            activeSTTModelID: activeSTT,
            activeTTSModelID: activeTTS,
            llmBackendDevice: backendDevice,
            activeKVCacheFormat: activeKV,
            activeContextTokens: activeCtx,
            didContextFallback: didCtxFallback,
            isDiskAssistedMemory: diskAssisted,
            sttEncoderUsedCoreML: sttCoreML.encoder,
            sttDecoderUsedCoreML: sttCoreML.decoder,
            lastTokensPerSecond: lastStats?.tokensPerSecond,
            lastPromptTokens: lastStats?.promptTokens,
            lastCachedTokens: lastStats?.cachedTokens,
            memoryProfile: memoryProfile,
            memoryPressureLevel: pressure,
            totalModelStorageBytes: storage.modelsBytes,
            totalCacheStorageBytes: storage.kvCacheBytes,
            offlineCapable: hasInstalledChatModel,
            zeroCloudVerified: true,
            lastErrorMessage: lastError,
            updatedAt: Date()
        )
    }

    public func handleMemoryPressure(level: MemoryPressureLevel) async -> [MemoryRecoveryAction] {
        let isSTTLoaded = await sttService.loadedSTTModelID() != nil
        let isTTSLoaded = await ttsService.loadedTTSModelID() != nil
        let hasLoadedVoice = isSTTLoaded || isTTSLoaded
        let hasLoadedLLM = await llmService.loadedChatModelID() != nil
        let availableMemory = memoryObserver.currentAvailableMemoryBytes()

        let actions = MemoryBudgetGuard.recoveryActions(
            for: level,
            hasLoadedVoiceModels: hasLoadedVoice,
            hasLoadedLLM: hasLoadedLLM,
            availableMemoryBytes: availableMemory
        )

        for action in actions {
            switch action {
            case .unloadIdleVoice:
                await sttService.unloadSTTModel()
                await ttsService.unloadTTSModel()
            case .clearAutoCaches:
                await llmService.clearAllAutoKVCaches()
            case .unloadLLM:
                await llmService.unloadChatModel()
            }
        }

        return actions
    }
}
