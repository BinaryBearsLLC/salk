package com.binarybears.salk.viewmodel

import com.binarybears.salk.core.catalog.ModelCategory
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.RuntimeDiagnostics
import com.binarybears.salk.core.domain.UserMemoryFormatter
import com.binarybears.salk.core.domain.UserMemorySection
import com.binarybears.salk.core.memory.MemoryBudgetGuard
import com.binarybears.salk.core.memory.MemoryPressureLevel
import com.binarybears.salk.core.memory.MemoryRecoveryAction
import com.binarybears.salk.core.protocols.AudioPipeline
import com.binarybears.salk.core.protocols.LLMRuntime
import com.binarybears.salk.core.protocols.ModelDownloadRuntime
import com.binarybears.salk.core.protocols.RuntimeLifecycle
import com.binarybears.salk.core.protocols.STTRuntime
import com.binarybears.salk.core.protocols.TTSRuntime
import com.binarybears.salk.core.protocols.WebSearchRuntime
import com.binarybears.salk.persistence.ConversationStore
import com.binarybears.salk.persistence.PreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class AppUiState(
    val preferences: AppPreferences,
    val diagnostics: RuntimeDiagnostics,
    val memorySections: List<UserMemorySection> = emptyList(),
    val isOffline: Boolean = false,
    val isOnMobileData: Boolean = false,
    val memoryWarningBanner: String? = null,
    val isBootstrapped: Boolean = false,
    val showOnboarding: Boolean = !preferences.hasCompletedOnboarding,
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
    physicalMemoryBytes: Long = 8_589_934_592L,
    clipboardCopy: (String) -> Unit = {},
) {
    private val initialPrefs = preferencesStore.load()
    private val initialProfile = MemoryBudgetGuard.evaluateDeviceMemory(
        physicalMemoryBytes = physicalMemoryBytes,
        availableMemoryBytes = physicalMemoryBytes / 2L,
        freeDiskSpaceBytes = 0L,
    )

    private val _uiState = MutableStateFlow(
        AppUiState(
            preferences = initialPrefs,
            diagnostics = RuntimeDiagnostics(memoryProfile = initialProfile),
            memorySections = UserMemoryFormatter.groupBySection(conversationStore.fetchMemoryItems()),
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
        clipboardCopy = clipboardCopy,
        onStatsUpdated = { refreshDiagnostics() },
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
        onModelsChanged = { refreshDiagnostics() },
        onPendingDownloadsChanged = { ids ->
            updatePreferences { it.copy(pendingDownloadIDs = ids) }
        },
        onWillDelete = { model -> stopUsing(model) },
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
    )

    private val lifecycleMutex = Mutex()
    private var latestForeground: Boolean? = null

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

        val needsReload = newValue.contextWindow != oldValue.contextWindow ||
            newValue.contextWindowAuto != oldValue.contextWindowAuto ||
            newValue.kvCacheMode != oldValue.kvCacheMode
        scope.launch {
            if (needsReload && llmRuntime.loadedChatModelID() != null) {
                chatViewModel.cancelGeneration()
                llmRuntime.unloadChatModel()
            }
            chatViewModel.refreshContextBudget()
        }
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
                model = prefs.resolvedChatModel,
                kvCacheMode = prefs.kvCacheMode,
                modelAlreadyLoaded = diag.activeChatModelID != null,
            )
        } else {
            prefs.contextWindow.clamped(profile.physicalMemoryBytes)
        }
    }

    suspend fun bootstrap() {
        if (_uiState.value.isBootstrapped) return
        _uiState.update { it.copy(isBootstrapped = true) }

        runCatching { lifecycleRuntime.startIfNeeded() }
        modelManagerViewModel.refresh()
        refreshDiagnostics()

        val diag = _uiState.value.diagnostics
        val prefs = _uiState.value.preferences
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
            _uiState.update { it.copy(showOnboarding = false) }
        }

        chatViewModel.refreshContextBudget()
        modelManagerViewModel.resumePendingDownloads()
    }

    /** Serializes foreground/background transitions so rapid lock/unlock never races. */
    suspend fun handleAppLifecycle(isForeground: Boolean) {
        latestForeground = isForeground
        lifecycleMutex.withLock {
            if (latestForeground != isForeground) return
            if (!isForeground) {
                chatViewModel.cancelGeneration()
                chatViewModel.stopReadAloud()
                if (voiceLoopViewModel.uiState.value.state.isActive) {
                    voiceLoopViewModel.stopSession()
                }
                if (voiceLoopViewModel.uiState.value.isPushToTalkRecording) {
                    voiceLoopViewModel.cancelPushToTalk()
                }
                modelManagerViewModel.appWentToBackground()
                lifecycleRuntime.pauseForBackground()
                refreshDiagnostics()
            } else {
                lifecycleRuntime.resumeFromBackground()
                modelManagerViewModel.appCameBack()
                refreshDiagnostics()
            }
        }
    }

    suspend fun updateConnectivity(isOffline: Boolean, isOnMobileData: Boolean) {
        _uiState.update { it.copy(isOffline = isOffline, isOnMobileData = isOnMobileData) }
        modelManagerViewModel.connectionChanged(isOffline, isOnMobileData)
    }

    fun completeOnboarding(firstQuestion: String? = null) {
        updatePreferences { it.copy(hasCompletedOnboarding = true) }
        _uiState.update { it.copy(showOnboarding = false) }
        val trimmed = firstQuestion?.trim().orEmpty()
        if (trimmed.isNotEmpty()) {
            scope.launch { chatViewModel.sendMessage(trimmed) }
        }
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

    fun dismissVoiceHint() {
        if (!_uiState.value.isVoiceHintDismissed) {
            preferencesStore.setVoiceHintDismissed(true)
            _uiState.update { it.copy(isVoiceHintDismissed = true) }
        }
    }
}
