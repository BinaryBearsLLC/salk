import Foundation
import Observation
import SalkCore

/// Observable ViewModel managing curated on-device model downloads, pause/resume/cancel,
/// SHA-256 verification status, free-disk headroom checks, active model switching, and cache cleanup.
@MainActor
@Observable
public final class ModelManagerViewModel {

    // MARK: - Observable State

    public private(set) var stateMachine = DownloadStateMachine()
    public private(set) var storageSummary = StorageSummary()

    public private(set) var activeChatModelID: String
    public private(set) var activeSTTModelID: String
    public private(set) var activeTTSModelID: String

    public private(set) var loadedChatModelID: String?
    public private(set) var loadedSTTModelID: String?
    public private(set) var loadedTTSModelID: String?

    public var isOffline: Bool = false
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

    private var downloadTasks: [String: Task<Void, Never>] = [:]
    private var activeDownloadTokens: [String: UUID] = [:]
    private var pausedOrCancelledIDs: Set<String> = []

    // MARK: - Init

    public init(
        downloadRuntime: any ModelDownloadRuntimeProtocol,
        llmRuntime: any LLMRuntimeProtocol,
        sttRuntime: any STTRuntimeProtocol,
        ttsRuntime: any TTSRuntimeProtocol,
        initialChatModelID: String = ModelCatalog.defaultChatModel.id,
        initialSTTModelID: String = ModelCatalog.defaultSTTModel.id,
        initialTTSModelID: String = ModelCatalog.defaultTTSModel.id,
        onSelectionChanged: (@MainActor (ModelCategory, ModelDescriptor) -> Void)? = nil,
        onModelsChanged: (@MainActor () async -> Void)? = nil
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
    }

    // MARK: - State Queries

    public func state(for model: ModelDescriptor) -> DownloadState {
        stateMachine.state(for: model.id)
    }

    public func isInstalled(_ model: ModelDescriptor) -> Bool {
        stateMachine.state(for: model.id).isInstalled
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
        ModelCatalog.chatModels.contains { stateMachine.state(for: $0.id).isInstalled }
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
        storageSummary = await downloadRuntime.storageSummary()
        loadedChatModelID = await llmRuntime.loadedChatModelID()
        loadedSTTModelID = await sttRuntime.loadedSTTModelID()
        loadedTTSModelID = await ttsRuntime.loadedTTSModelID()
    }

    public func syncSelectedModels(chatID: String, sttID: String, ttsID: String) {
        activeChatModelID = chatID
        activeSTTModelID = sttID
        activeTTSModelID = ttsID
    }

    // MARK: - Download Lifecycle

    public func startDownload(_ model: ModelDescriptor) async {
        errorMessage = nil
        diskWarningMessage = nil

        if isOffline {
            let message = SalkRuntimeError.offlineDownloadUnavailable.localizedDescription
            errorMessage = message
            stateMachine.apply(.fail(message: message), for: model.id)
            return
        }

        // Refresh disk headroom prior to download.
        storageSummary = await downloadRuntime.storageSummary()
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
            stateMachine.apply(.resume(totalBytes: model.expectedSize), for: model.id)
        } else {
            stateMachine.apply(.enqueue(totalBytes: model.expectedSize), for: model.id)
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
                        totalBytes: update.totalBytes > 0 ? update.totalBytes : model.expectedSize,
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
                    await self.autoSelectIfNeeded(model)
                } else {
                    self.stateMachine.apply(
                        .fail(message: "Download ended without verified local asset."),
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
        pausedOrCancelledIDs.insert(model.id)
        activeDownloadTokens.removeValue(forKey: model.id)
        downloadTasks[model.id]?.cancel()
        downloadTasks.removeValue(forKey: model.id)
        stateMachine.apply(.pause, for: model.id)
        await downloadRuntime.pauseDownload(modelID: model.id)
    }

    public func resumeDownload(_ model: ModelDescriptor) async {
        await startDownload(model)
    }

    public func cancelDownload(_ model: ModelDescriptor, clearPartialData: Bool = true) async {
        pausedOrCancelledIDs.insert(model.id)
        activeDownloadTokens.removeValue(forKey: model.id)
        downloadTasks[model.id]?.cancel()
        downloadTasks.removeValue(forKey: model.id)
        stateMachine.apply(.cancel(clearPartialData: clearPartialData), for: model.id)
        await downloadRuntime.cancelDownload(modelID: model.id, clearPartialData: clearPartialData)
        storageSummary = await downloadRuntime.storageSummary()
    }

    public func deleteModel(_ model: ModelDescriptor) async {
        errorMessage = nil
        if downloadTasks[model.id] != nil {
            await cancelDownload(model, clearPartialData: true)
        }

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
            errorMessage = "Could not delete \(model.shortName): \(error.localizedDescription)"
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

    /// Downloads the recommended chat model and optionally the offline voice pack (Parakeet STT + Supertonic TTS).
    public func downloadStarterPack(
        recommendedChatModel: ModelDescriptor = ModelCatalog.defaultChatModel,
        includeVoicePack: Bool
    ) async {
        if !isInstalled(recommendedChatModel) {
            await startDownload(recommendedChatModel)
        }
        if includeVoicePack {
            for voiceModel in ModelCatalog.voicePack where !isInstalled(voiceModel) {
                await startDownload(voiceModel)
            }
        }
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
            errorMessage = "Could not clear local caches: \(error.localizedDescription)"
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
