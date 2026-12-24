package com.binarybears.salk.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.binarybears.salk.core.catalog.ByteFormatting
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.ui.theme.SalkCardContainer
import com.binarybears.salk.ui.theme.SalkHairline
import com.binarybears.salk.ui.theme.SalkIconButton
import com.binarybears.salk.ui.theme.SalkNoticeCard
import com.binarybears.salk.ui.theme.SalkSectionHeader
import com.binarybears.salk.ui.theme.SalkSpace
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import com.binarybears.salk.viewmodel.AppViewModel
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun DiagnosticsScreen(
    appViewModel: AppViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    val scope = rememberCoroutineScope()
    val appState by appViewModel.uiState.collectAsState()
    val diag = appState.diagnostics

    LaunchedEffect(Unit) {
        appViewModel.refreshDiagnostics()
        appViewModel.refreshKnowledgePacks()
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
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SalkIconButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    onClick = onBack,
                )
                Text(text = "Diagnostics", style = SalkType.title, color = c.inkPrimary)
            }
            SalkIconButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = "Refresh diagnostics",
                onClick = {
                    scope.launch {
                        appViewModel.refreshDiagnostics()
                        appViewModel.refreshKnowledgePacks()
                    }
                },
            )
        }
        SalkHairline()

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = SalkSpace.pageHorizontal, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Privacy & Zero-Cloud Guarantee
            Column {
                SalkSectionHeader(title = "Privacy & zero-cloud")
                SalkCardContainer {
                    DiagnosticRow("Cloud inference endpoints", "0 (100% on-device)")
                    SalkHairline()
                    DiagnosticRow(
                        "Live web search",
                        appState.preferences.webSearchMode.displayName,
                    )
                    SalkHairline()
                    val memSections = appState.memorySections.size
                    val memItems = appState.memorySections.sumOf { it.items.size }
                    DiagnosticRow(
                        "Personal memory",
                        if (!appState.preferences.enableUserMemory) {
                            "Off"
                        } else if (memItems == 0) {
                            "On (empty · local SQLite)"
                        } else {
                            "On · $memSections ${if (memSections == 1) "section" else "sections"} ($memItems items)"
                        },
                    )
                    SalkHairline()
                    val totalPacks = appState.knowledgePacks.size
                    val activePacks = appState.knowledgePacks.count { it.enabled }
                    val activePassages = appState.knowledgePacks.filter { it.enabled }.sumOf { it.chunkCount }
                    DiagnosticRow(
                        "Knowledge packs",
                        when {
                            totalPacks == 0 -> "None installed (local FTS5)"
                            activePacks == 0 -> "$totalPacks installed · 0 active (offline)"
                            else -> "$activePacks active · $activePassages ${if (activePassages == 1) "passage" else "passages"} (local FTS5)"
                        },
                    )
                    SalkHairline()
                    DiagnosticRow("Analytics & telemetry", "None")
                    SalkHairline()
                    DiagnosticRow("Cloud backup", "Disabled (allowBackup=false)")
                    SalkHairline()
                    DiagnosticRow("Airplane Mode ready", if (diag.offlineCapable) "Yes" else "Download chat model")
                    SalkHairline()
                    DiagnosticRow(
                        "Current connection",
                        when {
                            appState.isOffline -> "Offline"
                            appState.isOnMobileData -> "Mobile data"
                            else -> "Wi-Fi / Online"
                        },
                    )
                }
            }

            // Device Memory & Storage
            Column {
                SalkSectionHeader(title = "Device memory & storage")
                SalkCardContainer {
                    DiagnosticRow("Physical RAM", diag.memoryProfile.formattedPhysicalMemory)
                    SalkHairline()
                    DiagnosticRow("Available RAM", diag.memoryProfile.formattedAvailableMemory)
                    SalkHairline()
                    DiagnosticRow("RAM tier", diag.memoryProfile.memoryTier.displayName)
                    SalkHairline()
                    DiagnosticRow("Memory pressure", diag.memoryPressureLevel.displayName)
                    SalkHairline()
                    DiagnosticRow("Free storage", diag.memoryProfile.formattedFreeDisk)
                    SalkHairline()
                    DiagnosticRow("Models on disk", ByteFormatting.formatBytes(diag.totalModelStorageBytes))
                    SalkHairline()
                    DiagnosticRow("KV cache on disk", ByteFormatting.formatBytes(diag.totalCacheStorageBytes))
                }
            }

            // QVAC Runtime (:qvac_worker)
            Column {
                SalkSectionHeader(title = "QVAC local runtime (0.28.0)")
                SalkCardContainer {
                    DiagnosticRow(
                        "Worker process (:qvac_worker)",
                        when {
                            diag.workerPaused -> "Paused"
                            diag.workerRunning -> "Running"
                            else -> "Idle"
                        },
                    )
                    SalkHairline()
                    DiagnosticRow(
                        "Loaded chat model",
                        diag.activeChatModelID?.let { ModelCatalog.model(it)?.displayName ?: it } ?: "Not loaded",
                    )
                    SalkHairline()
                    DiagnosticRow("LLM backend", diag.llmBackendDevice)
                    SalkHairline()
                    DiagnosticRow("KV cache format", diag.activeKVCacheFormat)
                    SalkHairline()
                    val effectivePreset = appViewModel.resolvedContextWindowPreset(appState.preferences, diag)
                    val ctxLabel = when {
                        diag.activeContextTokens != null && diag.didContextFallback ->
                            "${diag.activeContextTokens} tok (RAM fallback)"
                        diag.activeContextTokens != null && appState.preferences.contextWindowAuto && !appState.preferences.diskAssistedContext ->
                            "${diag.activeContextTokens} tok (Auto Fast · RAM)"
                        diag.activeContextTokens != null && appState.preferences.contextWindowAuto ->
                            "${diag.activeContextTokens} tok (Auto Extended · SSD)"
                        diag.activeContextTokens != null ->
                            "${diag.activeContextTokens} tok (Manual)"
                        appState.preferences.contextWindowAuto && !appState.preferences.diskAssistedContext ->
                            "Auto Fast (${effectivePreset.displayName} · RAM)"
                        appState.preferences.contextWindowAuto ->
                            "Auto Extended (${effectivePreset.displayName} · SSD)"
                        else ->
                            "${effectivePreset.displayName} (Manual)"
                    }
                    DiagnosticRow("Context window", ctxLabel)
                    SalkHairline()
                    DiagnosticRow(
                        "Memory mode",
                        when {
                            diag.isDiskAssistedMemory -> "Disk-assisted (SSD + mmap)"
                            appState.preferences.diskAssistedContext -> "Auto Extended · SSD ready"
                            diag.activeChatModelID != null -> "Fast RAM (mmap)"
                            else -> "Fast RAM"
                        },
                    )
                    SalkHairline()
                    DiagnosticRow(
                        "Loaded STT model",
                        diag.activeSTTModelID?.let { ModelCatalog.model(it)?.displayName ?: it } ?: "Not loaded",
                    )
                    if (!diag.sttBackendLabel.isNullOrBlank()) {
                        SalkHairline()
                        DiagnosticRow("STT backend", diag.sttBackendLabel!!)
                    }
                    SalkHairline()
                    DiagnosticRow(
                        "Loaded TTS model",
                        diag.activeTTSModelID?.let { ModelCatalog.model(it)?.displayName ?: it } ?: "Not loaded",
                    )
                }
            }

            // Last Generation Telemetry
            if (diag.lastTokensPerSecond != null || diag.lastPromptTokens != null) {
                Column {
                    SalkSectionHeader(title = "Last reply telemetry")
                    SalkCardContainer {
                        diag.lastTokensPerSecond?.let { tps ->
                            DiagnosticRow("Decode speed", String.format(Locale.US, "%.1f tok/s", tps))
                            SalkHairline()
                        }
                        diag.lastPromptTokens?.let { p ->
                            DiagnosticRow("Prompt tokens", p.toString())
                        }
                        diag.lastCachedTokens?.takeIf { it > 0 }?.let { cached ->
                            SalkHairline()
                            DiagnosticRow("KV-cached prefix tokens", cached.toString())
                        }
                    }
                }
            }

            if (!diag.lastErrorMessage.isNullOrBlank()) {
                SalkNoticeCard(
                    title = "Last runtime notice",
                    body = diag.lastErrorMessage!!,
                    isDanger = true,
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun DiagnosticRow(
    label: String,
    value: String,
) {
    val c = SalkTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = SalkType.subbody,
            color = c.inkSecondary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = SalkType.subbody.copy(fontWeight = FontWeight.Medium),
            color = c.inkPrimary,
        )
    }
}
