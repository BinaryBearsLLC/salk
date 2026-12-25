package com.binarybears.salk

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.WebSearchPermissionMode
import com.binarybears.salk.core.protocols.LLMGenerationRequest
import com.binarybears.salk.core.protocols.LLMStreamEvent
import com.binarybears.salk.core.protocols.MockSalkRuntime
import com.binarybears.salk.core.protocols.TTSAudioChunk
import com.binarybears.salk.persistence.InMemoryConversationStore
import com.binarybears.salk.runtime.QvacTTSService
import com.binarybears.salk.viewmodel.ChatViewModel
import com.binarybears.salk.viewmodel.VoiceConversationContext
import com.binarybears.salk.viewmodel.VoiceLoopViewModel
import com.binarybears.salk.viewmodel.currentLocalDateTimePromptLine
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
import java.time.ZoneId
import java.time.ZonedDateTime

class AudioAndDatePromptTest {

    private class CapturingRuntime(
        private val delegate: MockSalkRuntime,
    ) : com.binarybears.salk.core.protocols.LLMRuntime by delegate,
        com.binarybears.salk.core.protocols.STTRuntime by delegate,
        com.binarybears.salk.core.protocols.TTSRuntime by delegate,
        com.binarybears.salk.core.protocols.ModelDownloadRuntime by delegate,
        com.binarybears.salk.core.protocols.AudioPipeline by delegate {
        var lastRequest: LLMGenerationRequest? = null

        override fun streamCompletion(request: LLMGenerationRequest): Flow<LLMStreamEvent> {
            lastRequest = request
            return delegate.streamCompletion(request)
        }
    }

    @Test
    fun dateTimePromptLineIsCompactAndExact() {
        val fixed = ZonedDateTime.of(2026, 7, 14, 9, 5, 0, 0, ZoneId.of("UTC"))
        val line = currentLocalDateTimePromptLine(fixed)
        assertEquals("Current local date/time: Tuesday, 2026-07-14 09:05.", line)
        assertTrue("Header should stay compact (< 64 chars)", line.length < 64)
    }

    @Test
    fun chatViewModelInjectsCurrentDateEvenWhenWebSearchIsOff() = runBlocking {
        val base = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedReplyTokens = listOf("Today is verified."),
            tokenDelayMs = 0L,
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

        chat.sendMessage("What day is today?")

        val captured = runtime.lastRequest
        assertNotNull(captured)
        val prompt = captured!!.systemPrompt
        assertTrue("Expected offline date/time header in prompt", prompt.contains("Current local date/time:"))
        assertFalse("Should not contain duplicate Today's date sentence", prompt.contains("Today's date is"))
    }

    @Test
    fun voiceLoopInjectsCurrentDateOffline() = runBlocking {
        val base = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedTranscript = "What day is it?",
            scriptedReplyTokens = listOf("It is today."),
            tokenDelayMs = 1L,
            playbackDelayMs = 10L,
        )
        val runtime = CapturingRuntime(base)
        val prefs = AppPreferences(
            hasCompletedOnboarding = true,
            webSearchMode = WebSearchPermissionMode.OFF,
        )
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
                    conversationID = "voice-date-test",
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

        val captured = runtime.lastRequest
        assertNotNull(captured)
        assertTrue(
            "Expected date/time header in voice system prompt",
            captured!!.systemPrompt.contains("Current local date/time:"),
        )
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
