package com.binarybears.salk.runtime

import android.util.Log
import com.binarybears.salk.core.domain.AcceleratorClass
import com.binarybears.salk.core.domain.DeviceBenchmarkResult
import com.binarybears.salk.core.domain.DeviceRecommender
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

/**
 * Fast, 100% local on-device hardware micro-benchmark powering Salk's Onboarding Phone Check
 * and Settings recommendations.
 *
 * Measures tiled matrix/dot-product compute latency, ~8 MB sequential memory bandwidth latency,
 * live RAM/storage headroom, and detected accelerator class in ~200–500 ms with zero network calls.
 */
class DeviceBenchmarkService(
    private val memoryObserver: DeviceMemoryObserver,
    private val acceleratorDetector: () -> AcceleratorClass = { NpuBackendFactory.detectAcceleratorClass() },
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    /** Sink preventing JVM/ART dead-code elimination of benchmark accumulators. */
    @Volatile
    private var checksumSink: Float = 0f

    suspend fun runBenchmark(): DeviceBenchmarkResult = withContext(computeDispatcher) {
        val accelerator = runCatching { acceleratorDetector() }.getOrDefault(AcceleratorClass.STANDARD_CPU)
        val computeMs = measureComputeThroughputMs()
        val memoryMs = measureMemoryBandwidthMs()

        val physicalRam = memoryObserver.currentPhysicalMemoryBytes()
        val availableRam = memoryObserver.currentAvailableMemoryBytes()
        val freeStorage = memoryObserver.currentFreeDiskBytes()

        val result = DeviceRecommender.evaluate(
            accelerator = accelerator,
            computeScoreMs = computeMs,
            memoryScoreMs = memoryMs,
            physicalRamBytes = physicalRam,
            availableRamBytes = availableRam,
            freeStorageBytes = freeStorage,
        )
        Log.i(
            TAG,
            "Phone check completed accelerator=${result.accelerator} tier=${result.speedTier} " +
                "computeMs=$computeMs memoryMs=$memoryMs model=${result.recommendedChatModelID} " +
                "reasoningBudget=${result.recommendedReasoningBudget} maxTokens=${result.recommendedMaxResponseTokens}",
        )
        result
    }

    /** Compact tiled Float/Int8-style dot-product matrix loop (~12M MACs). */
    private fun measureComputeThroughputMs(): Long {
        val dim = COMPUTE_MATRIX_DIM
        val weights = ByteArray(dim * dim) { idx -> (((idx * 31) and 0x7F) - 64).toByte() }
        val activations = FloatArray(dim * dim) { idx -> ((idx % 29) - 14) * 0.03125f }

        // Short warmup pass so ART JIT stabilizes before timing.
        var warmupAcc = 0f
        for (i in 0 until dim) {
            warmupAcc += weights[i] * activations[i]
        }

        val startNano = System.nanoTime()
        var acc = warmupAcc * 0.0001f
        repeat(COMPUTE_REPEATS) {
            for (row in 0 until dim) {
                val rowBase = row * dim
                var sum0 = 0f
                var sum1 = 0f
                var sum2 = 0f
                var sum3 = 0f
                var col = 0
                while (col < dim) {
                    val w0 = weights[rowBase + col].toFloat()
                    val w1 = weights[rowBase + col + 1].toFloat()
                    val w2 = weights[rowBase + col + 2].toFloat()
                    val w3 = weights[rowBase + col + 3].toFloat()
                    val aBase = col * dim + row
                    sum0 += w0 * activations[aBase % activations.size]
                    sum1 += w1 * activations[(aBase + 1) % activations.size]
                    sum2 += w2 * activations[(aBase + 2) % activations.size]
                    sum3 += w3 * activations[(aBase + 3) % activations.size]
                    col += 4
                }
                acc += (sum0 + sum1 + sum2 + sum3) * 0.00001f
            }
        }
        val elapsedMs = ((System.nanoTime() - startNano) / 1_000_000.0).roundToLong().coerceAtLeast(1L)
        checksumSink = acc
        return elapsedMs
    }

    /** Sequential read/write sweep across an ~8 MB FloatArray (~48 MB total memory traffic). */
    private fun measureMemoryBandwidthMs(): Long {
        val count = MEMORY_SWEEP_FLOATS
        val buffer = FloatArray(count) { idx -> (idx and 0xFF) * 0.00390625f }

        val startNano = System.nanoTime()
        var acc = 0f
        repeat(MEMORY_SWEEP_PASSES) { pass ->
            val scale = if (pass % 2 == 0) 1.0001f else 0.9999f
            var i = 0
            while (i < count) {
                val v0 = buffer[i] * scale
                val v1 = buffer[i + 1] * scale
                val v2 = buffer[i + 2] * scale
                val v3 = buffer[i + 3] * scale
                buffer[i] = v0
                buffer[i + 1] = v1
                buffer[i + 2] = v2
                buffer[i + 3] = v3
                acc += v0 + v3
                i += 4
            }
        }
        val elapsedMs = ((System.nanoTime() - startNano) / 1_000_000.0).roundToLong().coerceAtLeast(1L)
        checksumSink += acc * 1e-6f
        return elapsedMs
    }

    companion object {
        private const val TAG = "SalkBench"
        private const val COMPUTE_MATRIX_DIM = 128
        private const val COMPUTE_REPEATS = 40
        private const val MEMORY_SWEEP_FLOATS = 2_097_152 // 8 MB
        private const val MEMORY_SWEEP_PASSES = 3
    }
}
