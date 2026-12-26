package com.binarybears.salk.core.memory

import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.MessageRole
import kotlinx.serialization.Serializable

/**
 * What the model still knows about a chat once its oldest messages no longer fit.
 * The messages themselves are never touched: this only decides what is sent to the model.
 */
@Serializable
data class ConversationMemory(
    /** Notes standing in for the messages before [firstRememberedID]. `null` when they were simply forgotten. */
    val summary: String? = null,
    /** First message still sent to the model word for word. `null` means the whole chat. */
    val firstRememberedID: String? = null,
    /** How many times this chat has been summed up since it was last allowed to forget. */
    val compactionCount: Int = 0,
) {
    init {
        require(compactionCount >= 0) { "compactionCount must be non-negative" }
    }

    companion object {
        val full = ConversationMemory()
    }
}

/** Which messages to sum up and which to keep word for word. */
data class CompactionPlan(
    val older: List<ChatTurn>,
    val recent: List<ChatTurn>,
    /** Measured tokens divided by estimated ones, for this very chat. */
    val tokenRatio: Double,
) {
    val firstRememberedID: String? get() = recent.firstOrNull()?.id
}

/** Pure logic behind "Salk summed up the messages above". */
object ConversationCompactor {
    /** Below this the chat never mentions how long it is. */
    const val noticeThreshold: Double = 0.70

    /** Once a reply is finished, sum up from here on. */
    const val compactionThreshold: Double = 0.80

    /** Before a new reply, make room first from here on. */
    const val urgentThreshold: Double = 0.90

    /** After this many summaries of summaries, ask the person instead. */
    const val maximumCompactions: Int = 3

    /** Part of the prompt that recent messages may keep. */
    const val recentFraction: Double = 0.35

    /** Longest reply allowed for the notes. */
    const val summaryTokenLimit: Int = 420

    private const val TURN_OVERHEAD: Int = 6

    /** Tokens to leave free for the next reply. */
    fun reservedResponseTokens(maxResponseTokens: Int, contextTokens: Int): Int =
        minOf(maxOf(256, maxResponseTokens), maxOf(256, contextTokens / 4))

    /** Longest reply that still fits next to a prompt of [promptTokens]. */
    fun responseTokenLimit(maxResponseTokens: Int, promptTokens: Int, contextTokens: Int): Int =
        minOf(maxResponseTokens, maxOf(256, contextTokens - promptTokens - 32))

    /** Messages to send to the model, oldest first. */
    fun rememberedTurns(turns: List<ChatTurn>, memory: ConversationMemory): List<ChatTurn> {
        val start = memory.firstRememberedID
            ?.let { id -> turns.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
            ?: 0
        return turns.drop(start).filter { turn ->
            !turn.isStreaming &&
                turn.errorMessage == null &&
                turn.content.isNotBlank()
        }
    }

    /** System prompt with the notes about the messages the model no longer sees. */
    fun systemPrompt(base: String, memory: ConversationMemory): String {
        val summary = memory.summary
        if (summary.isNullOrEmpty()) return base
        return "$base\n\nNotes from the earlier part of this chat, which you can no longer see in full:\n$summary"
    }

    /**
     * Splits a chat so that the recent part takes at most [recentFraction] of the prompt.
     * The recent part always starts with something the person wrote and always holds the last exchange.
     * Returns `null` when there is nothing older to sum up.
     */
    fun plan(turns: List<ChatTurn>, measuredTokens: Int, promptLimit: Int): CompactionPlan? {
        val lastQuestion = turns.indexOfLast { it.role == MessageRole.USER }
        if (lastQuestion <= 0) return null

        val costs = turns.map { MemoryBudgetGuard.estimateTokens(it.content) + TURN_OVERHEAD }
        val estimated = maxOf(1, costs.sum())
        val ratio = minOf(6.0, maxOf(1.0, measuredTokens.toDouble() / estimated.toDouble()))
        val budget = maxOf(1, promptLimit).toDouble() * recentFraction

        var cut = lastQuestion
        var running = costs.subList(lastQuestion, costs.size).sum()
        var index = lastQuestion - 1
        while (index > 0) {
            running += costs[index]
            if (running.toDouble() * ratio > budget) break
            if (turns[index].role == MessageRole.USER) cut = index
            index -= 1
        }

        return CompactionPlan(
            older = turns.subList(0, cut).toList(),
            recent = turns.subList(cut, turns.size).toList(),
            tokenRatio = ratio,
        )
    }

    /** The request that turns older messages into notes. */
    fun summaryPrompt(
        turns: List<ChatTurn>,
        previousSummary: String?,
        tokenRatio: Double,
        contextTokens: Int,
    ): String {
        val instructions =
            "Below is the earlier part of a chat between a person and Salk, an assistant. " +
                "Salk will soon lose it and will only have your notes, so write down what is needed to carry on: " +
                "what the person wants, the facts and names they gave, the answers and decisions already reached, " +
                "and whatever is still open. Skip greetings and long explanations.\n\n" +
                "Write in the same language as the chat, in short plain sentences, 200 words at most. " +
                "Reply with the notes only."
        val earlier = previousSummary?.let { "\n\nNotes you already had:\n$it" }.orEmpty()
        val fixedTokens = MemoryBudgetGuard.estimateTokens(instructions + earlier).toDouble() * tokenRatio
        val freeTokens = maxOf(200.0, (contextTokens - summaryTokenLimit - 128).toDouble() - fixedTokens)
        val characterLimit = (freeTokens / maxOf(1.0, tokenRatio) * 3.8 * 0.95).toInt()

        return "$instructions$earlier\n\nChat:\n${transcript(turns, characterLimit)}"
    }

    /** Tidies up the model's notes. `null` when there is nothing usable. */
    fun cleanSummary(raw: String): String? {
        var text = raw
        while (true) {
            val open = text.indexOf("<think>")
            if (open < 0) break
            val close = text.indexOf("</think>", startIndex = open + 7)
            val end = if (close >= 0) close + 8 else text.length
            text = text.removeRange(open, end)
        }
        text = text.trim()
        return if (text.length >= 12) text else null
    }

    /** Writes the chat out as text, shortening only the longest messages when it doesn't fit. */
    internal fun transcript(turns: List<ChatTurn>, characterLimit: Int): String {
        val spoken = turns.filter { it.role != MessageRole.SYSTEM }
        val labels = 10 * spoken.size
        val cap = perMessageCap(
            lengths = spoken.map { it.content.length },
            limit = maxOf(80 * spoken.size, characterLimit - labels),
        )
        return spoken.joinToString("\n") { turn ->
            val prefix = if (turn.role == MessageRole.USER) "Person: " else "Salk: "
            prefix + shortened(turn.content, cap)
        }
    }

    private fun perMessageCap(lengths: List<Int>, limit: Int): Int {
        if (lengths.sum() <= limit) return Int.MAX_VALUE
        var remaining = limit
        var left = lengths.size
        for (length in lengths.sorted()) {
            val share = remaining / maxOf(1, left)
            if (length > share) return share
            remaining -= length
            left -= 1
        }
        return Int.MAX_VALUE
    }

    private fun shortened(text: String, limit: Int): String {
        if (text.length <= limit) return text
        val head = limit * 2 / 3
        val tail = maxOf(0, limit - head - 5)
        return text.take(head) + " […] " + if (tail > 0) text.takeLast(tail) else ""
    }
}
