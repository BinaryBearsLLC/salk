package com.binarybears.salk

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.protocols.MockSalkRuntime
import com.binarybears.salk.core.voice.VoiceLoopState
import com.binarybears.salk.viewmodel.VoiceConversationContext
import com.binarybears.salk.viewmodel.VoiceLoopViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLoopViewModelTest {

    @Test
    fun pushToTalkDictationDeliversTranscript() = runBlocking {
        val runtime = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedTranscript = "Hello from Android microphone",
        )
        val dictated = mutableListOf<String>()
        val vm = VoiceLoopViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            preferencesProvider = { AppPreferences() },
            conversationContextProvider = { VoiceConversationContext("c1", emptyList()) },
            onDictationCompleted = { dictated.add(it) },
        )

        vm.startPushToTalk()
        assertTrue(vm.uiState.value.isPushToTalkRecording)
        delay(30L)
        vm.finishPushToTalk()

        assertFalse(vm.uiState.value.isPushToTalkRecording)
        assertEquals(listOf("Hello from Android microphone"), dictated)
    }

    @Test
    fun handsFreeLoopRunsFullVoiceTurnAndReturnsToListening() = runBlocking {
        val runtime = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedTranscript = "What is Salk?",
            scriptedReplyTokens = listOf("Salk is a private offline AI assistant."),
            tokenDelayMs = 2L,
            playbackDelayMs = 15L,
        )
        val completedTurns = mutableListOf<Pair<String, String>>()
        val vm = VoiceLoopViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            preferencesProvider = { AppPreferences() },
            conversationContextProvider = { VoiceConversationContext("c1", emptyList()) },
            onVoiceTurnCompleted = { user, reply, _, _ -> completedTurns.add(user to reply) },
        )

        vm.startHandsFreeLoop()
        assertEquals(VoiceLoopState.Listening, vm.uiState.value.state)
        delay(20L)

        vm.finishListeningManually()
        // Wait for STT -> LLM -> TTS -> back to Listening
        var waited = 0
        while (completedTurns.isEmpty() && waited < 60) {
            delay(20L)
            waited += 1
        }
        delay(60L)

        assertEquals(1, completedTurns.size)
        assertEquals("What is Salk?", completedTurns.first().first)
        assertEquals("Salk is a private offline AI assistant.", completedTurns.first().second)
        assertTrue(runtime.playbackChunksReceived > 0)
        assertEquals(VoiceLoopState.Listening, vm.uiState.value.state)

        vm.stopSession()
        assertEquals(VoiceLoopState.Idle, vm.uiState.value.state)
    }

    @Test
    fun speakerMuteSuppressesAudioWhileStreamingTranscript() = runBlocking {
        val runtime = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedTranscript = "Quiet answer please",
            scriptedReplyTokens = listOf("Silent reply on screen."),
            tokenDelayMs = 2L,
        )
        val completedTurns = mutableListOf<String>()
        val vm = VoiceLoopViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            preferencesProvider = { AppPreferences() },
            conversationContextProvider = { VoiceConversationContext("c1", emptyList()) },
            onVoiceTurnCompleted = { _, reply, _, _ -> completedTurns.add(reply) },
        )

        vm.setSpeakerMuted(true)
        vm.startHandsFreeLoop()
        delay(20L)
        vm.finishListeningManually()

        var waited = 0
        while (completedTurns.isEmpty() && waited < 50) {
            delay(20L)
            waited += 1
        }

        assertEquals(listOf("Silent reply on screen."), completedTurns)
        assertEquals(0, runtime.playbackChunksReceived)
        vm.stopSession()
    }

    @Test
    fun permissionDeniedEntersErrorState() = runBlocking {
        val runtime = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            simulatedMicrophoneGranted = false,
        )
        val vm = VoiceLoopViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            preferencesProvider = { AppPreferences() },
            conversationContextProvider = { VoiceConversationContext("c1", emptyList()) },
        )

        vm.startHandsFreeLoop()
        assertTrue(vm.uiState.value.state is VoiceLoopState.Error)
    }
}
