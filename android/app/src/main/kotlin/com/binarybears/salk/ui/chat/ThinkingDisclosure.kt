package com.binarybears.salk.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.binarybears.salk.ui.theme.SalkRadius
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.roundToInt

/** Live reasoning preview shown while the model is still inside `<think>...</think>`. */
@Composable
fun LiveReasoningView(
    text: String,
    startedAtMs: Long?,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    var elapsedSec by remember(startedAtMs) { mutableIntStateOf(0) }
    val scrollState = rememberScrollState()

    LaunchedEffect(startedAtMs) {
        if (startedAtMs == null) return@LaunchedEffect
        while (true) {
            elapsedSec = max(0, ((System.currentTimeMillis() - startedAtMs) / 1_000L).toInt())
            delay(500L)
        }
    }

    LaunchedEffect(text.length) {
        scrollState.scrollTo(scrollState.maxValue)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        val label = if (elapsedSec >= 1) "Thinking · ${elapsedSec}s" else "Thinking…"
        Text(
            text = label,
            style = SalkType.captionMedium,
            color = c.inkSecondary,
        )
        if (text.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 128.dp)
                    .clip(RoundedCornerShape(SalkRadius.card))
                    .background(c.surface)
                    .border(1.dp, c.hairline, RoundedCornerShape(SalkRadius.card)),
            ) {
                Text(
                    text = text.trim(),
                    style = SalkType.caption,
                    color = c.inkSecondary,
                    modifier = Modifier
                        .verticalScroll(scrollState)
                        .padding(12.dp),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(22.dp)
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(c.surface, Color.Transparent),
                            ),
                        ),
                )
            }
        }
    }
}

/** Collapsible reasoning summary shown after the answer has started or completed. */
@Composable
fun ThoughtSummaryView(
    text: String,
    durationSeconds: Double?,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    var expanded by remember { mutableStateOf(false) }

    val label = remember(durationSeconds) {
        val sec = durationSeconds?.roundToInt()
        when {
            sec == null || sec <= 0 -> "Thought process"
            sec == 1 -> "Thought for 1 second"
            else -> "Thought for $sec seconds"
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(SalkRadius.pill))
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start,
        ) {
            Icon(
                imageVector = if (expanded) Icons.Rounded.KeyboardArrowDown else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = c.inkTertiary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = label,
                style = SalkType.captionMedium,
                color = c.inkTertiary,
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .padding(top = 6.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(SalkRadius.card))
                    .background(c.surface)
                    .border(1.dp, c.hairline, RoundedCornerShape(SalkRadius.card))
                    .padding(12.dp),
            ) {
                Text(
                    text = text.trim(),
                    style = SalkType.caption,
                    color = c.inkSecondary,
                )
            }
        }
    }
}
