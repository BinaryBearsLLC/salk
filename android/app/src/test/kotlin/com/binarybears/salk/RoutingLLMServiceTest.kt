package com.binarybears.salk

import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.GenerationStats
import com.binarybears.salk.core.domain.HardwareBackendMode
import com.binarybears.salk.core.domain.ResolvedComputeEngine
import com.binarybears.salk.core.memory.HybridCheckpointConfig
import com.binarybears.salk.core.memory.KVCacheLoadAttempt
import com.binarybears.salk.core.memory.KVCachePolicy
import com.binarybears.salk.core.protocols.LLMGenerationRequest
import com.binarybears.salk.core.protocols.LLMLoadResult
import com.binarybears.salk.core.protocols.LLMModelFitAssessment
import com.binarybears.salk.core.protocols.LLMStreamEvent
import com.binarybears.salk.core.protocols.MockSalkRuntime
import com.binarybears.salk.persistence.InMemoryConversationStore
import com.binarybears.salk.persistence.InMemoryPreferencesStore
import com.binarybears.salk.runtime.LLMTelemetryRuntime
import com.binarybears.salk.runtime.QvacComputePreference
import com.binarybears.salk.runtime.RoutingLLMService
import com.binarybears.salk.viewmodel.AppViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutingLLMServiceTest {

    private class FakeTelemetryRuntime(
        private val label: String,
        private val eventLog: MutableList<String>,
        private val onLoadCheckOtherUnloaded: (() -> Unit)? = null,
    ) : LLMTelemetryRuntime {
        var loadedModelId: String? = null
        var loadedDiskAssisted: Boolean = false
        var loadCount: Int = 0
        var unloadCount: Int = 0

        override suspend fun loadedChatModelID(): String? = loadedModelId
        override suspend fun activeKVCacheFormat(): String = if (loadedModelId != null) "FP16" else "Not Loaded"
        override suspend fun backendDevice(): String = if (loadedModelId != null) label else "Not Loaded"
        override suspend fun activeContextSize(): Int? = if (loadedModelId != null) 8192 else null
        override suspend fun isDiskAssistedMemory(): Boolean = loadedModelId != null && loadedDiskAssisted
        override suspend fun lastGenerationStats(): GenerationStats? = null
        override suspend fun didContextFallback(): Boolean = false

        override suspend fun assessModelFit(model: ModelDescriptor, contextSize: Int): LLMModelFitAssessment =
            LLMModelFitAssessment(true, contextSize, model.estimatedActiveRAMBytes, 8_000_000_000L)

        override suspend fun loadChatModel(
            model: ModelDescriptor,
            contextSize: Int,
            kvPolicy: KVCachePolicy,
        ): LLMLoadResult {
            onLoadCheckOtherUnloaded?.invoke()
            loadCount += 1
            loadedModelId = model.id
            loadedDiskAssisted = kvPolicy.checkpointConfig.cacheCheckpoints > 1
            eventLog.add("load:$label")
            return LLMLoadResult(
                modelID = model.id,
                resolvedContextSize = contextSize,
                appliedAttempt = KVCacheLoadAttempt.f16Auto,
                backendDevice = label,
                usedFallback = false,
                isDiskAssistedMemory = loadedDiskAssisted,
            )
        }

        override suspend fun unloadChatModel() {
            if (loadedModelId != null) {
                unloadCount += 1
                loadedModelId = null
                loadedDiskAssisted = false
                eventLog.add("unload:$label")
            }
        }

        override suspend fun countTokens(modelID: String, messages: List<ChatTurn>, systemPrompt: String): Int = 10
        override fun streamCompletion(request: LLMGenerationRequest): Flow<LLMStreamEvent> = emptyFlow()
        override suspend fun cancelActiveGeneration() {}
        override suspend fun clearKVCache(conversationID: String) {}
        override suspend fun clearAllAutoKVCaches() {}
    }

    @Test
    fun hardwareBackendModeResolvesAllRoutingCombinations() {
        // AUTO + Fast RAM -> NPU when available, else GPU
        assertEquals(
            ResolvedComputeEngine.NPU,
            HardwareBackendMode.resolveTarget(HardwareBackendMode.AUTO, isNpuAvailable = true, isExtendedSsdContext = false),
        )
        assertEquals(
            ResolvedComputeEngine.GPU,
            HardwareBackendMode.resolveTarget(HardwareBackendMode.AUTO, isNpuAvailable = false, isExtendedSsdContext = false),
        )

        // AUTO + Extended SSD -> ALWAYS GPU so 16K-64K disk checkpoints work
        assertEquals(
            ResolvedComputeEngine.GPU,
            HardwareBackendMode.resolveTarget(HardwareBackendMode.AUTO, isNpuAvailable = true, isExtendedSsdContext = true),
        )
        assertEquals(
            ResolvedComputeEngine.GPU,
            HardwareBackendMode.resolveTarget(HardwareBackendMode.AUTO, isNpuAvailable = false, isExtendedSsdContext = true),
        )

        // Explicit NPU -> NPU when available, safe GPU fallback on non-Snapdragon
        assertEquals(
            ResolvedComputeEngine.NPU,
            HardwareBackendMode.resolveTarget(HardwareBackendMode.NPU, isNpuAvailable = true, isExtendedSsdContext = true),
        )
        assertEquals(
            ResolvedComputeEngine.GPU,
            HardwareBackendMode.resolveTarget(HardwareBackendMode.NPU, isNpuAvailable = false, isExtendedSsdContext = false),
        )

        // Explicit GPU & CPU
        assertEquals(
            ResolvedComputeEngine.GPU,
            HardwareBackendMode.resolveTarget(HardwareBackendMode.GPU, isNpuAvailable = true, isExtendedSsdContext = false),
        )
        assertEquals(
            ResolvedComputeEngine.CPU,
            HardwareBackendMode.resolveTarget(HardwareBackendMode.CPU, isNpuAvailable = true, isExtendedSsdContext = false),
        )
    }

    @Test
    fun routingServiceUnloadsPreviousEngineBeforeLoadingNewEngineToProtectRam() = runBlocking {
        val events = mutableListOf<String>()
        var qvacPref = QvacComputePreference.AUTO_GPU
        lateinit var npu: FakeTelemetryRuntime
        lateinit var qvac: FakeTelemetryRuntime

        npu = FakeTelemetryRuntime("Hexagon NPU (HTP)", events) {
            assertNull("QVAC must be unloaded before NPU loads", qvac.loadedModelId)
        }
        qvac = FakeTelemetryRuntime("OpenCL (GPU)", events) {
            assertNull("NPU must be unloaded before QVAC loads", npu.loadedModelId)
        }

        val router = RoutingLLMService(
            qvacLlm = qvac,
            npuLlm = npu,
            setQvacComputePreference = { qvacPref = it },
            initialMode = HardwareBackendMode.AUTO,
            initialExtendedSsd = false,
        )

        val fastPolicy = KVCachePolicy(checkpointConfig = HybridCheckpointConfig.diskBackedDefault)
        val ssdPolicy = KVCachePolicy(checkpointConfig = HybridCheckpointConfig.diskExtended)

        // 1. AUTO + Fast RAM -> loads NPU
        val npuRes = router.loadChatModel(ModelCatalog.qwen35_4B, 8192, fastPolicy)
        assertEquals("Hexagon NPU (HTP)", npuRes.backendDevice)
        assertFalse(router.isDiskAssistedMemory())
        assertEquals(ModelCatalog.qwen35_4B.id, npu.loadedModelId)
        assertNull(qvac.loadedModelId)

        // 2. AUTO + Extended SSD -> MUST unload NPU BEFORE loading QVAC GPU with SSD checkpoints
        router.updateRoutingConfig(HardwareBackendMode.AUTO, isExtendedSsd = true)
        val ssdRes = router.loadChatModel(ModelCatalog.qwen35_4B, 16384, ssdPolicy)
        assertEquals("OpenCL (GPU)", ssdRes.backendDevice)
        assertTrue(router.isDiskAssistedMemory())
        assertEquals(QvacComputePreference.AUTO_GPU, qvacPref)
        assertNull(npu.loadedModelId)
        assertEquals(ModelCatalog.qwen35_4B.id, qvac.loadedModelId)
        assertEquals(listOf("load:Hexagon NPU (HTP)", "unload:Hexagon NPU (HTP)", "load:OpenCL (GPU)"), events)

        // 3. Explicit CPU -> forces QvacComputePreference.CPU
        router.updateRoutingConfig(HardwareBackendMode.CPU, isExtendedSsd = false)
        router.loadChatModel(ModelCatalog.qwen35_4B, 8192, fastPolicy)
        assertEquals(QvacComputePreference.CPU, qvacPref)
        assertNull(npu.loadedModelId)

        // 4. Explicit NPU -> MUST unload QVAC BEFORE loading NPU again
        router.updateRoutingConfig(HardwareBackendMode.NPU, isExtendedSsd = false)
        val backToNpu = router.loadChatModel(ModelCatalog.qwen35_4B, 8192, fastPolicy)
        assertEquals("Hexagon NPU (HTP)", backToNpu.backendDevice)
        assertNull(qvac.loadedModelId)
        assertEquals(ModelCatalog.qwen35_4B.id, npu.loadedModelId)
    }

    @Test
    fun nonSnapdragonRouterFallsBackCleanlyToQvacGpuAndCpu() = runBlocking {
        val events = mutableListOf<String>()
        var qvacPref = QvacComputePreference.AUTO_GPU
        val qvac = FakeTelemetryRuntime("OpenCL (GPU)", events)

        val router = RoutingLLMService(
            qvacLlm = qvac,
            npuLlm = null,
            setQvacComputePreference = { qvacPref = it },
            initialMode = HardwareBackendMode.NPU,
            initialExtendedSsd = false,
        )

        assertFalse(router.isNpuAvailable)
        assertEquals(ResolvedComputeEngine.GPU, router.resolveTargetEngine())

        val res = router.loadChatModel(ModelCatalog.qwen35_4B, 8192, KVCachePolicy.default)
        assertEquals("OpenCL (GPU)", res.backendDevice)
        assertEquals(QvacComputePreference.AUTO_GPU, qvacPref)

        router.updateRoutingConfig(HardwareBackendMode.GPU, isExtendedSsd = false)
        assertEquals(QvacComputePreference.GPU, qvacPref)

        router.updateRoutingConfig(HardwareBackendMode.CPU, isExtendedSsd = false)
        assertEquals(QvacComputePreference.CPU, qvacPref)
    }

    @Test
    fun appViewModelExposesNpuAvailabilityAndUnloadsModelWhenEngineChanges() = runBlocking {
        val mock = MockSalkRuntime(preinstalledModels = ModelCatalog.fullPack)
        mock.loadChatModel(ModelCatalog.qwen35_4B, 8192, KVCachePolicy.default)
        val routingUpdates = mutableListOf<Pair<HardwareBackendMode, Boolean>>()

        val appVm = AppViewModel(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            llmRuntime = mock,
            sttRuntime = mock,
            ttsRuntime = mock,
            downloadRuntime = mock,
            audioPipeline = mock,
            lifecycleRuntime = mock,
            conversationStore = InMemoryConversationStore(),
            preferencesStore = InMemoryPreferencesStore(AppPreferences(hasCompletedOnboarding = true)),
            isNpuHardwareAvailable = true,
            onHardwareRoutingChanged = { mode, ssd -> routingUpdates.add(mode to ssd) },
        )

        assertTrue(appVm.uiState.value.isNpuHardwareAvailable)
        assertEquals(HardwareBackendMode.AUTO, appVm.uiState.value.preferences.hardwareBackendMode)
        assertEquals(listOf(HardwareBackendMode.AUTO to false), routingUpdates)

        appVm.setHardwareBackendMode(HardwareBackendMode.CPU)
        assertEquals(HardwareBackendMode.CPU, appVm.uiState.value.preferences.hardwareBackendMode)
        assertEquals(HardwareBackendMode.CPU to false, routingUpdates.last())

        // Model unloads cleanly on backend switch so next turn loads the newly selected engine
        var waited = 0
        while (mock.loadedChatModelID() != null && waited < 40) {
            delay(10L)
            waited += 1
        }
        assertNull("Expected loaded chat model to unload on backend mode change", mock.loadedChatModelID())
    }
}
