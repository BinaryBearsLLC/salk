package com.binarybears.salk

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.MessageRole
import com.binarybears.salk.core.domain.StarterPrompts
import com.binarybears.salk.core.domain.SupertonicVoice
import com.binarybears.salk.core.memory.ContextWindowPreset
import com.binarybears.salk.core.memory.MemoryBudgetGuard
import com.binarybears.salk.core.protocols.MockSalkRuntime
import com.binarybears.salk.core.protocols.TTSAudioChunk
import com.binarybears.salk.core.protocols.TTSRuntime
import com.binarybears.salk.core.protocols.TTSStreamingSession
import com.binarybears.salk.persistence.InMemoryConversationStore
import com.binarybears.salk.persistence.InMemoryPreferencesStore
import com.binarybears.salk.runtime.BackgroundReplyNotifier
import com.binarybears.salk.viewmodel.AppViewModel
import com.binarybears.salk.viewmodel.ChatViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupPreloadAndReadAloudTest {

    private class GatedTTSRuntime(
        private val delegate: MockSalkRuntime,
        private val synthesizeGate: CompletableDeferred<Unit>,
    ) : TTSRuntime by delegate {
        override suspend fun synthesize(text: String, voice: SupertonicVoice, speed: Double): TTSAudioChunk {
            synthesizeGate.await()
            return delegate.synthesize(text, voice, speed)
        }

        override suspend fun startStreamingSession(
            voice: SupertonicVoice,
            speed: Double,
            accumulateSentences: Boolean,
        ): TTSStreamingSession = delegate.startStreamingSession(voice, speed, accumulateSentences)
    }

    @Test
    fun readAloudShowsLoadingBeforeSpeakingAndSupportsCancelDuringLoading() = runBlocking {
        val mock = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            playbackDelayMs = 200L,
        )
        val synthGate = CompletableDeferred<Unit>()
        val gatedTts = GatedTTSRuntime(mock, synthGate)

        val vm = ChatViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = mock,
            ttsRuntime = gatedTts,
            downloadRuntime = mock,
            audioPipeline = mock,
            store = InMemoryConversationStore(),
            preferencesProvider = { AppPreferences() },
        )

        val turn = ChatTurn(
            id = "assistant-1",
            role = MessageRole.ASSISTANT,
            content = "Hello from Salk local voice playback.",
        )

        // Start Read Aloud -> immediately enters Loading state (not speaking yet!)
        vm.toggleReadAloud(turn)
        waitUntil { vm.uiState.value.loadingReadAloudMessageID == turn.id }
        assertEquals(turn.id, vm.uiState.value.loadingReadAloudMessageID)
        assertNull(vm.uiState.value.speakingMessageID)

        // Release synthesis -> transitions cleanly from Loading to Speaking
        synthGate.complete(Unit)
        waitUntil { vm.uiState.value.speakingMessageID == turn.id }
        assertNull(vm.uiState.value.loadingReadAloudMessageID)
        assertEquals(turn.id, vm.uiState.value.speakingMessageID)

        // Tapping again stops playback and clears both flags
        vm.toggleReadAloud(turn)
        assertNull(vm.uiState.value.loadingReadAloudMessageID)
        assertNull(vm.uiState.value.speakingMessageID)

        // Also verify tapping during Loading cancels cleanly
        val synthGate2 = CompletableDeferred<Unit>()
        val vm2 = ChatViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = mock,
            ttsRuntime = GatedTTSRuntime(mock, synthGate2),
            downloadRuntime = mock,
            audioPipeline = mock,
            store = InMemoryConversationStore(),
            preferencesProvider = { AppPreferences() },
        )
        vm2.toggleReadAloud(turn)
        waitUntil { vm2.uiState.value.loadingReadAloudMessageID == turn.id }
        vm2.toggleReadAloud(turn)
        assertNull(vm2.uiState.value.loadingReadAloudMessageID)
        assertNull(vm2.uiState.value.speakingMessageID)
    }

    @Test
    fun startupPreloadRespectsUserPreferencesAndRamGuard() = runBlocking {
        val mock = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            simulatedAvailableMemoryBytes = 5_000_000_000L,
        )
        val appVm = AppViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = mock,
            sttRuntime = mock,
            ttsRuntime = mock,
            downloadRuntime = mock,
            audioPipeline = mock,
            lifecycleRuntime = mock,
            conversationStore = InMemoryConversationStore(),
            preferencesStore = InMemoryPreferencesStore(
                AppPreferences(
                    hasCompletedOnboarding = true,
                    preloadTTSOnLaunch = true,
                    preloadSTTOnLaunch = true,
                    preloadLLMOnLaunch = false,
                ),
            ),
        )

        appVm.refreshDiagnostics()
        appVm.runStartupPreload()

        assertNotNull(mock.loadedTTSModelID())
        assertNotNull(mock.loadedSTTModelID())
        assertNull(mock.loadedChatModelID())
        assertFalse(appVm.uiState.value.startupPreload.isRunning)

        // Critical RAM skips heavy STT/LLM preload while keeping lightweight TTS
        val lowRamMock = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            simulatedAvailableMemoryBytes = 600_000_000L,
        )
        val lowRamVm = AppViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = lowRamMock,
            sttRuntime = lowRamMock,
            ttsRuntime = lowRamMock,
            downloadRuntime = lowRamMock,
            audioPipeline = lowRamMock,
            lifecycleRuntime = lowRamMock,
            conversationStore = InMemoryConversationStore(),
            preferencesStore = InMemoryPreferencesStore(
                AppPreferences(
                    hasCompletedOnboarding = true,
                    preloadTTSOnLaunch = true,
                    preloadSTTOnLaunch = true,
                    preloadLLMOnLaunch = true,
                ),
            ),
        )
        lowRamVm.refreshDiagnostics()
        lowRamVm.runStartupPreload()

        assertNotNull(lowRamMock.loadedTTSModelID())
        assertNull(lowRamMock.loadedSTTModelID())
        assertNull(lowRamMock.loadedChatModelID())
        assertTrue(!lowRamVm.uiState.value.startupPreload.showSplashOverlay)
    }

    @Test
    fun starterPromptsHasOverOneHundredUniqueEntriesAndWrapsCleanly() {
        assertTrue("Expected >= 100 starter prompts", StarterPrompts.all.size >= 100)
        assertEquals(StarterPrompts.all.size, StarterPrompts.all.distinct().size)
        val wrapped = StarterPrompts.slice(offset = StarterPrompts.all.size - 1, count = 3)
        assertEquals(3, wrapped.size)
        assertEquals(StarterPrompts.all.last(), wrapped[0])
        assertEquals(StarterPrompts.all[0], wrapped[1])
        assertEquals(StarterPrompts.all[1], wrapped[2])
    }

    @Test
    fun voicePreviewTransitionsFromLoadingToPlayingAndStopsCleanly() = runBlocking {
        val mock = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            playbackDelayMs = 200L,
        )
        val gate = CompletableDeferred<Unit>()
        val gatedTts = GatedTTSRuntime(mock, gate)
        val appVm = AppViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = mock,
            sttRuntime = mock,
            ttsRuntime = gatedTts,
            downloadRuntime = mock,
            audioPipeline = mock,
            lifecycleRuntime = mock,
            conversationStore = InMemoryConversationStore(),
            preferencesStore = InMemoryPreferencesStore(),
        )

        appVm.previewVoice(SupertonicVoice.M1)
        waitUntil { appVm.uiState.value.loadingPreviewVoice == SupertonicVoice.M1 }
        assertNull(appVm.uiState.value.playingPreviewVoice)

        gate.complete(Unit)
        waitUntil { appVm.uiState.value.playingPreviewVoice == SupertonicVoice.M1 }
        assertNull(appVm.uiState.value.loadingPreviewVoice)

        appVm.stopVoicePreview()
        assertNull(appVm.uiState.value.loadingPreviewVoice)
        assertNull(appVm.uiState.value.playingPreviewVoice)
    }

    @Test
    fun ssdAssistedContextUnlocksLargerContextWindowsWhenStorageHeadroomExists() {
        val ram8GB = 8_589_934_592L
        val ram12GB = 12_884_901_888L
        val free20GB = 20_000_000_000L

        assertEquals(
            ContextWindowPreset.EXTENDED_16K,
            ContextWindowPreset.maximumSafe(ram8GB, allowDiskExtension = false, freeDiskSpaceBytes = free20GB),
        )
        assertEquals(
            ContextWindowPreset.LARGE_32K,
            ContextWindowPreset.maximumSafe(ram8GB, allowDiskExtension = true, freeDiskSpaceBytes = free20GB),
        )
        assertEquals(
            ContextWindowPreset.ULTRA_64K,
            ContextWindowPreset.maximumSafe(ram12GB, allowDiskExtension = true, freeDiskSpaceBytes = free20GB),
        )

        val ramOnlyAuto = MemoryBudgetGuard.optimalContextWindow(
            physicalMemoryBytes = ram12GB,
            availableMemoryBytes = 3_100_000_000L,
            model = ModelCatalog.qwen35_4B,
            allowDiskExtension = false,
            freeDiskSpaceBytes = free20GB,
        )
        val ssdAuto = MemoryBudgetGuard.optimalContextWindow(
            physicalMemoryBytes = ram12GB,
            availableMemoryBytes = 3_100_000_000L,
            model = ModelCatalog.qwen35_4B,
            allowDiskExtension = true,
            freeDiskSpaceBytes = free20GB,
        )
        assertTrue(
            "SSD-assisted Auto context (${ssdAuto.tokenCount}) should exceed RAM-only (${ramOnlyAuto.tokenCount})",
            ssdAuto.tokenCount > ramOnlyAuto.tokenCount,
        )
    }

    @Test
    fun backgroundReplyKeepsGeneratingAndPostsLocalNotificationWhenFinished() = runBlocking {
        val mock = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedReplyTokens = listOf("Answer ", "finished ", "in ", "background."),
            tokenDelayMs = 40L,
        )
        var startedCount = 0
        var clearedCount = 0
        val delivered = mutableListOf<Pair<String, String>>()
        val fakeNotifier = object : BackgroundReplyNotifier {
            override fun onBackgroundGenerationStarted() { startedCount += 1 }
            override fun onBackgroundGenerationStopped() {}
            override fun onBackgroundReplyDelivered(conversationTitle: String, replyPreview: String) {
                delivered.add(conversationTitle to replyPreview)
            }
            override fun clearDeliveredNotifications() { clearedCount += 1 }
        }

        val appVm = AppViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = mock,
            sttRuntime = mock,
            ttsRuntime = mock,
            downloadRuntime = mock,
            audioPipeline = mock,
            lifecycleRuntime = mock,
            conversationStore = InMemoryConversationStore(),
            preferencesStore = InMemoryPreferencesStore(
                AppPreferences(hasCompletedOnboarding = true, hasSeenFeatureTour = true, backgroundRepliesEnabled = true),
            ),
            backgroundNotifier = fakeNotifier,
        )

        val job = launch { appVm.chatViewModel.sendMessage("Finish while I switch apps") }
        waitUntil { appVm.chatViewModel.uiState.value.isGenerating }

        // App moves to background mid-generation -> keeps running and notifies service
        appVm.handleAppLifecycle(isForeground = false)
        assertEquals(1, startedCount)
        assertEquals(0, mock.generationCancelledCount)

        job.join()
        assertEquals(1, delivered.size)
        assertTrue(delivered.single().second.contains("Answer finished in background."))

        // Returning to foreground clears delivered notifications
        appVm.handleAppLifecycle(isForeground = true)
        assertEquals(1, clearedCount)

        // Feature tour replay & completion persists cleanly
        appVm.showFeatureTour()
        assertTrue(appVm.uiState.value.isFeatureTourPresented)
        appVm.completeFeatureTour()
        assertFalse(appVm.uiState.value.isFeatureTourPresented)
        assertTrue(appVm.uiState.value.preferences.hasSeenFeatureTour)
    }

    private suspend fun waitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val start = System.currentTimeMillis()
        while (!predicate()) {
            if (System.currentTimeMillis() - start > timeoutMs) {
                throw AssertionError("Timed out waiting for condition")
            }
            delay(10L)
        }
    }
}
