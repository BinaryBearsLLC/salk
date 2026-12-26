package com.binarybears.salk.runtime

import android.content.Context
import android.util.Log
import com.binarybears.salk.core.domain.AcceleratorClass
import java.io.File

/**
 * Runtime hardware accelerator detector and factory for Salk's single universal Android APK.
 *
 * Automatically activates [GenieXNpuLLMService] (Qualcomm Hexagon HTP NPU) on Snapdragon devices
 * exposing FastRPC (`libcdsprpc.so`), and cleanly returns `null` (using [QvacLLMService] OpenCL /
 * Vulkan GPU / CPU) on all other Android devices, emulators, and Robolectric unit tests.
 */
object NpuBackendFactory {
    private const val TAG = "SalkNPU"

    private val hexagonFastRpcPaths = listOf(
        "/vendor/lib64/libcdsprpc.so",
        "/system/vendor/lib64/libcdsprpc.so",
    )

    private val gpuLibraryPaths = listOf(
        "/vendor/lib64/libOpenCL.so",
        "/system/vendor/lib64/libOpenCL.so",
        "/vendor/lib64/egl/libGLES_mali.so",
        "/system/lib64/libvulkan.so",
    )

    /** Returns true when Qualcomm Hexagon CDSP FastRPC transport is exposed by the device vendor partition. */
    fun hasHexagonFastRpc(): Boolean = runCatching {
        hexagonFastRpcPaths.any { File(it).isFile }
    }.getOrDefault(false)

    /** Returns true when standard Android GPU compute libraries (OpenCL or Vulkan) are present on device. */
    fun hasGpuLibrary(): Boolean = runCatching {
        gpuLibraryPaths.any { File(it).isFile }
    }.getOrDefault(false)

    /** Returns true if the GenieX SDK class is present on the classpath without triggering static native loads. */
    fun isGenieXAvailable(): Boolean = runCatching {
        Class.forName("com.geniex.sdk.GenieXSdk", false, NpuBackendFactory::class.java.classLoader)
        true
    }.getOrDefault(false)

    /** Detects the plain-language hardware accelerator tier available on this phone. */
    fun detectAcceleratorClass(): AcceleratorClass = when {
        QvacLLMService.isQualcommSoC() && hasHexagonFastRpc() -> AcceleratorClass.AI_CHIP
        hasGpuLibrary() -> AcceleratorClass.FAST_GPU
        else -> AcceleratorClass.STANDARD_CPU
    }

    /**
     * Instantiates [GenieXNpuLLMService] only when Qualcomm SoC + Hexagon FastRPC + GenieX SDK
     * are all verified present; otherwise returns `null` so [SalkRuntimeContainer] uses [QvacLLMService].
     */
    fun createOrNull(
        context: Context,
        runtimeManager: QvacRuntimeManager,
        modelStore: QvacModelStore,
        memoryObserver: DeviceMemoryObserver,
        fallbackLlm: QvacLLMService,
        customModelResolver: (String) -> com.binarybears.salk.core.catalog.ModelDescriptor? = { null },
    ): LLMTelemetryRuntime? {
        if (!QvacLLMService.isQualcommSoC() || !hasHexagonFastRpc() || !isGenieXAvailable()) {
            return null
        }
        return runCatching {
            GenieXNpuLLMService(
                context = context.applicationContext,
                runtimeManager = runtimeManager,
                modelStore = modelStore,
                memoryObserver = memoryObserver,
                fallbackLlm = fallbackLlm,
                customModelResolver = customModelResolver,
            )
        }.onFailure { error ->
            Log.w(TAG, "Unable to initialize Hexagon NPU backend; falling back to QVAC GPU: ${error.message}")
        }.getOrNull()
    }
}
