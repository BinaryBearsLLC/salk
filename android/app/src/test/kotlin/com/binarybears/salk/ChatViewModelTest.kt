package com.binarybears.salk

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.MessageRole
import com.binarybears.salk.core.protocols.MockSalkRuntime
import com.binarybears.salk.persistence.InMemoryConversationStore
import com.binarybears.salk.viewmodel.ChatViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatViewModelTest {

    private fun makeChat(
        runtime: MockSalkRuntime = MockSalkRuntime(preinstalledModels = ModelCatalog.fullPack, tokenDelayMs = 2L),
        prefs: AppPreferences = AppPreferences(),
        copied: MutableList<String> = mutableListOf(),
    ): Pair<ChatViewModel, InMemoryConversationStore> {
        val store = InMemoryConversationStore()
        var currentPrefs = prefs
        val vm = ChatViewModel(
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default),
            llmRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            store = store,
            preferencesProvider = { currentPrefs },
            clipboardCopy = { copied.add(it) },
        )
        return vm to store
    }

    @Test
    fun sendMessageStreamsAndPersistsReply() = runBlocking {
        val runtime = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedReplyTokens = listOf("Polio ", "vaccine ", "was ", "free."),
            tokenDelayMs = 1L,
        )
        val (vm, store) = makeChat(runtime = runtime)

        vm.sendMessage("Tell me about Jonas Salk")

        val state = vm.uiState.value
        assertFalse(state.isGenerating)
        assertEquals(2, state.messages.size)
        assertEquals(MessageRole.USER, state.messages[0].role)
        assertEquals("Tell me about Jonas Salk", state.messages[0].content)
        assertEquals(MessageRole.ASSISTANT, state.messages[1].role)
        assertEquals("Polio vaccine was free.", state.messages[1].content)
        assertNotNull(state.messages[1].stats)

        val persisted = store.fetchConversations()
        assertEquals(1, persisted.size)
        assertEquals(2, persisted.first().messages.size)
        assertTrue(persisted.first().title.contains("Jonas Salk"))
    }

    @Test
    fun thinkingModeCapturesReasoningTokensAndDuration() = runBlocking {
        val runtime = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedThinkingTokens = listOf("Step 1. ", "Step 2."),
            scriptedReplyTokens = listOf("Final answer."),
            tokenDelayMs = 2L,
        )
        val (vm, _) = makeChat(
            runtime = runtime,
            prefs = AppPreferences(enableThinking = true),
        )

        vm.sendMessage("Solve 2 + 2")

        val assistant = vm.uiState.value.messages.last()
        assertEquals("Final answer.", assistant.content)
        assertEquals("Step 1. Step 2.", assistant.thinkingContent)
        assertNotNull(assistant.thinkingDuration)
    }

    @Test
    fun regenerateRemovesPreviousAssistantMessageAndClearsKVCache() = runBlocking {
        val runtime = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedReplyTokens = listOf("First take."),
            tokenDelayMs = 1L,
        )
        val (vm, _) = makeChat(runtime = runtime)

        vm.sendMessage("Write a haiku")
        assertEquals("First take.", vm.uiState.value.messages.last().content)

        val convoId = vm.uiState.value.activeConversation!!.id
        runtime.scriptedReplyTokens = listOf("Second take.")
        vm.regenerateLastResponse()

        assertEquals(2, vm.uiState.value.messages.size)
        assertEquals("Second take.", vm.uiState.value.messages.last().content)
        assertTrue(runtime.clearedConversationKVCaches.contains(convoId))
    }

    @Test
    fun deleteConversationClearsKVCacheAndRemovesFromStore() = runBlocking {
        val runtime = MockSalkRuntime(preinstalledModels = ModelCatalog.fullPack, tokenDelayMs = 1L)
        val (vm, store) = makeChat(runtime = runtime)

        vm.sendMessage("Private message")
        val convo = vm.uiState.value.activeConversation!!
        vm.deleteConversation(convo)

        assertTrue(store.fetchConversations().isEmpty())
        assertTrue(vm.uiState.value.messages.isEmpty())
        assertTrue(runtime.clearedConversationKVCaches.contains(convo.id))
    }

    @Test
    fun missingModelShowsHelpfulErrorWithoutCrashing() = runBlocking {
        val runtime = MockSalkRuntime(preinstalledModels = emptyList())
        val (vm, _) = makeChat(runtime = runtime)

        vm.sendMessage("Hello?")

        assertNotNull(vm.uiState.value.errorBannerMessage)
        assertTrue(vm.uiState.value.isLastMessageUnanswered)
    }

    @Test
    fun copyAndReadAloudUpdateStateAndPlayback() = runBlocking {
        val runtime = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedReplyTokens = listOf("First paragraph.\n\nSecond paragraph."),
            tokenDelayMs = 1L,
            playbackDelayMs = 30L,
        )
        val copied = mutableListOf<String>()
        val (vm, _) = makeChat(runtime = runtime, copied = copied)

        vm.sendMessage("Speak to me")
        val reply = vm.uiState.value.messages.last()

        vm.copyMessage(reply)
        assertEquals(listOf(reply.content), copied)
        assertEquals(reply.id, vm.uiState.value.copiedMessageID)

        vm.toggleReadAloud(reply)
        delay(20L)
        assertEquals(reply.id, vm.uiState.value.speakingMessageID)

        vm.stopReadAloud()
        assertNull(vm.uiState.value.speakingMessageID)
        assertTrue(runtime.playbackStopCount >= 1)
    }

    @Test
    fun cancelGenerationStopsActiveStream() = runBlocking {
        val runtime = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedReplyTokens = List(40) { "word$it " },
            tokenDelayMs = 20L,
        )
        val (vm, _) = makeChat(runtime = runtime)

        val job = launch { vm.sendMessage("Tell a long story") }
        delay(50L)
        vm.cancelGeneration()
        job.join()

        assertFalse(vm.uiState.value.isGenerating)
        assertTrue(runtime.generationCancelledCount >= 1)
    }
}
