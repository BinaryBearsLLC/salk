import Foundation
import Network
import Observation
import SalkCore
import SwiftData
import SwiftUI
import UIKit

/// Progress state for customizable startup preloading of on-device services.
public struct StartupPreloadState: Sendable, Hashable {
    public var isRunning: Bool = false
    public var isOverlayDismissed: Bool = false
    public var currentStepLabel: String = ""
    public var completedSteps: Int = 0
    public var totalSteps: Int = 0

    public init(
        isRunning: Bool = false,
        isOverlayDismissed: Bool = false,
        currentStepLabel: String = "",
        completedSteps: Int = 0,
        totalSteps: Int = 0
    ) {
        self.isRunning = isRunning
        self.isOverlayDismissed = isOverlayDismissed
        self.currentStepLabel = currentStepLabel
        self.completedSteps = completedSteps
        self.totalSteps = totalSteps
    }

    public var progress: Double {
        totalSteps <= 0 ? 1.0 : min(1.0, max(0.0, Double(completedSteps) / Double(totalSteps)))
    }

    public var showSplashOverlay: Bool {
        isRunning && !isOverlayDismissed
    }
}

/// Top-level main-actor application coordinator wiring SalkCore runtime protocols,
/// local SwiftData persistence, memory pressure recovery, offline reachability monitoring,
/// onboarding, and SwiftUI `scenePhase` pause/resume.
@MainActor
@Observable
public final class AppViewModel {

    // MARK: - Child ViewModels

    public let chatViewModel: ChatViewModel
    public let modelManagerViewModel: ModelManagerViewModel
    public let voiceLoopViewModel: VoiceLoopViewModel
    public let evalController: SalkEvalController

    // MARK: - Observable State

    public var preferences: AppPreferences {
        didSet {
            guard preferences != oldValue else { return }
            preferencesStore.save(preferences)
            modelManagerViewModel.syncSelectedModels(
                chatID: preferences.selectedChatModelID,
                sttID: preferences.selectedSTTModelID,
                ttsID: preferences.selectedTTSModelID
            )
            let backendChanged = preferences.hardwareBackendMode != oldValue.hardwareBackendMode
            let needsReload = preferences.contextWindow != oldValue.contextWindow
                || preferences.contextWindowAuto != oldValue.contextWindowAuto
                || preferences.diskAssistedContext != oldValue.diskAssistedContext
                || backendChanged
                || preferences.kvCacheMode != oldValue.kvCacheMode
            Task {
                if backendChanged {
                    await llmRuntime.setHardwareBackendMode(preferences.hardwareBackendMode)
                }
                if needsReload, await llmRuntime.loadedChatModelID() != nil {
                    // The model starts again with the new settings at the next message.
                    await chatViewModel.cancelGeneration()
                    await llmRuntime.unloadChatModel()
                    await refreshDiagnostics()
                }
                await chatViewModel.refreshContextBudget()
            }
        }
    }

    public private(set) var diagnostics: RuntimeDiagnostics
    public private(set) var memorySections: [UserMemorySection] = []
    public private(set) var knowledgePacks: [KnowledgePack] = []
    public private(set) var isImportingKnowledgePack: Bool = false
    public private(set) var knowledgeImportError: String?
    public private(set) var deviceBenchmark: DeviceBenchmarkResult?
    public private(set) var isRunningDeviceCheck: Bool = false
    public private(set) var startupPreload = StartupPreloadState()
    public private(set) var loadingPreviewVoice: SupertonicVoice?
    public private(set) var playingPreviewVoice: SupertonicVoice?

    // Experimental Custom GGUF Models
    public private(set) var customChatModels: [ModelDescriptor] = []
    public private(set) var customModelPrecheck: CustomModelPrecheckResult?
    public private(set) var isCheckingCustomModel: Bool = false
    public private(set) var isDownloadingCustomModel: Bool = false
    public private(set) var customModelDownloadProgress: Double = 0.0
    public private(set) var customModelDownloadBytes: Int64 = 0
    public private(set) var customModelDownloadTotalBytes: Int64 = 0
    public private(set) var customModelError: String?

    public private(set) var isOffline: Bool = false
    public private(set) var memoryWarningBanner: String?
    public private(set) var isBootstrapped: Bool = false

    // Presentation State
    public var showOnboarding: Bool
    public var isFeatureTourPresented: Bool = false
    public var isSidebarPresented: Bool = false
    public var isVoiceSheetPresented: Bool = false
    public var isModelManagerPresented: Bool = false
    public var isSettingsPresented: Bool = false

    public var availableChatModels: [ModelDescriptor] {
        ModelCatalog.chatModels + customChatModels
    }

    public var resolvedChatModel: ModelDescriptor {
        if let custom = customChatModels.first(where: { $0.id == preferences.selectedChatModelID }) {
            return custom
        }
        return preferences.resolvedChatModel
    }

    public var starterPrompts: [StarterPrompt] {
        SalkSharedAdapter.starterPrompts()
    }

    public func rotatedStarterPrompts(count: Int = 4) -> [StarterPrompt] {
        StarterPromptsCatalog.sample(from: starterPrompts, count: count)
    }

    // MARK: - Dependencies

    public let conversationStore: LocalConversationStore
    private let preferencesStore: SalkPreferencesStore
    private let llmRuntime: any LLMRuntimeProtocol
    private let sttRuntime: any STTRuntimeProtocol
    private let ttsRuntime: any TTSRuntimeProtocol
    private let downloadRuntime: any ModelDownloadRuntimeProtocol
    private let audioPipeline: any AudioPipelineProtocol
    private let lifecycleRuntime: any RuntimeLifecycleProtocol
    private let webSearchRuntime: (any WebSearchRuntimeProtocol)?
    private let knowledgeRuntime: (any KnowledgeRuntimeProtocol)?
    private let knowledgeFileImporter: (@Sendable (URL) async throws -> KnowledgePack)?
    private let knowledgeShareExporter: (@Sendable (String) async throws -> URL)?
    private let deviceBenchmarkRunner: (@Sendable () async -> DeviceBenchmarkResult)?
    private let customModelManager: CustomModelManager?

    private let observerHolder = SystemObserverHolder()
    private var startupPreloadTask: Task<Void, Never>?
    private var voicePreviewTask: Task<Void, Never>?
    private var customModelDownloadTask: Task<Void, Never>?

    // MARK: - Initializers

    private var latestPhase: ScenePhase?
    private var phaseChange: Task<Void, Never>?

    public init(
        llmRuntime: any LLMRuntimeProtocol,
        sttRuntime: any STTRuntimeProtocol,
        ttsRuntime: any TTSRuntimeProtocol,
        downloadRuntime: any ModelDownloadRuntimeProtocol,
        audioPipeline: any AudioPipelineProtocol,
        lifecycleRuntime: any RuntimeLifecycleProtocol,
        webSearchRuntime: (any WebSearchRuntimeProtocol)? = nil,
        knowledgeRuntime: (any KnowledgeRuntimeProtocol)? = nil,
        knowledgeFileImporter: (@Sendable (URL) async throws -> KnowledgePack)? = nil,
        knowledgeShareExporter: (@Sendable (String) async throws -> URL)? = nil,
        deviceBenchmarkRunner: (@Sendable () async -> DeviceBenchmarkResult)? = nil,
        customModelManager: CustomModelManager? = nil,
        modelContainer: ModelContainer,
        preferencesStore: SalkPreferencesStore = SalkPreferencesStore(),
        startSystemObservers: Bool = true
    ) {
        self.llmRuntime = llmRuntime
        self.sttRuntime = sttRuntime
        self.ttsRuntime = ttsRuntime
        self.downloadRuntime = downloadRuntime
        self.audioPipeline = audioPipeline
        self.lifecycleRuntime = lifecycleRuntime
        self.webSearchRuntime = webSearchRuntime
        self.knowledgeRuntime = knowledgeRuntime
        self.knowledgeFileImporter = knowledgeFileImporter
        self.knowledgeShareExporter = knowledgeShareExporter
        self.deviceBenchmarkRunner = deviceBenchmarkRunner
        self.customModelManager = customModelManager
        self.conversationStore = LocalConversationStore(container: modelContainer)
        self.preferencesStore = preferencesStore

        let loadedPrefs = preferencesStore.load()
        self.preferences = loadedPrefs
        self.showOnboarding = !loadedPrefs.hasCompletedOnboarding
        self.memorySections = UserMemoryFormatter.groupBySection((try? self.conversationStore.fetchMemoryItems()) ?? [])

        let physicalRAM = ProcessInfo.processInfo.physicalMemory
        let initialProfile = MemoryBudgetGuard.evaluateDeviceMemory(
            physicalMemoryBytes: physicalRAM,
            availableMemoryBytes: physicalRAM / 2,
            freeDiskSpaceBytes: 0
        )
        self.diagnostics = RuntimeDiagnostics(memoryProfile: initialProfile)

        // Bridge closures use boxed reference set right after super/self init.
        let coordinatorBox = WeakAppViewModelBox()

        let chatVM = ChatViewModel(
            llmRuntime: llmRuntime,
            ttsRuntime: ttsRuntime,
            downloadRuntime: downloadRuntime,
            audioPipeline: audioPipeline,
            store: conversationStore,
            preferencesProvider: { coordinatorBox.value?.preferences ?? loadedPrefs },
            resolvedChatModelProvider: { coordinatorBox.value?.resolvedChatModel ?? loadedPrefs.resolvedChatModel },
            resolvedContextTokensProvider: {
                coordinatorBox.value?.resolvedContextWindowPreset().tokenCount ?? loadedPrefs.contextWindow.tokenCount
            },
            webSearchRuntime: webSearchRuntime,
            knowledgeRuntime: knowledgeRuntime,
            isOfflineProvider: { coordinatorBox.value?.isOffline ?? false },
            onWebSearchModeChanged: { mode in
                coordinatorBox.value?.preferences.webSearchMode = mode
            },
            onMemoryChanged: {
                coordinatorBox.value?.refreshMemory()
            },
            onStatsUpdated: {
                await coordinatorBox.value?.refreshDiagnostics()
            }
        )

        let modelVM = ModelManagerViewModel(
            downloadRuntime: downloadRuntime,
            llmRuntime: llmRuntime,
            sttRuntime: sttRuntime,
            ttsRuntime: ttsRuntime,
            initialChatModelID: loadedPrefs.selectedChatModelID,
            initialSTTModelID: loadedPrefs.selectedSTTModelID,
            initialTTSModelID: loadedPrefs.selectedTTSModelID,
            initialPendingDownloadIDs: loadedPrefs.pendingDownloadIDs,
            onSelectionChanged: { category, descriptor in
                guard let appVM = coordinatorBox.value else { return }
                switch category {
                case .chat:
                    appVM.preferences.selectedChatModelID = descriptor.id
                case .stt:
                    appVM.preferences.selectedSTTModelID = descriptor.id
                case .tts:
                    appVM.preferences.selectedTTSModelID = descriptor.id
                }
            },
            onModelsChanged: {
                await coordinatorBox.value?.refreshDiagnostics()
            },
            onPendingDownloadsChanged: { ids in
                coordinatorBox.value?.preferences.pendingDownloadIDs = ids
            },
            onWillDelete: { model in
                await coordinatorBox.value?.stopUsing(model)
            }
        )

        let voiceVM = VoiceLoopViewModel(
            llmRuntime: llmRuntime,
            sttRuntime: sttRuntime,
            ttsRuntime: ttsRuntime,
            downloadRuntime: downloadRuntime,
            audioPipeline: audioPipeline,
            preferencesProvider: { coordinatorBox.value?.preferences ?? loadedPrefs },
            resolvedContextTokensProvider: {
                coordinatorBox.value?.resolvedContextWindowPreset().tokenCount ?? loadedPrefs.contextWindow.tokenCount
            },
            conversationContextProvider: {
                await coordinatorBox.value?.chatViewModel.prepareVoiceTurn()
                    ?? VoiceConversationContext(conversationID: UUID(), history: [])
            },
            onVoiceTurnCompleted: { userText, assistantText, thinking, stats in
                coordinatorBox.value?.chatViewModel.recordVoiceTurn(
                    userTranscript: userText,
                    assistantReply: assistantText,
                    thinkingText: thinking,
                    stats: stats
                )
            },
            onDictationCompleted: { transcript in
                guard let appVM = coordinatorBox.value else { return }
                if appVM.chatViewModel.draftText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    appVM.chatViewModel.draftText = transcript
                } else {
                    appVM.chatViewModel.draftText += " " + transcript
                }
            },
            onDiagnosticsChanged: {
                await coordinatorBox.value?.refreshDiagnostics()
            }
        )

        let evalCtrl = SalkEvalController(
            llmRuntime: llmRuntime,
            downloadRuntime: downloadRuntime,
            preferencesProvider: { coordinatorBox.value?.preferences ?? loadedPrefs },
            resolvedContextTokensProvider: {
                coordinatorBox.value?.resolvedContextWindowPreset().tokenCount ?? loadedPrefs.contextWindow.tokenCount
            },
            onBeforeEval: {
                await coordinatorBox.value?.chatViewModel.cancelGeneration()
            },
            onAfterEval: {
                await coordinatorBox.value?.refreshDiagnostics()
            }
        )

        self.chatViewModel = chatVM
        self.modelManagerViewModel = modelVM
        self.voiceLoopViewModel = voiceVM
        self.evalController = evalCtrl

        coordinatorBox.value = self

        Task {
            await llmRuntime.setHardwareBackendMode(loadedPrefs.hardwareBackendMode)
        }

        if startSystemObservers {
            configureNetworkMonitor()
            configureMemoryWarningObserver()
        }
    }

    /// Convenience initializer for unified runtime conformers (e.g. `MockSalkRuntime` in previews & unit tests).
    public convenience init<R>(
        runtime: R,
        modelContainer: ModelContainer,
        preferencesStore: SalkPreferencesStore = SalkPreferencesStore(),
        startSystemObservers: Bool = false
    ) where R: LLMRuntimeProtocol
        & STTRuntimeProtocol
        & TTSRuntimeProtocol
        & ModelDownloadRuntimeProtocol
        & AudioPipelineProtocol
        & RuntimeLifecycleProtocol
    {
        self.init(
            llmRuntime: runtime,
            sttRuntime: runtime,
            ttsRuntime: runtime,
            downloadRuntime: runtime,
            audioPipeline: runtime,
            lifecycleRuntime: runtime,
            modelContainer: modelContainer,
            preferencesStore: preferencesStore,
            startSystemObservers: startSystemObservers
        )
    }

    // MARK: - App Lifecycle & Bootstrapping

    public func bootstrap() async {
        guard !isBootstrapped else { return }
        isBootstrapped = true

        do {
            try await lifecycleRuntime.startIfNeeded()
        } catch {
            // Keep UI responsive offline even if worklet startup defers.
        }

        await refreshCustomModels()
        await modelManagerViewModel.refresh()
        await refreshDiagnostics()
        await refreshKnowledgePacks()
        refreshMemory()

        // Apply sensible RAM-tailored defaults on first launch for constrained devices.
        if !preferences.hasCompletedOnboarding && diagnostics.memoryProfile.isBelowRecommendedRAM {
            preferences.selectedChatModelID = diagnostics.memoryProfile.recommendedChatModelID
            preferences.contextWindow = diagnostics.memoryProfile.recommendedMaxContext
        }

        // If user already has an installed chat model from an earlier session, let them skip onboarding smoothly.
        if modelManagerViewModel.hasInstalledChatModel && preferences.hasCompletedOnboarding {
            showOnboarding = false
            isFeatureTourPresented = !preferences.hasSeenFeatureTour
        }

        await chatViewModel.refreshContextBudget()
        await modelManagerViewModel.resumePendingDownloads()

        if !showOnboarding {
            launchStartupPreload()
        }
    }

    // MARK: - Context Window, Backend Routing, Voice & Tour Controls

    public func resolvedContextWindowPreset() -> ContextWindowPreset {
        let profile = diagnostics.memoryProfile
        if preferences.contextWindowAuto {
            return MemoryBudgetGuard.optimalContextWindow(
                physicalMemoryBytes: profile.physicalMemoryBytes,
                availableMemoryBytes: profile.availableMemoryBytes,
                model: resolvedChatModel,
                kvCacheMode: preferences.kvCacheMode,
                modelAlreadyLoaded: diagnostics.activeChatModelID != nullOrEmpty,
                allowDiskExtension: preferences.diskAssistedContext,
                freeDiskSpaceBytes: profile.freeDiskSpaceBytes
            )
        }
        return preferences.contextWindow.clamped(
            forPhysicalMemoryBytes: profile.physicalMemoryBytes,
            allowDiskExtension: preferences.diskAssistedContext,
            freeDiskSpaceBytes: profile.freeDiskSpaceBytes
        )
    }

    private var nullOrEmpty: String? { nil }

    public func setHardwareBackendMode(_ mode: HardwareBackendMode) {
        preferences.hardwareBackendMode = mode
    }

    public func setContextMemoryMode(_ mode: ContextMemoryMode) {
        preferences.contextMemoryMode = mode
    }

    public func setVoicePace(_ pace: VoicePacePreset) {
        preferences.voicePace = pace
        preferences.ttsSpeed = pace.speedMultiplier
    }

    public func setVoicePauseTolerance(_ tolerance: VoicePauseTolerance) {
        preferences.voicePauseTolerance = tolerance
    }

    public func openFeatureTour() {
        isFeatureTourPresented = true
    }

    public func completeFeatureTour() {
        preferences.hasSeenFeatureTour = true
        isFeatureTourPresented = false
    }

    // MARK: - On-Device Phone Check & Startup Preload

    public func runDeviceCheck() async {
        guard !isRunningDeviceCheck else { return }
        isRunningDeviceCheck = true
        defer { isRunningDeviceCheck = false }
        let result: DeviceBenchmarkResult
        if let runner = deviceBenchmarkRunner {
            result = await runner()
        } else {
            let profile = diagnostics.memoryProfile
            result = DeviceRecommender.evaluate(
                physicalMemoryBytes: profile.physicalMemoryBytes,
                freeDiskSpaceBytes: profile.freeDiskSpaceBytes,
                cpuCores: ProcessInfo.processInfo.processorCount,
                acceleratorClass: .fastGpu
            )
        }
        deviceBenchmark = result
        applyDeviceRecommendations(result)
    }

    /// Applies Phone Check calibrated budgets (`reasoningBudget` & `maxResponseTokens`) and
    /// RAM-safe voice preload defaults (`<= 8 GB` disables voice preload so LLM startup never
    /// competes with TTS/STT under Jetsam), unless the user explicitly customized budgets.
    public func applyDeviceRecommendations(
        _ result: DeviceBenchmarkResult,
        preferLongerChats: Bool = false,
        forceResetBudgets: Bool = false,
        applyPreloadDefaults: Bool = true
    ) {
        preferences.hasRunDeviceCheck = true
        if applyPreloadDefaults {
            preferences.preloadLLMOnLaunch = true
            preferences.preloadTTSOnLaunch = result.recommendedPreloadVoiceOnLaunch
            preferences.preloadSTTOnLaunch = result.recommendedPreloadVoiceOnLaunch
        }
        if preferLongerChats {
            preferences.diskAssistedContext = true
            preferences.contextWindowAuto = true
        }
        if forceResetBudgets || !preferences.hasUserCustomizedBudgets {
            preferences.reasoningBudget = result.recommendedReasoningBudget
            preferences.maxResponseTokens = result.recommendedMaxResponseTokens
            if forceResetBudgets {
                preferences.hasUserCustomizedBudgets = false
            }
        }
    }

    public func setCustomReasoningBudget(_ tokens: Int) {
        let clamped = min(4096, max(256, tokens))
        preferences.reasoningBudget = clamped
        preferences.hasUserCustomizedBudgets = true
    }

    public func setCustomMaxResponseTokens(_ tokens: Int) {
        let clamped = min(4096, max(256, tokens))
        preferences.maxResponseTokens = clamped
        preferences.hasUserCustomizedBudgets = true
    }

    public func resetBudgetsToPhoneCheckDefaults() {
        let baseline = deviceBenchmark ?? DeviceRecommender.evaluate(
            physicalMemoryBytes: diagnostics.memoryProfile.physicalMemoryBytes,
            freeDiskSpaceBytes: diagnostics.memoryProfile.freeDiskSpaceBytes,
            cpuCores: ProcessInfo.processInfo.processorCount,
            acceleratorClass: .fastGpu
        )
        applyDeviceRecommendations(baseline, forceResetBudgets: true, applyPreloadDefaults: false)
    }

    public func dismissStartupPreloadOverlay() {
        startupPreload.isOverlayDismissed = true
    }

    public func launchStartupPreload() {
        startupPreloadTask?.cancel()
        startupPreloadTask = Task { @MainActor [weak self] in
            await self?.runStartupPreload()
        }
    }

    private func runStartupPreload() async {
        let prefs = preferences
        let profile = diagnostics.memoryProfile
        let tightMemory = MemoryBudgetGuard.isTightMemory(availableMemoryBytes: profile.availableMemoryBytes)

        var steps: [(String, () async throws -> Void)] = []
        if prefs.preloadTTSOnLaunch {
            let ttsModel = prefs.resolvedTTSModel
            if await downloadRuntime.isInstalled(modelID: ttsModel.id),
               await ttsRuntime.loadedTTSModelID() != ttsModel.id
            {
                steps.append(("Warming up voice playback…", { [ttsRuntime] in
                    try await ttsRuntime.loadTTSModel(ttsModel, voice: prefs.selectedVoice)
                }))
            }
        }
        if prefs.preloadSTTOnLaunch && !tightMemory {
            let sttModel = prefs.resolvedSTTModel
            if await downloadRuntime.isInstalled(modelID: sttModel.id),
               await sttRuntime.loadedSTTModelID() != sttModel.id
            {
                steps.append(("Warming up speech recognition…", { [sttRuntime] in
                    try await sttRuntime.loadSTTModel(sttModel)
                }))
            }
        }
        if prefs.preloadLLMOnLaunch && !tightMemory && !profile.isBelowRecommendedRAM {
            let chatModel = resolvedChatModel
            let isChatInstalled: Bool
            if chatModel.isCustom {
                isChatInstalled = true
            } else {
                isChatInstalled = await downloadRuntime.isInstalled(modelID: chatModel.id)
            }
            if isChatInstalled, await llmRuntime.loadedChatModelID() != chatModel.id {
                let ctx = resolvedContextWindowPreset().tokenCount
                steps.append(("Warming up \(chatModel.friendlyName)…", { [llmRuntime] in
                    _ = try await llmRuntime.loadChatModel(chatModel, contextSize: ctx, kvPolicy: prefs.kvCachePolicy)
                }))
            }
        }

        guard !steps.isEmpty else {
            startupPreload = StartupPreloadState()
            return
        }

        startupPreload = StartupPreloadState(
            isRunning: true,
            isOverlayDismissed: false,
            currentStepLabel: steps[0].0,
            completedSteps: 0,
            totalSteps: steps.count
        )

        for (index, step) in steps.enumerated() {
            if Task.isCancelled { break }
            startupPreload.currentStepLabel = step.0
            try? await step.1()
            startupPreload.completedSteps = index + 1
        }
        startupPreload.isRunning = false
        await refreshDiagnostics()
    }

    // MARK: - Voice Preview Audition (All 10 Voices Without Closing Settings)

    public func toggleVoicePreview(_ voice: SupertonicVoice) {
        if playingPreviewVoice == voice || loadingPreviewVoice == voice {
            stopVoicePreview()
            return
        }
        stopVoicePreview()
        loadingPreviewVoice = voice
        let prefs = preferences
        let ttsModel = prefs.resolvedTTSModel

        voicePreviewTask = Task { @MainActor [weak self] in
            guard let self else { return }
            defer {
                if self.loadingPreviewVoice == voice { self.loadingPreviewVoice = nil }
                if self.playingPreviewVoice == voice { self.playingPreviewVoice = nil }
            }
            do {
                guard await self.downloadRuntime.isInstalled(modelID: ttsModel.id) else { return }
                if await self.ttsRuntime.loadedTTSModelID() != ttsModel.id {
                    try await self.ttsRuntime.loadTTSModel(ttsModel, voice: voice)
                }
                let sampleText = "Hi, I'm \(voice.firstName). Everything I say stays privately on your iPhone."
                let audio = try await self.ttsRuntime.synthesize(
                    text: sampleText,
                    voice: voice,
                    speed: prefs.ttsSpeed
                )
                try Task.checkCancellation()
                self.loadingPreviewVoice = nil
                self.playingPreviewVoice = voice
                try await self.audioPipeline.enqueuePlayback(audio)
                await self.audioPipeline.waitForPlaybackCompletion()
            } catch {
                // Cancelled or unavailable voice model; fail silently without disrupting settings.
            }
        }
    }

    public func stopVoicePreview() {
        voicePreviewTask?.cancel()
        voicePreviewTask = nil
        loadingPreviewVoice = nil
        playingPreviewVoice = nil
        Task { await audioPipeline.stopPlaybackImmediately() }
    }

    // MARK: - Personal Memory Management

    public func refreshMemory() {
        let items = (try? conversationStore.fetchMemoryItems()) ?? []
        memorySections = UserMemoryFormatter.groupBySection(items)
    }

    public func deleteMemoryItem(id: UUID) {
        try? conversationStore.deleteMemoryItem(id: id)
        refreshMemory()
    }

    public func deleteMemorySection(title: String) {
        try? conversationStore.deleteMemorySection(title: title)
        refreshMemory()
    }

    public func deleteAllMemory() {
        try? conversationStore.deleteAllMemoryItems()
        refreshMemory()
    }

    // MARK: - Offline Knowledge Packs & Portable `.salkpack` Share

    public func refreshKnowledgePacks() async {
        guard let knowledgeRuntime else {
            knowledgePacks = []
            return
        }
        knowledgePacks = await knowledgeRuntime.listPacks()
    }

    public func importKnowledgePack(from url: URL) async {
        guard let importer = knowledgeFileImporter else { return }
        isImportingKnowledgePack = true
        knowledgeImportError = nil
        defer { isImportingKnowledgePack = false }
        do {
            _ = try await importer(url)
            await refreshKnowledgePacks()
        } catch {
            knowledgeImportError = error.localizedDescription
        }
    }

    public func toggleKnowledgePack(packId: String, enabled: Bool) async {
        await knowledgeRuntime?.setPackEnabled(packId: packId, enabled: enabled)
        await refreshKnowledgePacks()
    }

    public func deleteKnowledgePack(packId: String) async {
        await knowledgeRuntime?.deletePack(packId: packId)
        await refreshKnowledgePacks()
    }

    public func chunksForKnowledgePack(packId: String) async -> [KnowledgeChunk] {
        await knowledgeRuntime?.chunksForPack(packId: packId) ?? []
    }

    public func exportKnowledgePackShareURL(packId: String) async throws -> URL {
        if let exporter = knowledgeShareExporter {
            return try await exporter(packId)
        }
        guard let knowledgeRuntime else {
            throw DocumentImportError.invalidSalkPack("Knowledge service unavailable.")
        }
        let (filename, json) = try await knowledgeRuntime.exportPackToSalkPack(packId: packId)
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("salk-shared-packs", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let url = dir.appendingPathComponent(filename)
        try Data(json.utf8).write(to: url, options: [.atomic])
        return url
    }

    // MARK: - Experimental Custom GGUF Models

    public func refreshCustomModels() async {
        guard let customModelManager else {
            customChatModels = []
            modelManagerViewModel.syncCustomChatModels([])
            return
        }
        let models = await customModelManager.listCustomDescriptors()
        customChatModels = models
        modelManagerViewModel.syncCustomChatModels(models)
    }

    public func clearCustomModelPrecheck() {
        customModelPrecheck = nil
        customModelError = nil
    }

    public func precheckCustomModelURL(_ rawUrl: String) async {
        guard let customModelManager else {
            customModelError = "Custom model manager is unavailable."
            return
        }
        isCheckingCustomModel = true
        customModelError = nil
        defer { isCheckingCustomModel = false }
        customModelPrecheck = await customModelManager.precheckCustomModelURL(rawUrl)
    }

    public func precheckCustomModelFile(url: URL) async {
        guard let customModelManager else {
            customModelError = "Custom model manager is unavailable."
            return
        }
        isCheckingCustomModel = true
        customModelError = nil
        defer { isCheckingCustomModel = false }
        customModelPrecheck = await customModelManager.precheckCustomModelFile(url: url)
    }

    @discardableResult
    public func downloadCustomModel(customDisplayName: String? = nil) async -> Bool {
        guard let customModelManager, let precheck = customModelPrecheck else { return false }
        guard precheck.canProceed else {
            customModelError = precheck.blockingReasons.first ?? "Model is incompatible."
            return false
        }

        isDownloadingCustomModel = true
        customModelError = nil
        customModelDownloadProgress = 0
        customModelDownloadBytes = 0
        customModelDownloadTotalBytes = precheck.fileSizeBytes

        do {
            let descriptor = try await customModelManager.downloadCustomModel(
                precheck: precheck,
                customDisplayName: customDisplayName
            ) { [weak self] fraction, written, total in
                Task { @MainActor [weak self] in
                    self?.customModelDownloadProgress = fraction
                    self?.customModelDownloadBytes = written
                    self?.customModelDownloadTotalBytes = total
                }
            }
            isDownloadingCustomModel = false
            customModelPrecheck = nil
            await refreshCustomModels()
            await modelManagerViewModel.refresh()
            preferences.selectedChatModelID = descriptor.id
            return true
        } catch {
            isDownloadingCustomModel = false
            customModelError = error.localizedDescription
            return false
        }
    }

    @discardableResult
    public func importCustomModelFile(url: URL, customDisplayName: String? = nil) async -> Bool {
        guard let customModelManager else { return false }
        isDownloadingCustomModel = true
        customModelError = nil
        defer { isDownloadingCustomModel = false }
        do {
            let descriptor = try await customModelManager.importCustomModelFile(
                url: url,
                customDisplayName: customDisplayName
            )
            customModelPrecheck = nil
            await refreshCustomModels()
            await modelManagerViewModel.refresh()
            preferences.selectedChatModelID = descriptor.id
            return true
        } catch {
            customModelError = error.localizedDescription
            return false
        }
    }

    public func cancelCustomModelDownload() {
        customModelDownloadTask?.cancel()
        customModelDownloadTask = nil
        Task { await customModelManager?.cancelDownload() }
        isDownloadingCustomModel = false
    }

    public func selectCustomModel(_ model: ModelDescriptor) {
        preferences.selectedChatModelID = model.id
        modelManagerViewModel.syncSelectedModels(
            chatID: model.id,
            sttID: preferences.selectedSTTModelID,
            ttsID: preferences.selectedTTSModelID
        )
    }

    public func deleteCustomModel(id: String) async {
        guard let customModelManager else { return }
        if let existing = customChatModels.first(where: { $0.id == id }) {
            await stopUsing(existing)
            if await llmRuntime.loadedChatModelID() == id {
                await llmRuntime.unloadChatModel()
            }
        }
        try? await customModelManager.deleteCustomModel(id: id)
        if preferences.selectedChatModelID == id {
            preferences.selectedChatModelID = ModelCatalog.defaultChatModel.id
        }
        await refreshCustomModels()
        await modelManagerViewModel.refresh()
        await refreshDiagnostics()
    }

    /// Locking and unlocking quickly must never let "wake up" overtake "go to sleep", so changes run one at a time
    /// and those already out of date are skipped.
    public func handleScenePhase(_ phase: ScenePhase) async {
        guard phase != .inactive else { return }
        latestPhase = phase
        let previous = phaseChange
        // iOS freezes the app moments after the screen locks: ask for the time to stop everything properly.
        let extraTime = phase == .background ? ExtraTime() : nil
        let change = Task {
            await previous?.value
            if latestPhase == phase { await apply(phase) }
            extraTime?.end()
        }
        phaseChange = change
        await change.value
    }

    private func apply(_ phase: ScenePhase) async {
        switch phase {
        case .background:
            await chatViewModel.cancelGeneration()
            await chatViewModel.stopReadAloud()
            if voiceLoopViewModel.state.isActive {
                await voiceLoopViewModel.stopSession()
            }
            if voiceLoopViewModel.isPushToTalkRecording {
                await voiceLoopViewModel.cancelPushToTalk()
            }
            await modelManagerViewModel.appWentToBackground()
            await lifecycleRuntime.pauseForBackground()
            await refreshDiagnostics()

        case .active:
            await lifecycleRuntime.resumeFromBackground()
            await modelManagerViewModel.appCameBack()
            await refreshDiagnostics()

        case .inactive:
            break

        @unknown default:
            break
        }
    }

    // MARK: - Onboarding & Actions

    /// - Parameter firstQuestion: What the person chose to ask while Salk was downloading.
    public func completeOnboarding(firstQuestion: String? = nil) {
        preferences.hasCompletedOnboarding = true
        showOnboarding = false
        guard let question = firstQuestion?.trimmingCharacters(in: .whitespacesAndNewlines), !question.isEmpty else { return }
        Task { await chatViewModel.sendMessage(question) }
    }

    /// Stops whatever is using `model`, so its files can be removed.
    private func stopUsing(_ model: ModelDescriptor) async {
        if model.category == .chat {
            await chatViewModel.cancelGeneration()
        }
        if model.category == .tts {
            await chatViewModel.stopReadAloud()
        }
        if voiceLoopViewModel.state.isActive {
            await voiceLoopViewModel.stopSession()
        }
        if model.category == .stt, voiceLoopViewModel.isPushToTalkRecording {
            await voiceLoopViewModel.cancelPushToTalk()
        }
    }

    public func refreshDiagnostics() async {
        diagnostics = await lifecycleRuntime.diagnostics()
    }

    public func handleMemoryPressure(level: MemoryPressureLevel) async {
        let actions = await lifecycleRuntime.handleMemoryPressure(level: level)
        await modelManagerViewModel.refresh()
        await refreshDiagnostics()

        guard !actions.isEmpty else { return }

        if actions.contains(.unloadLLM) {
            memoryWarningBanner = "Your iPhone needed memory, so Salk is resting. It wakes up when you send a message."
        }
    }

    public func dismissMemoryWarningBanner() {
        memoryWarningBanner = nil
    }

    public func toggleThinking() {
        preferences.enableThinking.toggle()
    }

    // MARK: - System Observers (Local-Only)

    private func configureNetworkMonitor() {
        let monitor = NWPathMonitor()
        monitor.pathUpdateHandler = { [weak self] path in
            let offline = (path.status != .satisfied)
            let mobileData = !offline && path.isExpensive
            Task { @MainActor [weak self] in
                guard let self else { return }
                self.isOffline = offline
                await self.modelManagerViewModel.connectionChanged(isOffline: offline, isOnMobileData: mobileData)
            }
        }
        monitor.start(queue: DispatchQueue(label: "com.binarybears.salk.reachability", qos: .utility))
        observerHolder.setPathMonitor(monitor)
    }

    private func configureMemoryWarningObserver() {
        let token = NotificationCenter.default.addObserver(
            forName: UIApplication.didReceiveMemoryWarningNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                await self?.handleMemoryPressure(level: .critical)
            }
        }
        observerHolder.setMemoryObserver(token)
    }
}

/// Time that iOS grants after the app leaves the screen.
@MainActor
private final class ExtraTime {
    private var id = UIBackgroundTaskIdentifier.invalid

    init() {
        id = UIApplication.shared.beginBackgroundTask { [weak self] in self?.end() }
    }

    func end() {
        guard id != .invalid else { return }
        UIApplication.shared.endBackgroundTask(id)
        id = .invalid
    }
}

/// Weak box allowing child ViewModels created during `AppViewModel.init` to read live coordinator state safely.
@MainActor
private final class WeakAppViewModelBox {
    weak var value: AppViewModel?
}

/// Thread-safe holder ensuring `NWPathMonitor` and `NotificationCenter` observers are cleaned up
/// cleanly on deallocation without violating Swift 6 `@MainActor` `deinit` isolation.
private final class SystemObserverHolder: @unchecked Sendable {
    private let lock = NSLock()
    private var pathMonitor: NWPathMonitor?
    private var memoryObserver: NSObjectProtocol?

    func setPathMonitor(_ monitor: NWPathMonitor) {
        lock.lock()
        let old = pathMonitor
        pathMonitor = monitor
        lock.unlock()
        old?.cancel()
    }

    func setMemoryObserver(_ token: NSObjectProtocol) {
        lock.lock()
        let old = memoryObserver
        memoryObserver = token
        lock.unlock()
        if let old {
            NotificationCenter.default.removeObserver(old)
        }
    }

    deinit {
        lock.lock()
        let monitor = pathMonitor
        let token = memoryObserver
        pathMonitor = nil
        memoryObserver = nil
        lock.unlock()
        monitor?.cancel()
        if let token {
            NotificationCenter.default.removeObserver(token)
        }
    }
}
