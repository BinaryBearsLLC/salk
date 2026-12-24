package com.binarybears.salk.core

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.MessageRole
import com.binarybears.salk.core.memory.ContextUsageLevel
import com.binarybears.salk.core.memory.ContextWindowPreset
import com.binarybears.salk.core.memory.KVCacheCompressionMode
import com.binarybears.salk.core.memory.MemoryBudgetGuard
import com.binarybears.salk.core.memory.MemoryPressureLevel
import com.binarybears.salk.core.memory.MemoryRecoveryAction
import com.binarybears.salk.core.memory.MemoryTier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MemoryBudgetGuardTest {
    @Test
    fun evaluatesMemoryTiersCorrectly() {
        assertEquals(MemoryTier.CONSTRAINED_UNDER_8GB, MemoryBudgetGuard.memoryTier(6_000_000_000L))
        assertEquals(MemoryTier.STANDARD_8GB, MemoryBudgetGuard.memoryTier(8_000_000_000L))
        assertEquals(MemoryTier.HIGH_12GB_PLUS, MemoryBudgetGuard.memoryTier(12_000_000_000L))
    }

    @Test
    fun diskSpaceGuardIncludesHeadroomAndFloor() {
        val assessmentLow = MemoryBudgetGuard.assessDiskSpace(ModelCatalog.qwen35_4B, 2_800_000_000L)
        assertFalse(assessmentLow.hasSufficientSpace)
        assertTrue(assessmentLow.shortfallBytes > 0L)

        val assessmentHigh = MemoryBudgetGuard.assessDiskSpace(ModelCatalog.qwen35_4B, 10_000_000_000L)
        assertTrue(assessmentHigh.hasSufficientSpace)
        assertEquals(0L, assessmentHigh.shortfallBytes)
    }

    @Test
    fun contextBudgetLevelsTransitionAtThresholds() {
        val normal = MemoryBudgetGuard.evaluateContextBudget(2000, 8192, 512)
        assertEquals(ContextUsageLevel.NORMAL, normal.level)
        assertFalse(normal.shouldOfferTrim)

        val warn = MemoryBudgetGuard.evaluateContextBudget(6200, 8192, 512)
        assertEquals(ContextUsageLevel.WARNING, warn.level)
        assertTrue(warn.shouldOfferTrim)

        val crit = MemoryBudgetGuard.evaluateContextBudget(7000, 8192, 512)
        assertEquals(ContextUsageLevel.CRITICAL, crit.level)

        val overflow = MemoryBudgetGuard.evaluateContextBudget(8000, 8192, 512)
        assertEquals(ContextUsageLevel.OVERFLOW, overflow.level)
    }

    @Test
    fun historyTrimmerKeepsSystemAndRecentTurns() {
        val turns = listOf(
            ChatTurn(role = MessageRole.USER, content = "a".repeat(400)),
            ChatTurn(role = MessageRole.ASSISTANT, content = "b".repeat(400)),
            ChatTurn(role = MessageRole.USER, content = "c".repeat(400)),
            ChatTurn(role = MessageRole.ASSISTANT, content = "d".repeat(400)),
            ChatTurn(role = MessageRole.USER, content = "latest question"),
            ChatTurn(role = MessageRole.ASSISTANT, content = "latest reply"),
        )
        val trimmed = MemoryBudgetGuard.trimHistory(
            turns = turns,
            systemPrompt = "You are Salk.",
            maxPromptTokens = 150,
            minimumRecentTurns = 2,
        )
        assertTrue(trimmed.didTrim)
        assertEquals("latest question", trimmed.keptTurns.first { it.role == MessageRole.USER }.content)
        assertEquals("latest reply", trimmed.keptTurns.last().content)
    }

    @Test
    fun recoveryActionsEscalateWithPressureAndLowAvailableRam() {
        val nominalWithLowRam = MemoryBudgetGuard.recoveryActions(
            pressure = MemoryPressureLevel.NOMINAL,
            hasLoadedVoiceModels = true,
            hasLoadedLLM = true,
            availableMemoryBytes = 900_000_000L,
        )
        assertEquals(
            listOf(MemoryRecoveryAction.UNLOAD_IDLE_VOICE, MemoryRecoveryAction.CLEAR_AUTO_CACHES),
            nominalWithLowRam,
        )

        val critical = MemoryBudgetGuard.recoveryActions(
            pressure = MemoryPressureLevel.CRITICAL,
            hasLoadedVoiceModels = false,
            hasLoadedLLM = true,
            availableMemoryBytes = 500_000_000L,
        )
        assertEquals(
            listOf(MemoryRecoveryAction.CLEAR_AUTO_CACHES, MemoryRecoveryAction.UNLOAD_LLM),
            critical,
        )
    }

    @Test
    fun optimalContextWindowAdaptsToPhysicalAndLiveAvailableRam() {
        // Auto Fast (RAM): 12 GB device caps 4B models at 8K for peak GPU tok/s speed
        assertEquals(
            ContextWindowPreset.STANDARD_8K,
            MemoryBudgetGuard.optimalContextWindow(
                physicalMemoryBytes = 12_000_000_000L,
                availableMemoryBytes = 6_000_000_000L,
                model = ModelCatalog.qwen35_4B,
                kvCacheMode = KVCacheCompressionMode.AUTO,
                allowDiskExtension = false,
            ),
        )

        // Auto Extended (SSD): unlocks 32K/16K for 4B when disk extension is opted in
        assertEquals(
            ContextWindowPreset.LARGE_32K,
            MemoryBudgetGuard.optimalContextWindow(
                physicalMemoryBytes = 12_000_000_000L,
                availableMemoryBytes = 6_000_000_000L,
                model = ModelCatalog.qwen35_4B,
                kvCacheMode = KVCacheCompressionMode.AUTO,
                allowDiskExtension = true,
                freeDiskSpaceBytes = 20_000_000_000L,
            ),
        )

        assertEquals(
            ContextWindowPreset.EXTENDED_16K,
            MemoryBudgetGuard.optimalContextWindow(
                physicalMemoryBytes = 12_000_000_000L,
                availableMemoryBytes = 4_600_000_000L,
                model = ModelCatalog.qwen35_4B,
                kvCacheMode = KVCacheCompressionMode.AUTO,
                allowDiskExtension = true,
                freeDiskSpaceBytes = 0L,
            ),
        )

        // 12 GB device with moderate free RAM (~3.9 GB) -> 8K (avoids ZRAM swap)
        assertEquals(
            ContextWindowPreset.STANDARD_8K,
            MemoryBudgetGuard.optimalContextWindow(
                physicalMemoryBytes = 12_000_000_000L,
                availableMemoryBytes = 3_900_000_000L,
                model = ModelCatalog.qwen35_4B,
                kvCacheMode = KVCacheCompressionMode.AUTO,
            ),
        )

        // Saturated RAM (< 2.5 GB free) -> drops safely to 4K
        assertEquals(
            ContextWindowPreset.COMPACT_4K,
            MemoryBudgetGuard.optimalContextWindow(
                physicalMemoryBytes = 12_000_000_000L,
                availableMemoryBytes = 2_000_000_000L,
                model = ModelCatalog.qwen35_4B,
                kvCacheMode = KVCacheCompressionMode.AUTO,
            ),
        )

        // Smaller 2B models on 8 GB devices still allow up to 16K in RAM
        assertEquals(
            ContextWindowPreset.EXTENDED_16K,
            MemoryBudgetGuard.optimalContextWindow(
                physicalMemoryBytes = 8_500_000_000L,
                availableMemoryBytes = 6_000_000_000L,
                model = ModelCatalog.qwen35_2B,
                kvCacheMode = KVCacheCompressionMode.AUTO,
            ),
        )
    }

    @Test
    fun contextFallbackLadderStepsDownAndClampsOnCriticalRam() {
        val normalLadder = MemoryBudgetGuard.contextFallbackLadder(
            requestedTokens = 32768,
            physicalMemoryBytes = 12_000_000_000L,
            availableMemoryBytes = 5_000_000_000L,
            model = ModelCatalog.qwen35_4B,
        )
        assertEquals(listOf(32768, 16384, 8192, 4096, 2048), normalLadder)

        // Under critical available RAM (< 1.6 GB), manual 32K clamps immediately to 4K -> 2K
        val criticalLadder = MemoryBudgetGuard.contextFallbackLadder(
            requestedTokens = 32768,
            physicalMemoryBytes = 12_000_000_000L,
            availableMemoryBytes = 1_100_000_000L,
            model = ModelCatalog.qwen35_4B,
        )
        assertEquals(listOf(4096, 2048), criticalLadder)
    }

    @Test
    fun diskAssistedMemoryActivatesOnConstrainedOrOccupiedRam() {
        // 6 GB device always enables disk-assisted lazy tensor streaming
        assertTrue(
            MemoryBudgetGuard.shouldUseDiskAssistedMemory(
                physicalMemoryBytes = 6_000_000_000L,
                availableMemoryBytes = 3_800_000_000L,
                model = ModelCatalog.qwen35_2B,
            ),
        )

        // 12 GB device with plenty of free RAM (> model active footprint) stays RAM-resident
        assertFalse(
            MemoryBudgetGuard.shouldUseDiskAssistedMemory(
                physicalMemoryBytes = 12_000_000_000L,
                availableMemoryBytes = 5_000_000_000L,
                model = ModelCatalog.qwen35_4B,
            ),
        )

        // 12 GB device with occupied RAM (< 4B active footprint) activates disk-assisted mode
        assertTrue(
            MemoryBudgetGuard.shouldUseDiskAssistedMemory(
                physicalMemoryBytes = 12_000_000_000L,
                availableMemoryBytes = 2_400_000_000L,
                model = ModelCatalog.qwen35_4B,
            ),
        )
    }
}
