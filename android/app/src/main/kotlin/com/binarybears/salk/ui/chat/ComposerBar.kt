package com.binarybears.salk.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.binarybears.salk.core.sun.SunMode
import com.binarybears.salk.ui.theme.ContextDiscView
import com.binarybears.salk.ui.theme.SalkIconButton
import com.binarybears.salk.ui.theme.SalkRadius
import com.binarybears.salk.ui.theme.SalkSpace
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import com.binarybears.salk.ui.theme.SunView
import com.binarybears.salk.ui.theme.rememberSalkHaptics

@Composable
fun ComposerBar(
    draftText: String,
    onDraftChange: (String) -> Unit,
    isGenerating: Boolean,
    enableThinking: Boolean,
    supportsThinking: Boolean,
    visibleContextFraction: Double?,
    isPushToTalkRecording: Boolean,
    audioLevel: Double,
    hasInstalledChatModel: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onToggleThinking: () -> Unit,
    onTapContextDisc: () -> Unit,
    onStartDictation: () -> Unit,
    onFinishDictation: () -> Unit,
    onCancelDictation: () -> Unit,
    onOpenVoiceLoop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    val haptics = rememberSalkHaptics()
    val shape = RoundedCornerShape(SalkRadius.composer)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(c.canvas)
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        if (isPushToTalkRecording) {
            DictationBar(
                audioLevel = audioLevel,
                onCancel = onCancelDictation,
                onDone = onFinishDictation,
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(c.surface)
                    .border(1.dp, c.hairline, shape)
                    .padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 8.dp),
            ) {
                BasicTextField(
                    value = draftText,
                    onValueChange = onDraftChange,
                    enabled = hasInstalledChatModel,
                    textStyle = SalkType.body.copy(color = c.inkPrimary),
                    cursorBrush = SolidColor(c.accent),
                    maxLines = 6,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 6.dp)
                        .semantics { contentDescription = "Message input" },
                    decorationBox = { innerTextField ->
                        Box(modifier = Modifier.fillMaxWidth()) {
                            if (draftText.isEmpty()) {
                                Text(
                                    text = if (hasInstalledChatModel) "Ask anything" else "Download Salk to start chatting",
                                    style = SalkType.body,
                                    color = c.inkTertiary,
                                )
                            }
                            innerTextField()
                        }
                    },
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (supportsThinking) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(SalkRadius.pill))
                                    .background(if (enableThinking) c.accent.copy(alpha = 0.16f) else c.surfaceSecondary)
                                    .clickable {
                                        haptics.tick()
                                        onToggleThinking()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Psychology,
                                    contentDescription = null,
                                    tint = if (enableThinking) c.accent else c.inkSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = "Think longer",
                                    style = SalkType.captionMedium,
                                    color = if (enableThinking) c.accent else c.inkSecondary,
                                )
                            }
                        }

                        if (visibleContextFraction != null) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .clickable(onClick = onTapContextDisc)
                                    .semantics { contentDescription = "Chat length" },
                                contentAlignment = Alignment.Center,
                            ) {
                                ContextDiscView(
                                    fraction = visibleContextFraction,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (!isGenerating) {
                            SalkIconButton(
                                icon = Icons.Rounded.Mic,
                                contentDescription = "Dictate",
                                onClick = {
                                    haptics.tap()
                                    onStartDictation()
                                },
                                tint = c.inkSecondary,
                                size = 38.dp,
                                iconSize = 20.dp,
                                enabled = hasInstalledChatModel,
                            )
                        }

                        when {
                            isGenerating -> {
                                SalkIconButton(
                                    icon = Icons.Rounded.Stop,
                                    contentDescription = "Stop",
                                    onClick = {
                                        haptics.warning()
                                        onStop()
                                    },
                                    tint = c.onInk,
                                    background = c.inkPrimary,
                                    size = 38.dp,
                                    iconSize = 18.dp,
                                )
                            }
                            draftText.isNotBlank() -> {
                                SalkIconButton(
                                    icon = Icons.Rounded.ArrowUpward,
                                    contentDescription = "Send",
                                    onClick = {
                                        haptics.confirm()
                                        onSend()
                                    },
                                    tint = c.onInk,
                                    background = c.inkPrimary,
                                    size = 38.dp,
                                    iconSize = 20.dp,
                                    enabled = hasInstalledChatModel,
                                )
                            }
                            else -> {
                                SalkIconButton(
                                    icon = Icons.Rounded.GraphicEq,
                                    contentDescription = "Talk to Salk",
                                    onClick = {
                                        haptics.tap()
                                        onOpenVoiceLoop()
                                    },
                                    tint = c.onInk,
                                    background = c.inkPrimary,
                                    size = 38.dp,
                                    iconSize = 20.dp,
                                    enabled = hasInstalledChatModel,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DictationBar(
    audioLevel: Double,
    onCancel: () -> Unit,
    onDone: () -> Unit,
) {
    val c = SalkTheme.colors
    val haptics = rememberSalkHaptics()
    val shape = RoundedCornerShape(SalkRadius.composer)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface)
            .border(1.dp, c.accent.copy(alpha = 0.45f), shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        SalkIconButton(
            icon = Icons.Rounded.Close,
            contentDescription = "Cancel dictation",
            onClick = onCancel,
            tint = c.inkSecondary,
            background = c.surfaceSecondary,
            size = 38.dp,
            iconSize = 18.dp,
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SunView(
                mode = SunMode.LISTENING,
                level = audioLevel,
                modifier = Modifier.size(30.dp),
                accessibilityLabel = "Listening",
            )
            Text(
                text = "Listening…",
                style = SalkType.bodyMedium,
                color = c.inkPrimary,
            )
        }

        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(SalkRadius.pill))
                .background(c.inkPrimary)
                .clickable(onClick = onDone)
                .padding(horizontal = 16.dp, vertical = 9.dp),
        ) {
            Text(
                text = "Done",
                style = SalkType.subbody.copy(fontWeight = FontWeight.Medium),
                color = c.onInk,
            )
        }
    }
}
