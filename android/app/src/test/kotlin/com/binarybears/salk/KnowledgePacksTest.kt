package com.binarybears.salk

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.KnowledgeToolOutcome
import com.binarybears.salk.core.protocols.MockSalkRuntime
import com.binarybears.salk.persistence.InMemoryConversationStore
import com.binarybears.salk.persistence.InMemoryPreferencesStore
import com.binarybears.salk.persistence.SqliteKnowledgeStore
import com.binarybears.salk.runtime.DocumentImportException
import com.binarybears.salk.runtime.DocumentImporter
import com.binarybears.salk.runtime.KnowledgeService
import com.binarybears.salk.viewmodel.AppViewModel
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KnowledgePacksTest {

    @Test
    fun importsRealMultiPagePdfIndexesSectionsPagesAndSearchesWithSqliteFts5() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(context)
        val dbName = "salk_knowledge_pdf_test_${System.nanoTime()}.db"
        val store = SqliteKnowledgeStore(context, dbName = dbName)
        val service = KnowledgeService(
            store = store,
            documentImporter = DocumentImporter(context),
            ioDispatcher = Dispatchers.Unconfined,
        )
        val pdfFile = createMountainSurvivalSamplePdf(context.cacheDir)

        try {
            val pack = service.importFile(pdfFile)

            assertEquals("Alpine Survival Field Manual", pack.title)
            assertEquals("pdf", pack.sourceType)
            assertTrue(pack.enabled)
            assertTrue("Expected at least 3 chunks for 3-page PDF", pack.chunkCount >= 3)
            assertTrue("Expected positive byte size", pack.sizeBytes > 0L)
            assertTrue(
                "Expected detected sections, got ${pack.sectionTitles}",
                pack.sectionTitles.any { it.contains("FIRE STARTING", ignoreCase = true) },
            )
            assertTrue(
                "Expected hypothermia section, got ${pack.sectionTitles}",
                pack.sectionTitles.any { it.contains("HYPOTHERMIA", ignoreCase = true) },
            )
            assertTrue(
                "Expected alpine plants section, got ${pack.sectionTitles}",
                pack.sectionTitles.any { it.contains("ALPINE PLANTS", ignoreCase = true) },
            )

            val chunks = service.listChunks(pack.id)
            assertEquals(pack.chunkCount, chunks.size)
            val pages = chunks.mapNotNull { it.pageNumber }.toSet()
            assertEquals(setOf(1, 2, 3), pages)

            // Search page 1: wet wood fire starting
            val fireHits = service.search("how to start fire with wet wood feather sticks")
            assertTrue("Expected hits for wet wood fire starting", fireHits.hits.isNotEmpty())
            val topFireHit = fireHits.hits.first()
            assertEquals(1, topFireHit.pageNumber)
            assertTrue(topFireHit.sectionHeading.contains("FIRE STARTING", ignoreCase = true))
            assertTrue(
                topFireHit.excerpt.contains("feather sticks", ignoreCase = true) ||
                    topFireHit.excerpt.contains("birch bark", ignoreCase = true),
            )

            // Search page 2: hypothermia first aid
            val hypoHits = service.search("hypothermia shivering gentle rewarming signs")
            assertTrue("Expected hits for hypothermia", hypoHits.hits.isNotEmpty())
            assertEquals(2, hypoHits.hits.first().pageNumber)
            assertTrue(hypoHits.hits.first().sectionHeading.contains("HYPOTHERMIA", ignoreCase = true))

            // Search page 3: alpine plants
            val plantHits = service.search("is Aconitum napellus toxic or edible?")
            assertTrue("Expected hits for Aconitum napellus", plantHits.hits.isNotEmpty())
            assertEquals(3, plantHits.hits.first().pageNumber)
            assertTrue(plantHits.hits.first().excerpt.contains("Aconitum napellus", ignoreCase = true))

            // Punctuation / FTS operator characters must never crash SQLite
            val noisyHits = store.searchChunks("(\"birch\" AND *wood*?) OR NOT -- \"Urtica dioica\"!")
            assertTrue("Sanitized FTS query should return valid hits", noisyHits.isNotEmpty())
        } finally {
            pdfFile.delete()
            store.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun rejectsBlankImageOnlyPdfWithClearMessage() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(context)
        val dbName = "salk_knowledge_empty_pdf_${System.nanoTime()}.db"
        val store = SqliteKnowledgeStore(context, dbName = dbName)
        val service = KnowledgeService(
            store = store,
            documentImporter = DocumentImporter(context),
            ioDispatcher = Dispatchers.Unconfined,
        )
        val blankPdf = File(context.cacheDir, "blank_scan_${System.nanoTime()}.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.save(blankPdf)
        }

        try {
            service.importFile(blankPdf)
            fail("Expected DocumentImportException for image-only/blank PDF")
        } catch (expected: DocumentImportException) {
            assertTrue(
                "Expected helpful scanned-PDF message, got: ${expected.message}",
                expected.message.orEmpty().contains("no selectable text", ignoreCase = true),
            )
            assertTrue(service.listPacks().isEmpty())
        } finally {
            blankPdf.delete()
            store.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun chatAndAppViewModelInjectPromptSearchToolDisableAndDeleteCleanly() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(context)
        val dbName = "salk_knowledge_vm_test_${System.nanoTime()}.db"
        val store = SqliteKnowledgeStore(context, dbName = dbName)
        val knowledgeService = KnowledgeService(
            store = store,
            documentImporter = DocumentImporter(context),
            ioDispatcher = Dispatchers.Unconfined,
        )
        val pdfFile = createMountainSurvivalSamplePdf(context.cacheDir)

        try {
            val runtime = MockSalkRuntime(
                preinstalledModels = ModelCatalog.fullPack,
                tokenDelayMs = 0L,
            ).apply {
                scriptedKnowledgeQuery = "wet wood feather sticks birch bark" to "Alpine Survival Field Manual"
            }
            val appVm = AppViewModel(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                llmRuntime = runtime,
                sttRuntime = runtime,
                ttsRuntime = runtime,
                downloadRuntime = runtime,
                audioPipeline = runtime,
                lifecycleRuntime = runtime,
                conversationStore = InMemoryConversationStore(),
                preferencesStore = InMemoryPreferencesStore(),
                knowledgeRuntime = knowledgeService,
            )

            // Import real PDF and refresh ViewModel state
            val importedPack = knowledgeService.importFile(pdfFile)
            appVm.refreshKnowledgePacks()
            assertEquals(1, appVm.uiState.value.knowledgePacks.size)
            assertEquals(importedPack.id, appVm.uiState.value.knowledgePacks.single().id)

            // Send chat turn -> enabled pack appears in system prompt & search_knowledge executes
            appVm.chatViewModel.sendMessage("How should I start a fire with wet wood in the mountains?")
            val firstReq = runtime.completionRequests.last()
            assertTrue("Expected enableKnowledgeSearch=true", firstReq.enableKnowledgeSearch)
            assertNotNull(firstReq.knowledgeSearchHandler)
            assertTrue(
                "System prompt should list active pack title",
                firstReq.systemPrompt.contains("Alpine Survival Field Manual"),
            )
            assertTrue(
                "System prompt should mention search_knowledge tool",
                firstReq.systemPrompt.contains("search_knowledge"),
            )

            assertEquals(1, runtime.knowledgeSearchOutcomes.size)
            val outcome = runtime.knowledgeSearchOutcomes.single()
            assertTrue("Expected Results outcome, got $outcome", outcome is KnowledgeToolOutcome.Results)
            val hits = (outcome as KnowledgeToolOutcome.Results).response.hits
            assertTrue("Expected matching PDF excerpts", hits.isNotEmpty())
            assertEquals(1, hits.first().pageNumber)
            assertTrue(hits.first().excerpt.contains("feather sticks", ignoreCase = true))

            // Voice mode context also includes the compact knowledge prompt index
            val voiceCtx = appVm.chatViewModel.prepareVoiceTurn()
            assertNotNull(voiceCtx.knowledgePromptIndex)
            assertTrue(voiceCtx.knowledgePromptIndex!!.contains("Alpine Survival Field Manual"))

            // Disable the pack -> excluded from search and from prompt index
            appVm.setKnowledgePackEnabled(importedPack.id, enabled = false)
            assertFalse(appVm.uiState.value.knowledgePacks.single().enabled)
            assertTrue(
                "Disabled pack must be excluded from search",
                knowledgeService.search("feather sticks").hits.isEmpty(),
            )

            appVm.chatViewModel.sendMessage("Check alpine plants again")
            val disabledReq = runtime.completionRequests.last()
            assertFalse("Expected enableKnowledgeSearch=false when all packs disabled", disabledReq.enableKnowledgeSearch)
            assertNull(disabledReq.knowledgeSearchHandler)
            assertFalse(
                "Disabled pack must not appear in system prompt",
                disabledReq.systemPrompt.contains("Alpine Survival Field Manual"),
            )
            assertEquals(
                "Tool must not be invoked when disabled",
                1,
                runtime.knowledgeSearchOutcomes.size,
            )

            val disabledVoiceCtx = appVm.chatViewModel.prepareVoiceTurn()
            assertNull(disabledVoiceCtx.knowledgePromptIndex)

            // Re-enable then delete -> pack and all chunks removed cleanly
            appVm.setKnowledgePackEnabled(importedPack.id, enabled = true)
            assertTrue(appVm.loadKnowledgeChunks(importedPack.id).isNotEmpty())

            appVm.deleteKnowledgePack(importedPack.id)
            assertTrue(appVm.uiState.value.knowledgePacks.isEmpty())
            assertTrue(store.fetchPacks().isEmpty())
            assertTrue(store.fetchChunks(importedPack.id).isEmpty())
            assertTrue(store.searchChunks("feather sticks", enabledOnly = false).isEmpty())
            assertTrue(store.searchChunks("Aconitum napellus", enabledOnly = false).isEmpty())
        } finally {
            pdfFile.delete()
            store.close()
            context.deleteDatabase(dbName)
        }
    }

    private fun createMountainSurvivalSamplePdf(directory: File): File {
        val file = File(directory, "alpine_survival_sample_${System.nanoTime()}.pdf")
        PDDocument().use { doc ->
            doc.documentInformation = PDDocumentInformation().apply {
                title = "Alpine Survival Field Manual"
                subject = "Offline wilderness first aid and alpine field reference"
            }

            addTextPage(
                doc = doc,
                heading = "FIRE STARTING WITH WET WOOD",
                lines = listOf(
                    "In wet alpine timberlines, avoid gathering soggy branches from the forest floor.",
                    "Split standing deadwood to reach the dry heartwood inside the trunk.",
                    "Carve thin curled shavings known as feather sticks to catch sparks reliably.",
                    "Strip papery outer birch bark, which contains flammable natural oils even when damp.",
                    "Build a dry baton platform beneath the tinder bundle to insulate flames from wet soil or snow.",
                ),
            )
            addTextPage(
                doc = doc,
                heading = "HYPOTHERMIA FIRST AID",
                lines = listOf(
                    "Mild hypothermia presents with vigorous shivering, clumsy fingers, and slurred speech.",
                    "Moderate to severe hypothermia causes shivering to stop, confusion, and slow breathing.",
                    "Move the casualty out of wind and rain, replace wet garments with dry insulating layers,",
                    "and cover the head and torso inside a vapor barrier or emergency bivy.",
                    "Use gentle passive rewarming and warm sweet drinks only if the patient is fully alert.",
                    "Never rub cold extremities vigorously or apply direct high heat to limbs.",
                ),
            )
            addTextPage(
                doc = doc,
                heading = "ALPINE PLANTS REFERENCE",
                lines = listOf(
                    "Aconitum napellus (monkshood) grows in damp alpine meadows with purple hood-shaped flowers.",
                    "WARNING: Aconitum napellus is lethally toxic in all parts due to aconitine alkaloids.",
                    "Never ingest or handle crushed stems with bare skin; it is NOT safe to eat.",
                    "Urtica dioica (stinging nettle) is an edible wild plant with serrated opposite leaves.",
                    "Wear gloves when harvesting young tops and boil leaves for at least two minutes to neutralize stinging hairs.",
                ),
            )

            doc.save(file)
        }
        return file
    }

    private fun addTextPage(
        doc: PDDocument,
        heading: String,
        lines: List<String>,
    ) {
        val page = PDPage(PDRectangle.A4)
        doc.addPage(page)
        PDPageContentStream(doc, page).use { stream ->
            var y = 760f
            stream.beginText()
            stream.setFont(PDType1Font.HELVETICA_BOLD, 16f)
            stream.newLineAtOffset(54f, y)
            stream.showText(heading)
            stream.endText()

            y -= 32f
            stream.beginText()
            stream.setFont(PDType1Font.HELVETICA, 11f)
            stream.newLineAtOffset(54f, y)
            for (line in lines) {
                stream.showText(line)
                stream.newLineAtOffset(0f, -18f)
            }
            stream.endText()
        }
    }
}
