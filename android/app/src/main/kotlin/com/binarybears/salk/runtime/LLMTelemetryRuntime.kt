package com.binarybears.salk.runtime

import com.binarybears.salk.core.domain.GenerationStats
import com.binarybears.salk.core.protocols.LLMRuntime

/**
 * Extended [LLMRuntime] contract exposing runtime diagnostics telemetry shared by
 * [QvacLLMService] and flavor-specific hardware backends (such as Hexagon NPU).
 */
interface LLMTelemetryRuntime : LLMRuntime {
    suspend fun lastGenerationStats(): GenerationStats?
    suspend fun didContextFallback(): Boolean
}
