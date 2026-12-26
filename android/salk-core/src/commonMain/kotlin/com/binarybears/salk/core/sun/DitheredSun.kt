package com.binarybears.salk.core.sun

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** What Salk is doing, as shown by its sun. */
enum class SunMode {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
    /** Dimmed and motionless: stopped, muted or not available. */
    STILL,
}

/** Where the sun sits inside its canvas. All values are in dp/points. */
data class SunPose(
    val x: Double,
    val y: Double,
    val radius: Double,
    /** Height of the horizon. Below it the sun is drawn as a reflection. */
    val horizon: Double = 0.0,
    /** 0 hides the horizon line and the reflection, 1 shows them. */
    val horizonOpacity: Double = 0.0,
    /** 0...1 light around the disc. */
    val glow: Double = 0.0,
) {
    /** Moves toward [target] with an exponential ease. [amount] is 0...1. */
    fun eased(toward: SunPose, amount: Double): SunPose {
        fun move(from: Double, to: Double, snap: Double): Double {
            val next = from + (to - from) * amount
            return if (abs(to - next) < snap) to else next
        }
        return SunPose(
            x = move(x, toward.x, 0.3),
            y = move(y, toward.y, 0.3),
            radius = move(radius, toward.radius, 0.3),
            horizon = move(horizon, toward.horizon, 0.3),
            horizonOpacity = move(horizonOpacity, toward.horizonOpacity, 0.005),
            glow = move(glow, toward.glow, 0.005),
        )
    }
}

/** One moment of the animation, ready to be drawn. */
data class SunFrame(
    val pose: SunPose,
    val mode: SunMode,
    val previousMode: SunMode = mode,
    /** 0 shows [previousMode], 1 shows [mode]. */
    val mix: Double = 1.0,
    val time: Double = DitheredSun.RESTING_TIME,
    /** Live sound level (0...1) while listening or speaking. `null` uses a gentle built-in rhythm. */
    val level: Double? = null,
)

/** A horizontal strip of equally coloured pixels. */
data class SunRun(
    val column: Int,
    val row: Int,
    val length: Int,
    /** `true` for the orange pixels, `false` for the ink ones. */
    val isSolar: Boolean,
)

/**
 * Salk's sun, drawn with a 4x4 Bayer dither.
 *
 * Every mode fills the same unit disc: the motion lives inside it and the edge stays put,
 * so the sun never changes size when Salk goes from listening to thinking to speaking.
 */
object DitheredSun {
    /** The moment used for motionless suns. */
    const val RESTING_TIME: Double = 2.4

    /** Below this radius, in dp/points, the sun is an avatar and is drawn with simpler shapes. */
    private const val SMALL_RADIUS: Double = 26.0

    private val bayer: Array<DoubleArray> = arrayOf(
        doubleArrayOf(0.0, 8.0, 2.0, 10.0),
        doubleArrayOf(12.0, 4.0, 14.0, 6.0),
        doubleArrayOf(3.0, 11.0, 1.0, 9.0),
        doubleArrayOf(15.0, 7.0, 13.0, 5.0),
    )

    /** Threshold (0...1) of the dither matrix at a cell. */
    fun threshold(column: Int, row: Int): Double =
        (bayer[row and 3][column and 3] + 0.5) / 16.0

    /** Pixel size, in dp/points, that suits a radius. */
    fun cellSize(radius: Double): Double = when {
        radius < SMALL_RADIUS -> 1.5
        radius < 60.0 -> 2.0
        else -> 3.0
    }

    /** Pixels to draw for [frame] in a canvas of [width] x [height] dp/points. */
    fun runs(frame: SunFrame, width: Double, height: Double, cell: Double): List<SunRun> {
        if (cell <= 0.0 || frame.pose.radius <= 0.0 || width <= 0.0 || height <= 0.0) return emptyList()

        val pose = frame.pose
        val radius = pose.radius
        val time = frame.time
        val amplitude = frame.level?.let { 0.2 + 0.8 * it.coerceIn(0.0, 1.0) }
            ?: (0.55 + 0.35 * sin(time * 5.0) * cos(time * 2.1))
        val hasHorizon = pose.horizonOpacity > 0.02
        val horizon = if (hasHorizon) pose.horizon else height + radius * 2.0
        val reach = radius * (1.1 + pose.glow * 0.9)
        val depth = minOf(39.0, radius * 0.4)
        val isSmall = radius < SMALL_RADIUS

        fun mirrored(index: Int, center: Double): Int =
            (abs((index + 0.5) * cell - center) / cell).toInt() + 2

        val firstColumn = maxOf(0, ((pose.x - reach) / cell).toInt())
        val lastColumn = minOf(ceil(width / cell).toInt(), ceil((pose.x + reach) / cell).toInt())
        val firstRow = maxOf(0, ((pose.y - reach) / cell).toInt())
        val lowest = maxOf(pose.y + reach, if (hasHorizon) horizon + depth else 0.0)
        val lastRow = minOf(ceil(height / cell).toInt(), ceil(lowest / cell).toInt())
        if (firstColumn >= lastColumn || firstRow >= lastRow) return emptyList()

        val runs = ArrayList<SunRun>(1024)

        for (row in firstRow until lastRow) {
            var py = (row + 0.5) * cell
            var fade = 1.0
            var shift = 0.0
            if (py > horizon) {
                val below = py - horizon
                if (below > depth || (row and 1) == 1) continue
                fade = 0.75 * (1.0 - below / depth) * pose.horizonOpacity
                shift = sin(row * 1.7 + time * 1.6) * below * 0.22
                py = horizon - below * 0.8
            }
            val v = (py - pose.y) / radius

            var runStart = 0
            var runLength = 0
            var runSolar = false

            fun closeRun() {
                if (runLength > 0) {
                    runs.add(SunRun(column = runStart, row = row, length = runLength, isSolar = runSolar))
                    runLength = 0
                }
            }

            for (column in firstColumn until lastColumn) {
                val u = ((column + 0.5) * cell - pose.x + shift) / radius
                val distance = sqrt(u * u + v * v)
                val limit = if (isSmall) {
                    threshold(mirrored(column, pose.x), mirrored(row, pose.y))
                } else {
                    threshold(column, row)
                }
                var value = 0.0
                var solar = 0.0

                if (distance < 1.1) {
                    val angle = atan2(v, u)
                    val shaded = shade(frame.mode, distance, angle, u, v, time, amplitude, radius)
                    value = shaded.first
                    solar = shaded.second
                    if (frame.mix < 1.0) {
                        val past = shade(frame.previousMode, distance, angle, u, v, time, amplitude, radius)
                        value = past.first + (value - past.first) * frame.mix
                        solar = past.second + (solar - past.second) * frame.mix
                    }
                }
                if (pose.glow > 0.02 && distance > 0.9) {
                    val halo = 0.42 * pose.glow * exp(-(distance - 0.9) * 2.6) *
                        (0.94 + 0.06 * sin(time * 1.7)) - 0.03
                    if (halo > value) {
                        value = halo
                        solar = 1.0
                    }
                }

                if (value * fade <= limit) {
                    closeRun()
                    continue
                }
                val isSolar = solar > limit * 0.85 + 0.1
                if (runLength > 0 && isSolar == runSolar) {
                    runLength += 1
                } else {
                    closeRun()
                    runStart = column
                    runLength = 1
                    runSolar = isSolar
                }
            }
            closeRun()
        }
        return runs
    }

    private fun shade(
        mode: SunMode,
        distance: Double,
        angle: Double,
        u: Double,
        v: Double,
        time: Double,
        amplitude: Double,
        radius: Double,
    ): Pair<Double, Double> = when (mode) {
        SunMode.LISTENING -> {
            val core = 1.0 - (distance / (0.38 + 0.12 * amplitude)).pow(2.3)
            val wave = sin(distance * 15.0 + time * 6.0) * 0.5 + 0.5
            val ring = if (distance < 1.0) {
                (1.0 - distance.pow(7.0)) * wave * ((distance - 0.34) * 5.0).coerceIn(0.0, 1.0)
            } else {
                0.0
            }
            maxOf(core, ring) to ring
        }

        SunMode.THINKING if radius < SMALL_RADIUS -> {
            val arm = sin(distance * 6.5 - time * 4.5 + angle * 2.0)
            val envelope = if (distance < 1.0) 1.0 - distance.pow(8.0) else 0.0
            val brightness = envelope * if (arm > -0.15) 0.95 else 0.3
            val solar = if (arm > 0.35) envelope * 1.1 else 0.0
            brightness to solar
        }

        SunMode.THINKING -> {
            val lattice = sin(u * 11.3 + time * 3.2) * cos(v * 11.3 - time * 2.7)
            val spiral = sin(distance * 20.0 - time * 4.5 + angle * 3.0)
            val envelope = if (distance < 1.0) 1.0 - distance.pow(5.0) else 0.0
            (envelope * (0.28 + 0.8 * ((lattice + spiral) * 0.25 + 0.5))) to
                (envelope * maxOf(0.0, spiral) * 0.9)
        }

        SunMode.SPEAKING -> {
            val wobble = (0.045 * sin(angle * 3.0 + time * 4.2) + 0.03 * cos(angle * 5.0 - time * 5.8)) * amplitude
            val r = distance / (0.99 + wobble)
            val band = exp(-((r - 0.7) * 4.0).pow(2.0)) * 1.2 * (0.6 + 0.5 * amplitude)
            val heart = maxOf(0.0, 1.0 - r * (2.3 - amplitude)) * 0.7
            (1.0 - r.pow(2.4)) to minOf(1.0, band + heart)
        }

        SunMode.STILL -> ((1.0 - distance.pow(2.0)) * 0.6) to 0.0

        SunMode.IDLE -> {
            val breath = sin(time * 1.7)
            val r = distance / (1.0 + 0.02 * breath)
            (1.0 - r.pow(2.2)) to ((1.0 - (r * (1.42 - 0.05 * breath)).pow(2.2)) * 0.9)
        }
    }
}
