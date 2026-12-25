package com.binarybears.salk.runtime

import android.content.Context

/**
 * Opt-in `snapdragonNpu` flavor factory providing [GenieXNpuLLMService] on Qualcomm Snapdragon
 * SoCs with Hexagon HTP, and returning `null` (falling back to QVAC GPU) on other chipsets.
 */
object NpuBackendFactory {
    fun createOrNull(
        context: Context,
        runtimeManager: QvacRuntimeManager,
        modelStore: QvacModelStore,
        memoryObserver: DeviceMemoryObserver,
        fallbackLlm: QvacLLMService,
    ): LLMTelemetryRuntime? {
        if (!QvacLLMService.isQualcommSoC()) return null
        return GenieXNpuLLMService(
            context = context.applicationContext,
            runtimeManager = runtimeManager,
            modelStore = modelStore,
            memoryObserver = memoryObserver,
            fallbackLlm = fallbackLlm,
        )
    }
}
