package com.binarybears.salk.core

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.MessageRole
import com.binarybears.salk.core.memory.KVCachePolicy
import com.binarybears.salk.core.protocols.LLMGenerationRequest
import com.binarybears.salk.core.protocols.LLMStreamEvent
import com.binarybears.salk.core.protocols.MockSalkRuntime
import com.binarybears.salk.core.sun.DitheredSun
import com.binarybears.salk.core.sun.SunFrame
import com.binarybears.salk.core.sun.SunMode
import com.binarybears.salk.core.sun.SunPose
import com.binarybears.salk.core.voice.SentenceChunker
import com.binarybears.salk.core.voice.SpeechSegment
import com.binarybears.salk.core.voice.VoiceLoopEffect
import com.binarybears.salk.core.voice.VoiceLoopEvent
import com.binarybears.salk.core.voice.VoiceLoopState
import com.binarybears.salk.core.voice.VoiceLoopStateMachine
import com.binarybears.salk.core.voice.VoiceMode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VoiceAndSunTest {
    @Test
    fun sentenceChunkerSplitsCleanlyAndIgnoresAbbreviationsAndDecimals() {
        val chunker = SentenceChunker(minSentenceCharacters = 15, cleanMarkdownForSpeech = true)
        val first = chunker.append("Dr. Salk tested 3.14 samples. Next sentence starts ")
        assertEquals(listOf("Dr. Salk tested 3.14 samples."), first)
        val second = chunker.append("with **bold** text!")
        assertTrue(second.isEmpty()) // wait for whitespace or flush
        val flushed = chunker.flush()
        assertEquals("Next sentence starts with bold text!", flushed)
    }

    @Test
    fun sentenceChunkerFastFirstClauseFlushesInitialClauseThenNormalSentences() {
        val chunker = SentenceChunker(minSentenceCharacters = 18, cleanMarkdownForSpeech = true, fastFirstClause = true)
        val first = chunker.append("On clear winter mornings, ")
        assertEquals(listOf("On clear winter mornings,"), first)
        val mid = chunker.append("temperatures drop rapidly, ")
        assertTrue(mid.isEmpty(), "Subsequent comma clause should wait for full sentence boundary")
        val done = chunker.append("especially in valleys. ")
        assertEquals(listOf("temperatures drop rapidly, especially in valleys."), done)
    }

    @Test
    fun speechSegmentsExcludeCodeAndTables() {
        val md = """
            # Intro

            First paragraph with **emphasis**.

            ```kotlin
            println("skip me")
            ```

            | A | B |
            | - | - |
            | 1 | 2 |

            - Item one
            - Item two
        """.trimIndent()
        val segments = SpeechSegment.segments(md)
        assertEquals(3, segments.size)
        assertEquals("Intro", segments[0].text)
        assertEquals("First paragraph with emphasis.", segments[1].text)
        assertEquals("Item one. Item two.", segments[2].text)
    }

    @Test
    fun voiceLoopStateMachineSupportsHandsFreeBargeInAndMute() {
        var sm = VoiceLoopStateMachine()
        val (s1, e1) = sm.handle(VoiceLoopEvent.Start(VoiceMode.HANDS_FREE_LOOP))
        sm = s1
        assertEquals(VoiceLoopState.Listening, sm.state)
        assertEquals(listOf(VoiceLoopEffect.StartMicrophoneCapture), e1)

        val (s2, e2) = sm.handle(VoiceLoopEvent.FinalTranscript("Hello Salk"))
        sm = s2
        assertEquals(VoiceLoopState.Thinking, sm.state)
        assertTrue(e2.contains(VoiceLoopEffect.SubmitTranscriptToLLM("Hello Salk")))

        val (s3, _) = sm.handle(VoiceLoopEvent.FirstAudioChunkReady)
        sm = s3
        assertEquals(VoiceLoopState.Speaking, sm.state)

        // Barge-in interrupts speaking and immediately returns to listening
        val (s4, e4) = sm.handle(VoiceLoopEvent.BargeIn)
        sm = s4
        assertEquals(VoiceLoopState.Listening, sm.state)
        assertTrue(e4.contains(VoiceLoopEffect.StopAudioPlaybackImmediately))
        assertTrue(e4.contains(VoiceLoopEffect.StartMicrophoneCapture))

        // Speaker mute prevents entering speaking state
        val (s5, e5) = sm.handle(VoiceLoopEvent.ToggleSpeakerMute)
        sm = s5
        assertTrue(sm.isSpeakerMuted)
        assertTrue(e5.contains(VoiceLoopEffect.SetSpeakerMuted(true)))

        val (s6, _) = sm.handle(VoiceLoopEvent.FinalTranscript("Silent test"))
        sm = s6
        val (s7, _) = sm.handle(VoiceLoopEvent.FirstAudioChunkReady)
        sm = s7
        assertEquals(VoiceLoopState.Thinking, sm.state) // stays thinking when muted
    }

    @Test
    fun ditheredSunProducesDeterministicRunsForAllModes() {
        for (mode in SunMode.entries) {
            val frame = SunFrame(
                pose = SunPose(x = 120.0, y = 120.0, radius = 90.0, horizon = 160.0, horizonOpacity = 1.0, glow = 0.6),
                mode = mode,
                time = DitheredSun.RESTING_TIME,
                level = 0.5,
            )
            val runs = DitheredSun.runs(frame, width = 240.0, height = 240.0, cell = 3.0)
            assertTrue(runs.isNotEmpty(), "Expected pixel runs for mode $mode")
            if (mode != SunMode.STILL) {
                assertTrue(runs.any { it.isSolar }, "Expected solar pixels for mode $mode")
            }
        }
    }

    @Test
    fun mockSalkRuntimeStreamsCompletionAndFallsBackFromTurboQuant() = runTest {
        val runtime = MockSalkRuntime(
            preinstalledModels = listOf(ModelCatalog.qwen35_4B),
            tokenDelayMs = 0L,
        )
        val loadResult = runtime.loadChatModel(ModelCatalog.qwen35_4B, 8192, KVCachePolicy.default)
        assertTrue(loadResult.usedFallback)
        assertFalse(loadResult.appliedAttempt.isTurboQuant)

        val events = runtime.streamCompletion(
            LLMGenerationRequest(
                conversationID = "conv-1",
                modelID = ModelCatalog.qwen35_4B.id,
                messages = listOf(ChatTurn(role = MessageRole.USER, content = "Hi")),
                systemPrompt = "You are Salk.",
                captureThinking = true,
            ),
        ).toList()

        assertTrue(events.any { it is LLMStreamEvent.ThinkingDelta })
        assertTrue(events.any { it is LLMStreamEvent.TextDelta })
        assertTrue(events.any { it is LLMStreamEvent.Completed })
    }
}
