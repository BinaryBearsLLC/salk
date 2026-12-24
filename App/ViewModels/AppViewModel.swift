import Foundation
import Network
import Observation
import SalkCore
import SwiftData
import SwiftUI
import UIKit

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
            let needsReload = preferences.contextWindow != oldValue.contextWindow
                || preferences.kvCacheMode != oldValue.kvCacheMode
            Task {
                if needsReload, await llmRuntime.loadedChatModelID() != nil {
                    // The model starts again with the new settings at the next message.
                    await chatViewModel.cancelGeneration()
                    await llmRuntime.unloadChatModel()
                }
                await chatViewModel.refreshContextBudget()
            }
        }
    }

    public private(set) var diagnostics: RuntimeDiagnostics
    public private(set) var isOffline: Bool = false
    public private(set) var memoryWarningBanner: String?
    public private(set) var isBootstrapped: Bool = false

    // Presentation State
    public var showOnboarding: Bool
    public var isSidebarPresented: Bool = false
    public var isVoiceSheetPresented: Bool = false
    public var isModelManagerPresented: Bool = false
    public var isSettingsPresented: Bool = false

    // MARK: - Dependencies

    public let conversationStore: LocalConversationStore
    private let preferencesStore: SalkPreferencesStore
    private let llmRuntime: any LLMRuntimeProtocol
    private let sttRuntime: any STTRuntimeProtocol
    private let ttsRuntime: any TTSRuntimeProtocol
    private let downloadRuntime: any ModelDownloadRuntimeProtocol
    private let audioPipeline: any AudioPipelineProtocol
    private let lifecycleRuntime: any RuntimeLifecycleProtocol

    private let observerHolder = SystemObserverHolder()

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
        self.conversationStore = LocalConversationStore(container: modelContainer)
        self.preferencesStore = preferencesStore

        let loadedPrefs = preferencesStore.load()
        self.preferences = loadedPrefs
        self.showOnboarding = !loadedPrefs.hasCompletedOnboarding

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

        self.chatViewModel = chatVM
        self.modelManagerViewModel = modelVM
        self.voiceLoopViewModel = voiceVM

        coordinatorBox.value = self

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

        await modelManagerViewModel.refresh()
        await refreshDiagnostics()

        // Apply sensible RAM-tailored defaults on first launch for constrained devices.
        if !preferences.hasCompletedOnboarding && diagnostics.memoryProfile.isBelowRecommendedRAM {
            preferences.selectedChatModelID = diagnostics.memoryProfile.recommendedChatModelID
            preferences.contextWindow = diagnostics.memoryProfile.recommendedMaxContext
        }

        // If user already has an installed chat model from an earlier session, let them skip onboarding smoothly.
        if modelManagerViewModel.hasInstalledChatModel && preferences.hasCompletedOnboarding {
            showOnboarding = false
        }

        await chatViewModel.refreshContextBudget()
        await modelManagerViewModel.resumePendingDownloads()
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
