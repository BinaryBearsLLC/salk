package com.binarybears.salk.core.platform

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

/** Current wall-clock timestamp in milliseconds since Unix epoch. */
expect fun currentTimeEpochMs(): Long

/** Generates a random RFC-4122 lowercase UUID string. */
expect fun randomUuidString(): String

/** Computes a lowercase hexadecimal SHA-256 digest of [data]. */
expect fun sha256HexDigest(data: ByteArray): String

/**
 * Pure Kotlin locale-independent fixed-decimal formatter (US `.` decimal separator).
 * Replaces JVM `String.format(Locale.US, "%.Nf", value)` across all KMP targets.
 */
fun formatFixed(value: Double, decimals: Int): String {
    if (!value.isFinite()) return "0" + if (decimals > 0) "." + "0".repeat(decimals) else ""
    val safeDecimals = decimals.coerceIn(0, 6)
    val scale = 10.0.pow(safeDecimals)
    val scaled = (abs(value) * scale).roundToLong()
    val sign = if (value < 0.0 && scaled != 0L) "-" else ""
    if (safeDecimals == 0) {
        return "$sign$scaled"
    }
    val factor = scale.toLong()
    val whole = scaled / factor
    val frac = (scaled % factor).toString().padStart(safeDecimals, '0')
    return "$sign$whole.$frac"
}
