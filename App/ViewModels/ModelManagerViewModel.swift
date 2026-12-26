import Foundation
import Observation
import SalkCore

/// Combined progress of several downloads.
public struct DownloadPackProgress: Sendable, Hashable {
    public var downloadedBytes: Int64 = 0
    public var totalBytes: Int64 = 0
    public var bytesPerSecond: Double = 0
    public var isComplete = false
    /// Nothing is moving any more and at least one download needs attention.
    public var isStopped = false

    public var fraction: Double {
        isComplete ? 1 : min(1, max(0, Double(downloadedBytes) / Double(max(1, totalBytes))))
    }

    public var secondsRemaining: TimeInterval? {
        guard bytesPerSecond > 1, !isComplete else { return nil }
        return Double(max(0, totalBytes - downloadedBytes)) / bytesPerSecond
    }
}

/// Observable ViewModel managing curated on-device model downloads, pause/resume/cancel,
/// SHA-256 verification status, free-disk headroom checks, active model switching, and cache cleanup.
@MainActor
@Observable
public final class ModelManagerViewModel {

    // MARK: - Observable State

    public private(set) var stateMachine = DownloadStateMachine()
    public private(set) var storageSummary = StorageSummary()
    public private(set) var customChatModels: [ModelDescriptor] = []

    public var availableChatModels: [ModelDescriptor] {
        ModelCatalog.chatModels + customChatModels
    }

    public private(set) var activeChatModelID: String
    public private(set) var activeSTTModelID: String
    public private(set) var activeTTSModelID: String

    public private(set) var loadedChatModelID: String?
    public private(set) var loadedSTTModelID: String?
    public private(set) var loadedTTSModelID: String?

    public var isOffline: Bool = false
    /// The only connection is one that may cost money.
    public private(set) var isOnMobileData: Bool = false
    /// The person agreed to use mobile data for downloads, until the app is closed.
    public private(set) var allowsMobileData: Bool = false
    /// Downloads that were asked for and carry on by themselves after an interruption.
    public private(set) var pendingDownloadIDs: [String]
    /// False until the files on this iPhone have been looked at once.
    public private(set) var hasCheckedFiles: Bool = false
    public private(set) var isClearingCaches: Bool = false
    public private(set) var diskWarningMessage: String?
    public private(set) var errorMessage: String?

    // MARK: - Dependencies

    private let downloadRuntime: any ModelDownloadRuntimeProtocol
    private let llmRuntime: any LLMRuntimeProtocol
    private let sttRuntime: any STTRuntimeProtocol
    private let ttsRuntime: any TTSRuntimeProtocol
    private let onSelectionChanged: (@MainActor (ModelCategory, ModelDescriptor) -> Void)?
    private let onModelsChanged: (@MainActor () async -> Void)?
    private let onPendingDownloadsChanged: (@MainActor ([String]) -> Void)?
    private let onWillDelete: (@MainActor (ModelDescriptor) async -> Void)?

    private var downloadTasks: [String: Task<Void, Never>] = [:]
    private var activeDownloadTokens: [String: UUID] = [:]
    private var pausedOrCancelledIDs: Set<String> = []
    private var isInBackground = false

    // MARK: - Init

    public init(
        downloadRuntime: any ModelDownloadRuntimeProtocol,
        llmRuntime: any LLMRuntimeProtocol,
        sttRuntime: any STTRuntimeProtocol,
        ttsRuntime: any TTSRuntimeProtocol,
        initialChatModelID: String = ModelCatalog.defaultChatModel.id,
        initialSTTModelID: String = ModelCatalog.defaultSTTModel.id,
        initialTTSModelID: String = ModelCatalog.defaultTTSModel.id,
        initialPendingDownloadIDs: [String] = [],
        onSelectionChanged: (@MainActor (ModelCategory, ModelDescriptor) -> Void)? = nil,
        onModelsChanged: (@MainActor () async -> Void)? = nil,
        onPendingDownloadsChanged: (@MainActor ([String]) -> Void)? = nil,
        onWillDelete: (@MainActor (ModelDescriptor) async -> Void)? = nil
    ) {
        self.downloadRuntime = downloadRuntime
        self.llmRuntime = llmRuntime
        self.sttRuntime = sttRuntime
        self.ttsRuntime = ttsRuntime
        self.activeChatModelID = initialChatModelID
        self.activeSTTModelID = initialSTTModelID
        self.activeTTSModelID = initialTTSModelID
        self.onSelectionChanged = onSelectionChanged
        self.onModelsChanged = onModelsChanged
        self.pendingDownloadIDs = initialPendingDownloadIDs
        self.onPendingDownloadsChanged = onPendingDownloadsChanged
        self.onWillDelete = onWillDelete
    }

    // MARK: - State Queries

    public func state(for model: ModelDescriptor) -> DownloadState {
        stateMachine.state(for: model.id)
    }

    public func syncCustomChatModels(_ models: [ModelDescriptor]) {
        customChatModels = models
        for model in models {
            stateMachine.apply(.complete(sizeBytes: model.downloadSize, sha256Verified: false), for: model.id)
        }
    }

    public func isInstalled(_ model: ModelDescriptor) -> Bool {
        if model.isCustom {
            return customChatModels.contains { $0.id == model.id }
        }
        return stateMachine.state(for: model.id).isInstalled
    }

    public func isSelected(_ model: ModelDescriptor) -> Bool {
        switch model.category {
        case .chat: return activeChatModelID == model.id
        case .stt: return activeSTTModelID == model.id
        case .tts: return activeTTSModelID == model.id
        }
    }

    public func isLoadedInMemory(_ model: ModelDescriptor) -> Bool {
        switch model.category {
        case .chat: return loadedChatModelID == model.id
        case .stt: return loadedSTTModelID == model.id
        case .tts: return loadedTTSModelID == model.id
        }
    }

    public var hasInstalledChatModel: Bool {
        !customChatModels.isEmpty || ModelCatalog.chatModels.contains { stateMachine.state(for: $0.id).isInstalled }
    }

    /// Known for sure, so that opening the app never claims that a model is missing while still looking.
    public var isMissingChatModel: Bool {
        hasCheckedFiles && !hasInstalledChatModel
    }

    public var hasInstalledSTTModel: Bool {
        ModelCatalog.sttModels.contains { stateMachine.state(for: $0.id).isInstalled }
    }

    public var hasInstalledTTSModel: Bool {
        ModelCatalog.ttsModels.contains { stateMachine.state(for: $0.id).isInstalled }
    }

    public var hasInstalledVoicePack: Bool {
        hasInstalledSTTModel && hasInstalledTTSModel
    }

    public var anyActiveDownload: Bool {
        ModelCatalog.all.contains { stateMachine.state(for: $0.id).isActive }
    }

    public var installedModels: [ModelDescriptor] {
        (ModelCatalog.all + customChatModels).filter { $0.isCustom || stateMachine.state(for: $0.id).isInstalled }
    }

    /// Downloads are waiting for Wi-Fi rather than spending the person's mobile data.
    public var isWaitingForWiFi: Bool {
        !pendingDownloadIDs.isEmpty && isOnMobileData && !allowsMobileData && !isOffline
    }

    public func progress(of models: [ModelDescriptor]) -> DownloadPackProgress {
        var result = DownloadPackProgress()
        var isMoving = false
        var needsAttention = false
        for model in models {
            let state = stateMachine.state(for: model.id)
            let size = max(model.downloadSize, state.totalBytes)
            result.totalBytes += size
            result.downloadedBytes += min(size, state.bytesDownloaded)
            result.bytesPerSecond += state.bytesPerSecond ?? 0
            if state.isActive { isMoving = true }
            if !state.isActive && !state.isInstalled { needsAttention = true }
        }
        result.isComplete = !models.isEmpty && models.allSatisfy(isInstalled)
        result.isStopped = needsAttention && !isMoving
        return result
    }

    /// Free room needed to download all of `models`, counting only what is still missing.
    public func requiredBytes(for models: [ModelDescriptor]) -> Int64 {
        let missing = models.filter { !isInstalled($0) }.reduce(Int64(0)) { $0 + $1.downloadSize }
        guard missing > 0 else { return 0 }
        return Int64(Double(missing) * MemoryBudgetGuard.diskHeadroomMultiplier) + MemoryBudgetGuard.diskSafetyFloorBytes
    }

    public func hasRoom(for models: [ModelDescriptor]) -> Bool {
        storageSummary.freeDiskBytes <= 0 || storageSummary.freeDiskBytes >= requiredBytes(for: models)
    }

    public func diskAssessment(for model: ModelDescriptor) -> DiskSpaceAssessment {
        MemoryBudgetGuard.assessDiskSpace(
            for: model,
            availableFreeBytes: storageSummary.freeDiskBytes
        )
    }

    // MARK: - Refresh & Sync

    public func refresh() async {
        let installed = await downloadRuntime.installedModels()
        stateMachine.syncInstalledRecords(installed)
        hasCheckedFiles = true
        storageSummary = await downloadRuntime.storageSummary()
        loadedChatModelID = await llmRuntime.loadedChatModelID()
        loadedSTTModelID = await sttRuntime.loadedSTTModelID()
        loadedTTSModelID = await ttsRuntime.loadedTTSModelID()
        for category in ModelCategory.allCases {
            await switchAwayFromMissingModel(in: category)
        }
    }

    /// If the model in use is gone, from this iPhone or from the catalog, but another one can do its job, use that one.
    private func switchAwayFromMissingModel(in category: ModelCategory) async {
        let models = ModelCatalog.models(in: category)
        if let current = models.first(where: isSelected), isInstalled(current) { return }
        guard let replacement = models.first(where: isInstalled) else { return }
        await selectModel(replacement)
    }

    public func syncSelectedModels(chatID: String, sttID: String, ttsID: String) {
        activeChatModelID = chatID
        activeSTTModelID = sttID
        activeTTSModelID = ttsID
    }

    // MARK: - Interruptions

    /// Call whenever the connection changes: downloads stop on mobile data and carry on over Wi-Fi.
    public func connectionChanged(isOffline: Bool, isOnMobileData: Bool) async {
        guard self.isOffline != isOffline || self.isOnMobileData != isOnMobileData else { return }
        self.isOffline = isOffline
        self.isOnMobileData = isOnMobileData
        if isOffline || isWaitingForWiFi {
            await interruptDownloads()
        } else {
            await resumePendingDownloads()
        }
    }

    /// The screen was locked or another app is in front: nothing downloads until Salk is back.
    public func appWentToBackground() async {
        isInBackground = true
        await interruptDownloads()
    }

    public func appCameBack() async {
        isInBackground = false
        await refresh()
        await resumePendingDownloads()
    }

    private var canDownloadNow: Bool { !isOffline && !isWaitingForWiFi && !isInBackground }

    /// Pauses what is being downloaded, remembering to carry on later. Nothing already downloaded is lost.
    public func interruptDownloads() async {
        for model in ModelCatalog.all where state(for: model).canPause {
            await suspendDownload(model)
        }
    }

    /// Carries on with the downloads that were interrupted by a lost connection, a locked screen or a closed app.
    public func resumePendingDownloads() async {
        for id in pendingDownloadIDs {
            guard canDownloadNow else { return }
            guard let model = ModelCatalog.model(id: id) else { continue }
            let state = state(for: model)
            if state.isInstalled {
                setPending(false, model)
            } else if !state.isActive {
                await startDownload(model)
            }
        }
    }

    /// Downloads `models` now, or as soon as there is Wi-Fi.
    public func requestDownloads(_ models: [ModelDescriptor], allowMobileData: Bool = false) async {
        if allowMobileData { allowsMobileData = true }
        for model in models where !isInstalled(model) {
            setPending(true, model)
        }
        await resumePendingDownloads()
    }

    private func setPending(_ isPending: Bool, _ model: ModelDescriptor) {
        guard pendingDownloadIDs.contains(model.id) != isPending else { return }
        if isPending {
            pendingDownloadIDs.append(model.id)
        } else {
            pendingDownloadIDs.removeAll { $0 == model.id }
        }
        onPendingDownloadsChanged?(pendingDownloadIDs)
    }

    // MARK: - Download Lifecycle

    public func startDownload(_ model: ModelDescriptor) async {
        errorMessage = nil
        diskWarningMessage = nil
        guard !isInstalled(model) else { return }
        setPending(true, model)

        if isOffline {
            let message = SalkRuntimeError.offlineDownloadUnavailable.localizedDescription
            errorMessage = message
            stateMachine.apply(.fail(message: message), for: model.id)
            return
        }

        // Refresh disk headroom prior to download.
        storageSummary = await downloadRuntime.storageSummary()
        // Meanwhile the screen may have been locked, or the same download asked for twice.
        guard canDownloadNow, pendingDownloadIDs.contains(model.id), !state(for: model).isActive else { return }
        if storageSummary.freeDiskBytes > 0 {
            let assessment = MemoryBudgetGuard.assessDiskSpace(
                for: model,
                availableFreeBytes: storageSummary.freeDiskBytes
            )
            if !assessment.hasSufficientSpace {
                let err = SalkRuntimeError.insufficientDiskSpace(
                    requiredBytes: assessment.requiredFreeBytes,
                    availableBytes: assessment.availableFreeBytes
                )
                let msg = err.localizedDescription
                diskWarningMessage = msg
                setPending(false, model)
                stateMachine.apply(.fail(message: msg), for: model.id)
                return
            }
        }

        downloadTasks[model.id]?.cancel()
        pausedOrCancelledIDs.remove(model.id)
        let downloadToken = UUID()
        activeDownloadTokens[model.id] = downloadToken

        let previousState = stateMachine.state(for: model.id)
        if previousState.isPaused || previousState.canResume {
            stateMachine.apply(.resume(totalBytes: model.downloadSize), for: model.id)
        } else {
            stateMachine.apply(.enqueue(totalBytes: model.downloadSize), for: model.id)
        }

        let task = Task { @MainActor [weak self] in
            guard let self else { return }

            guard !Task.isCancelled,
                  !self.pausedOrCancelledIDs.contains(model.id),
                  self.activeDownloadTokens[model.id] == downloadToken else {
                if self.activeDownloadTokens[model.id] == downloadToken {
                    self.downloadTasks.removeValue(forKey: model.id)
                    self.activeDownloadTokens.removeValue(forKey: model.id)
                }
                return
            }

            var speedEstimator = DownloadSpeedEstimator()
            let stream = await self.downloadRuntime.download(model)

            guard !Task.isCancelled,
                  !self.pausedOrCancelledIDs.contains(model.id),
                  self.activeDownloadTokens[model.id] == downloadToken else {
                if self.activeDownloadTokens[model.id] == downloadToken {
                    self.downloadTasks.removeValue(forKey: model.id)
                    self.activeDownloadTokens.removeValue(forKey: model.id)
                }
                return
            }

            do {
                for try await update in stream {
                    if Task.isCancelled
                        || self.pausedOrCancelledIDs.contains(model.id)
                        || self.activeDownloadTokens[model.id] != downloadToken {
                        break
                    }
                    let measuredRate: Double
                    if update.bytesPerSecond > 0 {
                        measuredRate = update.bytesPerSecond
                    } else {
                        measuredRate = speedEstimator.record(
                            bytesDownloaded: update.bytesDownloaded,
                            timestamp: Date().timeIntervalSinceReferenceDate
                        )
                    }

                    let normalized = ModelDownloadProgress(
                        modelID: update.modelID,
                        bytesDownloaded: update.bytesDownloaded,
                        totalBytes: update.totalBytes > 0 ? update.totalBytes : model.downloadSize,
                        fractionCompleted: update.fractionCompleted,
                        bytesPerSecond: measuredRate,
                        isVerifying: update.isVerifying
                    )
                    self.stateMachine.apply(.progress(normalized), for: model.id)
                }

                if Task.isCancelled
                    || self.pausedOrCancelledIDs.contains(model.id)
                    || self.activeDownloadTokens[model.id] != downloadToken {
                    return
                }

                // Confirm installed record & SHA-256 verification status from runtime.
                let installed = await self.downloadRuntime.installedModels()
                if let record = installed[model.id] {
                    self.stateMachine.apply(.hydrateInstalled(record), for: model.id)
                    self.setPending(false, model)
                    await self.autoSelectIfNeeded(model)
                } else {
                    self.stateMachine.apply(
                        .fail(message: "The download stopped before the end."),
                        for: model.id
                    )
                }
            } catch is CancellationError {
                // Handled explicitly by pauseDownload / cancelDownload.
            } catch {
                if !self.pausedOrCancelledIDs.contains(model.id),
                   self.activeDownloadTokens[model.id] == downloadToken {
                    let message = error.localizedDescription
                    self.errorMessage = message
                    self.stateMachine.apply(.fail(message: message), for: model.id)
                }
            }

            if self.activeDownloadTokens[model.id] == downloadToken {
                self.downloadTasks.removeValue(forKey: model.id)
                self.activeDownloadTokens.removeValue(forKey: model.id)
            }
            self.storageSummary = await self.downloadRuntime.storageSummary()
            await self.onModelsChanged?()
        }

        downloadTasks[model.id] = task
    }

    public func pauseDownload(_ model: ModelDescriptor) async {
        setPending(false, model)
        await suspendDownload(model)
    }

    private func suspendDownload(_ model: ModelDescriptor) async {
        pausedOrCancelledIDs.insert(model.id)
        activeDownloadTokens.removeValue(forKey: model.id)
        let task = downloadTasks.removeValue(forKey: model.id)
        stateMachine.apply(.pause, for: model.id)
        await downloadRuntime.pauseDownload(modelID: model.id)
        task?.cancel()
    }

    public func resumeDownload(_ model: ModelDescriptor) async {
        await startDownload(model)
    }

    public func cancelDownload(_ model: ModelDescriptor, clearPartialData: Bool = true) async {
        setPending(false, model)
        pausedOrCancelledIDs.insert(model.id)
        activeDownloadTokens.removeValue(forKey: model.id)
        let task = downloadTasks.removeValue(forKey: model.id)
        stateMachine.apply(.cancel(clearPartialData: clearPartialData), for: model.id)
        await downloadRuntime.cancelDownload(modelID: model.id, clearPartialData: clearPartialData)
        task?.cancel()
        storageSummary = await downloadRuntime.storageSummary()
    }

    public func deleteModel(_ model: ModelDescriptor) async {
        errorMessage = nil
        if downloadTasks[model.id] != nil {
            await cancelDownload(model, clearPartialData: true)
        }
        await onWillDelete?(model)

        // Unload active runtime handle before removing weights from disk.
        switch model.category {
        case .chat:
            if await llmRuntime.loadedChatModelID() == model.id {
                await llmRuntime.unloadChatModel()
            }
        case .stt:
            if await sttRuntime.loadedSTTModelID() == model.id {
                await sttRuntime.unloadSTTModel()
            }
        case .tts:
            if await ttsRuntime.loadedTTSModelID() == model.id {
                await ttsRuntime.unloadTTSModel()
            }
        }

        do {
            try await downloadRuntime.deleteModel(model)
            stateMachine.apply(.delete, for: model.id)
            await refresh()
            await onModelsChanged?()
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    public func deleteAllModels() async {
        for model in installedModels {
            await deleteModel(model)
            if errorMessage != nil { return }
        }
    }

    public func selectModel(_ model: ModelDescriptor) async {
        guard isInstalled(model) else { return }

        switch model.category {
        case .chat:
            if activeChatModelID != model.id {
                activeChatModelID = model.id
                if await llmRuntime.loadedChatModelID() != nil {
                    await llmRuntime.unloadChatModel()
                    loadedChatModelID = nil
                }
            }
        case .stt:
            if activeSTTModelID != model.id {
                activeSTTModelID = model.id
                if await sttRuntime.loadedSTTModelID() != nil {
                    await sttRuntime.unloadSTTModel()
                    loadedSTTModelID = nil
                }
            }
        case .tts:
            if activeTTSModelID != model.id {
                activeTTSModelID = model.id
                if await ttsRuntime.loadedTTSModelID() != nil {
                    await ttsRuntime.unloadTTSModel()
                    loadedTTSModelID = nil
                }
            }
        }

        onSelectionChanged?(model.category, model)
        await onModelsChanged?()
    }

    public func clearCaches() async {
        isClearingCaches = true
        errorMessage = nil
        defer { isClearingCaches = false }
        do {
            try await downloadRuntime.clearCaches()
            storageSummary = await downloadRuntime.storageSummary()
            await onModelsChanged?()
        } catch {
            errorMessage = "Salk couldn't clear its temporary files. \(error.localizedDescription)"
        }
    }

    /// Awaits completion of a specific active download task (helpful for deterministic tests).
    public func waitForDownload(modelID: String) async {
        if let task = downloadTasks[modelID] {
            await task.value
        }
    }

    /// Awaits all currently active download tasks.
    public func waitForActiveDownloads() async {
        let tasks = Array(downloadTasks.values)
        for task in tasks {
            await task.value
        }
    }

    public func dismissMessages() {
        errorMessage = nil
        diskWarningMessage = nil
    }

    // MARK: - Private Helpers

    private func autoSelectIfNeeded(_ model: ModelDescriptor) async {
        switch model.category {
        case .chat:
            let currentInstalled = stateMachine.state(for: activeChatModelID).isInstalled
            if !currentInstalled {
                activeChatModelID = model.id
                onSelectionChanged?(.chat, model)
            }
        case .stt:
            let currentInstalled = stateMachine.state(for: activeSTTModelID).isInstalled
            if !currentInstalled {
                activeSTTModelID = model.id
                onSelectionChanged?(.stt, model)
            }
        case .tts:
            let currentInstalled = stateMachine.state(for: activeTTSModelID).isInstalled
            if !currentInstalled {
                activeTTSModelID = model.id
                onSelectionChanged?(.tts, model)
            }
        }
    }
}
