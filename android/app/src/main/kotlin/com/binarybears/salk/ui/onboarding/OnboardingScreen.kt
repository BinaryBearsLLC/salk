package com.binarybears.salk.ui.onboarding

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AirplanemodeActive
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.binarybears.salk.core.catalog.ByteFormatting
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.domain.DeviceSpeedTier
import com.binarybears.salk.core.sun.SunMode
import com.binarybears.salk.core.sun.SunPose
import com.binarybears.salk.ui.models.DownloadProgressBar
import com.binarybears.salk.ui.models.DownloadText
import com.binarybears.salk.ui.theme.SalkCardContainer
import com.binarybears.salk.ui.theme.SalkFilledButton
import com.binarybears.salk.ui.theme.SalkHairline
import com.binarybears.salk.ui.theme.SalkNoticeCard
import com.binarybears.salk.ui.theme.SalkQuietButton
import com.binarybears.salk.ui.theme.SalkRadius
import com.binarybears.salk.ui.theme.SalkSheet
import com.binarybears.salk.ui.theme.SalkSpace
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import com.binarybears.salk.ui.theme.SunView
import com.binarybears.salk.ui.theme.WhyFreeSheet
import com.binarybears.salk.ui.theme.rememberSalkHaptics
import com.binarybears.salk.viewmodel.AppViewModel
import kotlinx.coroutines.launch

private enum class OnboardingStep {
    WELCOME,
    PHONE_CHECK,
    MOVE,
    SUNRISE,
    READY,
}

private val FIRST_QUESTIONS = listOf(
    "Explain why the sky is blue, in two sentences",
    "Give me a 15-minute dinner idea with pasta and garlic",
    "Write a calm, polite email rescheduling tomorrow's call",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingScreen(
    appViewModel: AppViewModel,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    val haptics = rememberSalkHaptics()
    val scope = rememberCoroutineScope()
    val appState by appViewModel.uiState.collectAsState()
    val modelState by appViewModel.modelManagerViewModel.uiState.collectAsState()

    val recommendedChat = appState.preferences.resolvedChatModel
    var includeVoice by remember { mutableStateOf(true) }
    var preferLongerChats by remember { mutableStateOf(false) }
    val selectedModels = remember(recommendedChat, includeVoice) {
        if (includeVoice) listOf(recommendedChat) + ModelCatalog.voicePack else listOf(recommendedChat)
    }
    val pack = modelState.progress(selectedModels)

    var step by remember {
        mutableStateOf(
            when {
                modelState.hasInstalledChatModel -> OnboardingStep.READY
                modelState.anyActiveDownload || modelState.pendingDownloadIDs.isNotEmpty() -> OnboardingStep.SUNRISE
                else -> OnboardingStep.WELCOME
            },
        )
    }
    var selectedFirstQuestion by remember { mutableStateOf<String?>(null) }
    var showWhyFree by remember { mutableStateOf(false) }
    var showContentsSheet by remember { mutableStateOf(false) }

    // Automatically run the quick local phone check when entering PHONE_CHECK and auto-apply calibrated defaults.
    LaunchedEffect(step) {
        if (step == OnboardingStep.PHONE_CHECK && appState.deviceBenchmark == null && !appState.isRunningDeviceCheck) {
            appViewModel.runDeviceCheck(applyRecommendations = true)
        }
    }

    // Advance automatically when the sunrise download completes.
    LaunchedEffect(step, pack.isComplete) {
        if (step == OnboardingStep.SUNRISE && pack.isComplete) {
            step = OnboardingStep.READY
        }
    }

    val sunMode = when (step) {
        OnboardingStep.WELCOME -> SunMode.IDLE
        OnboardingStep.PHONE_CHECK -> if (appState.isRunningDeviceCheck || appState.deviceBenchmark == null) SunMode.THINKING else SunMode.IDLE
        OnboardingStep.MOVE -> SunMode.IDLE
        OnboardingStep.SUNRISE -> if (pack.isStopped || modelState.isOffline || modelState.isWaitingForWiFi) SunMode.STILL else SunMode.THINKING
        OnboardingStep.READY -> SunMode.IDLE
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(c.canvas)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Animated Solar sky header shared across onboarding steps
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp),
        ) {
            SunView(
                mode = sunMode,
                pose = { w, h ->
                    val cx = w * 0.5
                    val horizonY = h * 0.72
                    when (step) {
                        OnboardingStep.WELCOME -> SunPose(
                            x = cx,
                            y = h * 0.50,
                            radius = minOf(w, h) * 0.28,
                            horizon = horizonY,
                            horizonOpacity = 0.0,
                            glow = 0.35,
                        )
                        OnboardingStep.PHONE_CHECK -> SunPose(
                            x = cx,
                            y = h * 0.50,
                            radius = minOf(w, h) * 0.29,
                            horizon = horizonY,
                            horizonOpacity = 0.0,
                            glow = if (appState.deviceBenchmark != null) 0.65 else 0.50,
                        )
                        OnboardingStep.MOVE -> SunPose(
                            x = cx,
                            y = horizonY + 18.0,
                            radius = minOf(w, h) * 0.28,
                            horizon = horizonY,
                            horizonOpacity = 0.9,
                            glow = 0.25,
                        )
                        OnboardingStep.SUNRISE -> {
                            val f = pack.fraction.coerceIn(0.0, 1.0)
                            val y = (horizonY + 24.0) - f * (horizonY * 0.52)
                            SunPose(
                                x = cx,
                                y = y,
                                radius = minOf(w, h) * 0.28,
                                horizon = horizonY,
                                horizonOpacity = (1.0 - f * 0.75).coerceIn(0.0, 1.0),
                                glow = 0.25 + f * 0.55,
                            )
                        }
                        OnboardingStep.READY -> SunPose(
                            x = cx,
                            y = h * 0.46,
                            radius = minOf(w, h) * 0.30,
                            horizon = horizonY,
                            horizonOpacity = 0.0,
                            glow = 0.75,
                        )
                    }
                },
                modifier = Modifier.fillMaxSize(),
                accessibilityLabel = "Salk sun",
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = SalkSpace.pageHorizontal),
        ) {
            when (step) {
                OnboardingStep.WELCOME -> {
                    Text(
                        text = "Salk",
                        style = SalkType.hero,
                        color = c.inkPrimary,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "A free, private AI that lives on your phone. No account, no cloud, and it works in Airplane Mode.",
                        style = SalkType.body,
                        color = c.inkSecondary,
                    )
                }

                OnboardingStep.PHONE_CHECK -> {
                    val result = appState.deviceBenchmark
                    if (appState.isRunningDeviceCheck || result == null) {
                        Text(
                            text = "Checking your phone",
                            style = SalkType.display,
                            color = c.inkPrimary,
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Salk is running a quick, private check to pick the smoothest model and speed setup for this phone.",
                            style = SalkType.body,
                            color = c.inkSecondary,
                        )
                    } else {
                        Text(
                            text = result.headline,
                            style = SalkType.display,
                            color = c.inkPrimary,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = result.summary,
                            style = SalkType.body,
                            color = c.inkSecondary,
                        )
                        Spacer(modifier = Modifier.height(16.dp))

                        SalkCardContainer {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    OnboardingBadge(text = result.speedTier.displayName, emphasized = true)
                                    OnboardingBadge(text = result.accelerator.displayName, emphasized = false)
                                }
                                Text(
                                    text = "Recommended setup: ${result.recommendedModelName}",
                                    style = SalkType.bodyMedium,
                                    color = c.inkPrimary,
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "HOW WOULD YOU LIKE SALK TO RUN?",
                            style = SalkType.overline,
                            color = c.inkTertiary,
                        )
                        Spacer(modifier = Modifier.height(8.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OnboardingSpeedChoicePill(
                                icon = Icons.Rounded.Bolt,
                                title = "Fast & responsive",
                                subtitle = "Recommended · Best speed",
                                selected = !preferLongerChats,
                                onClick = {
                                    haptics.tick()
                                    preferLongerChats = false
                                },
                                modifier = Modifier.weight(1f),
                            )
                            OnboardingSpeedChoicePill(
                                icon = Icons.Rounded.Storage,
                                title = "Extra-long chats",
                                subtitle = "Uses storage · slightly slower",
                                selected = preferLongerChats,
                                onClick = {
                                    haptics.tick()
                                    preferLongerChats = true
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                OnboardingStep.MOVE -> {
                    val totalSize = ByteFormatting.formatShort(selectedModels.sumOf { it.downloadSize })
                    val hasRoom = modelState.hasRoom(selectedModels)
                    val required = ByteFormatting.formatShort(modelState.requiredBytes(selectedModels))

                    Text(
                        text = "Move Salk onto your phone",
                        style = SalkType.display,
                        color = c.inkPrimary,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "To answer without the internet, Salk downloads its files once ($totalSize). After that, it never needs a signal.",
                        style = SalkType.body,
                        color = c.inkSecondary,
                    )
                    Spacer(modifier = Modifier.height(18.dp))

                    // Voice pack inclusion toggle
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(SalkRadius.card))
                            .background(c.surface)
                            .border(1.dp, c.hairline, RoundedCornerShape(SalkRadius.card))
                            .clickable { includeVoice = !includeVoice }
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Include offline voice",
                                style = SalkType.bodyMedium,
                                color = c.inkPrimary,
                            )
                            Text(
                                text = "Dictate and talk hands-free (+${ByteFormatting.formatShort(ModelCatalog.voicePack.sumOf { it.downloadSize })})",
                                style = SalkType.caption,
                                color = c.inkSecondary,
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(if (includeVoice) c.accent else c.surfaceSecondary),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (includeVoice) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = c.onAccent,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    if (!hasRoom) {
                        SalkNoticeCard(
                            title = "Not enough free storage",
                            body = "Salk needs about $required of free space to unpack safely. Free up a little space or turn off voice for now.",
                            isDanger = true,
                        )
                    } else if (modelState.isOffline) {
                        SalkNoticeCard(
                            title = "Connect once to download",
                            body = "Your phone is offline right now. Connect to Wi-Fi once to download Salk.",
                        )
                    } else if (modelState.isOnMobileData && !modelState.allowsMobileData) {
                        SalkNoticeCard(
                            title = "You're on mobile data",
                            body = "This is a $totalSize one-time download. Wi-Fi is best, or you can download over mobile data now.",
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    SalkQuietButton(
                        text = "What's inside this download?",
                        onClick = { showContentsSheet = true },
                    )
                }

                OnboardingStep.SUNRISE -> {
                    Text(
                        text = "Salk is arriving",
                        style = SalkType.display,
                        color = c.inkPrimary,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    DownloadProgressBar(
                        fraction = pack.fraction,
                        isPaused = pack.isStopped || modelState.isOffline || modelState.isWaitingForWiFi,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    val eta = DownloadText.remaining(pack.secondsRemaining)
                    val pct = (pack.fraction * 100).toInt()
                    val statusLine = when {
                        modelState.isOffline -> "Paused while offline · $pct%"
                        modelState.isWaitingForWiFi -> "Waiting for Wi-Fi · $pct%"
                        pack.isStopped -> "Paused · $pct%"
                        eta != null -> "$pct% · $eta"
                        else -> "Downloading… $pct%"
                    }
                    Text(
                        text = statusLine,
                        style = SalkType.subbody,
                        color = c.inkSecondary,
                    )
                    val err = modelState.errorMessage ?: modelState.diskWarningMessage
                    if (!err.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        SalkNoticeCard(body = err, isDanger = true)
                    }

                    Spacer(modifier = Modifier.height(22.dp))
                    Text(
                        text = "While you wait, pick a first question (optional)",
                        style = SalkType.captionMedium,
                        color = c.inkTertiary,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(SalkRadius.card))
                            .background(c.surface)
                            .border(1.dp, c.hairline, RoundedCornerShape(SalkRadius.card)),
                    ) {
                        FIRST_QUESTIONS.forEachIndexed { idx, q ->
                            val isSelected = selectedFirstQuestion == q
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectedFirstQuestion = if (isSelected) null else q
                                    }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = q,
                                    style = SalkType.subbody,
                                    color = if (isSelected) c.accent else c.inkPrimary,
                                    modifier = Modifier.weight(1f),
                                )
                                if (isSelected) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = c.accent,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                            if (idx < FIRST_QUESTIONS.lastIndex) SalkHairline()
                        }
                    }
                }

                OnboardingStep.READY -> {
                    Text(
                        text = "Salk lives here now",
                        style = SalkType.display,
                        color = c.inkPrimary,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Try turning on Airplane Mode from Android Quick Settings. Salk will keep right on working.",
                        style = SalkType.body,
                        color = c.inkSecondary,
                    )
                    Spacer(modifier = Modifier.height(18.dp))

                    // Live Airplane Mode proof card
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(SalkRadius.card))
                            .background(c.surface)
                            .border(
                                1.dp,
                                if (appState.isOffline) c.accent.copy(alpha = 0.6f) else c.hairline,
                                RoundedCornerShape(SalkRadius.card),
                            )
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(if (appState.isOffline) c.accent else c.surfaceSecondary),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (appState.isOffline) Icons.Rounded.AirplanemodeActive else Icons.Rounded.Wifi,
                                contentDescription = null,
                                tint = if (appState.isOffline) c.onAccent else c.inkPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column {
                            Text(
                                text = if (appState.isOffline) "Internet is off — Salk is ready" else "Internet is currently on",
                                style = SalkType.bodyMedium,
                                color = c.inkPrimary,
                            )
                            Text(
                                text = if (appState.isOffline) {
                                    "100% offline verified on this phone."
                                } else {
                                    "Swipe down from the top and try Airplane Mode anytime."
                                },
                                style = SalkType.caption,
                                color = c.inkSecondary,
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
        }

        // Bottom CTA area
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = SalkSpace.pageHorizontal, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (step) {
                OnboardingStep.WELCOME -> {
                    SalkFilledButton(
                        text = "Begin",
                        onClick = {
                            haptics.tap()
                            step = OnboardingStep.PHONE_CHECK
                        },
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    SalkQuietButton(
                        text = "Why is it free?",
                        onClick = {
                            haptics.tap()
                            showWhyFree = true
                        },
                    )
                }

                OnboardingStep.PHONE_CHECK -> {
                    val result = appState.deviceBenchmark
                    SalkFilledButton(
                        text = if (result == null) "Checking…" else "Continue",
                        enabled = result != null && !appState.isRunningDeviceCheck,
                        onClick = {
                            val checked = result ?: return@SalkFilledButton
                            haptics.confirm()
                            appViewModel.applyDeviceRecommendations(
                                result = checked,
                                preferLongerChats = preferLongerChats,
                            )
                            includeVoice = checked.speedTier != DeviceSpeedTier.LIGHT
                            step = OnboardingStep.MOVE
                        },
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    SalkQuietButton(
                        text = "Skip for now",
                        onClick = {
                            haptics.tap()
                            appViewModel.completeOnboarding()
                        },
                    )
                }

                OnboardingStep.MOVE -> {
                    val hasRoom = modelState.hasRoom(selectedModels)
                    val needMobile = modelState.isOnMobileData && !modelState.allowsMobileData
                    val totalSize = ByteFormatting.formatShort(selectedModels.sumOf { it.downloadSize })
                    SalkFilledButton(
                        text = if (needMobile) "Download on mobile data ($totalSize)" else "Download Salk ($totalSize)",
                        enabled = !modelState.isOffline && hasRoom,
                        onClick = {
                            step = OnboardingStep.SUNRISE
                            scope.launch {
                                appViewModel.modelManagerViewModel.requestDownloads(
                                    selectedModels,
                                    allowMobileData = needMobile,
                                )
                            }
                        },
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    SalkQuietButton(
                        text = "Skip for now",
                        onClick = { appViewModel.completeOnboarding() },
                    )
                }

                OnboardingStep.SUNRISE -> {
                    if (modelState.isWaitingForWiFi) {
                        SalkFilledButton(
                            text = "Download on mobile data",
                            onClick = {
                                scope.launch {
                                    appViewModel.modelManagerViewModel.requestDownloads(
                                        selectedModels,
                                        allowMobileData = true,
                                    )
                                }
                            },
                        )
                    } else if (pack.isStopped && !modelState.isOffline) {
                        SalkFilledButton(
                            text = "Resume download",
                            onClick = {
                                scope.launch {
                                    appViewModel.modelManagerViewModel.requestDownloads(
                                        selectedModels,
                                        allowMobileData = modelState.allowsMobileData,
                                    )
                                }
                            },
                        )
                    } else if (modelState.hasInstalledChatModel) {
                        SalkFilledButton(
                            text = "Start chatting now",
                            onClick = { step = OnboardingStep.READY },
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    SalkQuietButton(
                        text = "Keep downloading in background",
                        onClick = { appViewModel.completeOnboarding() },
                    )
                }

                OnboardingStep.READY -> {
                    SalkFilledButton(
                        text = if (selectedFirstQuestion != null) "Ask your first question" else "Open Salk",
                        onClick = { appViewModel.completeOnboarding(selectedFirstQuestion) },
                    )
                    if (selectedFirstQuestion != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        SalkQuietButton(
                            text = "Start with an empty chat",
                            onClick = { appViewModel.completeOnboarding(null) },
                        )
                    }
                }
            }
        }
    }

    if (showWhyFree) {
        WhyFreeSheet(onDismiss = { showWhyFree = false })
    }

    if (showContentsSheet) {
        DownloadContentsSheet(
            models = selectedModels,
            onDismiss = { showContentsSheet = false },
        )
    }
}

@Composable
private fun OnboardingBadge(
    text: String,
    emphasized: Boolean,
) {
    val c = SalkTheme.colors
    val bg: Color = if (emphasized) c.accent.copy(alpha = 0.14f) else c.surfaceSecondary
    val fg: Color = if (emphasized) c.accent else c.inkSecondary
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            style = SalkType.caption.copy(fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Medium),
            color = fg,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun OnboardingSpeedChoicePill(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(SalkRadius.card))
            .background(if (selected) c.accent.copy(alpha = 0.08f) else c.surface)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) c.accent else c.hairline,
                shape = RoundedCornerShape(SalkRadius.card),
            )
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) c.accent else c.inkSecondary,
                modifier = Modifier.size(18.dp),
            )
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(if (selected) c.accent else Color.Transparent)
                    .border(1.5.dp, if (selected) c.accent else c.hairline, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "Selected",
                        tint = c.onAccent,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
        Text(
            text = title,
            style = SalkType.subbody.copy(fontWeight = FontWeight.SemiBold),
            color = c.inkPrimary,
        )
        Text(
            text = subtitle,
            style = SalkType.caption,
            color = c.inkSecondary,
        )
    }
}

@Composable
private fun DownloadContentsSheet(
    models: List<ModelDescriptor>,
    onDismiss: () -> Unit,
) {
    val c = SalkTheme.colors
    SalkSheet(
        onDismissRequest = onDismiss,
        title = "What Salk downloads",
    ) {
        Text(
            text = "Every file is verified on your phone with a SHA-256 checksum and stored only on this device.",
            style = SalkType.subbody,
            color = c.inkSecondary,
        )
        Spacer(modifier = Modifier.height(14.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(SalkRadius.card))
                .background(c.surface)
                .border(1.dp, c.hairline, RoundedCornerShape(SalkRadius.card)),
        ) {
            models.forEachIndexed { idx, model ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = model.friendlyName,
                            style = SalkType.bodyMedium,
                            color = c.inkPrimary,
                        )
                        Text(
                            text = "${model.displayName} · ${model.category.displayName}",
                            style = SalkType.caption,
                            color = c.inkSecondary,
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = model.shortSize,
                        style = SalkType.captionMedium,
                        color = c.inkSecondary,
                    )
                }
                if (idx < models.lastIndex) SalkHairline()
            }
        }
        Spacer(modifier = Modifier.height(18.dp))
        SalkFilledButton(text = "Done", onClick = onDismiss)
    }
}
