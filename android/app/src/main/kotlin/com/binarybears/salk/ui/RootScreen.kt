package com.binarybears.salk.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.binarybears.salk.core.sun.SunMode
import com.binarybears.salk.core.sun.SunPose
import com.binarybears.salk.ui.chat.ChatScreen
import com.binarybears.salk.ui.models.ModelManagerScreen
import com.binarybears.salk.ui.onboarding.OnboardingScreen
import com.binarybears.salk.ui.settings.SettingsScreen
import com.binarybears.salk.ui.sidebar.ConversationSidebar
import com.binarybears.salk.ui.theme.MenuGlyph
import com.binarybears.salk.ui.theme.SalkHairline
import com.binarybears.salk.ui.theme.SalkIconButton
import com.binarybears.salk.ui.theme.SalkNoticeCard
import com.binarybears.salk.ui.theme.SalkRadius
import com.binarybears.salk.ui.theme.SalkSpace
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import com.binarybears.salk.ui.theme.SunView
import com.binarybears.salk.ui.voice.VoiceLoopScreen
import com.binarybears.salk.viewmodel.AppViewModel
import com.binarybears.salk.viewmodel.StartupPreloadState
import kotlinx.coroutines.launch

@Composable
fun RootScreen(
    appViewModel: AppViewModel,
    onKeepScreenOnChanged: (Boolean) -> Unit = {},
) {
    val c = SalkTheme.colors
    val scope = rememberCoroutineScope()
    val appState by appViewModel.uiState.collectAsState()
    val chatState by appViewModel.chatViewModel.uiState.collectAsState()
    val modelState by appViewModel.modelManagerViewModel.uiState.collectAsState()
    val voiceState by appViewModel.voiceLoopViewModel.uiState.collectAsState()

    val keepScreenOn = modelState.anyActiveDownload || appState.isVoiceSheetPresented || voiceState.state.isActive
    LaunchedEffect(keepScreenOn) {
        onKeepScreenOnChanged(keepScreenOn)
    }

    if (appState.showOnboarding) {
        OnboardingScreen(appViewModel = appViewModel)
        return
    }

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)

    // Back button closes full-screen overlays or drawer gracefully before exiting.
    BackHandler(
        enabled = appState.isVoiceSheetPresented ||
            appState.isModelManagerPresented ||
            appState.isSettingsPresented ||
            drawerState.isOpen,
    ) {
        when {
            appState.isVoiceSheetPresented -> {
                scope.launch {
                    appViewModel.voiceLoopViewModel.stopSession()
                    appViewModel.setVoiceSheetPresented(false)
                }
            }
            appState.isModelManagerPresented -> appViewModel.setModelManagerPresented(false)
            appState.isSettingsPresented -> appViewModel.setSettingsPresented(false)
            drawerState.isOpen -> scope.launch { drawerState.close() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.canvas),
    ) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ConversationSidebar(
                    appViewModel = appViewModel,
                    onCloseDrawer = { scope.launch { drawerState.close() } },
                    onOpenSettings = { appViewModel.setSettingsPresented(true) },
                )
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(c.canvas),
            ) {
                // Solar top bar: uneven 2-line menu, "Salk / On this phone", New Chat button
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(
                        modifier = Modifier
                            .size(SalkSpace.touchTarget)
                            .clip(CircleShape)
                            .clickable { scope.launch { drawerState.open() } }
                            .semantics { contentDescription = "Open chat history" },
                        contentAlignment = Alignment.Center,
                    ) {
                        MenuGlyph(color = c.inkPrimary)
                    }

                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "Salk",
                            style = SalkType.sectionTitle.copy(fontWeight = FontWeight.SemiBold),
                            color = c.inkPrimary,
                        )
                        val activeProject = chatState.activeConversation?.projectName
                        val subtitle = when {
                            appState.startupPreload.isRunning -> "Warming up…"
                            appState.isOffline && appState.diagnostics.isDiskAssistedMemory -> "Offline · Disk assist"
                            appState.isOffline -> "Offline · On this phone"
                            !activeProject.isNullOrBlank() && appState.diagnostics.isDiskAssistedMemory -> "$activeProject · Disk assist"
                            !activeProject.isNullOrBlank() -> "$activeProject · On this phone"
                            appState.diagnostics.isDiskAssistedMemory -> "On this phone · Disk assist"
                            else -> "On this phone"
                        }
                        Text(
                            text = subtitle,
                            style = SalkType.caption,
                            color = when {
                                appState.startupPreload.isRunning -> c.warning
                                appState.isOffline -> c.accent
                                else -> c.inkTertiary
                            },
                        )
                    }

                    SalkIconButton(
                        icon = Icons.Rounded.Edit,
                        contentDescription = "New chat",
                        onClick = { appViewModel.chatViewModel.createNewConversation() },
                        tint = c.inkPrimary,
                        size = SalkSpace.touchTarget,
                        iconSize = 20.dp,
                    )
                }
                SalkHairline()

                appState.memoryWarningBanner?.let { banner ->
                    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        SalkNoticeCard(
                            body = banner,
                            onDismiss = appViewModel::dismissMemoryWarningBanner,
                        )
                    }
                }

                ChatScreen(
                    appViewModel = appViewModel,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Full-screen Settings overlay
        if (appState.isSettingsPresented) {
            OverlayTouchBlocker {
                SettingsScreen(
                    appViewModel = appViewModel,
                    onClose = { appViewModel.setSettingsPresented(false) },
                    onOpenModels = { appViewModel.setModelManagerPresented(true) },
                )
            }
        }

        // Full-screen Model Manager overlay (renders above Settings when opened from Settings)
        if (appState.isModelManagerPresented) {
            OverlayTouchBlocker {
                ModelManagerScreen(
                    appViewModel = appViewModel,
                    onClose = { appViewModel.setModelManagerPresented(false) },
                )
            }
        }

        // Full-screen Voice Loop overlay
        if (appState.isVoiceSheetPresented) {
            OverlayTouchBlocker {
                VoiceLoopScreen(
                    appViewModel = appViewModel,
                    onClose = { appViewModel.setVoiceSheetPresented(false) },
                )
            }
        }

        // Solar animated startup warm-up overlay (fades out automatically or when skipped)
        AnimatedVisibility(
            visible = appState.startupPreload.showSplashOverlay,
            enter = fadeIn(animationSpec = tween(220)),
            exit = fadeOut(animationSpec = tween(380)),
        ) {
            OverlayTouchBlocker {
                StartupPreloadOverlay(
                    state = appState.startupPreload,
                    onOpenChatNow = appViewModel::dismissStartupPreloadOverlay,
                )
            }
        }
    }
}

@Composable
private fun StartupPreloadOverlay(
    state: StartupPreloadState,
    onOpenChatNow: () -> Unit,
) {
    val c = SalkTheme.colors
    val targetProgress = if (state.totalSteps <= 0) {
        1f
    } else {
        ((state.completedSteps.toFloat() + 0.35f) / state.totalSteps.toFloat()).coerceIn(0.15f, 1f)
    }
    val animatedProgress by animateFloatAsState(
        targetValue = targetProgress,
        animationSpec = tween(durationMillis = 450),
        label = "startup_preload_progress",
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.canvas)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 32.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Spacer(modifier = Modifier.height(24.dp))

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            SunView(
                mode = SunMode.THINKING,
                pose = { w, h ->
                    SunPose(
                        x = w / 2.0,
                        y = h / 2.0,
                        radius = minOf(w, h) * 0.42,
                        glow = 0.35 + 0.65 * animatedProgress.toDouble(),
                    )
                },
                modifier = Modifier.size(188.dp),
                accessibilityLabel = "Salk is warming up on-device AI",
            )

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Waking up Salk",
                    style = SalkType.display,
                    color = c.inkPrimary,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = state.currentStepLabel.ifBlank { "Preparing local models…" },
                    style = SalkType.subbody,
                    color = c.inkSecondary,
                    textAlign = TextAlign.Center,
                )
            }

            Column(
                modifier = Modifier.widthIn(max = 260.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LinearProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(SalkRadius.pill)),
                    color = c.accent,
                    trackColor = c.surfaceSecondary,
                )
                if (state.totalSteps > 1) {
                    Text(
                        text = "${minOf(state.completedSteps + 1, state.totalSteps)} of ${state.totalSteps} local engines",
                        style = SalkType.caption,
                        color = c.inkTertiary,
                    )
                }
            }
        }

        TextButton(onClick = onOpenChatNow) {
            Text(
                text = "Open chat now",
                style = SalkType.bodyMedium,
                color = c.inkSecondary,
            )
        }
    }
}

/**
 * Blocks touches from leaking through full-screen overlays to underlying screens without
 * intercepting drag/scroll gestures destined for scrollable children inside [content].
 */
@Composable
private fun OverlayTouchBlocker(content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(PointerEventPass.Main).changes.forEach { it.consume() }
                        }
                    }
                },
        )
        content()
    }
}
