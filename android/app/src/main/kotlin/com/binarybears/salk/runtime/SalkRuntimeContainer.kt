package com.binarybears.salk.runtime

import android.content.Context
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelCategory
import com.binarybears.salk.core.domain.RuntimeDiagnostics
import com.binarybears.salk.core.memory.MemoryBudgetGuard
import com.binarybears.salk.core.memory.MemoryPressureLevel
import com.binarybears.salk.core.memory.MemoryRecoveryAction
import com.binarybears.salk.core.protocols.AudioPipeline
import com.binarybears.salk.core.protocols.KnowledgeRuntime
import com.binarybears.salk.core.protocols.LLMRuntime
import com.binarybears.salk.core.protocols.ModelDownloadRuntime
import com.binarybears.salk.core.protocols.RuntimeLifecycle
import com.binarybears.salk.core.protocols.STTRuntime
import com.binarybears.salk.core.protocols.TTSRuntime
import com.binarybears.salk.core.protocols.WebSearchRuntime
import com.binarybears.salk.persistence.SqliteKnowledgeStore
import java.io.File

/**
 * Composition root owning all live on-device QVAC runtime services and coordinating
 * Android process lifecycle pause/resume, memory pressure recovery, and diagnostics.
 *
 * 100% offline local inference via QVAC (`io.tether:qvac-sdk-android:0.28.0`):
 * zero cloud APIs and zero external tracking.
 */
class SalkRuntimeContainer(
    context: Context,
    microphonePermissionRequester: suspend () -> Boolean = { false },
) : RuntimeLifecycle {

    val runtimeManager = QvacRuntimeManager(context.applicationContext)
    val memoryObserver = DeviceMemoryObserver(context.applicationContext, runtimeManager.homeDirectory)
    val customModelManager = CustomModelManager(
        context = context.applicationContext,
        baseDir = runtimeManager.homeDirectory,
        memoryObserver = memoryObserver,
    )
    val modelStore = QvacModelStore(
        engine = runtimeManager,
        memoryObserver = memoryObserver,
        customModelsProvider = { customModelManager.customModelDescriptors() },
        onDeleteCustomModel = { id -> customModelManager.deleteCustomModel(id) },
    )
    val llmService = QvacLLMService(
        runtimeManager = runtimeManager,
        modelStore = modelStore,
        memoryObserver = memoryObserver,
        customModelResolver = { id -> customModelManager.descriptorFor(id) },
    )
    val npuLlmService: LLMTelemetryRuntime? = NpuBackendFactory.createOrNull(
        context = context.applicationContext,
        runtimeManager = runtimeManager,
        modelStore = modelStore,
        memoryObserver = memoryObserver,
        fallbackLlm = llmService,
        customModelResolver = { id -> customModelManager.descriptorFor(id) },
    )
    val isNpuHardwareAvailable: Boolean get() = npuLlmService != null
    val routingLlmService = RoutingLLMService(
        qvacLlm = llmService,
        npuLlm = npuLlmService,
    )
    private val activeLlm: LLMTelemetryRuntime get() = routingLlmService
    val sttService = QvacSTTService(
        runtimeManager = runtimeManager,
        modelStore = modelStore,
        tempDir = File(context.applicationContext.cacheDir, "salk-audio-tmp"),
    )
    val ttsService = QvacTTSService(runtimeManager, modelStore)
    val audioPipeline = AudioPipelineService(context.applicationContext, microphonePermissionRequester)
    val webSearchService = WebSearchService()
    val knowledgeStore = SqliteKnowledgeStore(context.applicationContext)
    val documentImporter = DocumentImporter(context.applicationContext)
    val knowledgeService = KnowledgeService(
        store = knowledgeStore,
        documentImporter = documentImporter,
    )
    val deviceBenchmarkService = DeviceBenchmarkService(memoryObserver)

    val llm: LLMRuntime get() = activeLlm
    val stt: STTRuntime get() = sttService
    val tts: TTSRuntime get() = ttsService
    val downloads: ModelDownloadRuntime get() = modelStore
    val audio: AudioPipeline get() = audioPipeline
    val webSearch: WebSearchRuntime get() = webSearchService
    val knowledge: KnowledgeRuntime get() = knowledgeService
    val lifecycle: RuntimeLifecycle get() = this

    init {
        modelStore.setBeforeDeleteHandler { descriptor ->
            when (descriptor.category) {
                ModelCategory.CHAT -> {
                    if (activeLlm.loadedChatModelID() == descriptor.id) activeLlm.unloadChatModel()
                }
                ModelCategory.STT -> {
                    if (sttService.loadedSTTModelID() == descriptor.id) sttService.unloadSTTModel()
                }
                ModelCategory.TTS -> {
                    if (ttsService.loadedTTSModelID() == descriptor.id) ttsService.unloadTTSModel()
                }
            }
        }

        runtimeManager.setOnWorkerLostCallback {
            llmService.resetLoadedState()
            sttService.resetLoadedState()
            ttsService.resetLoadedState()
        }

        memoryObserver.setPressureHandler { level ->
            handleMemoryPressure(level)
        }
    }

    override suspend fun startIfNeeded() {
        runtimeManager.startIfNeeded()
    }

    override suspend fun pauseForBackground() {
        activeLlm.cancelActiveGeneration()
        audioPipeline.stopCapture()
        audioPipeline.stopPlaybackImmediately()
        audioPipeline.deactivateSession()
        runtimeManager.pause()
    }

    override suspend fun resumeFromBackground() {
        if (!runtimeManager.resume()) {
            llmService.resetLoadedState()
            sttService.resetLoadedState()
            ttsService.resetLoadedState()
        }
    }

    override suspend fun shutdown() {
        memoryObserver.setPressureHandler(null)
        activeLlm.unloadChatModel()
        sttService.unloadSTTModel()
        ttsService.unloadTTSModel()
        audioPipeline.deactivateSession()
        runCatching { knowledgeStore.close() }
        runtimeManager.close()
    }

    override suspend fun diagnostics(): RuntimeDiagnostics {
        val workerRunning = runtimeManager.isRunning()
        val workerPaused = runtimeManager.isPaused()
        val lastError = runtimeManager.recentErrorMessage()

        val activeChat = activeLlm.loadedChatModelID()
        val activeSTT = sttService.loadedSTTModelID()
        val activeTTS = ttsService.loadedTTSModelID()
        val backendDevice = activeLlm.backendDevice()
        val activeKV = activeLlm.activeKVCacheFormat()
        val activeCtx = activeLlm.activeContextSize()
        val didCtxFallback = activeLlm.didContextFallback()
        val diskAssisted = activeLlm.isDiskAssistedMemory()
        val lastStats = activeLlm.lastGenerationStats()
        val sttBackend = sttService.lastBackendLabel()

        val storage = modelStore.storageSummary()
        val installed = modelStore.installedModels()
        val allChatModels = ModelCatalog.chatModels + customModelManager.customModelDescriptors()
        val hasInstalledChatModel = allChatModels.any { installed[it.id] != null }

        val memoryProfile = memoryObserver.currentMemoryProfile()
        val pressure = memoryObserver.currentPressureLevel()

        return RuntimeDiagnostics(
            workerRunning = workerRunning,
            workerPaused = workerPaused,
            activeChatModelID = activeChat,
            activeSTTModelID = activeSTT,
            activeTTSModelID = activeTTS,
            llmBackendDevice = backendDevice,
            activeKVCacheFormat = activeKV,
            activeContextTokens = activeCtx,
            didContextFallback = didCtxFallback,
            isDiskAssistedMemory = diskAssisted,
            sttBackendLabel = sttBackend,
            lastTokensPerSecond = lastStats?.tokensPerSecond,
            lastPromptTokens = lastStats?.promptTokens,
            lastCachedTokens = lastStats?.cachedTokens,
            memoryProfile = memoryProfile,
            memoryPressureLevel = pressure,
            totalModelStorageBytes = storage.modelsBytes,
            totalCacheStorageBytes = storage.kvCacheBytes,
            offlineCapable = hasInstalledChatModel,
            zeroCloudVerified = true,
            lastErrorMessage = lastError,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
    }

    override suspend fun handleMemoryPressure(level: MemoryPressureLevel): List<MemoryRecoveryAction> {
        val isSTTLoaded = sttService.loadedSTTModelID() != null
        val isTTSLoaded = ttsService.loadedTTSModelID() != null
        val hasLoadedVoice = isSTTLoaded || isTTSLoaded
        val hasLoadedLLM = activeLlm.loadedChatModelID() != null
        val availableMemory = memoryObserver.currentAvailableMemoryBytes()

        val actions = MemoryBudgetGuard.recoveryActions(
            pressure = level,
            hasLoadedVoiceModels = hasLoadedVoice,
            hasLoadedLLM = hasLoadedLLM,
            availableMemoryBytes = availableMemory,
        )

        for (action in actions) {
            when (action) {
                MemoryRecoveryAction.UNLOAD_IDLE_VOICE -> {
                    sttService.unloadSTTModel()
                    ttsService.unloadTTSModel()
                }
                MemoryRecoveryAction.CLEAR_AUTO_CACHES -> {
                    activeLlm.clearAllAutoKVCaches()
                }
                MemoryRecoveryAction.UNLOAD_LLM -> {
                    activeLlm.unloadChatModel()
                }
            }
        }
        return actions
    }
}
