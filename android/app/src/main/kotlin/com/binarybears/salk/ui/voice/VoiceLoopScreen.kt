package com.binarybears.salk.ui.voice

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.binarybears.salk.core.protocols.SalkRuntimeError
import com.binarybears.salk.core.sun.SunMode
import com.binarybears.salk.core.voice.SentenceChunker
import com.binarybears.salk.core.voice.VoiceLoopState
import com.binarybears.salk.ui.theme.SalkFilledButton
import com.binarybears.salk.ui.theme.SalkIconButton
import com.binarybears.salk.ui.theme.SalkSpace
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import com.binarybears.salk.ui.theme.SunView
import com.binarybears.salk.viewmodel.AppViewModel
import kotlinx.coroutines.launch

@Composable
fun VoiceLoopScreen(
    appViewModel: AppViewModel,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val voiceState by appViewModel.voiceLoopViewModel.uiState.collectAsState()

    LaunchedEffect(Unit) {
        appViewModel.chatViewModel.stopReadAloud()
        appViewModel.voiceLoopViewModel.startHandsFreeLoop()
    }

    DisposableEffect(Unit) {
        onDispose {
            appViewModel.scope.launch {
                appViewModel.voiceLoopViewModel.stopSession()
            }
        }
    }

    val sunMode = when {
        voiceState.isPreparingModels -> SunMode.THINKING
        voiceState.state is VoiceLoopState.Listening -> if (voiceState.isMicMuted) SunMode.STILL else SunMode.LISTENING
        voiceState.state is VoiceLoopState.Transcribing -> SunMode.THINKING
        voiceState.state is VoiceLoopState.Thinking -> SunMode.THINKING
        voiceState.state is VoiceLoopState.Speaking -> SunMode.SPEAKING
        voiceState.state is VoiceLoopState.Error -> SunMode.STILL
        else -> SunMode.IDLE
    }

    val statusText = when {
        voiceState.isPreparingModels -> voiceState.preparationStatus ?: "Waking up…"
        voiceState.state is VoiceLoopState.Listening -> if (voiceState.isMicMuted) "Mic muted" else "Listening"
        voiceState.state is VoiceLoopState.Transcribing -> "Understanding…"
        voiceState.state is VoiceLoopState.Thinking -> "Thinking…"
        voiceState.state is VoiceLoopState.Speaking -> "Speaking"
        voiceState.state is VoiceLoopState.Error -> "Can't listen right now"
        else -> "Ready"
    }

    val hintText = when {
        voiceState.isPreparingModels -> "Loading local voice models on this phone"
        voiceState.state is VoiceLoopState.Listening && !voiceState.isMicMuted -> "Tap the sun when you're done speaking"
        voiceState.state is VoiceLoopState.Speaking -> "Tap the sun to interrupt"
        voiceState.state is VoiceLoopState.Thinking -> "Tap the sun to interrupt"
        voiceState.state is VoiceLoopState.Listening && voiceState.isMicMuted -> "Unmute your mic to speak"
        else -> ""
    }

    val captionText = remember(voiceState.state, voiceState.liveAssistantText, voiceState.livePartialTranscript) {
        when (voiceState.state) {
            is VoiceLoopState.Thinking, is VoiceLoopState.Speaking ->
                SentenceChunker.caption(voiceState.liveAssistantText)
            is VoiceLoopState.Listening, is VoiceLoopState.Transcribing ->
                voiceState.livePartialTranscript
            else -> ""
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(c.canvas)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = SalkSpace.pageHorizontal),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Top bar: Speaker mute toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            SalkIconButton(
                icon = if (voiceState.isSpeakerMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                contentDescription = if (voiceState.isSpeakerMuted) "Unmute Salk's voice" else "Mute Salk's voice",
                onClick = { scope.launch { appViewModel.voiceLoopViewModel.toggleSpeakerMute() } },
                tint = if (voiceState.isSpeakerMuted) c.accent else c.inkPrimary,
                background = c.surface,
                size = 48.dp,
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        // Interactive Sun centerpiece: tap to finish speaking or barge-in
        val interactionSource = remember { MutableInteractionSource() }
        Box(
            modifier = Modifier
                .size(220.dp)
                .clip(CircleShape)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = {
                        scope.launch {
                            when (voiceState.state) {
                                is VoiceLoopState.Listening -> appViewModel.voiceLoopViewModel.finishListeningManually()
                                is VoiceLoopState.Thinking,
                                is VoiceLoopState.Speaking,
                                is VoiceLoopState.Transcribing -> appViewModel.voiceLoopViewModel.bargeIn()
                                else -> Unit
                            }
                        }
                    },
                )
                .semantics { contentDescription = "Salk voice orb, $statusText" },
            contentAlignment = Alignment.Center,
        ) {
            SunView(
                mode = sunMode,
                level = if (sunMode == SunMode.LISTENING || sunMode == SunMode.SPEAKING) voiceState.audioLevel else null,
                modifier = Modifier.fillMaxSize(),
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = statusText,
            style = SalkType.title,
            color = c.inkPrimary,
            textAlign = TextAlign.Center,
        )

        if (hintText.isNotEmpty()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = hintText,
                style = SalkType.caption,
                color = c.inkTertiary,
                textAlign = TextAlign.Center,
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        // Live caption or error actions
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter,
        ) {
            val errState = voiceState.state as? VoiceLoopState.Error
            if (errState != null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = errState.message,
                        style = SalkType.body,
                        color = c.danger,
                        textAlign = TextAlign.Center,
                    )
                    if (errState.message == SalkRuntimeError.AudioPermissionDenied.message) {
                        SalkFilledButton(
                            text = "Open Android Settings",
                            onClick = {
                                val intent = Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", context.packageName, null),
                                )
                                context.startActivity(intent)
                            },
                        )
                    } else {
                        SalkFilledButton(
                            text = "Try again",
                            onClick = {
                                scope.launch {
                                    appViewModel.voiceLoopViewModel.clearError()
                                    appViewModel.voiceLoopViewModel.startHandsFreeLoop()
                                }
                            },
                        )
                    }
                }
            } else if (captionText.isNotBlank()) {
                val captionScroll = rememberScrollState()
                LaunchedEffect(captionText.length) {
                    captionScroll.scrollTo(captionScroll.maxValue)
                }
                Text(
                    text = captionText,
                    style = SalkType.body,
                    color = c.inkSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(captionScroll)
                        .padding(horizontal = 8.dp),
                )
            }
        }

        // Bottom controls: Mic mute + End voice loop
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SalkIconButton(
                icon = if (voiceState.isMicMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                contentDescription = if (voiceState.isMicMuted) "Unmute microphone" else "Mute microphone",
                onClick = { scope.launch { appViewModel.voiceLoopViewModel.toggleMicMute() } },
                tint = if (voiceState.isMicMuted) c.onAccent else c.inkPrimary,
                background = if (voiceState.isMicMuted) c.accent else c.surface,
                size = 60.dp,
                iconSize = 26.dp,
            )

            SalkIconButton(
                icon = Icons.Rounded.Close,
                contentDescription = "End voice chat",
                onClick = {
                    scope.launch {
                        appViewModel.voiceLoopViewModel.stopSession()
                        onClose()
                    }
                },
                tint = c.onAccent,
                background = c.danger,
                size = 60.dp,
                iconSize = 26.dp,
            )
        }
    }
}
