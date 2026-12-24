package com.binarybears.salk

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.WebSearchPermissionMode
import com.binarybears.salk.core.protocols.MockSalkRuntime
import com.binarybears.salk.core.protocols.WebSearchHit
import com.binarybears.salk.core.protocols.WebSearchResponse
import com.binarybears.salk.core.protocols.WebSearchRuntime
import com.binarybears.salk.core.protocols.WebSearchToolOutcome
import com.binarybears.salk.persistence.InMemoryConversationStore
import com.binarybears.salk.runtime.WebSearchService
import com.binarybears.salk.viewmodel.ChatViewModel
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

class WebSearchToolTest {

    private class FakeWebSearchRuntime : WebSearchRuntime {
        val queries = mutableListOf<String>()
        override suspend fun search(query: String, maxResults: Int): WebSearchResponse {
            queries.add(query)
            return WebSearchResponse(
                query = query,
                results = listOf(
                    WebSearchHit(
                        title = "Live Result for $query",
                        snippet = "Current real-time summary.",
                        url = "https://example.org/live",
                    ),
                ),
                source = "fake",
            )
        }
    }

    @Test
    fun parsesDuckDuckGoHtmlAndUnwrapsRedirectUrls() {
        val sampleHtml = """
            <div class="result">
              <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.org%2Fnews%3Fa%3D1&amp;rut=abc">
                <b>Breaking</b> News &amp; Updates
              </a>
              <a class="result__snippet">Latest <b>live</b> report from today&#39;s briefing.</a>
            </div>
            <div class="result">
              <a class="result__a" href="javascript:alert(1)">Unsafe Link</a>
              <div class="result__snippet">Should be ignored.</div>
            </div>
        """.trimIndent()

        val hits = WebSearchService.parseDuckDuckGoHtml(sampleHtml, maxResults = 5)
        assertEquals(1, hits.size)
        assertEquals("Breaking News & Updates", hits[0].title)
        assertEquals("https://example.org/news?a=1", hits[0].url)
        assertEquals("Latest live report from today's briefing.", hits[0].snippet)
    }

    @Test
    fun parsesInstantAnswerAndWikipediaFallbacks() {
        val instantJson = """
            {
              "Heading": "Kotlin",
              "AbstractText": "Kotlin is a cross-platform programming language.",
              "AbstractURL": "https://kotlinlang.org"
            }
        """.trimIndent()
        val instantHits = WebSearchService.parseDuckDuckGoInstantJson(instantJson, maxResults = 3)
        assertEquals(1, instantHits.size)
        assertEquals("Kotlin", instantHits[0].title)
        assertEquals("https://kotlinlang.org", instantHits[0].url)

        val wikiJson = """
            {
              "query": {
                "search": [
                  {"title": "Jonas Salk", "snippet": "American <span class=\"searchmatch\">virologist</span>."}
                ]
              }
            }
        """.trimIndent()
        val wikiHits = WebSearchService.parseWikipediaSearchJson(wikiJson, maxResults = 3)
        assertEquals(1, wikiHits.size)
        assertEquals("Jonas Salk", wikiHits[0].title)
        assertEquals("American virologist.", wikiHits[0].snippet)
        assertEquals("https://en.wikipedia.org/wiki/Jonas_Salk", wikiHits[0].url)
    }

    @Test
    fun askModePromptsOnceAndAlwaysAllowPersistsWithoutRePrompting() = runBlocking {
        val runtime = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedWebSearchQuery = "current weather Rome",
            tokenDelayMs = 0L,
        )
        val fakeSearch = FakeWebSearchRuntime()
        var prefs = AppPreferences(webSearchMode = WebSearchPermissionMode.ASK)

        val vm = ChatViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            store = InMemoryConversationStore(),
            preferencesProvider = { prefs },
            webSearchRuntime = fakeSearch,
            isOfflineProvider = { false },
            onWebSearchModeChanged = { newMode -> prefs = prefs.copy(webSearchMode = newMode) },
        )

        // Turn 1: ASK mode pops up permission dialog; user chooses "Allow once"
        val turn1 = launch { vm.sendMessage("What is the weather in Rome?") }
        waitUntil { vm.uiState.value.pendingWebSearchPermission != null }
        assertEquals("current weather Rome", vm.uiState.value.pendingWebSearchPermission?.query)
        vm.approvePendingWebSearchOnce()
        turn1.join()

        assertEquals(WebSearchPermissionMode.ASK, prefs.webSearchMode)
        assertEquals(listOf("current weather Rome"), fakeSearch.queries)
        assertTrue(runtime.webSearchOutcomes.last() is WebSearchToolOutcome.Results)

        // Turn 2: ASK mode prompts again; user chooses "Always allow"
        val turn2 = launch { vm.sendMessage("Check again") }
        waitUntil { vm.uiState.value.pendingWebSearchPermission != null }
        vm.approvePendingWebSearchAlways()
        turn2.join()

        assertEquals(WebSearchPermissionMode.ALWAYS_ALLOW, prefs.webSearchMode)
        assertEquals(2, fakeSearch.queries.size)

        // Turn 3: ALWAYS_ALLOW executes automatically without popping up any dialog
        vm.sendMessage("Check a third time")
        assertNull(vm.uiState.value.pendingWebSearchPermission)
        assertEquals(3, fakeSearch.queries.size)
        assertTrue(runtime.webSearchOutcomes.last() is WebSearchToolOutcome.Results)
    }

    @Test
    fun declineOfflineAndDisabledModesNeverTouchNetwork() = runBlocking {
        val runtime = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedWebSearchQuery = "latest headlines",
            tokenDelayMs = 0L,
        )
        val fakeSearch = FakeWebSearchRuntime()
        var prefs = AppPreferences(webSearchMode = WebSearchPermissionMode.ASK)
        var offline = false

        val vm = ChatViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            store = InMemoryConversationStore(),
            preferencesProvider = { prefs },
            webSearchRuntime = fakeSearch,
            isOfflineProvider = { offline },
        )

        // Case 1: User declines pop-up -> DeniedByUser, 0 searches
        val declinedTurn = launch { vm.sendMessage("Latest news?") }
        waitUntil { vm.uiState.value.pendingWebSearchPermission != null }
        vm.declinePendingWebSearch()
        declinedTurn.join()
        assertTrue(fakeSearch.queries.isEmpty())
        assertEquals(WebSearchToolOutcome.DeniedByUser, runtime.webSearchOutcomes.last())

        // Case 2: Device offline -> Offline immediately, no pop-up, 0 searches
        offline = true
        vm.sendMessage("Latest news offline?")
        assertNull(vm.uiState.value.pendingWebSearchPermission)
        assertTrue(fakeSearch.queries.isEmpty())
        assertEquals(WebSearchToolOutcome.Offline, runtime.webSearchOutcomes.last())

        // Case 3: Mode OFF -> enableWebSearch is false on LLM request
        offline = false
        prefs = prefs.copy(webSearchMode = WebSearchPermissionMode.OFF)
        vm.sendMessage("Strict offline check")
        assertFalse(runtime.completionRequests.last().enableWebSearch)
        assertTrue(fakeSearch.queries.isEmpty())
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
