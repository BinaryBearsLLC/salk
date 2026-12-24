package com.binarybears.salk.core

import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.MessageRole
import com.binarybears.salk.core.memory.ConversationCompactor
import com.binarybears.salk.core.memory.ConversationMemory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConversationCompactorTest {
    @Test
    fun planSplitsOlderAndRecentStartingAtUserTurn() {
        val turns = (1..8).flatMap { i ->
            listOf(
                ChatTurn(id = "u$i", role = MessageRole.USER, content = "Question number $i " + "detail ".repeat(40)),
                ChatTurn(id = "a$i", role = MessageRole.ASSISTANT, content = "Answer number $i " + "explanation ".repeat(40)),
            )
        }
        val plan = ConversationCompactor.plan(turns, measuredTokens = 4000, promptLimit = 4500)
        assertNotNull(plan)
        assertTrue(plan.older.isNotEmpty())
        assertTrue(plan.recent.isNotEmpty())
        assertEquals(MessageRole.USER, plan.recent.first().role)
        assertEquals("a8", plan.recent.last().id)
    }

    @Test
    fun cleanSummaryStripsThinkBlocksAndRejectsTinyOutput() {
        assertNull(ConversationCompactor.cleanSummary("<think>internal notes</think> too short"))
        val cleaned = ConversationCompactor.cleanSummary(
            "<think>reasoning here</think>\nUser is planning a trip to Rome in May and wants restaurant ideas.",
        )
        assertEquals("User is planning a trip to Rome in May and wants restaurant ideas.", cleaned)
    }

    @Test
    fun rememberedTurnsRespectsFirstRememberedIdAndFiltersStreaming() {
        val turns = listOf(
            ChatTurn(id = "1", role = MessageRole.USER, content = "Old"),
            ChatTurn(id = "2", role = MessageRole.ASSISTANT, content = "Old reply"),
            ChatTurn(id = "3", role = MessageRole.USER, content = "Recent"),
            ChatTurn(id = "4", role = MessageRole.ASSISTANT, content = "Streaming...", isStreaming = true),
        )
        val remembered = ConversationCompactor.rememberedTurns(
            turns,
            ConversationMemory(summary = "Earlier summary", firstRememberedID = "3", compactionCount = 1),
        )
        assertEquals(listOf("3"), remembered.map { it.id })
    }

    @Test
    fun systemPromptAppendsSummaryNotes() {
        val base = "You are Salk."
        assertEquals(base, ConversationCompactor.systemPrompt(base, ConversationMemory.full))
        val withNotes = ConversationCompactor.systemPrompt(base, ConversationMemory(summary = "Key facts."))
        assertTrue(withNotes.contains("Notes from the earlier part of this chat"))
        assertTrue(withNotes.contains("Key facts."))
    }
}
