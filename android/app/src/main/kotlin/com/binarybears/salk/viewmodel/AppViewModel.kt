package com.binarybears.salk.viewmodel

import android.net.Uri
import com.binarybears.salk.core.catalog.ModelCategory
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.domain.AcceleratorClass
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.CustomModelCompatibility
import com.binarybears.salk.core.domain.CustomModelEntry
import com.binarybears.salk.core.domain.CustomModelPrecheckResult
import com.binarybears.salk.core.domain.DeviceBenchmarkResult
import com.binarybears.salk.core.domain.DeviceRecommender
import com.binarybears.salk.core.domain.HardwareBackendMode
import com.binarybears.salk.core.domain.KnowledgeChunk
import com.binarybears.salk.core.domain.KnowledgePack
import com.binarybears.salk.core.domain.RuntimeDiagnostics
import com.binarybears.salk.core.domain.SupertonicVoice
import com.binarybears.salk.core.domain.UserMemoryFormatter
import com.binarybears.salk.core.domain.UserMemorySection
import com.binarybears.salk.core.domain.VoicePacePreset
import com.binarybears.salk.core.domain.VoicePauseTolerance
import com.binarybears.salk.core.memory.MemoryBudgetGuard
import com.binarybears.salk.core.memory.MemoryPressureLevel
import com.binarybears.salk.core.memory.MemoryRecoveryAction
import com.binarybears.salk.core.protocols.AudioPipeline
import com.binarybears.salk.core.protocols.KnowledgeRuntime
import com.binarybears.salk.core.protocols.LLMRuntime
import com.binarybears.salk.core.protocols.ModelDownloadProgress
import com.binarybears.salk.core.protocols.ModelDownloadRuntime
import com.binarybears.salk.core.protocols.RuntimeLifecycle
import com.binarybears.salk.core.protocols.STTRuntime
import com.binarybears.salk.core.protocols.TTSRuntime
import com.binarybears.salk.core.protocols.WebSearchRuntime
import com.binarybears.salk.persistence.ConversationStore
import com.binarybears.salk.persistence.PreferencesStore
import com.binarybears.salk.runtime.BackgroundReplyNotifier
import com.binarybears.salk.runtime.CustomModelManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** Progress state for customizable startup preloading of on-device services. */
data class StartupPreloadState(
    val isRunning: Boolean = false,
    val isOverlayDismissed: Boolean = false,
    val currentStepLabel: String = "",
    val completedSteps: Int = 0,
    val totalSteps: Int = 0,
) {
    val progress: Float
        get() = if (totalSteps <= 0) 1f else (completedSteps.toFloat() / totalSteps.toFloat()).coerceIn(0f, 1f)

    val showSplashOverlay: Boolean
        get() = isRunning && !isOverlayDismissed
}

data class AppUiState(
    val preferences: AppPreferences,
    val diagnostics: RuntimeDiagnostics,
    val memorySections: List<UserMemorySection> = emptyList(),
    val knowledgePacks: List<KnowledgePack> = emptyList(),
    val isImportingKnowledgePack: Boolean = false,
    val knowledgeImportError: String? = null,
    val customModels: List<CustomModelEntry> = emptyList(),
    val customModelPrecheck: CustomModelPrecheckResult? = null,
    val isPrecheckingCustomModel: Boolean = false,
    val customModelDownloadProgress: ModelDownloadProgress? = null,
    val isImportingCustomModel: Boolean = false,
    val customModelError: String? = null,
    val deviceBenchmark: DeviceBenchmarkResult? = null,
    val isRunningDeviceCheck: Boolean = false,
    val isNpuHardwareAvailable: Boolean = false,
    val startupPreload: StartupPreloadState = StartupPreloadState(),
    val loadingPreviewVoice: SupertonicVoice? = null,
    val playingPreviewVoice: SupertonicVoice? = null,
    val isOffline: Boolean = false,
    val isOnMobileData: Boolean = false,
    val memoryWarningBanner: String? = null,
    val isBootstrapped: Boolean = false,
    val showOnboarding: Boolean = !preferences.hasCompletedOnboarding,
    val isFeatureTourPresented: Boolean = false,
    val isVoiceSheetPresented: Boolean = false,
    val isModelManagerPresented: Boolean = false,
    val isSettingsPresented: Boolean = false,
    val isVoiceHintDismissed: Boolean = false,
)

/**
 * Top-level application coordinator wiring SalkCore runtime protocols, local SQLite persistence,
 * memory pressure recovery, connectivity monitoring, onboarding, and Android foreground/background hygiene.
 */
class AppViewModel(
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val llmRuntime: LLMRuntime,
    private val sttRuntime: STTRuntime,
    private val ttsRuntime: TTSRuntime,
    private val downloadRuntime: ModelDownloadRuntime,
    val audioPipeline: AudioPipeline,
    private val lifecycleRuntime: RuntimeLifecycle,
    private val webSearchRuntime: WebSearchRuntime? = null,
    val conversationStore: ConversationStore,
    private val preferencesStore: PreferencesStore,
    private val backgroundNotifier: BackgroundReplyNotifier? = null,
    physicalMemoryBytes: Long = 8_589_934_592L,
    clipboardCopy: (String) -> Unit = {},
    private val knowledgeRuntime: KnowledgeRuntime? = null,
    private val knowledgeUriImporter: (suspend (Uri) -> KnowledgePack)? = null,
    private val deviceBenchmarkRunner: (suspend () -> DeviceBenchmarkResult)? = null,
    private val isNpuHardwareAvailable: Boolean = false,
    private val onHardwareRoutingChanged: ((HardwareBackendMode, Boolean) -> Unit)? = null,
    private val customModelManager: CustomModelManager? = null,
) {
    private val initialPrefs = preferencesStore.load()
    private val initialProfile = MemoryBudgetGuard.evaluateDeviceMemory(
        physicalMemoryBytes = physicalMemoryBytes,
        availableMemoryBytes = physicalMemoryBytes / 2L,
        freeDiskSpaceBytes = 0L,
    )

    init {
        onHardwareRoutingChanged?.invoke(initialPrefs.hardwareBackendMode, initialPrefs.diskAssistedContext)
    }

    private val _uiState = MutableStateFlow(
        AppUiState(
            preferences = initialPrefs,
            diagnostics = RuntimeDiagnostics(memoryProfile = initialProfile),
            memorySections = UserMemoryFormatter.groupBySection(conversationStore.fetchMemoryItems()),
            customModels = customModelManager?.listCustomModels().orEmpty(),
            isNpuHardwareAvailable = isNpuHardwareAvailable,
            showOnboarding = !initialPrefs.hasCompletedOnboarding,
            isVoiceHintDismissed = preferencesStore.isVoiceHintDismissed(),
        ),
    )
    val uiState: StateFlow<AppUiState> = _uiState.asStateFlow()

    val chatViewModel: ChatViewModel = ChatViewModel(
        scope = scope,
        llmRuntime = llmRuntime,
        ttsRuntime = ttsRuntime,
        downloadRuntime = downloadRuntime,
        audioPipeline = audioPipeline,
        store = conversationStore,
        preferencesProvider = { _uiState.value.preferences },
        resolvedContextTokensProvider = { resolvedContextWindowPreset().tokenCount },
        webSearchRuntime = webSearchRuntime,
        isOfflineProvider = { _uiState.value.isOffline },
        onWebSearchModeChanged = { mode ->
            updatePreferences { it.copy(webSearchMode = mode) }
        },
        onMemoryChanged = { refreshMemory() },
        onReplyDelivered = { title, preview -> handleReplyDelivered(title, preview) },
        clipboardCopy = clipboardCopy,
        onStatsUpdated = { refreshDiagnostics() },
        knowledgeRuntime = knowledgeRuntime,
        chatModelResolver = { prefs -> resolvedChatModel(prefs) },
    )

    val modelManagerViewModel: ModelManagerViewModel = ModelManagerViewModel(
        scope = scope,
        downloadRuntime = downloadRuntime,
        llmRuntime = llmRuntime,
        sttRuntime = sttRuntime,
        ttsRuntime = ttsRuntime,
        initialChatModelID = initialPrefs.selectedChatModelID,
        initialSTTModelID = initialPrefs.selectedSTTModelID,
        initialTTSModelID = initialPrefs.selectedTTSModelID,
        initialPendingDownloadIDs = initialPrefs.pendingDownloadIDs,
        onSelectionChanged = { category, descriptor ->
            updatePreferences { prefs ->
                when (category) {
                    ModelCategory.CHAT -> prefs.copy(selectedChatModelID = descriptor.id)
                    ModelCategory.STT -> prefs.copy(selectedSTTModelID = descriptor.id)
                    ModelCategory.TTS -> prefs.copy(selectedTTSModelID = descriptor.id)
                }
            }
        },
        onModelsChanged = {
            refreshCustomModels()
            refreshDiagnostics()
        },
        onPendingDownloadsChanged = { ids ->
            updatePreferences { it.copy(pendingDownloadIDs = ids) }
        },
        onWillDelete = { model -> stopUsing(model) },
        customModelsProvider = { customModelManager?.customModelDescriptors().orEmpty() },
    )

    val voiceLoopViewModel: VoiceLoopViewModel = VoiceLoopViewModel(
        scope = scope,
        llmRuntime = llmRuntime,
        sttRuntime = sttRuntime,
        ttsRuntime = ttsRuntime,
        downloadRuntime = downloadRuntime,
        audioPipeline = audioPipeline,
        preferencesProvider = { _uiState.value.preferences },
        resolvedContextTokensProvider = { resolvedContextWindowPreset().tokenCount },
        conversationContextProvider = { chatViewModel.prepareVoiceTurn() },
        onVoiceTurnCompleted = { userText, assistantText, thinking, stats ->
            chatViewModel.recordVoiceTurn(userText, assistantText, thinking, stats)
        },
        onDictationCompleted = { transcript ->
            val currentDraft = chatViewModel.uiState.value.draftText
            val updated = if (currentDraft.isBlank()) transcript else "$currentDraft $transcript"
            chatViewModel.setDraftText(updated)
        },
        onDiagnosticsChanged = { refreshDiagnostics() },
        chatModelResolver = { prefs -> resolvedChatModel(prefs) },
    )

    private val lifecycleMutex = Mutex()
    private var latestForeground: Boolean = true
    private var isContinuingInBackground: Boolean = false
    private var startupPreloadJob: Job? = null
    private var voicePreviewJob: Job? = null
    private var customModelDownloadJob: Job? = null

    /** Resolves the active chat model including installed experimental custom GGUF models. */
    fun resolvedChatModel(prefs: AppPreferences = _uiState.value.preferences): ModelDescriptor {
        val customDescriptors = customModelManager?.customModelDescriptors().orEmpty()
        return prefs.resolvedChatModel(customDescriptors)
    }

    fun updatePreferences(transform: (AppPreferences) -> AppPreferences) {
        val oldValue = _uiState.value.preferences
        val newValue = transform(oldValue)
        if (newValue == oldValue) return

        _uiState.update { it.copy(preferences = newValue) }
        preferencesStore.save(newValue)
        modelManagerViewModel.syncSelectedModels(
            chatID = newValue.selectedChatModelID,
            sttID = newValue.selectedSTTModelID,
            ttsID = newValue.selectedTTSModelID,
        )

        val routingChanged = newValue.hardwareBackendMode != oldValue.hardwareBackendMode ||
            newValue.diskAssistedContext != oldValue.diskAssistedContext
        if (routingChanged) {
            onHardwareRoutingChanged?.invoke(newValue.hardwareBackendMode, newValue.diskAssistedContext)
        }

        val needsReload = newValue.contextWindow != oldValue.contextWindow ||
            newValue.contextWindowAuto != oldValue.contextWindowAuto ||
            newValue.diskAssistedContext != oldValue.diskAssistedContext ||
            newValue.hardwareBackendMode != oldValue.hardwareBackendMode ||
            newValue.kvCacheMode != oldValue.kvCacheMode
        scope.launch {
            if (needsReload && llmRuntime.loadedChatModelID() != null) {
                chatViewModel.cancelGeneration()
                llmRuntime.unloadChatModel()
                refreshDiagnostics()
            }
            chatViewModel.refreshContextBudget()
        }
    }

    fun setHardwareBackendMode(mode: HardwareBackendMode) {
        updatePreferences { it.copy(hardwareBackendMode = mode) }
    }

    fun setVoicePace(pace: VoicePacePreset) {
        updatePreferences { it.copy(voicePace = pace, ttsSpeed = pace.speedMultiplier) }
    }

    fun setVoicePauseTolerance(tolerance: VoicePauseTolerance) {
        updatePreferences { it.copy(voicePauseTolerance = tolerance) }
    }

    /**
     * Resolves the target context window preset: when `contextWindowAuto` is enabled,
     * dynamically measures physical + live available RAM for the selected model & KV cache;
     * otherwise honors the user's manual preset clamped to the device's physical RAM ceiling.
     */
    fun resolvedContextWindowPreset(
        prefs: AppPreferences = _uiState.value.preferences,
        diag: RuntimeDiagnostics = _uiState.value.diagnostics,
    ): com.binarybears.salk.core.memory.ContextWindowPreset {
        val profile = diag.memoryProfile
        return if (prefs.contextWindowAuto) {
            MemoryBudgetGuard.optimalContextWindow(
                physicalMemoryBytes = profile.physicalMemoryBytes,
                availableMemoryBytes = profile.availableMemoryBytes,
                model = resolvedChatModel(prefs),
                kvCacheMode = prefs.kvCacheMode,
                modelAlreadyLoaded = diag.activeChatModelID != null,
                allowDiskExtension = prefs.diskAssistedContext,
                freeDiskSpaceBytes = profile.freeDiskSpaceBytes,
            )
        } else {
            prefs.contextWindow.clamped(
                physicalMemoryBytes = profile.physicalMemoryBytes,
                allowDiskExtension = prefs.diskAssistedContext,
                freeDiskSpaceBytes = profile.freeDiskSpaceBytes,
            )
        }
    }

    suspend fun bootstrap() {
        if (_uiState.value.isBootstrapped) return
        _uiState.update { it.copy(isBootstrapped = true) }

        runCatching { lifecycleRuntime.startIfNeeded() }
        modelManagerViewModel.refresh()
        refreshDiagnostics()
        refreshKnowledgePacks()

        val diag = _uiState.value.diagnostics
        val prefs = _uiState.value.preferences
        // Upgrade untouched legacy v1 preload defaults (TTS-only) to full voice + chat startup preload.
        if (!prefs.hasCustomizedStartupPreload &&
            prefs.preloadTTSOnLaunch &&
            !prefs.preloadSTTOnLaunch &&
            !prefs.preloadLLMOnLaunch
        ) {
            updatePreferences {
                it.copy(
                    preloadTTSOnLaunch = true,
                    preloadSTTOnLaunch = true,
                    preloadLLMOnLaunch = true,
                )
            }
        }
        if (!prefs.hasCompletedOnboarding && diag.memoryProfile.isBelowRecommendedRAM) {
            updatePreferences {
                it.copy(
                    selectedChatModelID = diag.memoryProfile.recommendedChatModelID,
                    contextWindow = com.binarybears.salk.core.memory.ContextWindowPreset.recommended(
                        diag.memoryProfile.physicalMemoryBytes,
                    ),
                )
            }
        }

        if (modelManagerViewModel.uiState.value.hasInstalledChatModel &&
            _uiState.value.preferences.hasCompletedOnboarding
        ) {
            _uiState.update {
                it.copy(
                    showOnboarding = false,
                    isFeatureTourPresented = !it.preferences.hasSeenFeatureTour,
                )
            }
        }

        chatViewModel.refreshContextBudget()
        modelManagerViewModel.resumePendingDownloads()

        if (!_uiState.value.showOnboarding) {
            launchStartupPreload()
        }
    }

    fun dismissStartupPreloadOverlay() {
        _uiState.update { state ->
            state.copy(startupPreload = state.startupPreload.copy(isOverlayDismissed = true))
        }
    }

    /**
     * Preloads the user-selected local engines (TTS / STT / Chat LLM) on launch with a Solar
     * warm-up animation. Heavy LLM preloading is automatically skipped if free RAM is critical.
     */
    fun launchStartupPreload() {
        startupPreloadJob?.cancel()
        startupPreloadJob = scope.launch {
            runStartupPreload()
        }
    }

    internal suspend fun runStartupPreload() {
        val prefs = _uiState.value.preferences
        val diag = _uiState.value.diagnostics
        val criticalMemory = MemoryBudgetGuard.isCriticalAvailableMemory(diag.memoryProfile.availableMemoryBytes)
        val belowRecommendedPhysicalRam = diag.memoryProfile.isBelowRecommendedRAM

        val steps = ArrayList<Pair<String, suspend () -> Unit>>(3)
        if (prefs.preloadTTSOnLaunch) {
            val ttsModel = prefs.resolvedTTSModel
            if (downloadRuntime.isInstalled(ttsModel.id) && ttsRuntime.loadedTTSModelID() != ttsModel.id) {
                steps.add(
                    "Warming up voice playback…" to {
                        ttsRuntime.loadTTSModel(ttsModel, prefs.selectedVoice)
                    },
                )
            }
        }
        if (prefs.preloadSTTOnLaunch && !criticalMemory) {
            val sttModel = prefs.resolvedSTTModel
            if (downloadRuntime.isInstalled(sttModel.id) && sttRuntime.loadedSTTModelID() != sttModel.id) {
                steps.add(
                    "Warming up speech recognition…" to {
                        sttRuntime.loadSTTModel(sttModel)
                    },
                )
            }
        }
        if (prefs.preloadLLMOnLaunch && !criticalMemory && !belowRecommendedPhysicalRam) {
            val chatModel = resolvedChatModel(prefs)
            if (downloadRuntime.isInstalled(chatModel.id) && llmRuntime.loadedChatModelID() != chatModel.id) {
                val targetContext = resolvedContextWindowPreset(prefs, diag).tokenCount
                steps.add(
                    "Warming up ${chatModel.friendlyName}…" to {
                        llmRuntime.loadChatModel(chatModel, targetContext, prefs.kvCachePolicy)
                    },
                )
            }
        }

        if (steps.isEmpty()) {
            _uiState.update { it.copy(startupPreload = StartupPreloadState()) }
            return
        }

        _uiState.update {
            it.copy(
                startupPreload = StartupPreloadState(
                    isRunning = true,
                    isOverlayDismissed = false,
                    currentStepLabel = steps.first().first,
                    completedSteps = 0,
                    totalSteps = steps.size,
                ),
            )
        }

        try {
            steps.forEachIndexed { index, (label, loader) ->
                _uiState.update { state ->
                    state.copy(
                        startupPreload = state.startupPreload.copy(
                            currentStepLabel = label,
                            completedSteps = index,
                            totalSteps = steps.size,
                        ),
                    )
                }
                runCatching { loader() }
                refreshDiagnostics()
            }
            _uiState.update { state ->
                state.copy(
                    startupPreload = state.startupPreload.copy(
                        currentStepLabel = "Ready",
                        completedSteps = steps.size,
                        totalSteps = steps.size,
                    ),
                )
            }
        } catch (_: CancellationException) {
            // Cancelled cleanly on backgrounding
        } finally {
            _uiState.update { state ->
                state.copy(startupPreload = StartupPreloadState())
            }
            chatViewModel.refreshContextBudget()
        }
    }

    /** Serializes foreground/background transitions so rapid lock/unlock never races. */
    suspend fun handleAppLifecycle(isForeground: Boolean) {
        latestForeground = isForeground
        lifecycleMutex.withLock {
            if (latestForeground != isForeground) return
            if (!isForeground) {
                startupPreloadJob?.cancel()
                startupPreloadJob = null
                stopVoicePreview()
                _uiState.update { it.copy(startupPreload = StartupPreloadState()) }
                chatViewModel.stopReadAloud()
                if (voiceLoopViewModel.uiState.value.state.isActive) {
                    voiceLoopViewModel.stopSession()
                }
                if (voiceLoopViewModel.uiState.value.isPushToTalkRecording) {
                    voiceLoopViewModel.cancelPushToTalk()
                }
                modelManagerViewModel.appWentToBackground()

                val allowBgReply = _uiState.value.preferences.backgroundRepliesEnabled &&
                    chatViewModel.uiState.value.isGenerating
                if (allowBgReply) {
                    isContinuingInBackground = true
                    backgroundNotifier?.onBackgroundGenerationStarted()
                } else {
                    isContinuingInBackground = false
                    chatViewModel.cancelGeneration()
                    backgroundNotifier?.onBackgroundGenerationStopped()
                    lifecycleRuntime.pauseForBackground()
                }
                refreshDiagnostics()
            } else {
                isContinuingInBackground = false
                backgroundNotifier?.clearDeliveredNotifications()
                lifecycleRuntime.resumeFromBackground()
                modelManagerViewModel.appCameBack()
                refreshDiagnostics()
            }
        }
    }

    private fun handleReplyDelivered(conversationTitle: String, replyPreview: String) {
        if (!latestForeground && _uiState.value.preferences.backgroundRepliesEnabled) {
            isContinuingInBackground = false
            backgroundNotifier?.onBackgroundReplyDelivered(conversationTitle, replyPreview)
            scope.launch {
                lifecycleMutex.withLock {
                    if (!latestForeground && !chatViewModel.uiState.value.isGenerating) {
                        lifecycleRuntime.pauseForBackground()
                        refreshDiagnostics()
                    }
                }
            }
        }
    }

    suspend fun updateConnectivity(isOffline: Boolean, isOnMobileData: Boolean) {
        _uiState.update { it.copy(isOffline = isOffline, isOnMobileData = isOnMobileData) }
        modelManagerViewModel.connectionChanged(isOffline, isOnMobileData)
    }

    fun completeOnboarding(firstQuestion: String? = null) {
        updatePreferences { it.copy(hasCompletedOnboarding = true) }
        val shouldShowTour = !_uiState.value.preferences.hasSeenFeatureTour && firstQuestion.isNullOrBlank()
        _uiState.update {
            it.copy(
                showOnboarding = false,
                isFeatureTourPresented = shouldShowTour,
            )
        }
        val trimmed = firstQuestion?.trim().orEmpty()
        if (trimmed.isNotEmpty()) {
            scope.launch { chatViewModel.sendMessage(trimmed) }
        }
    }

    fun showFeatureTour() {
        _uiState.update { it.copy(isSettingsPresented = false, isFeatureTourPresented = true) }
    }

    fun completeFeatureTour() {
        updatePreferences { it.copy(hasSeenFeatureTour = true) }
        _uiState.update { it.copy(isFeatureTourPresented = false) }
    }

    private suspend fun stopUsing(model: ModelDescriptor) {
        if (model.category == ModelCategory.CHAT) {
            chatViewModel.cancelGeneration()
        }
        if (model.category == ModelCategory.TTS) {
            chatViewModel.stopReadAloud()
        }
        if (voiceLoopViewModel.uiState.value.state.isActive) {
            voiceLoopViewModel.stopSession()
        }
        if (model.category == ModelCategory.STT && voiceLoopViewModel.uiState.value.isPushToTalkRecording) {
            voiceLoopViewModel.cancelPushToTalk()
        }
    }

    suspend fun refreshDiagnostics() {
        val diag = lifecycleRuntime.diagnostics()
        _uiState.update { it.copy(diagnostics = diag) }
    }

    suspend fun handleMemoryPressure(level: MemoryPressureLevel) {
        val actions = lifecycleRuntime.handleMemoryPressure(level)
        modelManagerViewModel.refresh()
        refreshDiagnostics()
        if (actions.contains(MemoryRecoveryAction.UNLOAD_LLM)) {
            _uiState.update {
                it.copy(
                    memoryWarningBanner = "Your phone needed memory, so Salk is resting. It wakes up automatically with a safe context size when you send a message.",
                )
            }
        }
    }

    fun dismissMemoryWarningBanner() {
        _uiState.update { it.copy(memoryWarningBanner = null) }
    }

    fun toggleThinking() {
        updatePreferences { it.copy(enableThinking = !it.enableThinking) }
    }

    fun setVoiceSheetPresented(presented: Boolean) {
        _uiState.update { it.copy(isVoiceSheetPresented = presented) }
    }

    fun setModelManagerPresented(presented: Boolean) {
        _uiState.update { it.copy(isModelManagerPresented = presented) }
    }

    fun setSettingsPresented(presented: Boolean) {
        _uiState.update { it.copy(isSettingsPresented = presented) }
    }

    fun previewVoice(voice: SupertonicVoice) {
        val state = _uiState.value
        if (state.playingPreviewVoice == voice || state.loadingPreviewVoice == voice) {
            stopVoicePreview()
            return
        }
        stopVoicePreview()
        val prefs = _uiState.value.preferences
        val ttsModel = prefs.resolvedTTSModel
        voicePreviewJob = scope.launch {
            _uiState.update { it.copy(loadingPreviewVoice = voice, playingPreviewVoice = null) }
            try {
                chatViewModel.stopReadAloud()
                if (!downloadRuntime.isInstalled(ttsModel.id)) return@launch
                ttsRuntime.loadTTSModel(ttsModel, voice)
                val sample = "Hi, I'm ${voice.firstName}. Everything I say runs privately on your phone."
                val audio = ttsRuntime.synthesize(sample, voice, prefs.ttsSpeed)
                _uiState.update { it.copy(loadingPreviewVoice = null, playingPreviewVoice = voice) }
                audioPipeline.enqueuePlayback(audio)
                audioPipeline.waitForPlaybackCompletion()
            } catch (_: CancellationException) {
                // Stopped by user
            } catch (_: Throwable) {
                // Ignore preview errors quietly
            } finally {
                _uiState.update { current ->
                    if (current.loadingPreviewVoice == voice || current.playingPreviewVoice == voice) {
                        current.copy(loadingPreviewVoice = null, playingPreviewVoice = null)
                    } else {
                        current
                    }
                }
            }
        }
    }

    fun stopVoicePreview() {
        voicePreviewJob?.cancel()
        voicePreviewJob = null
        val hadPreview = _uiState.value.loadingPreviewVoice != null || _uiState.value.playingPreviewVoice != null
        _uiState.update { it.copy(loadingPreviewVoice = null, playingPreviewVoice = null) }
        if (hadPreview) {
            scope.launch { runCatching { audioPipeline.stopPlaybackImmediately() } }
        }
    }

    fun refreshMemory() {
        val grouped = UserMemoryFormatter.groupBySection(conversationStore.fetchMemoryItems())
        _uiState.update { it.copy(memorySections = grouped) }
    }

    fun deleteMemoryItem(id: String) {
        conversationStore.deleteMemoryItem(id)
        refreshMemory()
    }

    fun deleteMemorySection(section: String) {
        conversationStore.deleteMemorySection(section)
        refreshMemory()
    }

    fun deleteAllMemory() {
        conversationStore.deleteAllMemory()
        refreshMemory()
    }

    suspend fun refreshKnowledgePacks() {
        val runtime = knowledgeRuntime ?: return
        val packs = runCatching { runtime.listPacks() }.getOrDefault(emptyList())
        _uiState.update { it.copy(knowledgePacks = packs) }
    }

    suspend fun importKnowledgeUri(uri: Uri): KnowledgePack? {
        val importer = knowledgeUriImporter
        if (importer == null) {
            _uiState.update { it.copy(knowledgeImportError = "Document import is unavailable right now.") }
            return null
        }
        _uiState.update { it.copy(isImportingKnowledgePack = true, knowledgeImportError = null) }
        return try {
            val pack = importer.invoke(uri)
            refreshKnowledgePacks()
            pack
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            val message = error.message?.takeIf { it.isNotBlank() } ?: "Couldn't import that manual."
            _uiState.update { it.copy(knowledgeImportError = message) }
            null
        } finally {
            _uiState.update { it.copy(isImportingKnowledgePack = false) }
        }
    }

    suspend fun importKnowledgeText(
        title: String,
        rawText: String,
        sourceType: String = "txt",
    ): KnowledgePack? {
        val runtime = knowledgeRuntime
        if (runtime == null) {
            _uiState.update { it.copy(knowledgeImportError = "Knowledge packs are unavailable right now.") }
            return null
        }
        _uiState.update { it.copy(isImportingKnowledgePack = true, knowledgeImportError = null) }
        return try {
            val pack = runtime.importTextDocument(title = title, rawText = rawText, sourceType = sourceType)
            refreshKnowledgePacks()
            pack
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            val message = error.message?.takeIf { it.isNotBlank() } ?: "Couldn't import that document."
            _uiState.update { it.copy(knowledgeImportError = message) }
            null
        } finally {
            _uiState.update { it.copy(isImportingKnowledgePack = false) }
        }
    }

    suspend fun setKnowledgePackEnabled(packId: String, enabled: Boolean) {
        val runtime = knowledgeRuntime ?: return
        runCatching { runtime.setPackEnabled(packId, enabled) }
        refreshKnowledgePacks()
    }

    suspend fun deleteKnowledgePack(packId: String) {
        val runtime = knowledgeRuntime ?: return
        runCatching { runtime.deletePack(packId) }
        refreshKnowledgePacks()
    }

    suspend fun loadKnowledgeChunks(packId: String): List<KnowledgeChunk> {
        val runtime = knowledgeRuntime ?: return emptyList()
        return runCatching { runtime.listChunks(packId) }.getOrDefault(emptyList())
    }

    suspend fun exportKnowledgePack(packId: String): Result<Pair<String, String>> {
        val runtime = knowledgeRuntime
            ?: return Result.failure(IllegalStateException("Knowledge packs are unavailable right now."))
        return runtime.exportPackToSalkPack(packId)
    }

    suspend fun exportKnowledgePackFile(packId: String, cacheDir: File): Result<File> {
        return exportKnowledgePack(packId).mapCatching { (filename, payload) ->
            val dir = File(cacheDir, "shared-packs").apply { mkdirs() }
            val outFile = File(dir, filename)
            outFile.writeText(payload, Charsets.UTF_8)
            outFile
        }
    }

    fun dismissKnowledgeImportError() {
        _uiState.update { it.copy(knowledgeImportError = null) }
    }

    suspend fun runDeviceCheck(applyRecommendations: Boolean = false): DeviceBenchmarkResult {
        _uiState.update { it.copy(isRunningDeviceCheck = true) }
        return try {
            val result = deviceBenchmarkRunner?.invoke() ?: run {
                val profile = _uiState.value.diagnostics.memoryProfile
                val fallbackAccelerator = if (isNpuHardwareAvailable) {
                    AcceleratorClass.AI_CHIP
                } else {
                    AcceleratorClass.FAST_GPU
                }
                DeviceRecommender.evaluate(
                    accelerator = fallbackAccelerator,
                    computeScoreMs = 120L,
                    memoryScoreMs = 80L,
                    physicalRamBytes = profile.physicalMemoryBytes,
                    availableRamBytes = profile.availableMemoryBytes,
                    freeStorageBytes = profile.freeDiskSpaceBytes,
                )
            }
            _uiState.update { it.copy(deviceBenchmark = result) }
            if (applyRecommendations) {
                applyDeviceRecommendations(result)
            }
            result
        } finally {
            _uiState.update { it.copy(isRunningDeviceCheck = false) }
        }
    }

    fun applyDeviceRecommendations(
        result: DeviceBenchmarkResult,
        preferLongerChats: Boolean = false,
        forceResetBudgets: Boolean = false,
    ) {
        updatePreferences { prefs ->
            val applyCalibratedBudgets = !prefs.hasUserCustomizedBudgets || forceResetBudgets
            val canPreloadChat = result.recommendedPreloadChat ||
                result.physicalRamBytes >= MemoryBudgetGuard.recommendedMinimumPhysicalRAMBytes
            prefs.copy(
                selectedChatModelID = result.recommendedChatModelID,
                contextWindowAuto = true,
                diskAssistedContext = preferLongerChats || !result.recommendedFastMode,
                preloadTTSOnLaunch = result.recommendedPreloadVoiceOnLaunch,
                preloadSTTOnLaunch = result.recommendedPreloadVoiceOnLaunch,
                preloadLLMOnLaunch = canPreloadChat,
                reasoningBudget = if (applyCalibratedBudgets) {
                    result.recommendedReasoningBudget
                } else {
                    prefs.reasoningBudget
                },
                maxResponseTokens = if (applyCalibratedBudgets) {
                    result.recommendedMaxResponseTokens
                } else {
                    prefs.maxResponseTokens
                },
                hasUserCustomizedBudgets = if (forceResetBudgets) false else prefs.hasUserCustomizedBudgets,
                hasRunDeviceCheck = true,
            )
        }
    }

    fun setCustomReasoningBudget(tokens: Int) {
        val clamped = tokens.coerceIn(256, 4096)
        updatePreferences {
            it.copy(
                reasoningBudget = clamped,
                hasUserCustomizedBudgets = true,
            )
        }
    }

    fun setCustomMaxResponseTokens(tokens: Int) {
        val clamped = tokens.coerceIn(256, 8192)
        updatePreferences {
            it.copy(
                maxResponseTokens = clamped,
                hasUserCustomizedBudgets = true,
            )
        }
    }

    fun resetBudgetsToPhoneCheckDefaults() {
        val benchmark = _uiState.value.deviceBenchmark ?: run {
            val profile = _uiState.value.diagnostics.memoryProfile
            val accelerator = if (isNpuHardwareAvailable) {
                AcceleratorClass.AI_CHIP
            } else {
                AcceleratorClass.FAST_GPU
            }
            DeviceRecommender.evaluate(
                accelerator = accelerator,
                computeScoreMs = 120L,
                memoryScoreMs = 80L,
                physicalRamBytes = profile.physicalMemoryBytes,
                availableRamBytes = profile.availableMemoryBytes,
                freeStorageBytes = profile.freeDiskSpaceBytes,
            )
        }
        updatePreferences {
            it.copy(
                reasoningBudget = benchmark.recommendedReasoningBudget,
                maxResponseTokens = benchmark.recommendedMaxResponseTokens,
                hasUserCustomizedBudgets = false,
            )
        }
    }

    fun dismissVoiceHint() {
        if (!_uiState.value.isVoiceHintDismissed) {
            preferencesStore.setVoiceHintDismissed(true)
            _uiState.update { it.copy(isVoiceHintDismissed = true) }
        }
    }

    // MARK: - Experimental Custom GGUF Models

    fun refreshCustomModels() {
        val manager = customModelManager ?: return
        _uiState.update { it.copy(customModels = manager.listCustomModels()) }
    }

    suspend fun precheckCustomModelUrl(rawUrl: String): CustomModelPrecheckResult {
        val manager = customModelManager ?: return CustomModelPrecheckResult(
            compatibility = CustomModelCompatibility.INCOMPATIBLE,
            fileName = "",
            suggestedName = "Custom Model",
            quantization = "GGUF",
            parameterEstimate = "",
            fileSizeBytes = 0L,
            estimatedActiveRamBytes = 0L,
            requiredFreeDiskBytes = 0L,
            hasGgufHeader = false,
            freeDiskOk = true,
            ramSummary = "Custom models are unavailable right now.",
            blockingReasons = listOf("Custom model loader is unavailable."),
        )
        _uiState.update {
            it.copy(
                isPrecheckingCustomModel = true,
                customModelPrecheck = null,
                customModelError = null,
            )
        }
        return try {
            val result = manager.precheckCustomModelUrl(rawUrl)
            _uiState.update { it.copy(customModelPrecheck = result) }
            result
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            val msg = error.message ?: "Couldn't check model URL."
            _uiState.update { it.copy(customModelError = msg) }
            CustomModelPrecheckResult(
                compatibility = CustomModelCompatibility.INCOMPATIBLE,
                fileName = rawUrl,
                suggestedName = "Custom Model",
                quantization = "GGUF",
                parameterEstimate = "",
                fileSizeBytes = 0L,
                estimatedActiveRamBytes = 0L,
                requiredFreeDiskBytes = 0L,
                hasGgufHeader = false,
                freeDiskOk = true,
                ramSummary = "Unable to verify model memory fit",
                blockingReasons = listOf(msg),
            )
        } finally {
            _uiState.update { it.copy(isPrecheckingCustomModel = false) }
        }
    }

    suspend fun precheckCustomModelLocalFile(uri: Uri): CustomModelPrecheckResult {
        val manager = customModelManager ?: return CustomModelPrecheckResult(
            compatibility = CustomModelCompatibility.INCOMPATIBLE,
            fileName = "",
            suggestedName = "Custom Model",
            quantization = "GGUF",
            parameterEstimate = "",
            fileSizeBytes = 0L,
            estimatedActiveRamBytes = 0L,
            requiredFreeDiskBytes = 0L,
            hasGgufHeader = false,
            freeDiskOk = true,
            ramSummary = "Custom models are unavailable right now.",
            blockingReasons = listOf("Custom model loader is unavailable."),
        )
        _uiState.update {
            it.copy(
                isPrecheckingCustomModel = true,
                customModelPrecheck = null,
                customModelError = null,
            )
        }
        return try {
            val result = manager.precheckCustomModelLocalFile(uri)
            _uiState.update { it.copy(customModelPrecheck = result) }
            result
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            val msg = error.message ?: "Couldn't check selected file."
            _uiState.update { it.copy(customModelError = msg) }
            CustomModelPrecheckResult(
                compatibility = CustomModelCompatibility.INCOMPATIBLE,
                fileName = uri.lastPathSegment ?: "model.gguf",
                suggestedName = "Custom Model",
                quantization = "GGUF",
                parameterEstimate = "",
                fileSizeBytes = 0L,
                estimatedActiveRamBytes = 0L,
                requiredFreeDiskBytes = 0L,
                hasGgufHeader = false,
                freeDiskOk = true,
                ramSummary = "Unable to verify model memory fit",
                blockingReasons = listOf(msg),
            )
        } finally {
            _uiState.update { it.copy(isPrecheckingCustomModel = false) }
        }
    }

    fun startCustomModelDownload(
        precheck: CustomModelPrecheckResult,
        customDisplayName: String? = null,
    ) {
        val manager = customModelManager ?: run {
            _uiState.update { it.copy(customModelError = "Custom model loader is unavailable.") }
            return
        }
        if (!precheck.isAllowedToInstall) {
            _uiState.update {
                it.copy(customModelError = precheck.blockingReasons.firstOrNull() ?: "Model is not compatible.")
            }
            return
        }
        customModelDownloadJob?.cancel()
        customModelDownloadJob = scope.launch {
            _uiState.update {
                it.copy(
                    customModelError = null,
                    customModelDownloadProgress = ModelDownloadProgress(
                        modelID = "custom-pending",
                        bytesDownloaded = 0L,
                        totalBytes = precheck.fileSizeBytes,
                        fractionCompleted = 0.0,
                        bytesPerSecond = 0.0,
                        isVerifying = false,
                    ),
                )
            }
            try {
                manager.downloadCustomModel(precheck, customDisplayName).collect { progress ->
                    _uiState.update { it.copy(customModelDownloadProgress = progress) }
                }
                refreshCustomModels()
                modelManagerViewModel.refresh()
                refreshDiagnostics()
                _uiState.update { it.copy(customModelPrecheck = null) }
            } catch (_: CancellationException) {
                // Cancelled cleanly by user
            } catch (error: Throwable) {
                _uiState.update {
                    it.copy(customModelError = error.message ?: "Custom model download failed.")
                }
            } finally {
                _uiState.update { it.copy(customModelDownloadProgress = null) }
                customModelDownloadJob = null
            }
        }
    }

    fun cancelCustomModelDownload() {
        customModelDownloadJob?.cancel()
        customModelDownloadJob = null
        _uiState.update { it.copy(customModelDownloadProgress = null) }
    }

    suspend fun importCustomModelLocalFile(
        uri: Uri,
        customDisplayName: String? = null,
    ): CustomModelEntry? {
        val manager = customModelManager ?: run {
            _uiState.update { it.copy(customModelError = "Custom model loader is unavailable.") }
            return null
        }
        _uiState.update { it.copy(isImportingCustomModel = true, customModelError = null) }
        return try {
            val entry = manager.importCustomModelLocalFile(uri, customDisplayName)
            refreshCustomModels()
            modelManagerViewModel.refresh()
            refreshDiagnostics()
            _uiState.update { it.copy(customModelPrecheck = null) }
            entry
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            _uiState.update {
                it.copy(customModelError = error.message ?: "Couldn't import selected GGUF file.")
            }
            null
        } finally {
            _uiState.update { it.copy(isImportingCustomModel = false) }
        }
    }

    suspend fun selectCustomModel(modelId: String) {
        val descriptor = customModelManager?.descriptorFor(modelId) ?: return
        modelManagerViewModel.refresh()
        modelManagerViewModel.selectModel(descriptor)
    }

    suspend fun deleteCustomModel(modelId: String) {
        val descriptor = customModelManager?.descriptorFor(modelId)
        if (descriptor != null) {
            modelManagerViewModel.deleteModel(descriptor)
        }
        customModelManager?.deleteCustomModel(modelId)
        refreshCustomModels()
        modelManagerViewModel.refresh()
        refreshDiagnostics()
    }

    fun clearCustomModelPrecheck() {
        _uiState.update { it.copy(customModelPrecheck = null, customModelError = null) }
    }

    fun dismissCustomModelError() {
        _uiState.update { it.copy(customModelError = null) }
    }
}
