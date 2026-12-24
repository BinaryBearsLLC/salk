package com.binarybears.salk.ui.theme

import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.binarybears.salk.core.sun.DitheredSun
import com.binarybears.salk.core.sun.SunFrame
import com.binarybears.salk.core.sun.SunMode
import com.binarybears.salk.core.sun.SunPose
import kotlin.math.exp

/**
 * Holds smooth animation state between frames so pose, mode transitions, and sound levels
 * blend cleanly without resetting when Compose recomposes.
 */
private class SunEngine {
    private var currentPose: SunPose? = null
    private var currentMode: SunMode? = null
    private var previousMode: SunMode = SunMode.IDLE
    private var mix: Double = 1.0
    private var smoothedLevel: Double = 0.0
    private var lastTimeSec: Double? = null
    private var clockSec: Double = DitheredSun.RESTING_TIME

    fun step(
        nowSec: Double,
        targetPose: SunPose,
        targetMode: SunMode,
        level: Double?,
        isStatic: Boolean,
    ): SunFrame {
        if (isStatic) {
            currentPose = targetPose
            currentMode = targetMode
            previousMode = targetMode
            mix = 1.0
            return SunFrame(
                pose = targetPose,
                mode = targetMode,
                previousMode = targetMode,
                mix = 1.0,
                time = DitheredSun.RESTING_TIME,
                level = null,
            )
        }

        val prevTime = lastTimeSec
        lastTimeSec = nowSec
        val dt = if (prevTime == null) 0.0 else (nowSec - prevTime).coerceIn(0.0, 0.1)
        clockSec += dt

        val pose = currentPose?.eased(
            toward = targetPose,
            amount = 1.0 - exp(-dt * 7.0),
        ) ?: targetPose
        currentPose = pose

        val curMode = currentMode
        if (curMode == null) {
            currentMode = targetMode
            previousMode = targetMode
            mix = 1.0
        } else if (curMode != targetMode) {
            previousMode = curMode
            currentMode = targetMode
            mix = 0.0
        } else if (mix < 1.0) {
            mix = minOf(1.0, mix + dt * 3.4)
        }

        val effectiveLevel = if (level != null) {
            val clamped = level.coerceIn(0.0, 1.0)
            val rate = if (clamped > smoothedLevel) 16.0 else 7.0
            smoothedLevel += (clamped - smoothedLevel) * (1.0 - exp(-dt * rate))
            smoothedLevel
        } else {
            smoothedLevel *= exp(-dt * 6.0)
            null
        }

        return SunFrame(
            pose = pose,
            mode = targetMode,
            previousMode = previousMode,
            mix = mix,
            time = clockSec,
            level = effectiveLevel,
        )
    }
}

@Composable
fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1.0f,
            ) == 0f
        }.getOrDefault(false)
    }
}

/**
 * Salk's 4x4 Bayer dithered sun, rendered at 24 fps with Solar orange & Ink pixels.
 * Pass `pose` for custom placement (e.g. onboarding sunrise with horizon reflection),
 * or omit it to center the sun inside the canvas bounds.
 */
@Composable
fun SunView(
    mode: SunMode,
    modifier: Modifier = Modifier,
    level: Double? = null,
    pose: ((widthDp: Double, heightDp: Double) -> SunPose)? = null,
    still: Boolean = false,
    accessibilityLabel: String? = null,
) {
    val c = SalkTheme.colors
    val reduceMotion = rememberReduceMotion()
    val isStatic = still || reduceMotion || mode == SunMode.STILL
    val engine = remember { SunEngine() }
    var frameTickNanos by remember { mutableLongStateOf(0L) }

    LaunchedEffect(isStatic) {
        if (isStatic) return@LaunchedEffect
        var lastEmitted = 0L
        val frameIntervalNs = 41_666_667L // ~24 fps
        while (true) {
            withFrameNanos { frameNanos ->
                if (frameNanos - lastEmitted >= frameIntervalNs) {
                    lastEmitted = frameNanos
                    frameTickNanos = frameNanos
                }
            }
        }
    }

    val solarColor = c.accent
    val inkColor = c.inkPrimary
    val hairlineColor = c.hairline

    Canvas(
        modifier = modifier.semantics {
            if (!accessibilityLabel.isNullOrBlank()) {
                contentDescription = accessibilityLabel
            }
        },
    ) {
        // Read tick to re-draw at 24 fps without reallocating layout.
        val nowSec = frameTickNanos / 1_000_000_000.0
        val densityVal = density.toDouble()
        val widthDp = size.width.toDouble() / densityVal
        val heightDp = size.height.toDouble() / densityVal
        if (widthDp <= 0.0 || heightDp <= 0.0) return@Canvas

        val targetPose = pose?.invoke(widthDp, heightDp) ?: SunPose(
            x = widthDp * 0.5,
            y = heightDp * 0.5,
            radius = minOf(widthDp, heightDp) * 0.44,
        )

        val frame = engine.step(
            nowSec = nowSec,
            targetPose = targetPose,
            targetMode = mode,
            level = level,
            isStatic = isStatic,
        )

        val cellDp = DitheredSun.cellSize(frame.pose.radius)
        val cellPx = (cellDp * densityVal).toFloat()
        val runs = DitheredSun.runs(frame, widthDp, heightDp, cellDp)

        for (run in runs) {
            drawRect(
                color = if (run.isSolar) solarColor else inkColor,
                topLeft = Offset(run.column * cellPx, run.row * cellPx),
                size = Size(run.length * cellPx + 0.5f, cellPx + 0.5f),
            )
        }

        if (frame.pose.horizonOpacity > 0.02) {
            val horizonY = (frame.pose.horizon * densityVal).toFloat()
            drawLine(
                color = hairlineColor.copy(alpha = (hairlineColor.alpha * frame.pose.horizonOpacity).toFloat()),
                start = Offset(0f, horizonY),
                end = Offset(size.width, horizonY),
                strokeWidth = 1f * density,
            )
        }
    }
}

/**
 * Quiet context fullness disc shown in the composer when a chat grows past 70% full.
 */
@Composable
fun ContextDiscView(
    fraction: Double,
    modifier: Modifier = Modifier,
    color: Color = SalkTheme.colors.inkSecondary,
    accentColor: Color = SalkTheme.colors.accent,
) {
    val clamped = fraction.coerceIn(0.0, 1.0).toFloat()
    val fill = if (clamped >= 0.85f) accentColor else color
    Canvas(modifier = modifier) {
        val stroke = 1.4.dp.toPx()
        val r = (minOf(size.width, size.height) - stroke) / 2f
        val center = Offset(size.width / 2f, size.height / 2f)

        val circlePath = Path().apply {
            addOval(
                androidx.compose.ui.geometry.Rect(
                    left = center.x - r,
                    top = center.y - r,
                    right = center.x + r,
                    bottom = center.y + r,
                ),
            )
        }
        clipPath(circlePath) {
            val fillHeight = (r * 2f) * clamped
            drawRect(
                color = fill,
                topLeft = Offset(center.x - r, center.y + r - fillHeight),
                size = Size(r * 2f, fillHeight),
            )
        }
        drawCircle(
            color = fill,
            radius = r,
            center = center,
            style = Stroke(width = stroke),
        )
    }
}
