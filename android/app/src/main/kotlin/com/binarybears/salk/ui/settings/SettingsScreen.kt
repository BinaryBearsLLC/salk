package com.binarybears.salk.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.binarybears.salk.core.catalog.ByteFormatting
import com.binarybears.salk.core.domain.SupertonicVoice
import com.binarybears.salk.core.domain.WebSearchPermissionMode
import com.binarybears.salk.core.memory.ContextWindowPreset
import com.binarybears.salk.core.memory.KVCacheCompressionMode
import com.binarybears.salk.ui.theme.SalkButtonStyle
import com.binarybears.salk.ui.theme.SalkCardContainer
import com.binarybears.salk.ui.theme.SalkFilledButton
import com.binarybears.salk.ui.theme.SalkHairline
import com.binarybears.salk.ui.theme.SalkIconButton
import com.binarybears.salk.ui.theme.SalkSectionHeader
import com.binarybears.salk.ui.theme.SalkSheet
import com.binarybears.salk.ui.theme.SalkSpace
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import com.binarybears.salk.ui.theme.WhyFreeSheet
import com.binarybears.salk.ui.theme.rememberSalkHaptics
import com.binarybears.salk.viewmodel.AppViewModel
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    appViewModel: AppViewModel,
    onClose: () -> Unit,
    onOpenModels: () -> Unit,
    onRequestNotificationPermission: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    val haptics = rememberSalkHaptics()
    val scope = rememberCoroutineScope()
    val appState by appViewModel.uiState.collectAsState()
    val modelState by appViewModel.modelManagerViewModel.uiState.collectAsState()
    val prefs = appState.preferences

    var showDiagnostics by remember { mutableStateOf(false) }
    var showMemoryInspector by remember { mutableStateOf(false) }
    var showKnowledgePacks by remember { mutableStateOf(false) }
    var showVoicePicker by remember { mutableStateOf(false) }
    var showWebSearchPicker by remember { mutableStateOf(false) }
    var showPreloadPicker by remember { mutableStateOf(false) }
    var showContextPicker by remember { mutableStateOf(false) }
    var showKVPicker by remember { mutableStateOf(false) }
    var showWhyFree by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }
    var confirmDeleteChats by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()

    LaunchedEffect(Unit) {
        appViewModel.refreshKnowledgePacks()
    }

    LaunchedEffect(showAdvanced) {
        if (showAdvanced) {
            kotlinx.coroutines.delay(180L)
            scrollState.animateScrollTo((scrollState.value + 520).coerceAtMost(scrollState.maxValue))
        }
    }

    if (showDiagnostics) {
        DiagnosticsScreen(
            appViewModel = appViewModel,
            onBack = { showDiagnostics = false },
            modifier = modifier,
        )
        return
    }

    if (showMemoryInspector) {
        MemoryInspectorScreen(
            appViewModel = appViewModel,
            onBack = { showMemoryInspector = false },
            modifier = modifier,
        )
        return
    }

    if (showKnowledgePacks) {
        KnowledgePacksScreen(
            appViewModel = appViewModel,
            onBack = { showKnowledgePacks = false },
            modifier = modifier,
        )
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(c.canvas)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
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
                onClick = onClose,
            )
        }
        SalkHairline()

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = SalkSpace.pageHorizontal, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            // Core settings
            Column {
                SalkSectionHeader(title = "Salk on this phone")
                SalkCardContainer {
                    NavigationSettingRow(
                        title = "Models",
                        subtitle = "${prefs.resolvedChatModel.friendlyName} · ${ByteFormatting.formatShort(modelState.storageSummary.modelsBytes)} on phone",
                        onClick = onOpenModels,
                    )
                    SalkHairline()
                    NavigationSettingRow(
                        title = "Voice",
                        subtitle = "${prefs.selectedVoice.firstName} · ${prefs.selectedVoice.toneDescription}",
                        onClick = { showVoicePicker = true },
                    )
                    SalkHairline()
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(text = "Speaking speed", style = SalkType.body, color = c.inkPrimary)
                            Text(
                                text = String.format(Locale.US, "%.2fx", prefs.ttsSpeed),
                                style = SalkType.subbody.copy(fontWeight = FontWeight.Medium),
                                color = c.inkSecondary,
                            )
                        }
                        Slider(
                            value = prefs.ttsSpeed.toFloat(),
                            onValueChange = { v ->
                                val stepped = ((v * 20f).roundToInt() / 20.0).coerceIn(0.75, 1.40)
                                appViewModel.updatePreferences { it.copy(ttsSpeed = stepped) }
                            },
                            valueRange = 0.75f..1.40f,
                            colors = SliderDefaults.colors(
                                thumbColor = c.accent,
                                activeTrackColor = c.accent,
                                inactiveTrackColor = c.surfaceSecondary,
                            ),
                        )
                    }
                    SalkHairline()
                    ToggleSettingRow(
                        title = "Sum up long chats automatically",
                        subtitle = "Keeps older chats nimble without losing what matters",
                        checked = prefs.autoTrimContext,
                        onCheckedChange = { checked ->
                            appViewModel.updatePreferences { it.copy(autoTrimContext = checked) }
                        },
                    )
                    SalkHairline()
                    ToggleSettingRow(
                        title = "Personal memory",
                        subtitle = "Remember lasting details about you across chats on this phone",
                        checked = prefs.enableUserMemory,
                        onCheckedChange = { checked ->
                            appViewModel.updatePreferences { it.copy(enableUserMemory = checked) }
                        },
                    )
                    SalkHairline()
                    val sectionCount = appState.memorySections.size
                    val itemCount = appState.memorySections.sumOf { it.items.size }
                    val memorySummary = if (itemCount == 0) {
                        "Nothing remembered yet"
                    } else {
                        "$sectionCount ${if (sectionCount == 1) "section" else "sections"} · $itemCount ${if (itemCount == 1) "memory" else "memories"}"
                    }
                    NavigationSettingRow(
                        title = "Inspect memory",
                        subtitle = memorySummary,
                        onClick = { showMemoryInspector = true },
                    )
                    SalkHairline()
                    val activePacks = appState.knowledgePacks.filter { it.enabled }
                    val activePassages = activePacks.sumOf { it.chunkCount }
                    val knowledgeSummary = when {
                        appState.knowledgePacks.isEmpty() -> "Import PDF/text manuals offline"
                        activePacks.isEmpty() -> "${appState.knowledgePacks.size} installed · None active"
                        else -> "${activePacks.size} active · $activePassages ${if (activePassages == 1) "passage" else "passages"}"
                    }
                    NavigationSettingRow(
                        title = "Knowledge packs",
                        subtitle = knowledgeSummary,
                        onClick = {
                            haptics.tap()
                            showKnowledgePacks = true
                        },
                    )
                    SalkHairline()
                    val preloadSummary = buildList {
                        if (prefs.preloadTTSOnLaunch) add("TTS playback")
                        if (prefs.preloadSTTOnLaunch) add("Speech input")
                        if (prefs.preloadLLMOnLaunch) add("Chat AI")
                    }.ifEmpty { listOf("Off") }.joinToString(", ")
                    NavigationSettingRow(
                        title = "Startup preload",
                        subtitle = preloadSummary,
                        onClick = { showPreloadPicker = true },
                    )
                    SalkHairline()
                    ToggleSettingRow(
                        title = "Background replies & notifications",
                        subtitle = "Keep answering when you switch apps and notify locally when ready",
                        checked = prefs.backgroundRepliesEnabled,
                        onCheckedChange = { checked ->
                            appViewModel.updatePreferences { it.copy(backgroundRepliesEnabled = checked) }
                            if (checked) onRequestNotificationPermission()
                        },
                    )
                    SalkHairline()
                    NavigationSettingRow(
                        title = "Live web search",
                        subtitle = prefs.webSearchMode.displayName,
                        onClick = { showWebSearchPicker = true },
                    )
                    SalkHairline()
                    NavigationSettingRow(
                        title = "App tour",
                        subtitle = "Replay the animated guide to Salk's features",
                        onClick = {
                            haptics.tap()
                            appViewModel.showFeatureTour()
                        },
                    )
                    SalkHairline()
                    NavigationSettingRow(
                        title = "Why is Salk free?",
                        subtitle = "No servers, no subscriptions, no tracking",
                        onClick = { showWhyFree = true },
                    )
                }
            }

            // Collapsible Advanced section
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                        haptics.tick()
                        showAdvanced = !showAdvanced
                    }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "ADVANCED",
                        style = SalkType.overline,
                        color = c.inkTertiary,
                    )
                    Icon(
                        imageVector = if (showAdvanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = c.inkTertiary,
                        modifier = Modifier.size(18.dp),
                    )
                }

                AnimatedVisibility(visible = showAdvanced) {
                    SalkCardContainer {
                        NavigationSettingRow(
                            title = "Diagnostics",
                            subtitle = "Runtime health, RAM, GPU/CPU backend, privacy audit",
                            onClick = { showDiagnostics = true },
                        )
                        SalkHairline()
                        ToggleSettingRow(
                            title = "Show answer speed",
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
                            onClick = { showContextPicker = true },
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
                            onClick = { showKVPicker = true },
                        )
                        SalkHairline()
                        StepperSettingRow(
                            title = "Max answer length",
                            valueText = "${prefs.maxResponseTokens} tokens",
                            canDecrement = prefs.maxResponseTokens > 512,
                            canIncrement = prefs.maxResponseTokens < 4096,
                            onDecrement = {
                                appViewModel.updatePreferences {
                                    it.copy(maxResponseTokens = maxOf(512, it.maxResponseTokens - 256))
                                }
                            },
                            onIncrement = {
                                appViewModel.updatePreferences {
                                    it.copy(maxResponseTokens = minOf(4096, it.maxResponseTokens + 256))
                                }
                            },
                        )
                        SalkHairline()
                        StepperSettingRow(
                            title = "Reasoning budget",
                            valueText = "${prefs.reasoningBudget} tokens",
                            canDecrement = prefs.reasoningBudget > 256,
                            canIncrement = prefs.reasoningBudget < 4096,
                            onDecrement = {
                                appViewModel.updatePreferences {
                                    it.copy(reasoningBudget = maxOf(256, it.reasoningBudget - 256))
                                }
                            },
                            onIncrement = {
                                appViewModel.updatePreferences {
                                    it.copy(reasoningBudget = minOf(4096, it.reasoningBudget + 256))
                                }
                            },
                        )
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
                        ToggleSettingRow(
                            title = "Low-memory voice mode",
                            subtitle = "Unload voice models immediately after each voice session",
                            checked = prefs.lowMemoryVoiceMode,
                            onCheckedChange = { checked ->
                                appViewModel.updatePreferences { it.copy(lowMemoryVoiceMode = checked) }
                            },
                        )
                        SalkHairline()
                        NavigationSettingRow(
                            title = if (modelState.isClearingCaches) "Clearing temporary files…" else "Clear temporary files",
                            subtitle = "${ByteFormatting.formatBytes(modelState.storageSummary.kvCacheBytes)} of conversation cache",
                            onClick = {
                                if (!modelState.isClearingCaches) {
                                    scope.launch { appViewModel.modelManagerViewModel.clearCaches() }
                                }
                            },
                        )
                    }
                }
            }

            // Danger action: delete all chats
            SalkFilledButton(
                text = "Delete all chats",
                style = SalkButtonStyle.OUTLINE,
                onClick = { confirmDeleteChats = true },
            )

            Spacer(modifier = Modifier.height(16.dp))
        }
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
                            .clickable {
                                appViewModel.updatePreferences { it.copy(selectedVoice = voice) }
                                appViewModel.stopVoicePreview()
                                showVoicePicker = false
                            }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = voice.displayName, style = SalkType.bodyMedium, color = c.inkPrimary)
                            Text(text = voice.toneDescription, style = SalkType.caption, color = c.inkSecondary)
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (modelState.hasInstalledTTSModel) {
                                if (isLoadingPreview) {
                                    androidx.compose.foundation.layout.Box(
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clickable { appViewModel.stopVoicePreview() },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator(
                                            color = c.warning,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                } else {
                                    SalkIconButton(
                                        icon = if (isPlayingPreview) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp,
                                        contentDescription = if (isPlayingPreview) "Stop preview" else "Preview ${voice.firstName}",
                                        onClick = {
                                            haptics.tap()
                                            appViewModel.previewVoice(voice)
                                        },
                                        tint = if (isPlayingPreview) c.accent else c.inkSecondary,
                                        background = if (isPlayingPreview) c.accent.copy(alpha = 0.16f) else c.surfaceSecondary,
                                        size = 36.dp,
                                        iconSize = 18.dp,
                                    )
                                }
                            }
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
        SalkSheet(onDismissRequest = { showPreloadPicker = false }, title = "Startup preload") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Choose which local engines warm up automatically when Salk opens. Heavy models are skipped automatically when free RAM is low.",
                    style = SalkType.subbody,
                    color = c.inkSecondary,
                )
                Spacer(modifier = Modifier.height(4.dp))
                SalkCardContainer {
                    ToggleSettingRow(
                        title = "Voice playback (TTS)",
                        subtitle = "Preload Supertonic (~130 MB RAM) so Read aloud and Voice chat start immediately",
                        checked = prefs.preloadTTSOnLaunch,
                        onCheckedChange = { checked ->
                            appViewModel.updatePreferences {
                                it.copy(preloadTTSOnLaunch = checked, hasCustomizedStartupPreload = true)
                            }
                        },
                    )
                    SalkHairline()
                    ToggleSettingRow(
                        title = "Speech recognition (STT)",
                        subtitle = "Preload Parakeet (~310 MB RAM) for instant dictation & Voice chat",
                        checked = prefs.preloadSTTOnLaunch,
                        onCheckedChange = { checked ->
                            appViewModel.updatePreferences {
                                it.copy(preloadSTTOnLaunch = checked, hasCustomizedStartupPreload = true)
                            }
                        },
                    )
                    SalkHairline()
                    ToggleSettingRow(
                        title = "Chat AI model (LLM)",
                        subtitle = "Preload ${prefs.resolvedChatModel.friendlyName} on 8 GB+ phones for instant first replies",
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
        SalkSheet(onDismissRequest = { showWebSearchPicker = false }, title = "Live web search") {
            WebSearchPermissionMode.entries.forEachIndexed { idx, mode ->
                val selected = prefs.webSearchMode == mode
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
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
                // 1. Auto Fast (RAM) — Recommended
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
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(c.accent.copy(alpha = 0.14f))
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = "Recommended",
                                    style = SalkType.caption.copy(fontWeight = FontWeight.SemiBold),
                                    color = c.accent,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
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

                // 2. Auto Extended (SSD)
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

                // 3. Manual Presets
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
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(c.surfaceSecondary)
                                            .padding(horizontal = 7.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = "SSD · slower",
                                            style = SalkType.caption.copy(fontWeight = FontWeight.Medium),
                                            color = c.inkSecondary,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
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
                        confirmDeleteChats = false
                        scope.launch { appViewModel.chatViewModel.deleteAllConversations() }
                    },
                ) {
                    Text("Delete all", color = c.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteChats = false }) {
                    Text("Cancel", color = c.inkSecondary)
                }
            },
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

@Composable
private fun StepperSettingRow(
    title: String,
    valueText: String,
    canDecrement: Boolean,
    canIncrement: Boolean,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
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
            Text(text = valueText, style = SalkType.caption, color = c.inkSecondary)
        }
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
