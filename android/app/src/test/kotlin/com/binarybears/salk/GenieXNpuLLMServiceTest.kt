package com.binarybears.salk

import com.binarybears.salk.runtime.GenieXNpuLLMService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GenieXNpuLLMServiceTest {

    @Test
    fun resolveEffectiveReasoningBudgetEnforcesMinimumAndNullWhenDisabled() {
        assertNull(GenieXNpuLLMService.resolveEffectiveReasoningBudget(captureThinking = false, requestedBudget = 1024))
        assertEquals(
            GenieXNpuLLMService.MIN_REASONING_BUDGET,
            GenieXNpuLLMService.resolveEffectiveReasoningBudget(captureThinking = true, requestedBudget = 32),
        )
        assertEquals(
            GenieXNpuLLMService.DEFAULT_REASONING_BUDGET,
            GenieXNpuLLMService.resolveEffectiveReasoningBudget(captureThinking = true, requestedBudget = null),
        )
        assertEquals(
            1536,
            GenieXNpuLLMService.resolveEffectiveReasoningBudget(captureThinking = true, requestedBudget = 1536),
        )
    }

    @Test
    fun computeSinglePassMaxTokensReservesRoomForBothThinkingAndAnswer() {
        assertEquals(
            1024,
            GenieXNpuLLMService.computeSinglePassMaxTokens(
                baseMaxTokens = 1024,
                captureThinking = false,
                effectiveReasoningBudget = null,
                activeContextSize = 8192,
            ),
        )
        assertEquals(
            3584,
            GenieXNpuLLMService.computeSinglePassMaxTokens(
                baseMaxTokens = 2048,
                captureThinking = true,
                effectiveReasoningBudget = 1536,
                activeContextSize = 8192,
            ),
        )
        // Clamped sensibly inside a tight 4K context window while never shrinking below baseMaxTokens.
        assertEquals(
            3840,
            GenieXNpuLLMService.computeSinglePassMaxTokens(
                baseMaxTokens = 2560,
                captureThinking = true,
                effectiveReasoningBudget = 2048,
                activeContextSize = 4096,
            ),
        )
    }

    @Test
    fun buildThinkingContinuationPromptPreservesExactPrefixAndClosesThinkTag() {
        val withOpenThink = "<|im_start|>assistant\n<think>\n"
        val prompt1 = GenieXNpuLLMService.buildThinkingContinuationPrompt(
            templatedPrompt = withOpenThink,
            partialThinking = "Step 1: check parity.\nStep 2: verify remainder.   ",
        )
        assertTrue(prompt1.startsWith(withOpenThink))
        assertTrue(prompt1.endsWith("Step 2: verify remainder.\n</think>\n"))
        assertEquals(1, prompt1.split("<think>").size - 1)

        val withoutOpenThink = "<|im_start|>assistant\n"
        val prompt2 = GenieXNpuLLMService.buildThinkingContinuationPrompt(
            templatedPrompt = withoutOpenThink,
            partialThinking = "Reasoning trace",
        )
        assertTrue(prompt2.startsWith(withoutOpenThink))
        assertTrue(prompt2.endsWith("<think>\nReasoning trace\n</think>\n"))
    }

    @Test
    fun parserTracksThinkingModeForBudgetCutoffAndTransitionsCleanlyOnClose() {
        val parser = GenieXNpuLLMService.ThinkingAndToolStreamParser(initialThinking = true)
        assertTrue(parser.isInThinkingMode())

        var budgetHits = 0
        val budget = 3
        val thinking = StringBuilder()
        val tokens = listOf("Let ", "us ", "compute ", "more ", "steps")
        for (tok in tokens) {
            val parsed = parser.push(tok)
            thinking.append(parsed.thinking)
            if (parser.isInThinkingMode()) {
                budgetHits += 1
                if (budgetHits >= budget) break
            }
        }
        assertEquals(3, budgetHits)
        assertTrue(parser.isInThinkingMode())
        val flushed = parser.flush()
        thinking.append(flushed.thinking)
        assertEquals("Let us compute ", thinking.toString())

        // Verify normal completion exits thinking mode before visible answer tokens.
        val normalParser = GenieXNpuLLMService.ThinkingAndToolStreamParser(initialThinking = true)
        val first = normalParser.push("Done thinking.</think>Final answer.")
        assertFalse(normalParser.isInThinkingMode())
        assertEquals("Done thinking.", first.thinking)
        val tail = normalParser.flush()
        assertEquals("Final answer.", first.content + tail.content)
    }
}
