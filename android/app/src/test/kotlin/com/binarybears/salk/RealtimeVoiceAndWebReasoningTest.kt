package com.binarybears.salk

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.memory.ContextWindowPreset
import com.binarybears.salk.core.protocols.MockSalkRuntime
import com.binarybears.salk.core.protocols.WebSearchHit
import com.binarybears.salk.core.protocols.WebSearchResponse
import com.binarybears.salk.core.protocols.WebSearchToolOutcome
import com.binarybears.salk.core.voice.SentenceChunker
import com.binarybears.salk.persistence.InMemoryConversationStore
import com.binarybears.salk.persistence.InMemoryPreferencesStore
import com.binarybears.salk.runtime.QvacLLMService
import com.binarybears.salk.viewmodel.AppViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RealtimeVoiceAndWebReasoningTest {

    @Test
    fun sentenceChunkerFastFirstClauseFlushesEarlyThenSwitchesToNormalSentences() {
        val fast = SentenceChunker(fastFirstClause = true)
        val standard = SentenceChunker(fastFirstClause = false)

        // Short comma clause with >= 4 words flushes immediately in fastFirstClause mode
        val firstFast = fast.append("In high mountain valleys, ")
        val firstStandard = standard.append("In high mountain valleys, ")
        assertEquals(listOf("In high mountain valleys,"), firstFast)
        assertTrue("Standard chunker should wait for full sentence", firstStandard.isEmpty())

        // Subsequent comma clause does NOT flush early; waits for full sentence
        val secondComma = fast.append("cold air settles quickly, ")
        assertTrue("Subsequent clause should use standard sentence boundary", secondComma.isEmpty())
        val secondSentence = fast.append("creating frost overnight. Next ")
        assertEquals(listOf("cold air settles quickly, creating frost overnight."), secondSentence)
        assertEquals("Next", fast.flush())
    }

    @Test
    fun sentenceChunkerFastFirstClauseHandlesShortSentenceAndTenWordFallback() {
        val shortSentence = SentenceChunker(fastFirstClause = true)
        assertEquals(listOf("Sure!"), shortSentence.append("Sure! Here"))

        val noPunct = SentenceChunker(fastFirstClause = true)
        val emitted = noPunct.append("One two three four five six seven eight nine ten eleven")
        assertEquals(1, emitted.size)
        assertEquals("One two three four five six seven eight nine ten", emitted.single())
        assertEquals("eleven", noPunct.flush())
    }

    @Test
    fun webSearchAutoReasoningEnablesOnlyWhenLiveResultsArrive() {
        // Offline / no web results with Think longer OFF -> stays OFF (zero speed penalty)
        assertEquals(
            false to 0L,
            QvacLLMService.resolvePostToolReasoning(
                initialCaptureThinking = false,
                initialReasoningBudget = 1024,
                receivedWebSearchResults = false,
            ),
        )

        // Live web results with Think longer OFF -> auto-enables reasoning with >= 1024 budget
        assertEquals(
            true to 1024L,
            QvacLLMService.resolvePostToolReasoning(
                initialCaptureThinking = false,
                initialReasoningBudget = null,
                receivedWebSearchResults = true,
            ),
        )
        assertEquals(
            true to 1024L,
            QvacLLMService.resolvePostToolReasoning(
                initialCaptureThinking = false,
                initialReasoningBudget = 512,
                receivedWebSearchResults = true,
            ),
        )
        assertEquals(
            true to 2048L,
            QvacLLMService.resolvePostToolReasoning(
                initialCaptureThinking = false,
                initialReasoningBudget = 2048,
                receivedWebSearchResults = true,
            ),
        )

        // Explicit Think longer ON -> preserved regardless of web search
        assertEquals(
            true to 2048L,
            QvacLLMService.resolvePostToolReasoning(
                initialCaptureThinking = true,
                initialReasoningBudget = 2048,
                receivedWebSearchResults = false,
            ),
        )

        val encoded = QvacLLMService.encodeWebSearchOutcome(
            query = "alpine weather",
            outcome = WebSearchToolOutcome.Results(
                WebSearchResponse(
                    query = "alpine weather",
                    results = listOf(WebSearchHit("Report", "Clear skies", "https://example.org")),
                    source = "test",
                ),
            ),
        )
        assertTrue(encoded.toString().contains("cross-check", ignoreCase = true))
    }

    @Test
    fun autoFastRamIsDefaultAndSwitchesCleanlyWithAutoExtendedSsd() {
        val defaults = AppPreferences()
        assertTrue("Context window should default to Auto", defaults.contextWindowAuto)
        assertFalse("Auto Fast (RAM) should default diskAssistedContext=false", defaults.diskAssistedContext)
        assertTrue(defaults.preloadTTSOnLaunch)
        assertTrue(defaults.preloadSTTOnLaunch)
        assertTrue(defaults.preloadLLMOnLaunch)

        val runtime = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            simulatedPhysicalMemoryBytes = 12_000_000_000L,
            simulatedAvailableMemoryBytes = 6_000_000_000L,
        )
        val app = AppViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            lifecycleRuntime = runtime,
            conversationStore = InMemoryConversationStore(),
            preferencesStore = InMemoryPreferencesStore(defaults),
            physicalMemoryBytes = 12_000_000_000L,
        )

        // Default: Auto Fast (RAM)
        assertTrue(app.uiState.value.preferences.contextWindowAuto)
        assertFalse(app.uiState.value.preferences.diskAssistedContext)

        // Switch to Auto Extended (SSD)
        app.updatePreferences { it.copy(contextWindowAuto = true, diskAssistedContext = true) }
        assertTrue(app.uiState.value.preferences.contextWindowAuto)
        assertTrue(app.uiState.value.preferences.diskAssistedContext)

        // Switch to manual 16K and back to Auto Fast (RAM)
        app.updatePreferences {
            it.copy(contextWindowAuto = false, contextWindow = ContextWindowPreset.EXTENDED_16K)
        }
        assertFalse(app.uiState.value.preferences.contextWindowAuto)
        assertEquals(ContextWindowPreset.EXTENDED_16K, app.resolvedContextWindowPreset())

        app.updatePreferences { it.copy(contextWindowAuto = true, diskAssistedContext = false) }
        assertTrue(app.uiState.value.preferences.contextWindowAuto)
        assertFalse(app.uiState.value.preferences.diskAssistedContext)
    }
}
