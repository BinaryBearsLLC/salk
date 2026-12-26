package com.binarybears.salk.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.binarybears.salk.core.catalog.ByteFormatting
import com.binarybears.salk.core.domain.DeviceBenchmarkResult
import com.binarybears.salk.core.domain.HardwareBackendMode
import com.binarybears.salk.core.domain.SupertonicVoice
import com.binarybears.salk.core.domain.VoicePacePreset
import com.binarybears.salk.core.domain.VoicePauseTolerance
import com.binarybears.salk.core.domain.WebSearchPermissionMode
import com.binarybears.salk.core.eval.SALK_EVAL_SUITE_VERSION
import com.binarybears.salk.core.eval.SalkEvalSuite
import com.binarybears.salk.core.memory.ContextWindowPreset
import com.binarybears.salk.core.memory.KVCacheCompressionMode
import com.binarybears.salk.core.sun.SunMode
import com.binarybears.salk.runtime.EvalRunUiState
import com.binarybears.salk.runtime.SalkEvalController
import com.binarybears.salk.ui.theme.SalkButtonStyle
import com.binarybears.salk.ui.theme.SalkCardContainer
import com.binarybears.salk.ui.theme.SalkFilledButton
import com.binarybears.salk.ui.theme.SalkHairline
import com.binarybears.salk.ui.theme.SalkIconButton
import com.binarybears.salk.ui.theme.SalkInlineButton
import com.binarybears.salk.ui.theme.SalkNoticeCard
import com.binarybears.salk.ui.theme.SalkQuietButton
import com.binarybears.salk.ui.theme.SalkRadius
import com.binarybears.salk.ui.theme.SalkSectionHeader
import com.binarybears.salk.ui.theme.SalkSheet
import com.binarybears.salk.ui.theme.SalkSpace
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import com.binarybears.salk.ui.theme.SunView
import com.binarybears.salk.ui.theme.WhyFreeSheet
import com.binarybears.salk.ui.theme.rememberSalkHaptics
import com.binarybears.salk.viewmodel.AppViewModel
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

private enum class SettingsDestination {
    HOME,
    AI_AND_SPEED,
    VOICE_AND_SPEECH,
    MEMORY_AND_MANUALS,
    PRIVACY_AND_CONNECTIONS,
    ADVANCED,
    INSPECT_MEMORY,
    KNOWLEDGE_PACKS,
    DIAGNOSTICS,
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    appViewModel: AppViewModel,
    onClose: () -> Unit,
    onOpenModels: () -> Unit,
    onRequestNotificationPermission: () -> Unit = {},
    modifier: Modifier = Modifier,
    evalController: SalkEvalController? = null,
) {
    val c = SalkTheme.colors
    val context = LocalContext.current
    val resolvedEvalController = remember(context, evalController) {
        evalController ?: SalkEvalController.fromContextOrNull(context)
    }
    val evalState by resolvedEvalController?.uiState?.collectAsState()
        ?: remember { mutableStateOf<EvalRunUiState>(EvalRunUiState.Idle) }
    val haptics = rememberSalkHaptics()
    val scope = rememberCoroutineScope()
    val appState by appViewModel.uiState.collectAsState()
    val modelState by appViewModel.modelManagerViewModel.uiState.collectAsState()
    val prefs = appState.preferences

    var destination by remember { mutableStateOf(SettingsDestination.HOME) }
    var showSimpleSpeedPicker by remember { mutableStateOf(false) }
    var showEnginePicker by remember { mutableStateOf(false) }
    var showVoicePicker by remember { mutableStateOf(false) }
    var showVoicePacePicker by remember { mutableStateOf(false) }
    var showVoicePausePicker by remember { mutableStateOf(false) }
    var showWebSearchPicker by remember { mutableStateOf(false) }
    var showPreloadPicker by remember { mutableStateOf(false) }
    var showContextPicker by remember { mutableStateOf(false) }
    var showKVPicker by remember { mutableStateOf(false) }
    var showEvalSheet by remember { mutableStateOf(false) }
    var showCustomModelWarning by remember { mutableStateOf(false) }
    var showCustomModelSheet by remember { mutableStateOf(false) }
    var showWhyFree by remember { mutableStateOf(false) }
    var confirmDeleteChats by remember { mutableStateOf(false) }
    var recommendationsApplied by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        appViewModel.refreshKnowledgePacks()
    }

    fun navigateBack() {
        haptics.tap()
        destination = when (destination) {
            SettingsDestination.HOME -> {
                onClose()
                SettingsDestination.HOME
            }
            SettingsDestination.INSPECT_MEMORY,
            SettingsDestination.KNOWLEDGE_PACKS,
            -> SettingsDestination.MEMORY_AND_MANUALS
            SettingsDestination.DIAGNOSTICS -> SettingsDestination.ADVANCED
            SettingsDestination.AI_AND_SPEED,
            SettingsDestination.VOICE_AND_SPEECH,
            SettingsDestination.MEMORY_AND_MANUALS,
            SettingsDestination.PRIVACY_AND_CONNECTIONS,
            SettingsDestination.ADVANCED,
            -> SettingsDestination.HOME
        }
    }

    BackHandler(enabled = destination != SettingsDestination.HOME) {
        navigateBack()
    }

    if (destination == SettingsDestination.DIAGNOSTICS) {
        DiagnosticsScreen(
            appViewModel = appViewModel,
            onBack = { navigateBack() },
            modifier = modifier,
        )
        return
    }

    if (destination == SettingsDestination.INSPECT_MEMORY) {
        MemoryInspectorScreen(
            appViewModel = appViewModel,
            onBack = { navigateBack() },
            modifier = modifier,
        )
        return
    }

    if (destination == SettingsDestination.KNOWLEDGE_PACKS) {
        KnowledgePacksScreen(
            appViewModel = appViewModel,
            onBack = { navigateBack() },
            modifier = modifier,
        )
        return
    }

    val sectionCount = appState.memorySections.size
    val itemCount = appState.memorySections.sumOf { it.items.size }
    val memorySummary = if (itemCount == 0) {
        "Nothing remembered yet"
    } else {
        "$sectionCount ${if (sectionCount == 1) "section" else "sections"} · $itemCount ${if (itemCount == 1) "memory" else "memories"}"
    }

    val activePacks = appState.knowledgePacks.filter { it.enabled }
    val activePassages = activePacks.sumOf { it.chunkCount }
    val knowledgeSummary = when {
        appState.knowledgePacks.isEmpty() -> "Add PDF or text guides offline"
        activePacks.isEmpty() -> "${appState.knowledgePacks.size} saved · None active"
        else -> "${activePacks.size} active · $activePassages ${if (activePassages == 1) "passage" else "passages"}"
    }

    val speedModeSummary = when {
        !prefs.contextWindowAuto -> "Custom (${prefs.contextWindow.displayName})"
        prefs.diskAssistedContext -> "Extra-long chats"
        else -> "Fast & responsive"
    }

    val engineSummary = when (prefs.hardwareBackendMode) {
        HardwareBackendMode.AUTO -> when {
            appState.isNpuHardwareAvailable && prefs.diskAssistedContext ->
                "Automatic · Graphics (GPU) for extra-long chats"
            appState.isNpuHardwareAvailable ->
                "Automatic · AI Chip (NPU)"
            else ->
                "Automatic"
        }
        HardwareBackendMode.NPU ->
            if (appState.isNpuHardwareAvailable) HardwareBackendMode.NPU.displayName else "Automatic"
        HardwareBackendMode.GPU -> HardwareBackendMode.GPU.displayName
        HardwareBackendMode.CPU -> HardwareBackendMode.CPU.displayName
    }

    val activeChatModel = appViewModel.resolvedChatModel(prefs)
    val aiHomeSubtitle = if (prefs.hardwareBackendMode == HardwareBackendMode.AUTO) {
        "${activeChatModel.friendlyName} · $speedModeSummary"
    } else {
        "${activeChatModel.friendlyName} · ${prefs.hardwareBackendMode.shortLabel} · $speedModeSummary"
    }

    val internetShortLabel = when (prefs.webSearchMode) {
        WebSearchPermissionMode.ASK -> "Ask"
        WebSearchPermissionMode.ALWAYS_ALLOW -> "Allowed"
        WebSearchPermissionMode.OFF -> "Off"
    }

    val guideCountLabel = when (val total = appState.knowledgePacks.size) {
        0 -> "No guides"
        1 -> "1 guide"
        else -> "$total guides"
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(c.canvas)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        when (destination) {
            SettingsDestination.HOME -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = SalkSpace.pageHorizontal, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(text = "Settings", style = SalkType.title, color = c.inkPrimary)
                    SalkIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "Close settings",
                        onClick = {
                            haptics.tap()
                            onClose()
                        },
                    )
                }
            }
            SettingsDestination.AI_AND_SPEED -> SettingsSubHeader("AI & Speed", onBack = { navigateBack() })
            SettingsDestination.VOICE_AND_SPEECH -> SettingsSubHeader("Voice & Speech", onBack = { navigateBack() })
            SettingsDestination.MEMORY_AND_MANUALS -> SettingsSubHeader("Memory & Manuals", onBack = { navigateBack() })
            SettingsDestination.PRIVACY_AND_CONNECTIONS -> SettingsSubHeader("Privacy & Connections", onBack = { navigateBack() })
            SettingsDestination.ADVANCED -> SettingsSubHeader("Advanced", onBack = { navigateBack() })
            else -> Unit
        }
        SalkHairline()

        key(destination) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = SalkSpace.pageHorizontal, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                when (destination) {
                    SettingsDestination.HOME -> {
                        Column {
                            SalkSectionHeader(title = "Salk")
                            SalkCardContainer {
                                IconNavigationSettingRow(
                                    icon = Icons.Rounded.AutoAwesome,
                                    title = "AI & Speed",
                                    subtitle = aiHomeSubtitle,
                                    onClick = {
                                        haptics.tap()
                                        destination = SettingsDestination.AI_AND_SPEED
                                    },
                                )
                                SalkHairline()
                                IconNavigationSettingRow(
                                    icon = Icons.Rounded.RecordVoiceOver,
                                    title = "Voice & Speech",
                                    subtitle = "${prefs.selectedVoice.firstName} · ${prefs.voicePace.displayName}",
                                    onClick = {
                                        haptics.tap()
                                        destination = SettingsDestination.VOICE_AND_SPEECH
                                    },
                                )
                                SalkHairline()
                                IconNavigationSettingRow(
                                    icon = Icons.AutoMirrored.Rounded.MenuBook,
                                    title = "Memory & Manuals",
                                    subtitle = "${if (prefs.enableUserMemory) "Personal memory" else "Memory off"} · $guideCountLabel",
                                    onClick = {
                                        haptics.tap()
                                        destination = SettingsDestination.MEMORY_AND_MANUALS
                                    },
                                )
                                SalkHairline()
                                IconNavigationSettingRow(
                                    icon = Icons.Rounded.Shield,
                                    title = "Privacy & Connections",
                                    subtitle = "Offline first · Internet: $internetShortLabel",
                                    onClick = {
                                        haptics.tap()
                                        destination = SettingsDestination.PRIVACY_AND_CONNECTIONS
                                    },
                                )
                            }
                        }

                        Column {
                            SalkSectionHeader(title = "Guide & System")
                            SalkCardContainer {
                                IconNavigationSettingRow(
                                    icon = Icons.Rounded.Explore,
                                    title = "App tour",
                                    subtitle = "Replay the interactive guide",
                                    onClick = {
                                        haptics.tap()
                                        appViewModel.showFeatureTour()
                                    },
                                )
                                SalkHairline()
                                IconNavigationSettingRow(
                                    icon = Icons.Rounded.Tune,
                                    title = "Advanced",
                                    subtitle = "Speed stats, context size & diagnostics",
                                    onClick = {
                                        haptics.tap()
                                        destination = SettingsDestination.ADVANCED
                                    },
                                )
                            }
                        }

                        SalkFilledButton(
                            text = "Delete all chats",
                            style = SalkButtonStyle.OUTLINE,
                            onClick = {
                                haptics.warning()
                                confirmDeleteChats = true
                            },
                        )
                    }

                    SettingsDestination.AI_AND_SPEED -> {
                        SalkCardContainer {
                            NavigationSettingRow(
                                title = "Models",
                                subtitle = "${activeChatModel.friendlyName} · ${ByteFormatting.formatShort(modelState.storageSummary.modelsBytes)} on phone",
                                onClick = {
                                    haptics.tap()
                                    onOpenModels()
                                },
                            )
                            SalkHairline()
                            NavigationSettingRow(
                                title = "Chat speed & length",
                                subtitle = speedModeSummary,
                                onClick = {
                                    haptics.tap()
                                    showSimpleSpeedPicker = true
                                },
                            )
                            SalkHairline()
                            NavigationSettingRow(
                                title = "Processing engine",
                                subtitle = engineSummary,
                                onClick = {
                                    haptics.tap()
                                    showEnginePicker = true
                                },
                            )
                            SalkHairline()
                            val preloadSummary = buildList {
                                if (prefs.preloadTTSOnLaunch) add("Speaking voice")
                                if (prefs.preloadSTTOnLaunch) add("Voice listening")
                                if (prefs.preloadLLMOnLaunch) add("Main AI brain")
                            }.ifEmpty { listOf("Off") }.joinToString(", ")
                            NavigationSettingRow(
                                title = "Ready on launch",
                                subtitle = preloadSummary,
                                onClick = {
                                    haptics.tap()
                                    showPreloadPicker = true
                                },
                            )
                        }

                        if (appState.isNpuHardwareAvailable &&
                            prefs.hardwareBackendMode == HardwareBackendMode.NPU &&
                            prefs.diskAssistedContext
                        ) {
                            SalkNoticeCard(
                                title = "AI Chip stays in fast memory",
                                body = "AI Chip (NPU) does not use SSD disk swap. Switch Processing engine to Automatic or Graphics (GPU) for full Extended (SSD) memory.",
                                actions = {
                                    SalkInlineButton(
                                        text = "Switch to Automatic",
                                        emphasized = true,
                                        onClick = {
                                            haptics.tick()
                                            appViewModel.setHardwareBackendMode(HardwareBackendMode.AUTO)
                                        },
                                    )
                                },
                            )
                        }

                        Column {
                            SalkSectionHeader(title = "Phone check")
                            PhoneCheckCard(
                                result = appState.deviceBenchmark,
                                isRunning = appState.isRunningDeviceCheck,
                                recommendationsApplied = recommendationsApplied,
                                onRunCheck = {
                                    haptics.tap()
                                    recommendationsApplied = false
                                    scope.launch { appViewModel.runDeviceCheck(applyRecommendations = false) }
                                },
                                onApplyRecommendations = { result ->
                                    haptics.confirm()
                                    appViewModel.applyDeviceRecommendations(
                                        result = result,
                                        preferLongerChats = prefs.diskAssistedContext,
                                    )
                                    recommendationsApplied = true
                                },
                            )
                        }
                    }

                    SettingsDestination.VOICE_AND_SPEECH -> {
                        SalkCardContainer {
                            NavigationSettingRow(
                                title = "Salk's voice",
                                subtitle = "${prefs.selectedVoice.firstName} · ${prefs.selectedVoice.toneDescription}",
                                onClick = {
                                    haptics.tap()
                                    showVoicePicker = true
                                },
                            )
                            SalkHairline()
                            NavigationSettingRow(
                                title = "Speaking speed",
                                subtitle = "${prefs.voicePace.displayName} (${String.format(Locale.US, "%.2fx", prefs.voicePace.speedMultiplier)})",
                                onClick = {
                                    haptics.tap()
                                    showVoicePacePicker = true
                                },
                            )
                            SalkHairline()
                            NavigationSettingRow(
                                title = "Listening pause",
                                subtitle = "${prefs.voicePauseTolerance.displayName} · Wait before replying in voice chat",
                                onClick = {
                                    haptics.tap()
                                    showVoicePausePicker = true
                                },
                            )
                            SalkHairline()
                            ToggleSettingRow(
                                title = "Save memory after talking",
                                subtitle = "Free up phone memory automatically after each voice chat",
                                checked = prefs.lowMemoryVoiceMode,
                                onCheckedChange = { checked ->
                                    appViewModel.updatePreferences { it.copy(lowMemoryVoiceMode = checked) }
                                },
                            )
                        }
                    }

                    SettingsDestination.MEMORY_AND_MANUALS -> {
                        SalkCardContainer {
                            ToggleSettingRow(
                                title = "Personal memory",
                                subtitle = "Remember lasting details about you across chats on this phone",
                                checked = prefs.enableUserMemory,
                                onCheckedChange = { checked ->
                                    appViewModel.updatePreferences { it.copy(enableUserMemory = checked) }
                                },
                            )
                            SalkHairline()
                            NavigationSettingRow(
                                title = "What Salk remembers",
                                subtitle = memorySummary,
                                onClick = {
                                    haptics.tap()
                                    destination = SettingsDestination.INSPECT_MEMORY
                                },
                            )
                            SalkHairline()
                            NavigationSettingRow(
                                title = "My manuals & guides",
                                subtitle = knowledgeSummary,
                                onClick = {
                                    haptics.tap()
                                    destination = SettingsDestination.KNOWLEDGE_PACKS
                                },
                            )
                            SalkHairline()
                            ToggleSettingRow(
                                title = "Sum up long chats automatically",
                                subtitle = "Keeps older chats nimble without losing what matters",
                                checked = prefs.autoTrimContext,
                                onCheckedChange = { checked ->
                                    appViewModel.updatePreferences { it.copy(autoTrimContext = checked) }
                                },
                            )
                        }
                    }

                    SettingsDestination.PRIVACY_AND_CONNECTIONS -> {
                        SalkCardContainer {
                            NavigationSettingRow(
                                title = "Internet lookup",
                                subtitle = prefs.webSearchMode.displayName,
                                onClick = {
                                    haptics.tap()
                                    showWebSearchPicker = true
                                },
                            )
                            SalkHairline()
                            ToggleSettingRow(
                                title = "Finish replies in background",
                                subtitle = "Keep answering when you switch apps and notify locally when ready",
                                checked = prefs.backgroundRepliesEnabled,
                                onCheckedChange = { checked ->
                                    appViewModel.updatePreferences { it.copy(backgroundRepliesEnabled = checked) }
                                    if (checked) onRequestNotificationPermission()
                                },
                            )
                            SalkHairline()
                            NavigationSettingRow(
                                title = "Why is Salk free?",
                                subtitle = "No servers, no subscriptions, no tracking",
                                onClick = {
                                    haptics.tap()
                                    showWhyFree = true
                                },
                            )
                        }
                    }

                    SettingsDestination.ADVANCED -> {
                        SalkCardContainer {
                            NavigationSettingRow(
                                title = "Diagnostics",
                                subtitle = "Runtime health, RAM, GPU/NPU/CPU backend, privacy audit",
                                onClick = {
                                    haptics.tap()
                                    destination = SettingsDestination.DIAGNOSTICS
                                },
                            )
                            SalkHairline()
                            val evalRowSubtitle = when (val st = evalState) {
                                is EvalRunUiState.Idle ->
                                    "Salk Eval Suite v$SALK_EVAL_SUITE_VERSION · ${SalkEvalSuite.defaultCases.size} automated tests"
                                is EvalRunUiState.Running ->
                                    "Running ${st.currentIndex}/${st.totalCases} · ${st.currentCategory.displayName}"
                                is EvalRunUiState.Completed ->
                                    "Last score: ${String.format(Locale.US, "%.1f%%", st.report.overallScorePercent)} (${st.report.passedCases}/${st.report.totalCases})"
                                is EvalRunUiState.Failed ->
                                    "Last run stopped · Tap to view or retry"
                            }
                            NavigationSettingRow(
                                title = "Quality benchmark (Eval Suite)",
                                subtitle = evalRowSubtitle,
                                onClick = {
                                    haptics.tap()
                                    showEvalSheet = true
                                },
                            )
                            SalkHairline()
                            val customModelSubtitle = when (val count = appState.customModels.size) {
                                0 -> "Import or download a third-party GGUF model"
                                1 -> "1 custom GGUF model installed"
                                else -> "$count custom GGUF models installed"
                            }
                            NavigationSettingRow(
                                title = "Custom model (Experimental)",
                                subtitle = customModelSubtitle,
                                onClick = {
                                    haptics.tap()
                                    showCustomModelWarning = true
                                },
                            )
                            SalkHairline()
                            ToggleSettingRow(
                                title = "Show answer speed (tok/s)",
                                subtitle = "Display tokens per second under replies",
                                checked = prefs.showsSpeed,
                                onCheckedChange = { checked ->
                                    appViewModel.updatePreferences { it.copy(showsSpeed = checked) }
                                },
                            )
                            SalkHairline()
                            val effectivePreset = appViewModel.resolvedContextWindowPreset(prefs, appState.diagnostics)
                            val contextSubtitle = when {
                                prefs.contextWindowAuto && !prefs.diskAssistedContext ->
                                    "Auto Fast · ${effectivePreset.displayName} (RAM · max speed)"
                                prefs.contextWindowAuto && prefs.diskAssistedContext ->
                                    "Auto Extended · ${effectivePreset.displayName} (SSD · slower tok/s)"
                                prefs.diskAssistedContext ->
                                    "${prefs.contextWindow.displayName} · Manual (SSD · slower)"
                                else ->
                                    "${prefs.contextWindow.displayName} · Manual (RAM)"
                            }
                            NavigationSettingRow(
                                title = "Context window",
                                subtitle = contextSubtitle,
                                onClick = {
                                    haptics.tap()
                                    showContextPicker = true
                                },
                            )
                            SalkHairline()
                            val freeDiskLabel = appState.diagnostics.memoryProfile.formattedFreeDisk
                            ToggleSettingRow(
                                title = "Disk-assisted context (SSD)",
                                subtitle = "Uses mmap & flash storage ($freeDiskLabel free) to unlock 16K–64K contexts. Trades some tok/s speed for longer chats.",
                                checked = prefs.diskAssistedContext,
                                onCheckedChange = { checked ->
                                    appViewModel.updatePreferences { it.copy(diskAssistedContext = checked) }
                                },
                            )
                            SalkHairline()
                            NavigationSettingRow(
                                title = "KV cache compression",
                                subtitle = prefs.kvCacheMode.displayName,
                                onClick = {
                                    haptics.tap()
                                    showKVPicker = true
                                },
                            )
                            SalkHairline()
                            val budgetBadge = if (prefs.hasUserCustomizedBudgets) "Custom" else "Auto-tuned by Phone Check"
                            StepperSettingRow(
                                title = "Max answer length",
                                valueText = "${prefs.maxResponseTokens} tokens",
                                badgeText = budgetBadge,
                                badgeEmphasized = !prefs.hasUserCustomizedBudgets,
                                canDecrement = prefs.maxResponseTokens > 512,
                                canIncrement = prefs.maxResponseTokens < 4096,
                                onDecrement = {
                                    appViewModel.setCustomMaxResponseTokens(maxOf(512, prefs.maxResponseTokens - 256))
                                },
                                onIncrement = {
                                    appViewModel.setCustomMaxResponseTokens(minOf(4096, prefs.maxResponseTokens + 256))
                                },
                            )
                            SalkHairline()
                            StepperSettingRow(
                                title = "Reasoning budget",
                                valueText = "${prefs.reasoningBudget} tokens",
                                badgeText = budgetBadge,
                                badgeEmphasized = !prefs.hasUserCustomizedBudgets,
                                canDecrement = prefs.reasoningBudget > 256,
                                canIncrement = prefs.reasoningBudget < 4096,
                                onDecrement = {
                                    appViewModel.setCustomReasoningBudget(maxOf(256, prefs.reasoningBudget - 256))
                                },
                                onIncrement = {
                                    appViewModel.setCustomReasoningBudget(minOf(4096, prefs.reasoningBudget + 256))
                                },
                            )
                            if (prefs.hasUserCustomizedBudgets) {
                                SalkHairline()
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    SalkQuietButton(
                                        text = "Reset to Phone Check defaults",
                                        color = c.accent,
                                        onClick = {
                                            haptics.confirm()
                                            appViewModel.resetBudgetsToPhoneCheckDefaults()
                                        },
                                    )
                                }
                            }
                            SalkHairline()
                            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(text = "Creativity (temperature)", style = SalkType.body, color = c.inkPrimary)
                                    Text(
                                        text = String.format(Locale.US, "%.2f", prefs.temperature),
                                        style = SalkType.subbody.copy(fontWeight = FontWeight.Medium),
                                        color = c.inkSecondary,
                                    )
                                }
                                Slider(
                                    value = prefs.temperature.toFloat(),
                                    onValueChange = { v ->
                                        val stepped = ((v * 20f).roundToInt() / 20.0).coerceIn(0.0, 1.2)
                                        appViewModel.updatePreferences { it.copy(temperature = stepped) }
                                    },
                                    valueRange = 0.0f..1.2f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = c.accent,
                                        activeTrackColor = c.accent,
                                        inactiveTrackColor = c.surfaceSecondary,
                                    ),
                                )
                            }
                            SalkHairline()
                            NavigationSettingRow(
                                title = if (modelState.isClearingCaches) "Clearing temporary files…" else "Clear temporary files",
                                subtitle = "${ByteFormatting.formatBytes(modelState.storageSummary.kvCacheBytes)} of conversation cache",
                                onClick = {
                                    if (!modelState.isClearingCaches) {
                                        haptics.tap()
                                        scope.launch { appViewModel.modelManagerViewModel.clearCaches() }
                                    }
                                },
                            )
                        }
                    }

                    else -> Unit
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (showSimpleSpeedPicker) {
        val autoFastPreset = appViewModel.resolvedContextWindowPreset(
            prefs.copy(contextWindowAuto = true, diskAssistedContext = false),
            appState.diagnostics,
        )
        val autoExtendedPreset = appViewModel.resolvedContextWindowPreset(
            prefs.copy(contextWindowAuto = true, diskAssistedContext = true),
            appState.diagnostics,
        )
        SalkSheet(onDismissRequest = { showSimpleSpeedPicker = false }, title = "Chat speed & length") {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            haptics.tick()
                            appViewModel.updatePreferences {
                                it.copy(
                                    contextWindowAuto = true,
                                    diskAssistedContext = false,
                                    contextWindow = autoFastPreset,
                                )
                            }
                            showSimpleSpeedPicker = false
                        }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Fast & responsive",
                                style = SalkType.bodyMedium,
                                color = c.inkPrimary,
                                maxLines = 1,
                                softWrap = false,
                            )
                            SettingsBadge(text = "Recommended", emphasized = true)
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Best everyday speed. Keeps replies quick and fluid automatically.",
                            style = SalkType.caption,
                            color = c.inkSecondary,
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    if (prefs.contextWindowAuto && !prefs.diskAssistedContext) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "Selected",
                            tint = c.accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                SalkHairline()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            haptics.tick()
                            appViewModel.updatePreferences {
                                it.copy(
                                    contextWindowAuto = true,
                                    diskAssistedContext = true,
                                    contextWindow = autoExtendedPreset,
                                )
                            }
                            showSimpleSpeedPicker = false
                        }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Extra-long chats",
                            style = SalkType.bodyMedium,
                            color = c.inkPrimary,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Uses phone storage for much longer conversations. Slightly slower replies.",
                            style = SalkType.caption,
                            color = c.inkSecondary,
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    if (prefs.contextWindowAuto && prefs.diskAssistedContext) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "Selected",
                            tint = c.accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                SalkHairline()
                Spacer(modifier = Modifier.height(6.dp))
                SalkQuietButton(
                    text = "Need exact token limits? See Advanced",
                    color = c.accent,
                    onClick = {
                        haptics.tap()
                        showSimpleSpeedPicker = false
                        destination = SettingsDestination.ADVANCED
                    },
                )
            }
        }
    }

    if (showEnginePicker) {
        val visibleModes = buildList {
            add(HardwareBackendMode.AUTO)
            if (appState.isNpuHardwareAvailable) add(HardwareBackendMode.NPU)
            add(HardwareBackendMode.GPU)
            add(HardwareBackendMode.CPU)
        }
        SalkSheet(onDismissRequest = { showEnginePicker = false }, title = "Processing engine") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                visibleModes.forEachIndexed { idx, mode ->
                    val selected = prefs.hardwareBackendMode == mode
                    val icon = when (mode) {
                        HardwareBackendMode.AUTO -> Icons.Rounded.AutoAwesome
                        HardwareBackendMode.NPU -> Icons.Rounded.Memory
                        HardwareBackendMode.GPU -> Icons.Rounded.Speed
                        HardwareBackendMode.CPU -> Icons.Rounded.Tune
                    }
                    val subtitle = when (mode) {
                        HardwareBackendMode.AUTO -> if (appState.isNpuHardwareAvailable) {
                            "Fastest AI Chip for normal chats; automatically switches to GPU when you enable Extended (SSD) memory."
                        } else {
                            "Uses the fastest processor available on your phone."
                        }
                        HardwareBackendMode.NPU ->
                            "Fastest speed in RAM (does not use SSD disk swap)."
                        HardwareBackendMode.GPU ->
                            "Balanced speed with full Extended (SSD) memory support."
                        HardwareBackendMode.CPU ->
                            "Maximum compatibility; slower but uses less graphics memory."
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                haptics.tick()
                                appViewModel.setHardwareBackendMode(mode)
                                showEnginePicker = false
                            }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(if (selected) c.accent.copy(alpha = 0.14f) else c.surfaceSecondary),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = if (selected) c.accent else c.inkPrimary,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = mode.displayName,
                                    style = SalkType.bodyMedium,
                                    color = c.inkPrimary,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                if (mode == HardwareBackendMode.AUTO) {
                                    SettingsBadge(text = "Recommended", emphasized = true)
                                }
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = subtitle,
                                style = SalkType.caption,
                                color = c.inkSecondary,
                            )
                            if (mode == HardwareBackendMode.NPU && prefs.diskAssistedContext) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "NPU stays in RAM — pick Automatic or Graphics (GPU) for full SSD swap.",
                                    style = SalkType.caption.copy(fontWeight = FontWeight.Medium),
                                    color = c.accent,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "Selected",
                                tint = c.accent,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    if (idx < visibleModes.lastIndex) SalkHairline()
                }
            }
        }
    }

    if (showEvalSheet) {
        SalkEvalSheet(
            evalState = evalState,
            activeEngineLabel = engineSummary,
            isNpuHardwareAvailable = appState.isNpuHardwareAvailable,
            isControllerAvailable = resolvedEvalController != null,
            onStartEval = { overrideMode ->
                resolvedEvalController?.startEval(overrideMode)
            },
            onCancelEval = {
                resolvedEvalController?.cancelEval()
            },
            onShareJson = { jsonText ->
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_SUBJECT, "Salk Eval Suite v$SALK_EVAL_SUITE_VERSION Report (JSON)")
                    putExtra(Intent.EXTRA_TEXT, jsonText)
                }
                val chooser = Intent.createChooser(shareIntent, "Share Salk Eval JSON").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { context.startActivity(chooser) }
            },
            onCopyMarkdown = { markdownText ->
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("Salk Eval Markdown", markdownText))
            },
            onDismiss = { showEvalSheet = false },
            latestJsonProvider = { resolvedEvalController?.latestReportJson() },
            latestMarkdownProvider = { resolvedEvalController?.latestReportMarkdown() },
        )
    }

    if (showVoicePacePicker) {
        SalkSheet(onDismissRequest = { showVoicePacePicker = false }, title = "Speaking speed") {
            VoicePacePreset.entries.forEachIndexed { idx, pace ->
                val selected = prefs.voicePace == pace
                val subtitle = when (pace) {
                    VoicePacePreset.RELAXED -> "Calm, unhurried pace (0.88x)"
                    VoicePacePreset.NORMAL -> "Natural everyday pace (1.00x)"
                    VoicePacePreset.BRISK -> "Faster, energetic pace (1.15x)"
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            haptics.tick()
                            appViewModel.setVoicePace(pace)
                            showVoicePacePicker = false
                        }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = pace.displayName, style = SalkType.bodyMedium, color = c.inkPrimary)
                        Text(text = subtitle, style = SalkType.caption, color = c.inkSecondary)
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    if (selected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "Selected",
                            tint = c.accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                if (idx < VoicePacePreset.entries.lastIndex) SalkHairline()
            }
        }
    }

    if (showVoicePausePicker) {
        SalkSheet(onDismissRequest = { showVoicePausePicker = false }, title = "Listening pause") {
            VoicePauseTolerance.entries.forEachIndexed { idx, tolerance ->
                val selected = prefs.voicePauseTolerance == tolerance
                val subtitle = when (tolerance) {
                    VoicePauseTolerance.QUICK -> "Replies quickly after short pauses"
                    VoicePauseTolerance.BALANCED -> "Natural pause for breathing mid-thought"
                    VoicePauseTolerance.PATIENT -> "Extra time to think before Salk answers"
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            haptics.tick()
                            appViewModel.setVoicePauseTolerance(tolerance)
                            showVoicePausePicker = false
                        }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = tolerance.displayName, style = SalkType.bodyMedium, color = c.inkPrimary)
                        Text(text = subtitle, style = SalkType.caption, color = c.inkSecondary)
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    if (selected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "Selected",
                            tint = c.accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                if (idx < VoicePauseTolerance.entries.lastIndex) SalkHairline()
            }
        }
    }

    if (showCustomModelWarning) {
        CustomModelExperimentalWarningDialog(
            onCancel = { showCustomModelWarning = false },
            onContinue = {
                showCustomModelWarning = false
                showCustomModelSheet = true
            },
        )
    }

    if (showCustomModelSheet) {
        CustomModelSheet(
            appViewModel = appViewModel,
            onDismiss = { showCustomModelSheet = false },
        )
    }

    if (showWhyFree) {
        WhyFreeSheet(onDismiss = { showWhyFree = false })
    }

    if (showVoicePicker) {
        SalkSheet(
            onDismissRequest = {
                appViewModel.stopVoicePreview()
                showVoicePicker = false
            },
            title = "Salk's voice",
        ) {
            Text(
                text = if (modelState.hasInstalledTTSModel) {
                    "Tap the play button to preview any voice, or tap a name to choose it."
                } else {
                    "Download Salk's voice in Models to hear audio previews."
                },
                style = SalkType.caption,
                color = c.inkSecondary,
            )
            Spacer(modifier = Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                SupertonicVoice.entries.forEachIndexed { idx, voice ->
                    val selected = prefs.selectedVoice == voice
                    val isLoadingPreview = appState.loadingPreviewVoice == voice
                    val isPlayingPreview = appState.playingPreviewVoice == voice
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    haptics.tick()
                                    appViewModel.updatePreferences { it.copy(selectedVoice = voice) }
                                    appViewModel.stopVoicePreview()
                                    showVoicePicker = false
                                }
                                .padding(vertical = 4.dp, horizontal = 2.dp),
                        ) {
                            Text(text = voice.displayName, style = SalkType.bodyMedium, color = c.inkPrimary)
                            Text(text = voice.toneDescription, style = SalkType.caption, color = c.inkSecondary)
                        }
                        if (isLoadingPreview) {
                            Surface(
                                modifier = Modifier.size(38.dp),
                                shape = CircleShape,
                                color = c.warningSurface,
                            ) {
                                Box(
                                    modifier = Modifier.clickable {
                                        haptics.tap()
                                        appViewModel.stopVoicePreview()
                                    },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(
                                        color = c.warning,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        } else {
                            SalkIconButton(
                                icon = if (isPlayingPreview) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                contentDescription = if (isPlayingPreview) "Stop preview" else "Preview ${voice.firstName}",
                                onClick = {
                                    haptics.tap()
                                    appViewModel.previewVoice(voice)
                                },
                                enabled = modelState.hasInstalledTTSModel,
                                tint = if (isPlayingPreview) c.accent else c.inkPrimary,
                                background = if (isPlayingPreview) c.accent.copy(alpha = 0.16f) else c.surfaceSecondary,
                                size = 38.dp,
                                iconSize = 20.dp,
                            )
                        }
                        Box(
                            modifier = Modifier.size(22.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "Selected",
                                    tint = c.accent,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                    if (idx < SupertonicVoice.entries.lastIndex) SalkHairline()
                }
            }
        }
    }

    if (showPreloadPicker) {
        SalkSheet(onDismissRequest = { showPreloadPicker = false }, title = "Ready on launch") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Choose which parts of Salk warm up automatically when you open the app. Heavy pieces pause automatically if your phone is low on memory.",
                    style = SalkType.subbody,
                    color = c.inkSecondary,
                )
                Spacer(modifier = Modifier.height(4.dp))
                SalkCardContainer {
                    ToggleSettingRow(
                        title = "Salk's speaking voice",
                        subtitle = "Warm up Salk's voice so Read aloud and Voice chat start right away",
                        checked = prefs.preloadTTSOnLaunch,
                        onCheckedChange = { checked ->
                            appViewModel.updatePreferences {
                                it.copy(preloadTTSOnLaunch = checked, hasCustomizedStartupPreload = true)
                            }
                        },
                    )
                    SalkHairline()
                    ToggleSettingRow(
                        title = "Voice listening",
                        subtitle = "Warm up speech listening for instant dictation and hands-free talk",
                        checked = prefs.preloadSTTOnLaunch,
                        onCheckedChange = { checked ->
                            appViewModel.updatePreferences {
                                it.copy(preloadSTTOnLaunch = checked, hasCustomizedStartupPreload = true)
                            }
                        },
                    )
                    SalkHairline()
                    ToggleSettingRow(
                        title = "Main AI brain",
                        subtitle = "Warm up ${prefs.resolvedChatModel.friendlyName} on launch for instant first replies",
                        checked = prefs.preloadLLMOnLaunch,
                        onCheckedChange = { checked ->
                            appViewModel.updatePreferences {
                                it.copy(preloadLLMOnLaunch = checked, hasCustomizedStartupPreload = true)
                            }
                        },
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }

    if (showWebSearchPicker) {
        SalkSheet(onDismissRequest = { showWebSearchPicker = false }, title = "Internet lookup") {
            WebSearchPermissionMode.entries.forEachIndexed { idx, mode ->
                val selected = prefs.webSearchMode == mode
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            haptics.tick()
                            appViewModel.updatePreferences { it.copy(webSearchMode = mode) }
                            showWebSearchPicker = false
                        }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = mode.displayName, style = SalkType.bodyMedium, color = c.inkPrimary)
                        Text(text = mode.subtitle, style = SalkType.caption, color = c.inkSecondary)
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    if (selected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "Selected",
                            tint = c.accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                if (idx < WebSearchPermissionMode.entries.lastIndex) SalkHairline()
            }
        }
    }

    if (showContextPicker) {
        val memProfile = appState.diagnostics.memoryProfile
        val safePresets = ContextWindowPreset.safePresets(
            physicalMemoryBytes = memProfile.physicalMemoryBytes,
            allowDiskExtension = true,
            freeDiskSpaceBytes = memProfile.freeDiskSpaceBytes,
        )
        val ramOnlyMax = ContextWindowPreset.maximumSafe(memProfile.physicalMemoryBytes).tokenCount
        val autoFastPreset = appViewModel.resolvedContextWindowPreset(
            prefs.copy(contextWindowAuto = true, diskAssistedContext = false),
            appState.diagnostics,
        )
        val autoExtendedPreset = appViewModel.resolvedContextWindowPreset(
            prefs.copy(contextWindowAuto = true, diskAssistedContext = true),
            appState.diagnostics,
        )
        SalkSheet(onDismissRequest = { showContextPicker = false }, title = "Context window") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            haptics.tick()
                            appViewModel.updatePreferences {
                                it.copy(
                                    contextWindowAuto = true,
                                    diskAssistedContext = false,
                                    contextWindow = autoFastPreset,
                                )
                            }
                            showContextPicker = false
                        }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Auto Fast (RAM)",
                                style = SalkType.bodyMedium,
                                color = c.inkPrimary,
                                maxLines = 1,
                                softWrap = false,
                            )
                            SettingsBadge(text = "Recommended", emphasized = true)
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Maximum tok/s speed · Adapts within fast RAM (${autoFastPreset.displayName} now)",
                            style = SalkType.caption,
                            color = c.inkSecondary,
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    if (prefs.contextWindowAuto && !prefs.diskAssistedContext) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "Selected",
                            tint = c.accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                SalkHairline()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            haptics.tick()
                            appViewModel.updatePreferences {
                                it.copy(
                                    contextWindowAuto = true,
                                    diskAssistedContext = true,
                                    contextWindow = autoExtendedPreset,
                                )
                            }
                            showContextPicker = false
                        }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Auto Extended (SSD)",
                            style = SalkType.bodyMedium,
                            color = c.inkPrimary,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Longer context (16K–64K, ${autoExtendedPreset.displayName} now) using SSD storage (${memProfile.formattedFreeDisk} free) · Penalizes tok/s speed",
                            style = SalkType.caption,
                            color = c.inkSecondary,
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    if (prefs.contextWindowAuto && prefs.diskAssistedContext) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "Selected",
                            tint = c.accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                SalkHairline()

                Text(
                    text = "MANUAL PRESETS",
                    style = SalkType.overline,
                    color = c.inkTertiary,
                    modifier = Modifier.padding(top = 14.dp, bottom = 4.dp),
                )
                safePresets.forEachIndexed { idx, preset ->
                    val selected = !prefs.contextWindowAuto && prefs.contextWindow == preset
                    val usesSsdExtension = preset.tokenCount > ramOnlyMax
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                haptics.tick()
                                appViewModel.updatePreferences {
                                    it.copy(
                                        contextWindowAuto = false,
                                        contextWindow = preset,
                                        diskAssistedContext = usesSsdExtension,
                                    )
                                }
                                showContextPicker = false
                            }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = preset.displayName,
                                    style = SalkType.bodyMedium,
                                    color = c.inkPrimary,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                if (usesSsdExtension) {
                                    SettingsBadge(text = "SSD · slower", emphasized = false)
                                }
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = if (usesSsdExtension) {
                                    "${preset.subtitle} · Uses SSD (trades speed for length)"
                                } else {
                                    "${preset.subtitle} · Fast RAM"
                                },
                                style = SalkType.caption,
                                color = c.inkSecondary,
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "Selected",
                                tint = c.accent,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    if (idx < safePresets.lastIndex) SalkHairline()
                }
            }
        }
    }

    if (showKVPicker) {
        SalkSheet(onDismissRequest = { showKVPicker = false }, title = "KV cache compression") {
            KVCacheCompressionMode.entries.forEachIndexed { idx, mode ->
                val selected = prefs.kvCacheMode == mode
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            haptics.tick()
                            appViewModel.updatePreferences { it.copy(kvCacheMode = mode) }
                            showKVPicker = false
                        }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = mode.displayName, style = SalkType.bodyMedium, color = c.inkPrimary)
                        Text(text = mode.summary, style = SalkType.caption, color = c.inkSecondary)
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    if (selected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "Selected",
                            tint = c.accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                if (idx < KVCacheCompressionMode.entries.lastIndex) SalkHairline()
            }
        }
    }

    if (confirmDeleteChats) {
        AlertDialog(
            onDismissRequest = { confirmDeleteChats = false },
            containerColor = c.sheet,
            titleContentColor = c.inkPrimary,
            textContentColor = c.inkSecondary,
            title = { Text("Delete all chats?") },
            text = { Text("Every conversation and its local memory cache will be removed from this phone permanently.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        haptics.warning()
                        confirmDeleteChats = false
                        scope.launch { appViewModel.chatViewModel.deleteAllConversations() }
                    },
                ) {
                    Text("Delete all", color = c.danger)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        haptics.tap()
                        confirmDeleteChats = false
                    },
                ) {
                    Text("Cancel", color = c.inkSecondary)
                }
            },
        )
    }
}

@Composable
private fun SettingsSubHeader(
    title: String,
    onBack: () -> Unit,
) {
    val c = SalkTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SalkIconButton(
            icon = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Back",
            onClick = onBack,
        )
        Text(text = title, style = SalkType.title, color = c.inkPrimary)
    }
}

@Composable
private fun IconNavigationSettingRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val c = SalkTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(c.surfaceSecondary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = c.inkPrimary,
                modifier = Modifier.size(19.dp),
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = SalkType.bodyMedium, color = c.inkPrimary)
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = subtitle, style = SalkType.caption, color = c.inkSecondary)
        }
        Spacer(modifier = Modifier.width(10.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = c.inkTertiary,
            modifier = Modifier.size(20.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhoneCheckCard(
    result: DeviceBenchmarkResult?,
    isRunning: Boolean,
    recommendationsApplied: Boolean,
    onRunCheck: () -> Unit,
    onApplyRecommendations: (DeviceBenchmarkResult) -> Unit,
) {
    val c = SalkTheme.colors
    SalkCardContainer {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isRunning) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    SunView(
                        mode = SunMode.THINKING,
                        modifier = Modifier.size(56.dp),
                        accessibilityLabel = "Checking your phone",
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Checking your phone…",
                            style = SalkType.bodyMedium,
                            color = c.inkPrimary,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Finding the quickest, smoothest setup for this phone.",
                            style = SalkType.caption,
                            color = c.inkSecondary,
                        )
                    }
                }
            } else if (result != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SunView(
                        mode = SunMode.IDLE,
                        modifier = Modifier.size(48.dp),
                        accessibilityLabel = "Phone check complete",
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = result.headline,
                            style = SalkType.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = c.inkPrimary,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = result.summary,
                            style = SalkType.caption,
                            color = c.inkSecondary,
                        )
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SettingsBadge(text = result.speedTier.displayName, emphasized = true)
                    SettingsBadge(text = result.accelerator.displayName, emphasized = false)
                    SettingsBadge(text = "Best fit: ${result.recommendedModelName}", emphasized = false)
                }

                if (recommendationsApplied) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(SalkRadius.pill))
                            .background(c.accent.copy(alpha = 0.12f))
                            .border(1.dp, c.accent.copy(alpha = 0.30f), RoundedCornerShape(SalkRadius.pill))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = c.accent,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Recommended settings applied",
                            style = SalkType.captionMedium,
                            color = c.accent,
                        )
                    }
                } else {
                    SalkFilledButton(
                        text = "Apply recommended settings",
                        onClick = { onApplyRecommendations(result) },
                    )
                }

                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    SalkQuietButton(
                        text = "Run phone check again",
                        onClick = onRunCheck,
                    )
                }
            } else {
                Text(
                    text = "Quick phone check",
                    style = SalkType.bodyMedium,
                    color = c.inkPrimary,
                )
                Text(
                    text = "Run a quick check on this phone to see the best Salk model and launch settings for everyday speed.",
                    style = SalkType.caption,
                    color = c.inkSecondary,
                )
                SalkFilledButton(
                    text = "Run phone check",
                    style = SalkButtonStyle.NEUTRAL,
                    onClick = onRunCheck,
                )
            }
        }
    }
}

@Composable
private fun SettingsBadge(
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
            .padding(horizontal = 7.dp, vertical = 3.dp),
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
private fun NavigationSettingRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val c = SalkTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = SalkType.body, color = c.inkPrimary)
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = subtitle, style = SalkType.caption, color = c.inkSecondary)
        }
        Spacer(modifier = Modifier.width(12.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = c.inkTertiary,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun ToggleSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val c = SalkTheme.colors
    val haptics = rememberSalkHaptics()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                haptics.tick()
                onCheckedChange(!checked)
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = SalkType.body, color = c.inkPrimary)
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = subtitle, style = SalkType.caption, color = c.inkSecondary)
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = { next ->
                haptics.tick()
                onCheckedChange(next)
            },
            colors = SwitchDefaults.colors(
                checkedThumbColor = c.onAccent,
                checkedTrackColor = c.accent,
                uncheckedThumbColor = c.inkSecondary,
                uncheckedTrackColor = c.surfaceSecondary,
                uncheckedBorderColor = c.hairline,
            ),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepperSettingRow(
    title: String,
    valueText: String,
    canDecrement: Boolean,
    canIncrement: Boolean,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    badgeText: String? = null,
    badgeEmphasized: Boolean = false,
) {
    val c = SalkTheme.colors
    val haptics = rememberSalkHaptics()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = SalkType.body, color = c.inkPrimary)
            Spacer(modifier = Modifier.height(2.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = valueText, style = SalkType.caption, color = c.inkSecondary)
                if (badgeText != null) {
                    SettingsBadge(text = badgeText, emphasized = badgeEmphasized)
                }
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SalkIconButton(
                icon = Icons.Rounded.Remove,
                contentDescription = "Decrease $title",
                onClick = {
                    haptics.tick()
                    onDecrement()
                },
                enabled = canDecrement,
                background = c.surfaceSecondary,
                size = 34.dp,
                iconSize = 18.dp,
            )
            SalkIconButton(
                icon = Icons.Rounded.Add,
                contentDescription = "Increase $title",
                onClick = {
                    haptics.tick()
                    onIncrement()
                },
                enabled = canIncrement,
                background = c.surfaceSecondary,
                size = 34.dp,
                iconSize = 18.dp,
            )
        }
    }
}
