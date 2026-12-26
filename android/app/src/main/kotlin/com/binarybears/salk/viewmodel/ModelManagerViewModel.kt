package com.binarybears.salk.viewmodel

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelCategory
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.downloads.DownloadEvent
import com.binarybears.salk.core.downloads.DownloadSpeedEstimator
import com.binarybears.salk.core.downloads.DownloadState
import com.binarybears.salk.core.downloads.DownloadStateMachine
import com.binarybears.salk.core.memory.DiskSpaceAssessment
import com.binarybears.salk.core.memory.MemoryBudgetGuard
import com.binarybears.salk.core.protocols.LLMRuntime
import com.binarybears.salk.core.protocols.ModelDownloadProgress
import com.binarybears.salk.core.protocols.ModelDownloadRuntime
import com.binarybears.salk.core.protocols.STTRuntime
import com.binarybears.salk.core.protocols.SalkRuntimeError
import com.binarybears.salk.core.protocols.StorageSummary
import com.binarybears.salk.core.protocols.TTSRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/** Combined progress of several downloads. */
data class DownloadPackProgress(
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val bytesPerSecond: Double = 0.0,
    val isComplete: Boolean = false,
    /** Nothing is moving any more and at least one download needs attention. */
    val isStopped: Boolean = false,
) {
    val fraction: Double
        get() = if (isComplete) 1.0 else (downloadedBytes.toDouble() / maxOf(1L, totalBytes).toDouble()).coerceIn(0.0, 1.0)

    val secondsRemaining: Double?
        get() = if (bytesPerSecond > 1.0 && !isComplete) {
            maxOf(0L, totalBytes - downloadedBytes).toDouble() / bytesPerSecond
        } else {
            null
        }
}

data class ModelManagerUiState(
    val stateMachine: DownloadStateMachine = DownloadStateMachine(),
    val storageSummary: StorageSummary = StorageSummary(),
    val customChatModels: List<ModelDescriptor> = emptyList(),
    val activeChatModelID: String = ModelCatalog.defaultChatModel.id,
    val activeSTTModelID: String = ModelCatalog.defaultSTTModel.id,
    val activeTTSModelID: String = ModelCatalog.defaultTTSModel.id,
    val loadedChatModelID: String? = null,
    val loadedSTTModelID: String? = null,
    val loadedTTSModelID: String? = null,
    val isOffline: Boolean = false,
    val isOnMobileData: Boolean = false,
    val allowsMobileData: Boolean = false,
    val pendingDownloadIDs: List<String> = emptyList(),
    val hasCheckedFiles: Boolean = false,
    val isClearingCaches: Boolean = false,
    val diskWarningMessage: String? = null,
    val errorMessage: String? = null,
) {
    fun state(model: ModelDescriptor): DownloadState = stateMachine.state(model.id)
    fun isInstalled(model: ModelDescriptor): Boolean = state(model).isInstalled
    fun isSelected(model: ModelDescriptor): Boolean = when (model.category) {
        ModelCategory.CHAT -> activeChatModelID == model.id
        ModelCategory.STT -> activeSTTModelID == model.id
        ModelCategory.TTS -> activeTTSModelID == model.id
    }

    val allChatModels: List<ModelDescriptor>
        get() = ModelCatalog.chatModels + customChatModels

    val hasInstalledChatModel: Boolean
        get() = allChatModels.any { stateMachine.state(it.id).isInstalled }

    val isMissingChatModel: Boolean
        get() = hasCheckedFiles && !hasInstalledChatModel

    val hasInstalledSTTModel: Boolean
        get() = ModelCatalog.sttModels.any { stateMachine.state(it.id).isInstalled }

    val hasInstalledTTSModel: Boolean
        get() = ModelCatalog.ttsModels.any { stateMachine.state(it.id).isInstalled }

    val hasInstalledVoicePack: Boolean
        get() = hasInstalledSTTModel && hasInstalledTTSModel

    val anyActiveDownload: Boolean
        get() = (ModelCatalog.all + customChatModels).any { stateMachine.state(it.id).isActive }

    val installedModels: List<ModelDescriptor>
        get() = (ModelCatalog.all + customChatModels).filter { stateMachine.state(it.id).isInstalled }

    val isWaitingForWiFi: Boolean
        get() = pendingDownloadIDs.isNotEmpty() && isOnMobileData && !allowsMobileData && !isOffline

    fun progress(models: List<ModelDescriptor>): DownloadPackProgress {
        var downloaded = 0L
        var total = 0L
        var bps = 0.0
        var isMoving = false
        var needsAttention = false
        for (model in models) {
            val st = stateMachine.state(model.id)
            val size = maxOf(model.downloadSize, st.totalBytes)
            total += size
            downloaded += minOf(size, st.bytesDownloaded)
            bps += st.bytesPerSecond ?: 0.0
            if (st.isActive) isMoving = true
            if (!st.isActive && !st.isInstalled) needsAttention = true
        }
        val complete = models.isNotEmpty() && models.all(::isInstalled)
        return DownloadPackProgress(
            downloadedBytes = downloaded,
            totalBytes = total,
            bytesPerSecond = bps,
            isComplete = complete,
            isStopped = needsAttention && !isMoving,
        )
    }

    fun requiredBytes(models: List<ModelDescriptor>): Long {
        val missing = models.filterNot(::isInstalled).sumOf { it.downloadSize }
        if (missing <= 0L) return 0L
        return (missing.toDouble() * MemoryBudgetGuard.diskHeadroomMultiplier).toLong() +
            MemoryBudgetGuard.diskSafetyFloorBytes
    }

    fun hasRoom(models: List<ModelDescriptor>): Boolean =
        storageSummary.freeDiskBytes <= 0L || storageSummary.freeDiskBytes >= requiredBytes(models)

    fun diskAssessment(model: ModelDescriptor): DiskSpaceAssessment =
        MemoryBudgetGuard.assessDiskSpace(model, storageSummary.freeDiskBytes)
}

/**
 * ViewModel managing curated on-device model downloads, pause/resume/cancel,
 * SHA-256 verification status, free-disk headroom checks, Wi-Fi/mobile-data policy,
 * active model switching, and cache cleanup.
 */
class ModelManagerViewModel(
    private val scope: CoroutineScope,
    private val downloadRuntime: ModelDownloadRuntime,
    private val llmRuntime: LLMRuntime,
    private val sttRuntime: STTRuntime,
    private val ttsRuntime: TTSRuntime,
    initialChatModelID: String = ModelCatalog.defaultChatModel.id,
    initialSTTModelID: String = ModelCatalog.defaultSTTModel.id,
    initialTTSModelID: String = ModelCatalog.defaultTTSModel.id,
    initialPendingDownloadIDs: List<String> = emptyList(),
    private val onSelectionChanged: ((ModelCategory, ModelDescriptor) -> Unit)? = null,
    private val onModelsChanged: (suspend () -> Unit)? = null,
    private val onPendingDownloadsChanged: ((List<String>) -> Unit)? = null,
    private val onWillDelete: (suspend (ModelDescriptor) -> Unit)? = null,
    private val customModelsProvider: () -> List<ModelDescriptor> = { emptyList() },
) {
    private val _uiState = MutableStateFlow(
        ModelManagerUiState(
            activeChatModelID = initialChatModelID,
            activeSTTModelID = initialSTTModelID,
            activeTTSModelID = initialTTSModelID,
            pendingDownloadIDs = initialPendingDownloadIDs,
        ),
    )
    val uiState: StateFlow<ModelManagerUiState> = _uiState.asStateFlow()

    private val downloadJobs = HashMap<String, Job>()
    private val activeDownloadTokens = HashMap<String, String>()
    private val pausedOrCancelledIDs = HashSet<String>()
    private var isInBackground = false

    private val canDownloadNow: Boolean
        get() {
            val s = _uiState.value
            return !s.isOffline && !s.isWaitingForWiFi && !isInBackground
        }

    suspend fun refresh() {
        val customChat = customModelsProvider()
        val installed = downloadRuntime.installedModels()
        val storage = downloadRuntime.storageSummary()
        val loadedChat = llmRuntime.loadedChatModelID()
        val loadedSTT = sttRuntime.loadedSTTModelID()
        val loadedTTS = ttsRuntime.loadedTTSModelID()

        _uiState.update { state ->
            state.copy(
                stateMachine = state.stateMachine.syncInstalledRecords(installed),
                customChatModels = customChat,
                hasCheckedFiles = true,
                storageSummary = storage,
                loadedChatModelID = loadedChat,
                loadedSTTModelID = loadedSTT,
                loadedTTSModelID = loadedTTS,
            )
        }
        for (category in ModelCategory.entries) {
            switchAwayFromMissingModel(category)
        }
    }

    private suspend fun switchAwayFromMissingModel(category: ModelCategory) {
        val s = _uiState.value
        val models = if (category == ModelCategory.CHAT) {
            ModelCatalog.chatModels + s.customChatModels
        } else {
            ModelCatalog.models(category)
        }
        val current = models.firstOrNull { s.isSelected(it) }
        if (current != null && s.isInstalled(current)) return
        val replacement = models.firstOrNull { s.isInstalled(it) } ?: return
        selectModel(replacement)
    }

    fun syncSelectedModels(chatID: String, sttID: String, ttsID: String) {
        _uiState.update {
            it.copy(activeChatModelID = chatID, activeSTTModelID = sttID, activeTTSModelID = ttsID)
        }
    }

    suspend fun connectionChanged(isOffline: Boolean, isOnMobileData: Boolean) {
        val prev = _uiState.value
        if (prev.isOffline == isOffline && prev.isOnMobileData == isOnMobileData) return
        _uiState.update { it.copy(isOffline = isOffline, isOnMobileData = isOnMobileData) }
        if (isOffline || _uiState.value.isWaitingForWiFi) {
            interruptDownloads()
        } else {
            resumePendingDownloads()
        }
    }

    suspend fun appWentToBackground() {
        isInBackground = true
        interruptDownloads()
    }

    suspend fun appCameBack() {
        isInBackground = false
        refresh()
        resumePendingDownloads()
    }

    suspend fun interruptDownloads() {
        val s = _uiState.value
        for (model in ModelCatalog.all) {
            if (s.state(model).canPause) {
                suspendDownload(model)
            }
        }
    }

    suspend fun resumePendingDownloads() {
        val pending = _uiState.value.pendingDownloadIDs.toList()
        for (id in pending) {
            if (!canDownloadNow) return
            val model = ModelCatalog.model(id) ?: continue
            val st = _uiState.value.state(model)
            if (st.isInstalled) {
                setPending(false, model)
            } else if (!st.isActive) {
                startDownload(model)
            }
        }
    }

    suspend fun requestDownloads(models: List<ModelDescriptor>, allowMobileData: Boolean = false) {
        if (allowMobileData) {
            _uiState.update { it.copy(allowsMobileData = true) }
        }
        for (model in models) {
            if (!_uiState.value.isInstalled(model)) {
                setPending(true, model)
            }
        }
        resumePendingDownloads()
    }

    private fun setPending(isPending: Boolean, model: ModelDescriptor) {
        val current = _uiState.value.pendingDownloadIDs
        if (current.contains(model.id) == isPending) return
        val updated = if (isPending) current + model.id else current.filterNot { it == model.id }
        _uiState.update { it.copy(pendingDownloadIDs = updated) }
        onPendingDownloadsChanged?.invoke(updated)
    }

    suspend fun startDownload(model: ModelDescriptor) {
        _uiState.update { it.copy(errorMessage = null, diskWarningMessage = null) }
        if (_uiState.value.isInstalled(model)) return
        setPending(true, model)

        if (_uiState.value.isOffline) {
            val msg = SalkRuntimeError.OfflineDownloadUnavailable.message
            _uiState.update { s ->
                s.copy(
                    errorMessage = msg,
                    stateMachine = s.stateMachine.apply(DownloadEvent.Fail(msg), model.id).first,
                )
            }
            return
        }

        val storage = downloadRuntime.storageSummary()
        _uiState.update { it.copy(storageSummary = storage) }
        if (!canDownloadNow ||
            !_uiState.value.pendingDownloadIDs.contains(model.id) ||
            _uiState.value.state(model).isActive
        ) {
            return
        }

        if (storage.freeDiskBytes > 0L) {
            val assessment = MemoryBudgetGuard.assessDiskSpace(model, storage.freeDiskBytes)
            if (!assessment.hasSufficientSpace) {
                val msg = SalkRuntimeError.InsufficientDiskSpace(
                    assessment.requiredFreeBytes,
                    assessment.availableFreeBytes,
                ).message
                setPending(false, model)
                _uiState.update { s ->
                    s.copy(
                        diskWarningMessage = msg,
                        stateMachine = s.stateMachine.apply(DownloadEvent.Fail(msg), model.id).first,
                    )
                }
                return
            }
        }

        downloadJobs[model.id]?.cancel()
        pausedOrCancelledIDs.remove(model.id)
        val downloadToken = UUID.randomUUID().toString()
        activeDownloadTokens[model.id] = downloadToken

        val prev = _uiState.value.state(model)
        val startEvent = if (prev.isPaused || prev.canResume) {
            DownloadEvent.Resume(model.downloadSize)
        } else {
            DownloadEvent.Enqueue(model.downloadSize)
        }
        _uiState.update { s ->
            s.copy(stateMachine = s.stateMachine.apply(startEvent, model.id).first)
        }

        val job = scope.launch {
            if (pausedOrCancelledIDs.contains(model.id) || activeDownloadTokens[model.id] != downloadToken) {
                cleanupToken(model.id, downloadToken)
                return@launch
            }

            val speedEstimator = DownloadSpeedEstimator()
            try {
                downloadRuntime.download(model).collect { update ->
                    if (pausedOrCancelledIDs.contains(model.id) || activeDownloadTokens[model.id] != downloadToken) {
                        throw CancellationException("Stopped")
                    }
                    val rate = if (update.bytesPerSecond > 0.0) {
                        update.bytesPerSecond
                    } else {
                        speedEstimator.record(update.bytesDownloaded, System.nanoTime() / 1_000_000_000.0)
                    }
                    val normalized = ModelDownloadProgress(
                        modelID = update.modelID,
                        bytesDownloaded = update.bytesDownloaded,
                        totalBytes = if (update.totalBytes > 0L) update.totalBytes else model.downloadSize,
                        fractionCompleted = update.fractionCompleted,
                        bytesPerSecond = rate,
                        isVerifying = update.isVerifying,
                    )
                    _uiState.update { s ->
                        s.copy(stateMachine = s.stateMachine.apply(DownloadEvent.Progress(normalized), model.id).first)
                    }
                }

                if (pausedOrCancelledIDs.contains(model.id) || activeDownloadTokens[model.id] != downloadToken) {
                    cleanupToken(model.id, downloadToken)
                    return@launch
                }

                val installed = downloadRuntime.installedModels()
                val record = installed[model.id]
                if (record != null) {
                    _uiState.update { s ->
                        s.copy(stateMachine = s.stateMachine.apply(DownloadEvent.HydrateInstalled(record), model.id).first)
                    }
                    setPending(false, model)
                    autoSelectIfNeeded(model)
                } else {
                    _uiState.update { s ->
                        s.copy(
                            stateMachine = s.stateMachine.apply(
                                DownloadEvent.Fail("The download stopped before the end."),
                                model.id,
                            ).first,
                        )
                    }
                }
            } catch (_: CancellationException) {
                // Handled explicitly by pause/cancel
            } catch (error: Throwable) {
                if (!pausedOrCancelledIDs.contains(model.id) && activeDownloadTokens[model.id] == downloadToken) {
                    val msg = error.message ?: "Download failed."
                    _uiState.update { s ->
                        s.copy(
                            errorMessage = msg,
                            stateMachine = s.stateMachine.apply(DownloadEvent.Fail(msg), model.id).first,
                        )
                    }
                }
            }

            cleanupToken(model.id, downloadToken)
            val updatedStorage = downloadRuntime.storageSummary()
            _uiState.update { it.copy(storageSummary = updatedStorage) }
            onModelsChanged?.invoke()
        }
        downloadJobs[model.id] = job
    }

    private fun cleanupToken(modelID: String, token: String) {
        if (activeDownloadTokens[modelID] == token) {
            downloadJobs.remove(modelID)
            activeDownloadTokens.remove(modelID)
        }
    }

    suspend fun pauseDownload(model: ModelDescriptor) {
        setPending(false, model)
        suspendDownload(model)
    }

    private suspend fun suspendDownload(model: ModelDescriptor) {
        pausedOrCancelledIDs.add(model.id)
        activeDownloadTokens.remove(model.id)
        val job = downloadJobs.remove(model.id)
        _uiState.update { s ->
            s.copy(stateMachine = s.stateMachine.apply(DownloadEvent.Pause, model.id).first)
        }
        downloadRuntime.pauseDownload(model.id)
        job?.cancel()
    }

    suspend fun resumeDownload(model: ModelDescriptor) {
        startDownload(model)
    }

    suspend fun cancelDownload(model: ModelDescriptor, clearPartialData: Boolean = true) {
        setPending(false, model)
        pausedOrCancelledIDs.add(model.id)
        activeDownloadTokens.remove(model.id)
        val job = downloadJobs.remove(model.id)
        _uiState.update { s ->
            s.copy(stateMachine = s.stateMachine.apply(DownloadEvent.Cancel(clearPartialData), model.id).first)
        }
        downloadRuntime.cancelDownload(model.id, clearPartialData)
        job?.cancel()
        val storage = downloadRuntime.storageSummary()
        _uiState.update { it.copy(storageSummary = storage) }
    }

    suspend fun deleteModel(model: ModelDescriptor) {
        _uiState.update { it.copy(errorMessage = null) }
        if (downloadJobs[model.id] != null) {
            cancelDownload(model, clearPartialData = true)
        }
        onWillDelete?.invoke(model)

        when (model.category) {
            ModelCategory.CHAT -> if (llmRuntime.loadedChatModelID() == model.id) llmRuntime.unloadChatModel()
            ModelCategory.STT -> if (sttRuntime.loadedSTTModelID() == model.id) sttRuntime.unloadSTTModel()
            ModelCategory.TTS -> if (ttsRuntime.loadedTTSModelID() == model.id) ttsRuntime.unloadTTSModel()
        }

        try {
            downloadRuntime.deleteModel(model)
            _uiState.update { s ->
                s.copy(stateMachine = s.stateMachine.apply(DownloadEvent.Delete, model.id).first)
            }
            refresh()
            onModelsChanged?.invoke()
        } catch (error: Throwable) {
            _uiState.update { it.copy(errorMessage = error.message ?: "Unable to delete model.") }
        }
    }

    suspend fun deleteAllModels() {
        for (model in _uiState.value.installedModels) {
            deleteModel(model)
            if (_uiState.value.errorMessage != null) return
        }
    }

    suspend fun selectModel(model: ModelDescriptor) {
        if (!_uiState.value.isInstalled(model)) return
        when (model.category) {
            ModelCategory.CHAT -> {
                if (_uiState.value.activeChatModelID != model.id) {
                    _uiState.update { it.copy(activeChatModelID = model.id) }
                    if (llmRuntime.loadedChatModelID() != null) {
                        llmRuntime.unloadChatModel()
                        _uiState.update { it.copy(loadedChatModelID = null) }
                    }
                }
            }
            ModelCategory.STT -> {
                if (_uiState.value.activeSTTModelID != model.id) {
                    _uiState.update { it.copy(activeSTTModelID = model.id) }
                    if (sttRuntime.loadedSTTModelID() != null) {
                        sttRuntime.unloadSTTModel()
                        _uiState.update { it.copy(loadedSTTModelID = null) }
                    }
                }
            }
            ModelCategory.TTS -> {
                if (_uiState.value.activeTTSModelID != model.id) {
                    _uiState.update { it.copy(activeTTSModelID = model.id) }
                    if (ttsRuntime.loadedTTSModelID() != null) {
                        ttsRuntime.unloadTTSModel()
                        _uiState.update { it.copy(loadedTTSModelID = null) }
                    }
                }
            }
        }
        onSelectionChanged?.invoke(model.category, model)
        onModelsChanged?.invoke()
    }

    suspend fun clearCaches() {
        _uiState.update { it.copy(isClearingCaches = true, errorMessage = null) }
        try {
            downloadRuntime.clearCaches()
            val storage = downloadRuntime.storageSummary()
            _uiState.update { it.copy(storageSummary = storage) }
            onModelsChanged?.invoke()
        } catch (error: Throwable) {
            _uiState.update {
                it.copy(errorMessage = "Salk couldn't clear its temporary files. ${error.message.orEmpty()}")
            }
        } finally {
            _uiState.update { it.copy(isClearingCaches = false) }
        }
    }

    suspend fun waitForDownload(modelID: String) {
        downloadJobs[modelID]?.join()
    }

    suspend fun waitForActiveDownloads() {
        downloadJobs.values.toList().forEach { it.join() }
    }

    fun dismissMessages() {
        _uiState.update { it.copy(errorMessage = null, diskWarningMessage = null) }
    }

    private fun autoSelectIfNeeded(model: ModelDescriptor) {
        val s = _uiState.value
        when (model.category) {
            ModelCategory.CHAT -> {
                if (!s.stateMachine.state(s.activeChatModelID).isInstalled) {
                    _uiState.update { it.copy(activeChatModelID = model.id) }
                    onSelectionChanged?.invoke(ModelCategory.CHAT, model)
                }
            }
            ModelCategory.STT -> {
                if (!s.stateMachine.state(s.activeSTTModelID).isInstalled) {
                    _uiState.update { it.copy(activeSTTModelID = model.id) }
                    onSelectionChanged?.invoke(ModelCategory.STT, model)
                }
            }
            ModelCategory.TTS -> {
                if (!s.stateMachine.state(s.activeTTSModelID).isInstalled) {
                    _uiState.update { it.copy(activeTTSModelID = model.id) }
                    onSelectionChanged?.invoke(ModelCategory.TTS, model)
                }
            }
        }
    }
}
