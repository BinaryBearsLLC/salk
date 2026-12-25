package com.binarybears.salk

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.AcceleratorClass
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.DeviceRecommender
import com.binarybears.salk.core.domain.DeviceSpeedTier
import com.binarybears.salk.core.memory.ContextWindowPreset
import com.binarybears.salk.core.memory.MemoryPressureLevel
import com.binarybears.salk.core.protocols.MockSalkRuntime
import com.binarybears.salk.persistence.InMemoryConversationStore
import com.binarybears.salk.persistence.InMemoryPreferencesStore
import com.binarybears.salk.runtime.NpuBackendFactory
import com.binarybears.salk.viewmodel.AppViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppViewModelTest {

    @Test
    fun bootstrapAdaptsLowRamPhoneBeforeOnboarding() = runBlocking {
        val runtime = MockSalkRuntime(
            simulatedPhysicalMemoryBytes = 6_000_000_000L,
            simulatedAvailableMemoryBytes = 3_000_000_000L,
        )
        val prefsStore = InMemoryPreferencesStore(AppPreferences(hasCompletedOnboarding = false))
        val app = AppViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            lifecycleRuntime = runtime,
            conversationStore = InMemoryConversationStore(),
            preferencesStore = prefsStore,
            physicalMemoryBytes = 6_000_000_000L,
        )

        app.bootstrap()

        assertTrue(app.uiState.value.isBootstrapped)
        assertTrue(app.uiState.value.showOnboarding)
        assertEquals(ModelCatalog.qwen35_2B.id, app.uiState.value.preferences.selectedChatModelID)
        assertEquals(ContextWindowPreset.COMPACT_4K, app.uiState.value.preferences.contextWindow)
    }

    @Test
    fun completeOnboardingSendsFirstQuestion() = runBlocking {
        val runtime = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedReplyTokens = listOf("Rayleigh scattering makes the sky blue."),
            tokenDelayMs = 1L,
        )
        val app = AppViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            lifecycleRuntime = runtime,
            conversationStore = InMemoryConversationStore(),
            preferencesStore = InMemoryPreferencesStore(),
        )

        app.bootstrap()
        app.completeOnboarding(firstQuestion = "Why is the sky blue?")

        var waited = 0
        while (app.chatViewModel.uiState.value.messages.size < 2 && waited < 50) {
            delay(20L)
            waited += 1
        }

        assertFalse(app.uiState.value.showOnboarding)
        assertTrue(app.uiState.value.preferences.hasCompletedOnboarding)
        assertEquals(2, app.chatViewModel.uiState.value.messages.size)
        assertEquals("Rayleigh scattering makes the sky blue.", app.chatViewModel.uiState.value.messages.last().content)
    }

    @Test
    fun lifecycleBackgroundPausesWorkerAndForegroundResumes() = runBlocking {
        val runtime = MockSalkRuntime(preinstalledModels = ModelCatalog.fullPack)
        val app = AppViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            lifecycleRuntime = runtime,
            conversationStore = InMemoryConversationStore(),
            preferencesStore = InMemoryPreferencesStore(AppPreferences(hasCompletedOnboarding = true)),
        )

        app.bootstrap()
        assertTrue(runtime.workerRunning)
        assertFalse(runtime.workerPaused)

        app.handleAppLifecycle(isForeground = false)
        assertTrue(runtime.workerPaused)

        app.handleAppLifecycle(isForeground = true)
        assertFalse(runtime.workerPaused)
    }

    @Test
    fun criticalMemoryPressureUnloadsLLMAndShowsBanner() = runBlocking {
        val runtime = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            simulatedAvailableMemoryBytes = 1_200_000_000L,
            tokenDelayMs = 1L,
        )
        val app = AppViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            lifecycleRuntime = runtime,
            conversationStore = InMemoryConversationStore(),
            preferencesStore = InMemoryPreferencesStore(AppPreferences(hasCompletedOnboarding = true)),
        )

        app.bootstrap()
        app.chatViewModel.sendMessage("Load the model")
        assertNotNull(runtime.loadedChatModelID())

        app.handleMemoryPressure(MemoryPressureLevel.CRITICAL)

        assertNull(runtime.loadedChatModelID())
        assertNotNull(app.uiState.value.memoryWarningBanner)

        app.dismissMemoryWarningBanner()
        assertNull(app.uiState.value.memoryWarningBanner)
    }

    @Test
    fun deviceCheckAppliesRecommendationsAndKeepsSpeedIndicatorOffByDefault() = runBlocking {
        assertFalse(AppPreferences().showsSpeed)

        val runtime = MockSalkRuntime(preinstalledModels = ModelCatalog.fullPack)
        val prefsStore = InMemoryPreferencesStore(AppPreferences(hasCompletedOnboarding = false))
        val benchmark = DeviceRecommender.evaluate(
            accelerator = AcceleratorClass.AI_CHIP,
            computeScoreMs = 42L,
            memoryScoreMs = 18L,
            physicalRamBytes = 12_000_000_000L,
            availableRamBytes = 6_000_000_000L,
            freeStorageBytes = 64_000_000_000L,
        )
        val app = AppViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            lifecycleRuntime = runtime,
            conversationStore = InMemoryConversationStore(),
            preferencesStore = prefsStore,
            deviceBenchmarkRunner = { benchmark },
        )

        app.bootstrap()
        val result = app.runDeviceCheck(applyRecommendations = true)

        assertEquals(DeviceSpeedTier.FAST, result.speedTier)
        assertEquals(result, app.uiState.value.deviceBenchmark)
        assertFalse(app.uiState.value.isRunningDeviceCheck)
        assertTrue(app.uiState.value.preferences.hasRunDeviceCheck)
        assertEquals(ModelCatalog.qwen35_4B.id, app.uiState.value.preferences.selectedChatModelID)
        assertTrue(app.uiState.value.preferences.contextWindowAuto)
        assertFalse(app.uiState.value.preferences.diskAssistedContext)
        assertTrue(app.uiState.value.preferences.preloadTTSOnLaunch)
        assertTrue(app.uiState.value.preferences.preloadSTTOnLaunch)
        assertTrue(app.uiState.value.preferences.preloadLLMOnLaunch)
        assertFalse(app.uiState.value.preferences.showsSpeed)
    }

    @Test
    fun npuBackendFactoryDetectsSafelyWithoutCrashingOnHostJvm() {
        val detected = NpuBackendFactory.detectAcceleratorClass()
        assertNotNull(detected)
        assertFalse(NpuBackendFactory.hasHexagonFastRpc())
    }
}
