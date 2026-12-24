package com.binarybears.salk.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import com.binarybears.salk.ui.chat.ChatScreen
import com.binarybears.salk.ui.models.ModelManagerScreen
import com.binarybears.salk.ui.onboarding.OnboardingScreen
import com.binarybears.salk.ui.settings.SettingsScreen
import com.binarybears.salk.ui.sidebar.ConversationSidebar
import com.binarybears.salk.ui.theme.MenuGlyph
import com.binarybears.salk.ui.theme.SalkHairline
import com.binarybears.salk.ui.theme.SalkIconButton
import com.binarybears.salk.ui.theme.SalkNoticeCard
import com.binarybears.salk.ui.theme.SalkSpace
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import com.binarybears.salk.ui.voice.VoiceLoopScreen
import com.binarybears.salk.viewmodel.AppViewModel
import kotlinx.coroutines.launch

@Composable
fun RootScreen(
    appViewModel: AppViewModel,
    onKeepScreenOnChanged: (Boolean) -> Unit = {},
) {
    val c = SalkTheme.colors
    val scope = rememberCoroutineScope()
    val appState by appViewModel.uiState.collectAsState()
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
                        val subtitle = when {
                            appState.isOffline && appState.diagnostics.isDiskAssistedMemory -> "Offline · Disk assist"
                            appState.isOffline -> "Offline · On this phone"
                            appState.diagnostics.isDiskAssistedMemory -> "On this phone · Disk assist"
                            else -> "On this phone"
                        }
                        Text(
                            text = subtitle,
                            style = SalkType.caption,
                            color = if (appState.isOffline) c.accent else c.inkTertiary,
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
    }
}

/** Consumes unhandled pointer events so full-screen overlays never leak taps to screens behind them. */
@Composable
private fun OverlayTouchBlocker(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        event.changes.forEach { it.consume() }
                    }
                }
            },
    ) {
        content()
    }
}
