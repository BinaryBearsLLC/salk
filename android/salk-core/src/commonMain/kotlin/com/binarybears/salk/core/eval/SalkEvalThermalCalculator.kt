package com.binarybears.salk.core.eval

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/** Raw point-in-time platform sensor reading sampled before, during, or after an eval run. */
@Serializable
data class RawThermalSnapshot(
    val batteryPercent: Int? = null,
    val isCharging: Boolean? = null,
    val batteryTempC: Double? = null,
    val powerWatts: Double? = null,
    val chargeCounterUah: Long? = null,
    val voltageMv: Int? = null,
    val thermalState: String? = null,
)

/**
 * Pure Kotlin Multiplatform calculator summarizing sustained speed, thermal throttling retention,
 * battery delta, temperature excursion, and discharge energy efficiency identically across Android and iOS.
 */
object SalkEvalThermalCalculator {

    private const val WINDOW_CASES = 5

    fun summarize(
        start: RawThermalSnapshot,
        end: RawThermalSnapshot,
        samples: List<EvalTelemetrySample>,
        totalDurationMs: Long,
        totalCompletionTokens: Int,
    ): EvalThermalEnergySummary {
        val batteryStart = start.batteryPercent ?: samples.firstNotNullOfOrNull { it.batteryPercent }
        val batteryEnd = end.batteryPercent ?: samples.lastOrNull { it.batteryPercent != null }?.batteryPercent
        val batteryDelta = if (batteryStart != null && batteryEnd != null) {
            batteryEnd - batteryStart
        } else {
            null
        }

        val isCharging = when {
            start.isCharging == true || end.isCharging == true -> true
            start.isCharging == false && end.isCharging == false -> false
            else -> start.isCharging ?: end.isCharging
        }

        val allTemps = buildList {
            start.batteryTempC?.let(::add)
            samples.mapNotNullTo(this) { it.batteryTempC }
            end.batteryTempC?.let(::add)
        }
        val tempStart = start.batteryTempC ?: samples.firstNotNullOfOrNull { it.batteryTempC }
        val tempEnd = end.batteryTempC ?: samples.lastOrNull { it.batteryTempC != null }?.batteryTempC
        val tempPeak = allTemps.maxOrNull()
        val tempDelta = if (tempStart != null && tempEnd != null) {
            round1(tempEnd - tempStart)
        } else {
            null
        }

        val dischargePowerReadings = if (isCharging == true) {
            emptyList()
        } else {
            buildList {
                start.powerWatts?.takeIf { it > 0.0 }?.let(::add)
                samples.mapNotNullTo(this) { it.powerWatts?.takeIf { w -> w > 0.0 } }
                end.powerWatts?.takeIf { it > 0.0 }?.let(::add)
            }
        }
        val avgPower = if (dischargePowerReadings.isNotEmpty()) round2(dischargePowerReadings.average()) else null
        val peakPower = dischargePowerReadings.maxOrNull()?.let(::round2)

        val estimatedEnergyMwh = if (isCharging == true) {
            null
        } else {
            val startCharge = start.chargeCounterUah
            val endCharge = end.chargeCounterUah
            val voltages = listOfNotNull(start.voltageMv, end.voltageMv).filter { it > 0 }
            val avgVoltageV = if (voltages.isNotEmpty()) voltages.average() / 1000.0 else 3.85

            when {
                startCharge != null && endCharge != null && startCharge > endCharge -> {
                    val deltaMah = (startCharge - endCharge).toDouble() / 1000.0
                    round2(deltaMah * avgVoltageV)
                }
                avgPower != null && totalDurationMs > 0L -> {
                    val hours = totalDurationMs.toDouble() / 3_600_000.0
                    round2(avgPower * hours * 1000.0)
                }
                else -> null
            }
        }

        val tokensPerWh = if (estimatedEnergyMwh != null && estimatedEnergyMwh > 0.0 && totalCompletionTokens > 0) {
            round1(totalCompletionTokens.toDouble() / (estimatedEnergyMwh / 1000.0))
        } else {
            null
        }

        val mwhPerThousandTokens = if (estimatedEnergyMwh != null && estimatedEnergyMwh > 0.0 && totalCompletionTokens > 0) {
            round2(estimatedEnergyMwh / (totalCompletionTokens.toDouble() / 1000.0))
        } else {
            null
        }

        val allThermalStates = buildList {
            start.thermalState?.takeIf { it.isNotBlank() }?.let(::add)
            samples.mapNotNullTo(this) { it.thermalState?.takeIf(String::isNotBlank) }
            end.thermalState?.takeIf { it.isNotBlank() }?.let(::add)
        }
        val thermalStart = start.thermalState?.takeIf { it.isNotBlank() } ?: allThermalStates.firstOrNull()
        val thermalEnd = end.thermalState?.takeIf { it.isNotBlank() } ?: allThermalStates.lastOrNull()
        val thermalPeak = allThermalStates.maxByOrNull { thermalSeverityRank(it) }

        val nonZeroDecodes = samples.map { it.decodeTokPerSec }.filter { it > 0.0 }
        val coolDecode = if (nonZeroDecodes.isNotEmpty()) {
            round1(nonZeroDecodes.take(WINDOW_CASES).average())
        } else {
            null
        }
        val sustainedDecode = if (nonZeroDecodes.isNotEmpty()) {
            round1(nonZeroDecodes.takeLast(WINDOW_CASES).average())
        } else {
            null
        }
        val retention = if (coolDecode != null && coolDecode > 0.0 && sustainedDecode != null) {
            round1((sustainedDecode / coolDecode) * 100.0)
        } else {
            null
        }

        return EvalThermalEnergySummary(
            batteryStartPercent = batteryStart,
            batteryEndPercent = batteryEnd,
            batteryDeltaPercent = batteryDelta,
            isCharging = isCharging,
            batteryTempStartC = tempStart?.let(::round1),
            batteryTempPeakC = tempPeak?.let(::round1),
            batteryTempEndC = tempEnd?.let(::round1),
            batteryTempDeltaC = tempDelta,
            avgPowerWatts = avgPower,
            peakPowerWatts = peakPower,
            estimatedEnergyMwh = estimatedEnergyMwh,
            tokensPerWh = tokensPerWh,
            mwhPerThousandTokens = mwhPerThousandTokens,
            thermalStateStart = thermalStart,
            thermalStatePeak = thermalPeak,
            thermalStateEnd = thermalEnd,
            coolDecodeTokPerSec = coolDecode,
            sustainedDecodeTokPerSec = sustainedDecode,
            thermalRetentionPercent = retention,
            samples = samples,
        )
    }

    internal fun thermalSeverityRank(raw: String): Int = when (raw.trim().uppercase()) {
        "NONE", "NOMINAL" -> 0
        "LIGHT", "FAIR" -> 1
        "MODERATE", "SERIOUS" -> 2
        "SEVERE" -> 3
        "CRITICAL" -> 4
        "EMERGENCY" -> 5
        "SHUTDOWN" -> 6
        else -> 0
    }

    private fun round1(value: Double): Double {
        if (!value.isFinite()) return 0.0
        return (value * 10.0).roundToInt() / 10.0
    }

    private fun round2(value: Double): Double {
        if (!value.isFinite()) return 0.0
        return (value * 100.0).roundToInt() / 100.0
    }
}
