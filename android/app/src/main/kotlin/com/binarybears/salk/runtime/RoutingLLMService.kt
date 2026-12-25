package com.binarybears.salk.runtime

import android.util.Log
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.GenerationStats
import com.binarybears.salk.core.domain.HardwareBackendMode
import com.binarybears.salk.core.domain.ResolvedComputeEngine
import com.binarybears.salk.core.memory.KVCachePolicy
import com.binarybears.salk.core.protocols.LLMGenerationRequest
import com.binarybears.salk.core.protocols.LLMLoadResult
import com.binarybears.salk.core.protocols.LLMModelFitAssessment
import com.binarybears.salk.core.protocols.LLMStreamEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Hardware-aware [LLMTelemetryRuntime] router dispatching between Qualcomm Hexagon NPU
 * ([npuLlm]) and QVAC GPU/CPU ([qvacLlm]) based on `(HardwareBackendMode, isExtendedSsdContext)`.
 *
 * Guarantees strict single-model RAM safety: whenever the active backend switches (e.g.
 * `NPU <-> GPU` or `GPU <-> CPU`), the previously active runtime is cancelled and unloaded
 * BEFORE loading the target runtime so two multi-gigabyte models never coexist in memory.
 */
class RoutingLLMService internal constructor(
    private val qvacLlm: LLMTelemetryRuntime,
    private val npuLlm: LLMTelemetryRuntime?,
    private val setQvacComputePreference: (QvacComputePreference) -> Unit,
    initialMode: HardwareBackendMode = HardwareBackendMode.AUTO,
    initialExtendedSsd: Boolean = false,
) : LLMTelemetryRuntime {

    constructor(
        qvacLlm: QvacLLMService,
        npuLlm: LLMTelemetryRuntime?,
        initialMode: HardwareBackendMode = HardwareBackendMode.AUTO,
        initialExtendedSsd: Boolean = false,
    ) : this(
        qvacLlm = qvacLlm,
        npuLlm = npuLlm,
        setQvacComputePreference = { pref -> qvacLlm.setComputePreference(pref) },
        initialMode = initialMode,
        initialExtendedSsd = initialExtendedSsd,
    )

    private val routingMutex = Mutex()

    @Volatile
    private var preferredMode: HardwareBackendMode = initialMode

    @Volatile
    private var extendedSsdEnabled: Boolean = initialExtendedSsd

    @Volatile
    private var activeEngine: ResolvedComputeEngine? = null

    val isNpuAvailable: Boolean get() = npuLlm != null

    init {
        applyQvacComputePreference(resolveTargetEngine(initialMode, initialExtendedSsd))
    }

    fun resolveTargetEngine(
        mode: HardwareBackendMode = preferredMode,
        isExtendedSsd: Boolean = extendedSsdEnabled,
    ): ResolvedComputeEngine = HardwareBackendMode.resolveTarget(
        mode = mode,
        isNpuAvailable = isNpuAvailable,
        isExtendedSsdContext = isExtendedSsd,
    )

    fun updateRoutingConfig(mode: HardwareBackendMode, isExtendedSsd: Boolean) {
        preferredMode = mode
        extendedSsdEnabled = isExtendedSsd
        val target = resolveTargetEngine(mode, isExtendedSsd)
        applyQvacComputePreference(target)
    }

    private fun applyQvacComputePreference(target: ResolvedComputeEngine) {
        val pref = when {
            target == ResolvedComputeEngine.CPU -> QvacComputePreference.CPU
            preferredMode == HardwareBackendMode.GPU -> QvacComputePreference.GPU
            else -> QvacComputePreference.AUTO_GPU
        }
        setQvacComputePreference(pref)
    }

    private fun runtimeFor(engine: ResolvedComputeEngine): LLMTelemetryRuntime =
        if (engine == ResolvedComputeEngine.NPU && npuLlm != null) npuLlm else qvacLlm

    private fun currentRuntime(): LLMTelemetryRuntime {
        val loaded = activeEngine
        return if (loaded != null) runtimeFor(loaded) else runtimeFor(resolveTargetEngine())
    }

    override suspend fun loadedChatModelID(): String? {
        val loaded = activeEngine
        if (loaded != null) {
            return runtimeFor(loaded).loadedChatModelID()
        }
        return npuLlm?.loadedChatModelID() ?: qvacLlm.loadedChatModelID()
    }

    override suspend fun activeKVCacheFormat(): String = currentRuntime().activeKVCacheFormat()

    override suspend fun backendDevice(): String = currentRuntime().backendDevice()

    override suspend fun activeContextSize(): Int? = currentRuntime().activeContextSize()

    override suspend fun isDiskAssistedMemory(): Boolean = currentRuntime().isDiskAssistedMemory()

    override suspend fun lastGenerationStats(): GenerationStats? = currentRuntime().lastGenerationStats()

    override suspend fun didContextFallback(): Boolean = currentRuntime().didContextFallback()

    override suspend fun assessModelFit(model: ModelDescriptor, contextSize: Int): LLMModelFitAssessment =
        runtimeFor(resolveTargetEngine()).assessModelFit(model, contextSize)

    override suspend fun loadChatModel(
        model: ModelDescriptor,
        contextSize: Int,
        kvPolicy: KVCachePolicy,
    ): LLMLoadResult = routingMutex.withLock {
        val effectiveExtendedSsd = extendedSsdEnabled || kvPolicy.checkpointConfig.cacheCheckpoints > 1
        val target = HardwareBackendMode.resolveTarget(
            mode = preferredMode,
            isNpuAvailable = isNpuAvailable,
            isExtendedSsdContext = effectiveExtendedSsd,
        )
        val previous = activeEngine

        // CRITICAL RAM SAFETY: Always unload any previously active engine before loading a different one
        // so two ~3 GB models never coexist in memory.
        if (previous != null && previous != target) {
            val prevRuntime = runtimeFor(previous)
            runCatching {
                Log.i(TAG, "Switching compute engine $previous -> $target; unloading previous model first")
            }
            runCatching { prevRuntime.cancelActiveGeneration() }
            runCatching { prevRuntime.unloadChatModel() }
            activeEngine = null
        }

        // Defensively ensure the non-target runtime holds zero weights in RAM.
        val targetRuntime = runtimeFor(target)
        val otherRuntime = if (targetRuntime === npuLlm) qvacLlm else npuLlm
        if (otherRuntime != null && otherRuntime.loadedChatModelID() != null) {
            runCatching { otherRuntime.cancelActiveGeneration() }
            runCatching { otherRuntime.unloadChatModel() }
        }

        applyQvacComputePreference(target)

        val result = targetRuntime.loadChatModel(model, contextSize, kvPolicy)
        activeEngine = target
        result
    }

    override suspend fun unloadChatModel() = routingMutex.withLock {
        activeEngine = null
        val npu = npuLlm
        if (npu != null && npu.loadedChatModelID() != null) {
            runCatching { npu.unloadChatModel() }
        }
        if (qvacLlm.loadedChatModelID() != null) {
            runCatching { qvacLlm.unloadChatModel() }
        }
    }

    override suspend fun countTokens(modelID: String, messages: List<ChatTurn>, systemPrompt: String): Int =
        currentRuntime().countTokens(modelID, messages, systemPrompt)

    override fun streamCompletion(request: LLMGenerationRequest): Flow<LLMStreamEvent> =
        currentRuntime().streamCompletion(request)

    override suspend fun cancelActiveGeneration() {
        runCatching { npuLlm?.cancelActiveGeneration() }
        runCatching { qvacLlm.cancelActiveGeneration() }
    }

    override suspend fun clearKVCache(conversationID: String) {
        runCatching { npuLlm?.clearKVCache(conversationID) }
        runCatching { qvacLlm.clearKVCache(conversationID) }
    }

    override suspend fun clearAllAutoKVCaches() {
        runCatching { npuLlm?.clearAllAutoKVCaches() }
        runCatching { qvacLlm.clearAllAutoKVCaches() }
    }

    companion object {
        private const val TAG = "SalkRouter"
    }
}
