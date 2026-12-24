package com.binarybears.salk.ui.models

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import com.binarybears.salk.core.sun.DitheredSun
import com.binarybears.salk.ui.theme.SalkTheme
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Bayer-dithered Solar progress bar matching Salk's tactile visual language.
 * Filled columns shine in Solar orange, with a dithered fade right at the leading edge.
 */
@Composable
fun DownloadProgressBar(
    fraction: Double,
    modifier: Modifier = Modifier,
    isPaused: Boolean = false,
) {
    val c = SalkTheme.colors
    val clamped = fraction.coerceIn(0.0, 1.0)
    val fillColor = if (isPaused) c.inkTertiary else c.accent
    val trackColor = c.surfaceSecondary

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(8.dp),
    ) {
        val cell = 2.dp.toPx()
        val cols = maxOf(1, ceil(size.width / cell).toInt())
        val rows = maxOf(1, ceil(size.height / cell).toInt())
        val edge = clamped * cols.toDouble()
        val feather = 4.0

        drawRect(color = trackColor, size = size)

        for (row in 0 until rows) {
            for (col in 0 until cols) {
                val dist = col.toDouble() - edge
                val filled = when {
                    dist < -feather -> true
                    dist > feather -> false
                    else -> {
                        val densityVal = ((edge - col.toDouble()) / (feather * 2.0) + 0.5).coerceIn(0.0, 1.0)
                        densityVal > DitheredSun.threshold(col, row)
                    }
                }
                if (filled) {
                    drawRect(
                        color = fillColor,
                        topLeft = Offset(col * cell, row * cell),
                        size = Size(cell + 0.5f, cell + 0.5f),
                    )
                }
            }
        }
    }
}

/** Friendly plain-English download time & progress strings matching iOS Salk. */
object DownloadText {
    fun remaining(seconds: Double?): String? {
        if (seconds == null || !seconds.isFinite() || seconds <= 0.0) return null
        val total = seconds.roundToInt()
        return when {
            total < 45 -> "Less than a minute left"
            total < 90 -> "About a minute left"
            total < 3600 -> "About ${(total + 30) / 60} minutes left"
            else -> {
                val hours = total / 3600
                val mins = (total % 3600) / 60
                if (mins < 5) "About $hours hr left" else "About $hours hr $mins min left"
            }
        }
    }
}
