package com.binarybears.salk.runtime

import android.content.Context

/**
 * Standard (pure Apache-2.0 QVAC) flavor factory: bundles no proprietary NPU SDK,
 * keeping the default APK lean and 100% open-source.
 */
object NpuBackendFactory {
    fun createOrNull(
        context: Context,
        runtimeManager: QvacRuntimeManager,
        modelStore: QvacModelStore,
        memoryObserver: DeviceMemoryObserver,
        fallbackLlm: QvacLLMService,
    ): LLMTelemetryRuntime? = null
}
