package com.binarybears.salk

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.MessageRole
import com.binarybears.salk.core.memory.ContextWindowPreset
import com.binarybears.salk.core.memory.ConversationCompactor
import com.binarybears.salk.core.memory.ConversationMemory
import com.binarybears.salk.core.protocols.MockSalkRuntime
import com.binarybears.salk.persistence.InMemoryConversationStore
import com.binarybears.salk.viewmodel.ChatViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LongChatTest {

    @Test
    fun makeRoomCompactsOlderMessagesAndPreservesSummary() = runBlocking {
        val runtime = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedReplyTokens = listOf("The user asked about local AI on Android and wants concise answers."),
            tokenDelayMs = 0L,
        )
        val store = InMemoryConversationStore()
        val prefs = AppPreferences(
            contextWindow = ContextWindowPreset.COMPACT_4K,
            maxResponseTokens = 1024,
            autoTrimContext = true,
        )
        val vm = ChatViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            store = store,
            preferencesProvider = { prefs },
        )

        val convo = vm.createNewConversation()!!
        val longChunk = "Android local inference runs with QVAC offline. ".repeat(60)
        repeat(6) { idx ->
            store.appendMessage(convo.id, role = MessageRole.USER, content = "Question $idx: $longChunk")
            store.appendMessage(convo.id, role = MessageRole.ASSISTANT, content = "Answer $idx: $longChunk")
        }
        vm.reloadConversations()
        vm.refreshContextBudget()

        assertTrue(vm.uiState.value.canMakeRoom)
        val compacted = vm.makeRoom()
        assertTrue(compacted)

        val memory = vm.uiState.value.memory
        assertNotNull(memory.summary)
        assertNotNull(memory.firstRememberedID)
        assertEquals(1, memory.compactionCount)
        assertTrue(runtime.clearedConversationKVCaches.contains(convo.id))
    }

    @Test
    fun forgetOldestMessagesDropsOlderTurnsWithoutSummary() = runBlocking {
        val runtime = MockSalkRuntime(preinstalledModels = ModelCatalog.fullPack, tokenDelayMs = 0L)
        val store = InMemoryConversationStore()
        val prefs = AppPreferences(
            contextWindow = ContextWindowPreset.COMPACT_4K,
            maxResponseTokens = 1024,
            autoTrimContext = false,
        )
        val vm = ChatViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            store = store,
            preferencesProvider = { prefs },
        )

        val convo = vm.createNewConversation()!!
        val filler = "Detailed conversation history about on-device models. ".repeat(55)
        repeat(6) { idx ->
            store.appendMessage(convo.id, role = MessageRole.USER, content = "Turn $idx $filler")
            store.appendMessage(convo.id, role = MessageRole.ASSISTANT, content = "Reply $idx $filler")
        }
        vm.reloadConversations()
        vm.refreshContextBudget()

        assertTrue(vm.uiState.value.needsLongChatChoice)
        vm.forgetOldestMessages()

        val memory = vm.uiState.value.memory
        assertNull(memory.summary)
        assertNotNull(memory.firstRememberedID)
        assertEquals(0, memory.compactionCount)
    }

    @Test
    fun reachingMaxCompactionsPromptsUserForLongChatChoice() = runBlocking {
        val runtime = MockSalkRuntime(preinstalledModels = ModelCatalog.fullPack, tokenDelayMs = 0L)
        val store = InMemoryConversationStore()
        val prefs = AppPreferences(
            contextWindow = ContextWindowPreset.COMPACT_4K,
            maxResponseTokens = 1024,
            autoTrimContext = true,
        )
        val vm = ChatViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            store = store,
            preferencesProvider = { prefs },
        )

        val convo = vm.createNewConversation()!!
        store.updateConversation(
            convo.copy(
                memorySummary = "Earlier notes.",
                compactionCount = ConversationCompactor.maximumCompactions,
            ),
        )
        val filler = "Lots of tokens to push this chat over eighty percent full. ".repeat(65)
        repeat(6) { idx ->
            store.appendMessage(convo.id, role = MessageRole.USER, content = "User $idx $filler")
            store.appendMessage(convo.id, role = MessageRole.ASSISTANT, content = "Assistant $idx $filler")
        }
        vm.reloadConversations()
        vm.refreshContextBudget()

        assertTrue(vm.uiState.value.needsLongChatChoice)
        assertTrue(
            ConversationCompactor.rememberedTurns(
                vm.uiState.value.messages,
                ConversationMemory(firstRememberedID = vm.uiState.value.messages.last().id),
            ).size == 1,
        )
    }

    @Test
    fun autoCompactionTracksDynamicFallbackContextSize() = runBlocking {
        // Runtime simulates a device whose active context size stepped down to 4K
        val runtime = MockSalkRuntime(
            preinstalledModels = ModelCatalog.fullPack,
            scriptedReplyTokens = listOf("Concise summary of the earlier discussion."),
            tokenDelayMs = 0L,
            simulatedPhysicalMemoryBytes = 8_500_000_000L,
            simulatedAvailableMemoryBytes = 2_000_000_000L,
        )
        val store = InMemoryConversationStore()
        // User selected 16K manually, but resolved/loaded context stepped down to 4K
        val prefs = AppPreferences(
            contextWindow = ContextWindowPreset.EXTENDED_16K,
            contextWindowAuto = false,
            maxResponseTokens = 1024,
            autoTrimContext = true,
        )
        val vm = ChatViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = runtime,
            ttsRuntime = runtime,
            downloadRuntime = runtime,
            audioPipeline = runtime,
            store = store,
            preferencesProvider = { prefs },
            resolvedContextTokensProvider = { ContextWindowPreset.COMPACT_4K.tokenCount },
        )

        val convo = vm.createNewConversation()!!
        val longChunk = "Auto compaction should respect the real active context window. ".repeat(55)
        repeat(6) { idx ->
            store.appendMessage(convo.id, role = MessageRole.USER, content = "Msg $idx: $longChunk")
            store.appendMessage(convo.id, role = MessageRole.ASSISTANT, content = "Ans $idx: $longChunk")
        }
        vm.reloadConversations()
        vm.refreshContextBudget()

        assertEquals(ContextWindowPreset.COMPACT_4K.tokenCount, vm.uiState.value.contextBudget.maxTokens)
        assertTrue(vm.uiState.value.canMakeRoom)
        assertTrue(vm.makeRoom())
        assertEquals(1, vm.uiState.value.memory.compactionCount)
    }
}
