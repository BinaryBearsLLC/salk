package com.binarybears.salk

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.ChatTagColor
import com.binarybears.salk.core.domain.ChatTagIcon
import com.binarybears.salk.core.domain.MessageRole
import com.binarybears.salk.core.domain.UserMemoryFormatter
import com.binarybears.salk.core.protocols.MockSalkRuntime
import com.binarybears.salk.core.protocols.SaveMemoryToolOutcome
import com.binarybears.salk.persistence.InMemoryConversationStore
import com.binarybears.salk.persistence.InMemoryPreferencesStore
import com.binarybears.salk.persistence.SqliteConversationStore
import com.binarybears.salk.viewmodel.AppViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UserMemoryTest {

    @Test
    fun sqliteStoreGroupsDeduplicatesAndDeletesBySectionOrItem() {
        val context = RuntimeEnvironment.getApplication()
        val store = SqliteConversationStore(context, dbName = "salk_memory_test.db")
        try {
            store.deleteAllMemory()
            val item1 = store.upsertMemoryItem("Preferences", "Prefers concise answers")
            store.upsertMemoryItem("preferences", "Prefers concise answers") // duplicate, should not multiply
            val item2 = store.upsertMemoryItem("Preferences", "Likes dark mode")
            store.upsertMemoryItem("Projects", "Building a local-first mobile app")

            val sections = UserMemoryFormatter.groupBySection(store.fetchMemoryItems())
            assertEquals(2, sections.size)
            val prefSection = sections.first { it.title.equals("Preferences", ignoreCase = true) }
            assertEquals(2, prefSection.items.size)

            // Delete a single item
            store.deleteMemoryItem(item1.id)
            val afterSingleDelete = UserMemoryFormatter.groupBySection(store.fetchMemoryItems())
            assertEquals(1, afterSingleDelete.first { it.title.equals("Preferences", ignoreCase = true) }.items.size)
            assertEquals(item2.fact, afterSingleDelete.first { it.title.equals("Preferences", ignoreCase = true) }.items.single().fact)

            // Delete an entire section
            store.deleteMemorySection("Preferences")
            val afterSectionDelete = UserMemoryFormatter.groupBySection(store.fetchMemoryItems())
            assertEquals(1, afterSectionDelete.size)
            assertEquals("Projects", afterSectionDelete.single().title)

            // Delete all
            store.deleteAllMemory()
            assertTrue(store.fetchMemoryItems().isEmpty())
            assertNull(UserMemoryFormatter.formatForSystemPrompt(emptyList()))
        } finally {
            context.deleteDatabase("salk_memory_test.db")
        }
    }

    @Test
    fun llmToolSavesSectionMemoryInjectsAcrossChatsAndRespectsDeletionAndToggle() = runBlocking {
        val runtime = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedMemorySave = "Work" to "Develops offline privacy-focused software",
            tokenDelayMs = 0L,
        )
        val store = InMemoryConversationStore()
        val prefsStore = InMemoryPreferencesStore(AppPreferences(enableUserMemory = true))
        val appVm = AppViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            sttRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            lifecycleRuntime = runtime,
            conversationStore = store,
            preferencesStore = prefsStore,
        )

        // Chat 1: LLM invokes remember_fact tool -> persisted & reflected in AppUiState.memorySections
        appVm.chatViewModel.sendMessage("Remember that I develop offline privacy-focused software.")
        assertTrue(runtime.savedMemoryOutcomes.last() is SaveMemoryToolOutcome.Saved)
        assertEquals(1, appVm.uiState.value.memorySections.size)
        assertEquals("Work", appVm.uiState.value.memorySections.single().title)
        assertEquals(
            "Develops offline privacy-focused software",
            appVm.uiState.value.memorySections.single().items.single().fact,
        )

        // Chat 2 (brand new conversation): saved memory section is injected into the system prompt
        runtime.scriptedMemorySave = null
        appVm.chatViewModel.createNewConversation()
        appVm.chatViewModel.sendMessage("What kind of software do I build?")
        val promptWithMemory = runtime.completionRequests.last().systemPrompt
        assertTrue(promptWithMemory.contains("[Work]"))
        assertTrue(promptWithMemory.contains("Develops offline privacy-focused software"))

        // Voice mode context also carries saved user memory
        val voiceCtx = appVm.chatViewModel.prepareVoiceTurn()
        assertNotNull(voiceCtx.userMemoryPrompt)
        assertTrue(voiceCtx.userMemoryPrompt!!.contains("Develops offline privacy-focused software"))

        // Turning off Personal memory stops tool & prompt injection without wiping stored items
        appVm.updatePreferences { it.copy(enableUserMemory = false) }
        appVm.chatViewModel.sendMessage("Test with memory disabled")
        val disabledReq = runtime.completionRequests.last()
        assertFalse(disabledReq.enableUserMemory)
        assertFalse(disabledReq.systemPrompt.contains("Develops offline privacy-focused software"))
        assertEquals(1, appVm.uiState.value.memorySections.size)

        // Re-enable and delete the entire "Work" section from Memory Inspector
        appVm.updatePreferences { it.copy(enableUserMemory = true) }
        appVm.deleteMemorySection("Work")
        assertTrue(appVm.uiState.value.memorySections.isEmpty())
        appVm.chatViewModel.sendMessage("After deleting section")
        assertFalse(runtime.completionRequests.last().systemPrompt.contains("Develops offline privacy-focused software"))
    }

    @Test
    fun sqlitePersistsChatProjectColorAndIconAndFiltersSidebar() {
        val context = RuntimeEnvironment.getApplication()
        val store = SqliteConversationStore(context, dbName = "salk_projects_test.db")
        try {
            val workChat = store.createConversation(title = "Architecture notes")
            store.appendMessage(workChat.id, role = MessageRole.USER, content = "Let's plan KMP")
            val homeChat = store.createConversation(title = "Espresso recipe")
            store.appendMessage(homeChat.id, role = MessageRole.USER, content = "18g in 36g out")

            val runtime = MockSalkRuntime(preinstalledModels = ModelCatalog.fullPack, tokenDelayMs = 0L)
            val appVm = AppViewModel(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
                llmRuntime = runtime,
                sttRuntime = runtime,
                ttsRuntime = runtime,
                downloadRuntime = runtime,
                audioPipeline = runtime,
                lifecycleRuntime = runtime,
                conversationStore = store,
                preferencesStore = InMemoryPreferencesStore(),
            )

            appVm.chatViewModel.updateConversationOrganization(
                conversationId = workChat.id,
                projectName = "Work",
                tagColor = ChatTagColor.SLATE,
                tagIcon = ChatTagIcon.CODE,
            )
            appVm.chatViewModel.updateConversationOrganization(
                conversationId = homeChat.id,
                projectName = "Personal",
                tagColor = ChatTagColor.AMBER,
                tagIcon = ChatTagIcon.HOME,
            )

            val reloaded = store.fetchConversation(workChat.id)
            assertNotNull(reloaded)
            assertEquals("Work", reloaded!!.projectName)
            assertEquals(ChatTagColor.SLATE, reloaded.tagColor)
            assertEquals(ChatTagIcon.CODE, reloaded.tagIcon)
            assertEquals(listOf("Personal", "Work"), appVm.chatViewModel.uiState.value.availableProjects)

            appVm.chatViewModel.setProjectFilter("Work")
            assertEquals(1, appVm.chatViewModel.uiState.value.filteredConversations.size)
            assertEquals(workChat.id, appVm.chatViewModel.uiState.value.filteredConversations.single().id)

            // Clearing the only chat in the active filter resets filter back to All cleanly
            appVm.chatViewModel.updateConversationOrganization(
                conversationId = workChat.id,
                projectName = null,
                tagColor = ChatTagColor.NONE,
                tagIcon = ChatTagIcon.NONE,
            )
            assertNull(appVm.chatViewModel.uiState.value.selectedProjectFilter)
            assertEquals(2, appVm.chatViewModel.uiState.value.filteredConversations.size)
        } finally {
            context.deleteDatabase("salk_projects_test.db")
        }
    }
}
