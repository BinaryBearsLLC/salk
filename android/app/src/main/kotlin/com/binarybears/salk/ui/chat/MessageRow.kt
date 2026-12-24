package com.binarybears.salk.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.sun.SunMode
import com.binarybears.salk.ui.theme.SalkHairline
import com.binarybears.salk.ui.theme.SalkRadius
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import com.binarybears.salk.ui.theme.SunView
import com.binarybears.salk.viewmodel.ReplyPreparation

@Composable
fun UserMessageRow(
    turn: ChatTurn,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    val bubbleShape = RoundedCornerShape(
        topStart = SalkRadius.bubble,
        topEnd = SalkRadius.bubble,
        bottomStart = SalkRadius.bubble,
        bottomEnd = SalkRadius.bubbleTail,
    )
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 310.dp)
                .clip(bubbleShape)
                .background(c.bubble)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                text = turn.content,
                style = SalkType.body,
                color = c.inkPrimary,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AssistantMessageRow(
    turn: ChatTurn,
    preparation: ReplyPreparation?,
    toolStatus: String? = null,
    thinkingStartedAtMs: Long?,
    isLastAssistantMessage: Boolean,
    canRegenerate: Boolean,
    isLoadingReadAloud: Boolean = false,
    isSpeaking: Boolean,
    speakingBlockID: String?,
    isCopied: Boolean,
    showsSpeed: Boolean,
    onCopy: () -> Unit,
    onToggleReadAloud: () -> Unit,
    onRegenerate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    val sunMode = when {
        turn.isStreaming || isLoadingReadAloud -> SunMode.THINKING
        isSpeaking -> SunMode.SPEAKING
        else -> SunMode.IDLE
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        SunView(
            mode = sunMode,
            still = !turn.isStreaming && !isSpeaking && !isLoadingReadAloud,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(24.dp),
            accessibilityLabel = if (turn.isStreaming) "Salk is thinking" else "Salk",
        )
        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            val hasAnswerText = turn.content.isNotBlank()
            val hasThinking = !turn.thinkingContent.isNullOrBlank()

            if (turn.isStreaming && !hasAnswerText) {
                when {
                    preparation == ReplyPreparation.LOADING_MODEL -> {
                        Text(
                            text = "Waking up…",
                            style = SalkType.subbody,
                            color = c.inkSecondary,
                        )
                    }
                    preparation == ReplyPreparation.MAKING_ROOM -> {
                        Text(
                            text = "Making room in this chat…",
                            style = SalkType.subbody,
                            color = c.inkSecondary,
                        )
                    }
                    !toolStatus.isNullOrBlank() -> {
                        Text(
                            text = toolStatus,
                            style = SalkType.subbody,
                            color = c.accent,
                        )
                    }
                    hasThinking -> {
                        LiveReasoningView(
                            text = turn.thinkingContent.orEmpty(),
                            startedAtMs = thinkingStartedAtMs,
                        )
                    }
                    else -> {
                        Text(
                            text = "Thinking…",
                            style = SalkType.subbody,
                            color = c.inkSecondary,
                        )
                    }
                }
            } else {
                if (hasThinking) {
                    ThoughtSummaryView(
                        text = turn.thinkingContent.orEmpty(),
                        durationSeconds = turn.thinkingDuration,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }

                if (turn.errorMessage != null) {
                    Text(
                        text = turn.errorMessage ?: turn.content,
                        style = SalkType.body,
                        color = c.danger,
                    )
                } else if (hasAnswerText) {
                    StreamingMarkdownView(
                        text = turn.content,
                        isStreaming = turn.isStreaming,
                        speakingBlockID = if (isSpeaking) speakingBlockID else null,
                    )
                }
            }

            if (!turn.isStreaming && turn.errorMessage == null && hasAnswerText) {
                Spacer(modifier = Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isLoadingReadAloud) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(SalkRadius.pill))
                                .background(c.warningSurface)
                                .clickable(onClick = onToggleReadAloud)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                color = c.warning,
                                strokeWidth = 1.8.dp,
                                modifier = Modifier.size(12.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Loading",
                                style = SalkType.captionMedium,
                                color = c.warning,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    } else if (isSpeaking) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(SalkRadius.pill))
                                .background(c.accent.copy(alpha = 0.16f))
                                .clickable(onClick = onToggleReadAloud)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Stop,
                                contentDescription = null,
                                tint = c.accent,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Stop reading",
                                style = SalkType.captionMedium,
                                color = c.accent,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    } else {
                        MessageActionButton(
                            icon = if (isCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            label = if (isCopied) "Copied" else "Copy",
                            highlighted = isCopied,
                            onClick = onCopy,
                        )
                        MessageActionButton(
                            icon = Icons.AutoMirrored.Rounded.VolumeUp,
                            label = "Read aloud",
                            onClick = onToggleReadAloud,
                        )
                        if (isLastAssistantMessage && canRegenerate) {
                            MessageActionButton(
                                icon = Icons.Rounded.Refresh,
                                label = "Try again",
                                onClick = onRegenerate,
                            )
                        }
                    }

                    if (showsSpeed && turn.stats != null) {
                        Text(
                            text = turn.stats!!.formattedSpeed,
                            style = SalkType.caption,
                            color = c.inkTertiary,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageActionButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    highlighted: Boolean = false,
) {
    val c = SalkTheme.colors
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(SalkRadius.pill))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (highlighted) c.accent else c.inkTertiary,
            modifier = Modifier.size(15.dp),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            style = SalkType.caption,
            color = if (highlighted) c.accent else c.inkTertiary,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** Quiet divider shown above the first still-remembered turn when older messages were compacted or forgotten. */
@Composable
fun MemoryNoteRow(
    hasSummary: Boolean,
    onTapSummary: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SalkHairline(modifier = Modifier.weight(1f))
        val text = if (hasSummary) {
            "Salk summed up the messages above"
        } else {
            "Salk is no longer reading the messages above"
        }
        Box(
            modifier = Modifier
                .padding(horizontal = 10.dp)
                .clip(RoundedCornerShape(SalkRadius.pill))
                .background(c.surface)
                .border(1.dp, c.hairline, RoundedCornerShape(SalkRadius.pill))
                .then(if (hasSummary && onTapSummary != null) Modifier.clickable(onClick = onTapSummary) else Modifier)
                .padding(horizontal = 12.dp, vertical = 5.dp),
        ) {
            Text(
                text = text,
                style = SalkType.caption.copy(fontWeight = if (hasSummary) FontWeight.Medium else FontWeight.Normal),
                color = if (hasSummary) c.inkSecondary else c.inkTertiary,
            )
        }
        SalkHairline(modifier = Modifier.weight(1f))
    }
}
