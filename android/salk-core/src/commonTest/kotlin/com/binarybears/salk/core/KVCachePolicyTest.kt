package com.binarybears.salk.core

import com.binarybears.salk.core.memory.ContextWindowPreset
import com.binarybears.salk.core.memory.KVCacheCompressionMode
import com.binarybears.salk.core.memory.KVCacheLoadAttempt
import com.binarybears.salk.core.memory.KVCachePolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class KVCachePolicyTest {
    @Test
    fun autoModeFallbackLadderNormalAndTightMemory() {
        val policy = KVCachePolicy(mode = KVCacheCompressionMode.AUTO)
        val normal = policy.loadAttempts(tightMemory = false)
        assertEquals(
            listOf(
                KVCacheLoadAttempt.turboQuant,
                KVCacheLoadAttempt.q8FA,
                KVCacheLoadAttempt.q4FA,
                KVCacheLoadAttempt.f16Auto,
            ),
            normal,
        )
        assertTrue(normal.first().isTurboQuant)

        val tight = policy.loadAttempts(tightMemory = true)
        assertEquals(
            listOf(
                KVCacheLoadAttempt.turboQuant,
                KVCacheLoadAttempt.q4FA,
                KVCacheLoadAttempt.q8FA,
                KVCacheLoadAttempt.f16Auto,
            ),
            tight,
        )
    }

    @Test
    fun contextClampingRespectsPhysicalMemory() {
        val ram6GB = 6_000_000_000L
        val ram8GB = 8_589_934_592L
        val ram12GB = 12_884_901_888L

        assertEquals(ContextWindowPreset.COMPACT_4K, ContextWindowPreset.recommended(ram6GB))
        assertEquals(ContextWindowPreset.STANDARD_8K, ContextWindowPreset.maximumSafe(ram6GB))
        assertEquals(ContextWindowPreset.STANDARD_8K, ContextWindowPreset.LARGE_32K.clamped(ram6GB))

        assertEquals(ContextWindowPreset.STANDARD_8K, ContextWindowPreset.recommended(ram8GB))
        assertEquals(ContextWindowPreset.EXTENDED_16K, ContextWindowPreset.maximumSafe(ram8GB))
        assertEquals(ContextWindowPreset.EXTENDED_16K, ContextWindowPreset.LARGE_32K.clamped(ram8GB))

        assertEquals(ContextWindowPreset.EXTENDED_16K, ContextWindowPreset.recommended(ram12GB))
        assertEquals(ContextWindowPreset.LARGE_32K, ContextWindowPreset.maximumSafe(ram12GB))
        assertEquals(ContextWindowPreset.LARGE_32K, ContextWindowPreset.LARGE_32K.clamped(ram12GB))
    }

    @Test
    fun diskBackedCheckpointsAreDefault() {
        val policy = KVCachePolicy.default
        assertEquals("disk", policy.checkpointConfig.cacheCheckpointStorage)
        assertEquals(0, policy.checkpointConfig.cacheRamMib)
        assertEquals(1, policy.checkpointConfig.cacheCheckpoints)
    }
}
