package com.binarybears.salk

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.WebSearchPermissionMode
import com.binarybears.salk.core.protocols.LLMGenerationRequest
import com.binarybears.salk.core.protocols.LLMRuntime
import com.binarybears.salk.core.protocols.LLMStreamEvent
import com.binarybears.salk.core.protocols.MockSalkRuntime
import com.binarybears.salk.core.protocols.TTSAudioChunk
import com.binarybears.salk.persistence.InMemoryConversationStore
import com.binarybears.salk.runtime.QvacTTSService
import com.binarybears.salk.viewmodel.ChatViewModel
import com.binarybears.salk.viewmodel.VoiceConversationContext
import com.binarybears.salk.viewmodel.VoiceLoopViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioAndDatePromptTest {

    private class CapturingRuntime(
        private val delegate: MockSalkRuntime,
    ) : LLMRuntime by delegate,
        com.binarybears.salk.core.protocols.STTRuntime by delegate,
        com.binarybears.salk.core.protocols.TTSRuntime by delegate,
        com.binarybears.salk.core.protocols.ModelDownloadRuntime by delegate,
        com.binarybears.salk.core.protocols.AudioPipeline by delegate {
        @Volatile
        var lastRequest: LLMGenerationRequest? = null

        override fun streamCompletion(request: LLMGenerationRequest): Flow<LLMStreamEvent> {
            lastRequest = request
            return delegate.streamCompletion(request)
        }
    }

    @Test
    fun offlineChatAndVoiceSystemPromptsStayLeanWithoutExtraDateInjection() = runBlocking {
        val base = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedTranscript = "Hello Salk",
            scriptedReplyTokens = listOf("Hi there."),
            tokenDelayMs = 1L,
            playbackDelayMs = 10L,
        )
        val runtime = CapturingRuntime(base)
        val prefs = AppPreferences(
            hasCompletedOnboarding = true,
            webSearchMode = WebSearchPermissionMode.OFF,
        )
        val chat = ChatViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            store = InMemoryConversationStore(),
            preferencesProvider = { prefs },
        )

        chat.sendMessage("Hello!")
        val chatPrompt = runtime.lastRequest?.systemPrompt
        assertNotNull(chatPrompt)
        assertFalse("Offline chat prompt should stay lean without extra date/time injection", chatPrompt!!.contains("Current local date/time:"))
        assertFalse("Offline chat prompt should not inject web-search date line", chatPrompt.contains("Today's date is"))

        runtime.lastRequest = null
        val voice = VoiceLoopViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            preferencesProvider = { prefs },
            conversationContextProvider = {
                VoiceConversationContext(
                    conversationID = "voice-lean-test",
                    history = emptyList(),
                )
            },
        )
        voice.startHandsFreeLoop()
        delay(20L)
        voice.finishListeningManually()
        var waited = 0
        while (runtime.lastRequest == null && waited < 80) {
            delay(15L)
            waited += 1
        }
        voice.stopSession()

        val voicePrompt = runtime.lastRequest?.systemPrompt
        assertNotNull(voicePrompt)
        assertFalse("Voice prompt should stay lean without extra date/time injection", voicePrompt!!.contains("Current local date/time:"))
    }

    @Test
    fun supertonicTtsStepsAndPcmNormalizationStayCleanWithoutClipping() {
        assertTrue(
            "Supertonic 3 needs >= 5 inference steps to avoid metallic/warped speech",
            QvacTTSService.SUPERTONIC_INFERENCE_STEPS >= 5L,
        )

        // Verify Int16 Little-Endian decoding preserves sample rate & normalized range
        val shorts = shortArrayOf(0, 16384, -16384, Short.MAX_VALUE, Short.MIN_VALUE)
        val bytes = ByteArray(shorts.size * 2)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (s in shorts) bb.putShort(s)

        val chunk = TTSAudioChunk.fromPcmInt16LittleEndian(bytes, sampleRate = 44_100)
        assertEquals(44_100, chunk.sampleRate)
        assertEquals(1, chunk.channels)
        assertEquals(shorts.size, chunk.samples.size)
        assertEquals(0f, chunk.samples[0], 1e-4f)
        assertEquals(0.5f, chunk.samples[1], 1e-4f)
        assertEquals(-0.5f, chunk.samples[2], 1e-4f)

        val (peak, rms) = QvacTTSService.measureAmplitude(chunk.samples)
        assertTrue("Peak amplitude must stay <= 1.0f", peak <= 1.0f)
        assertTrue("Non-silent waveform must have positive RMS", rms > 0.1f)

        // Out-of-range doubles clamp cleanly without NaN/overflow
        val clamped = QvacTTSService.normalizeSignedInt16Doubles(listOf(50_000.0, -50_000.0, 0.0))
        assertEquals(1.0f, clamped[0], 1e-5f)
        assertEquals(-1.0f, clamped[1], 1e-5f)
        assertEquals(0.0f, clamped[2], 1e-5f)
    }
}
