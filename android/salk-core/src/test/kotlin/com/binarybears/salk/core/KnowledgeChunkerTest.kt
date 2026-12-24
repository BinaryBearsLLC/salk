package com.binarybears.salk.core

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.KnowledgeChunker
import com.binarybears.salk.core.domain.KnowledgePack
import com.binarybears.salk.core.domain.KnowledgeSearchHit
import com.binarybears.salk.core.domain.KnowledgeSearchResponse
import com.binarybears.salk.core.domain.KnowledgeToolOutcome
import com.binarybears.salk.core.domain.MessageRole
import com.binarybears.salk.core.protocols.LLMGenerationRequest
import com.binarybears.salk.core.protocols.LLMStreamEvent
import com.binarybears.salk.core.protocols.MockSalkRuntime
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KnowledgeChunkerTest {

    @Test
    fun emptyAndBlankInputProducesNoChunks() {
        assertTrue(KnowledgeChunker.chunkDocument("pack-1", "").isEmpty())
        assertTrue(KnowledgeChunker.chunkDocument("pack-1", "   \n\n\t  ").isEmpty())
        assertTrue(KnowledgeChunker.chunkDocument("pack-1", "[Page 1]\n\n[Page 2]\n").isEmpty())
    }

    @Test
    fun detectsMarkdownHeadingsAndTracksOrder() {
        val markdown = """
            # Wilderness Firecraft

            Always clear dry leaves away from the hearth before sparking tinder.

            ## Wet Wood Techniques

            Split dead standing branches to expose the dry inner heartwood. Carve thin feather sticks for ignition.

            ### Birch Bark Tinder

            Thin strips of dry bark ignite even in damp mountain fog.
        """.trimIndent()

        val chunks = KnowledgeChunker.chunkDocument(packId = "pack-md", rawText = markdown)
        assertEquals(3, chunks.size)

        assertEquals("Wilderness Firecraft", chunks[0].sectionHeading)
        assertEquals(0, chunks[0].orderIndex)
        assertEquals("pack-md", chunks[0].packId)
        assertTrue(chunks[0].content.contains("clear dry leaves"))

        assertEquals("Wet Wood Techniques", chunks[1].sectionHeading)
        assertEquals(1, chunks[1].orderIndex)
        assertTrue(chunks[1].content.contains("feather sticks"))

        assertEquals("Birch Bark Tinder", chunks[2].sectionHeading)
        assertEquals(2, chunks[2].orderIndex)
        assertTrue(chunks[2].content.contains("Birch Bark").not() || chunks[2].content.contains("Thin strips"))
    }

    @Test
    fun detectsPageMarkersAndPreservesPageNumbersWithoutLeakingMarkerText() {
        val pdfExtracted = """
            [Page 1]
            FIRE STARTING

            In wet alpine weather, split damp branches down to dry inner wood and shave feather sticks.

            [Page 2]
            HYPOTHERMIA FIRST AID

            Move the person out of wind and rain, replace wet clothing with dry insulation, and rewarm gradually.

            [Page 3]
            3. Alpine Plants

            Never eat Aconitum napellus (monkshood); it is highly toxic even in small quantities.
        """.trimIndent()

        val chunks = KnowledgeChunker.chunkDocument(packId = "pack-pdf", rawText = pdfExtracted)
        assertEquals(3, chunks.size)

        assertEquals(1, chunks[0].pageNumber)
        assertEquals("FIRE STARTING", chunks[0].sectionHeading)
        assertFalse(chunks[0].content.contains("[Page 1]"))

        assertEquals(2, chunks[1].pageNumber)
        assertEquals("HYPOTHERMIA FIRST AID", chunks[1].sectionHeading)
        assertFalse(chunks[1].content.contains("[Page 2]"))

        assertEquals(3, chunks[2].pageNumber)
        assertEquals("3. Alpine Plants", chunks[2].sectionHeading)
        assertFalse(chunks[2].content.contains("[Page 3]"))
    }

    @Test
    fun doesNotMistakeConsecutiveNumberedListForHeadings() {
        val text = """
            # Camp Setup

            1. Choose flat ground above flood lines.
            2. Stake the windward corners first.
            3. Tension the guylines evenly.
        """.trimIndent()

        val chunks = KnowledgeChunker.chunkDocument(packId = "pack-list", rawText = text)
        assertEquals(1, chunks.size)
        assertEquals("Camp Setup", chunks[0].sectionHeading)
        assertTrue(chunks[0].content.contains("1. Choose flat ground"))
        assertTrue(chunks[0].content.contains("3. Tension the guylines"))
    }

    @Test
    fun splitsLongSectionWithCleanBoundaryOverlap() {
        val sentences = (1..18).joinToString(" ") { idx ->
            "Sentence number $idx describes practical alpine field guidance for reliable shelter construction."
        }
        val doc = "# Shelter Building\n\n$sentences"

        val chunks = KnowledgeChunker.chunkDocument(
            packId = "pack-long",
            rawText = doc,
            targetChars = 420,
            overlapChars = 110,
        )

        assertTrue(chunks.size >= 3, "Expected at least 3 chunks, got ${chunks.size}")
        for (i in chunks.indices) {
            assertEquals("Shelter Building", chunks[i].sectionHeading)
            assertEquals(i, chunks[i].orderIndex)
            assertTrue(chunks[i].content.length <= 440, "Chunk $i too long: ${chunks[i].content.length}")
        }

        // Consecutive chunks must share overlapping words from the tail of the prior chunk.
        val firstTailWords = chunks[0].content.split(Regex("\\s+")).takeLast(4).joinToString(" ")
        assertTrue(
            chunks[1].content.contains(firstTailWords),
            "Expected chunk 1 to contain overlap '$firstTailWords', actual: ${chunks[1].content.take(160)}",
        )
    }

    @Test
    fun summarizeSectionsReturnsDistinctHeadingsInOrderWithLimit() {
        val doc = """
            # Firecraft
            Tinder notes.

            ## firecraft
            Duplicate case-insensitive heading should not repeat.

            ## Water Treatment
            Boil for one minute at rolling boil.

            ## Navigation
            Use terrain association and compass bearings.

            ## First Aid
            Control severe bleeding first.
        """.trimIndent()

        val chunks = KnowledgeChunker.chunkDocument("pack-sec", doc)
        assertEquals(
            listOf("Firecraft", "Water Treatment", "Navigation", "First Aid"),
            KnowledgeChunker.summarizeSections(chunks),
        )
        assertEquals(
            listOf("Firecraft", "Water Treatment"),
            KnowledgeChunker.summarizeSections(chunks, maxSections = 2),
        )
    }

    @Test
    fun formatPromptIndexListsOnlyEnabledPacksAndRespectsBudget() {
        val enabledPack = KnowledgePack(
            id = "p1",
            title = "Alpine Field Manual",
            description = "Mountain guide",
            sourceType = "pdf",
            enabled = true,
            chunkCount = 14,
            sectionTitles = listOf("Fire Starting", "Hypothermia", "Alpine Plants"),
        )
        val disabledPack = KnowledgePack(
            id = "p2",
            title = "Secret Disabled Manual",
            description = "Disabled",
            sourceType = "md",
            enabled = false,
            chunkCount = 5,
            sectionTitles = listOf("Hidden Section"),
        )

        assertNull(KnowledgeChunker.formatPromptIndex(emptyList()))
        assertNull(KnowledgeChunker.formatPromptIndex(listOf(disabledPack)))

        val prompt = KnowledgeChunker.formatPromptIndex(listOf(enabledPack, disabledPack))
        assertNotNull(prompt)
        assertTrue(prompt.contains("Alpine Field Manual"))
        assertTrue(prompt.contains("Fire Starting"))
        assertFalse(prompt.contains("Secret Disabled Manual"))
        assertFalse(prompt.contains("Hidden Section"))

        // Verify strict maxChars budget with many packs
        val manyPacks = (1..20).map { i ->
            KnowledgePack(
                id = "pack-$i",
                title = "Reference Handbook Volume $i",
                sourceType = "pdf",
                enabled = true,
                chunkCount = 20,
                sectionTitles = listOf("Introduction", "Emergency Procedures", "Equipment Checklist"),
            )
        }
        val compact = KnowledgeChunker.formatPromptIndex(manyPacks, maxChars = 220)
        assertNotNull(compact)
        assertTrue(compact.length <= 220, "Prompt index exceeded maxChars: ${compact.length}")
        assertTrue(compact.contains("Reference Handbook Volume 1"))
    }

    @Test
    fun mockSalkRuntimeInvokesKnowledgeSearchHandlerWhenEnabled() = runTest {
        val model = ModelCatalog.defaultChatModel
        val runtime = MockSalkRuntime(
            preinstalledModels = listOf(model),
            scriptedKnowledgeQuery = "wet wood fire" to "Alpine Field Manual",
            tokenDelayMs = 0L,
        )

        val request = LLMGenerationRequest(
            conversationID = "conv-1",
            modelID = model.id,
            messages = listOf(ChatTurn(role = MessageRole.USER, content = "How do I light wet wood?")),
            systemPrompt = "Test prompt",
            enableKnowledgeSearch = true,
            knowledgeSearchHandler = { query, packName ->
                assertEquals("wet wood fire", query)
                assertEquals("Alpine Field Manual", packName)
                KnowledgeToolOutcome.Results(
                    KnowledgeSearchResponse(
                        query = query,
                        hits = listOf(
                            KnowledgeSearchHit(
                                packId = "p1",
                                packTitle = "Alpine Field Manual",
                                sectionHeading = "Wet Wood Techniques",
                                pageNumber = 1,
                                excerpt = "Split damp branches and shave feather sticks.",
                                score = 4.2,
                            ),
                        ),
                    ),
                )
            },
        )

        val events = runtime.streamCompletion(request).toList()
        assertTrue(events.any { it is LLMStreamEvent.ToolStatus && it.statusText?.contains("knowledge", ignoreCase = true) == true })
        assertEquals(1, runtime.knowledgeSearchOutcomes.size)
        val outcome = assertIs<KnowledgeToolOutcome.Results>(runtime.knowledgeSearchOutcomes.first())
        assertEquals(1, outcome.response.hits.size)
        assertEquals("Wet Wood Techniques", outcome.response.hits.first().sectionHeading)
    }
}
