package com.binarybears.salk.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.binarybears.salk.core.catalog.ByteFormatting
import com.binarybears.salk.core.domain.CustomModelCompatibility
import com.binarybears.salk.core.domain.CustomModelEntry
import com.binarybears.salk.core.domain.CustomModelPrecheckResult
import com.binarybears.salk.core.protocols.ModelDownloadProgress
import com.binarybears.salk.ui.theme.SalkButtonStyle
import com.binarybears.salk.ui.theme.SalkCardContainer
import com.binarybears.salk.ui.theme.SalkFilledButton
import com.binarybears.salk.ui.theme.SalkHairline
import com.binarybears.salk.ui.theme.SalkIconButton
import com.binarybears.salk.ui.theme.SalkInlineButton
import com.binarybears.salk.ui.theme.SalkNoticeCard
import com.binarybears.salk.ui.theme.SalkRadius
import com.binarybears.salk.ui.theme.SalkSectionHeader
import com.binarybears.salk.ui.theme.SalkSheet
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import com.binarybears.salk.ui.theme.rememberSalkHaptics
import com.binarybears.salk.viewmodel.AppViewModel
import kotlinx.coroutines.launch

private val COMPATIBLE_GREEN_DARK = Color(0xFF38C6B0)
private val COMPATIBLE_GREEN_LIGHT = Color(0xFF108472)

private enum class CustomModelSourceTab(val label: String) {
    URL("From link (URL)"),
    LOCAL_FILE("Local file (.gguf)"),
}

/**
 * Mandatory experimental warning gate shown BEFORE opening the Custom GGUF model sheet.
 */
@Composable
fun CustomModelExperimentalWarningDialog(
    onCancel: () -> Unit,
    onContinue: () -> Unit,
) {
    val c = SalkTheme.colors
    val haptics = rememberSalkHaptics()
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = c.sheet,
        titleContentColor = c.inkPrimary,
        textContentColor = c.inkSecondary,
        icon = {
            Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = c.warning,
                modifier = Modifier.size(28.dp),
            )
        },
        title = {
            Text(
                text = "Experimental feature",
                style = SalkType.sectionTitle,
            )
        },
        text = {
            Text(
                text = "Custom third-party GGUF models are experimental. They may not fit your phone's memory, may run slowly, or may lack support for Salk tools like Personal Memory and Manuals. Salk always runs a format, storage, and memory check before downloading or importing.",
                style = SalkType.subbody,
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    haptics.tap()
                    onContinue()
                },
            ) {
                Text(
                    text = "I understand, continue",
                    color = c.accent,
                    style = SalkType.bodyMedium,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    haptics.tap()
                    onCancel()
                },
            ) {
                Text(
                    text = "Cancel",
                    color = c.inkSecondary,
                    style = SalkType.bodyMedium,
                )
            }
        },
    )
}

/**
 * Experimental Custom GGUF Model sheet wired to [AppViewModel].
 */
@Composable
fun CustomModelSheet(
    appViewModel: AppViewModel,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val appState by appViewModel.uiState.collectAsState()
    var pendingLocalUri by remember { mutableStateOf<Uri?>(null) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            pendingLocalUri = uri
            scope.launch { appViewModel.precheckCustomModelLocalFile(uri) }
        }
    }

    CustomModelSheetContent(
        customModels = appState.customModels,
        selectedModelId = appState.preferences.selectedChatModelID,
        precheck = appState.customModelPrecheck,
        isPrechecking = appState.isPrecheckingCustomModel,
        downloadProgress = appState.customModelDownloadProgress,
        isImporting = appState.isImportingCustomModel,
        errorMessage = appState.customModelError,
        hasSelectedLocalFile = pendingLocalUri != null,
        onCheckUrl = { rawUrl ->
            pendingLocalUri = null
            scope.launch { appViewModel.precheckCustomModelUrl(rawUrl) }
        },
        onPickLocalFile = {
            filePicker.launch(arrayOf("application/octet-stream", "*/*"))
        },
        onDownloadPrechecked = { precheck, name ->
            scope.launch { appViewModel.startCustomModelDownload(precheck, customDisplayName = name) }
        },
        onImportLocalFile = { name ->
            val uri = pendingLocalUri ?: return@CustomModelSheetContent
            scope.launch {
                val added = appViewModel.importCustomModelLocalFile(uri, customDisplayName = name)
                if (added != null) pendingLocalUri = null
            }
        },
        onCancelDownload = { appViewModel.cancelCustomModelDownload() },
        onSelectModel = { id -> scope.launch { appViewModel.selectCustomModel(id) } },
        onDeleteModel = { id -> scope.launch { appViewModel.deleteCustomModel(id) } },
        onClearPrecheck = {
            pendingLocalUri = null
            appViewModel.clearCustomModelPrecheck()
        },
        onDismissError = { appViewModel.dismissCustomModelError() },
        onDismiss = onDismiss,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomModelSheetContent(
    customModels: List<CustomModelEntry>,
    selectedModelId: String,
    precheck: CustomModelPrecheckResult?,
    isPrechecking: Boolean,
    downloadProgress: ModelDownloadProgress?,
    isImporting: Boolean,
    errorMessage: String?,
    hasSelectedLocalFile: Boolean,
    onCheckUrl: (String) -> Unit,
    onPickLocalFile: () -> Unit,
    onDownloadPrechecked: (CustomModelPrecheckResult, String?) -> Unit,
    onImportLocalFile: (String?) -> Unit,
    onCancelDownload: () -> Unit,
    onSelectModel: (String) -> Unit,
    onDeleteModel: (String) -> Unit,
    onClearPrecheck: () -> Unit,
    onDismissError: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = SalkTheme.colors
    val haptics = rememberSalkHaptics()
    var activeTab by remember { mutableStateOf(CustomModelSourceTab.URL) }
    var urlInput by remember { mutableStateOf("") }
    var customNameInput by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<CustomModelEntry?>(null) }

    val isBusy = isPrechecking || downloadProgress != null || isImporting

    SalkSheet(
        onDismissRequest = onDismiss,
        title = "Custom model (Experimental)",
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Source switcher: From link (URL) vs Local file (.gguf)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(SalkRadius.pill))
                    .background(c.surfaceSecondary)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                CustomModelSourceTab.entries.forEach { tab ->
                    val selected = activeTab == tab
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(SalkRadius.pill))
                            .background(if (selected) c.surface else Color.Transparent)
                            .clickable(enabled = !isBusy) {
                                if (activeTab != tab) {
                                    haptics.tick()
                                    activeTab = tab
                                    onClearPrecheck()
                                }
                            }
                            .padding(vertical = 9.dp, horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = tab.label,
                            style = SalkType.captionMedium,
                            color = if (selected) c.inkPrimary else c.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Input controls per tab
            when (activeTab) {
                CustomModelSourceTab.URL -> {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        enabled = !isBusy,
                        singleLine = true,
                        label = { Text("GGUF link (https://…)") },
                        placeholder = { Text("https://huggingface.co/.../model.gguf") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Link,
                                contentDescription = null,
                                tint = c.inkTertiary,
                            )
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = c.accent,
                            unfocusedBorderColor = c.hairline,
                            focusedTextColor = c.inkPrimary,
                            unfocusedTextColor = c.inkPrimary,
                            focusedLabelColor = c.accent,
                            unfocusedLabelColor = c.inkSecondary,
                        ),
                        shape = RoundedCornerShape(SalkRadius.card),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SalkFilledButton(
                        text = if (isPrechecking) "Checking compatibility…" else "Check compatibility",
                        style = SalkButtonStyle.NEUTRAL,
                        enabled = urlInput.isNotBlank() && !isBusy,
                        onClick = {
                            haptics.tap()
                            onCheckUrl(urlInput.trim())
                        },
                    )
                }

                CustomModelSourceTab.LOCAL_FILE -> {
                    SalkFilledButton(
                        text = if (isPrechecking) "Checking local file…" else "Choose .gguf file from phone",
                        style = SalkButtonStyle.NEUTRAL,
                        icon = Icons.Rounded.UploadFile,
                        enabled = !isBusy,
                        onClick = {
                            haptics.tap()
                            onPickLocalFile()
                        },
                    )
                }
            }

            if (isPrechecking) {
                SalkCardContainer {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            color = c.accent,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "Verifying GGUF header, storage, and memory fit…",
                            style = SalkType.caption,
                            color = c.inkSecondary,
                        )
                    }
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                SalkNoticeCard(
                    title = "Couldn't add custom model",
                    body = errorMessage,
                    isDanger = true,
                    onDismiss = {
                        haptics.tap()
                        onDismissError()
                    },
                )
            }

            // Active download progress
            if (downloadProgress != null) {
                val pct = (downloadProgress.fractionCompleted * 100.0).toInt().coerceIn(0, 100)
                SalkCardContainer {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = if (downloadProgress.isVerifying) "Verifying GGUF file…" else "Downloading model…",
                                style = SalkType.bodyMedium,
                                color = c.inkPrimary,
                            )
                            Text(
                                text = "$pct%",
                                style = SalkType.captionMedium,
                                color = c.accent,
                            )
                        }
                        LinearProgressIndicator(
                            progress = { downloadProgress.fractionCompleted.toFloat().coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(SalkRadius.pill)),
                            color = c.accent,
                            trackColor = c.surfaceSecondary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${ByteFormatting.formatBytes(downloadProgress.bytesDownloaded)} / ${ByteFormatting.formatBytes(downloadProgress.totalBytes)}",
                                style = SalkType.caption,
                                color = c.inkSecondary,
                            )
                            SalkInlineButton(
                                text = "Cancel",
                                destructive = true,
                                onClick = {
                                    haptics.warning()
                                    onCancelDownload()
                                },
                            )
                        }
                    }
                }
            }

            if (isImporting) {
                SalkCardContainer {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            color = c.accent,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "Copying GGUF model into Salk's private storage…",
                            style = SalkType.caption,
                            color = c.inkSecondary,
                        )
                    }
                }
            }

            // Pre-Check Verdict Card
            if (precheck != null) {
                CustomModelPrecheckCard(
                    precheck = precheck,
                    isLocalImport = activeTab == CustomModelSourceTab.LOCAL_FILE && hasSelectedLocalFile,
                    isBusy = isBusy,
                    customName = customNameInput,
                    onCustomNameChange = { customNameInput = it },
                    onInstall = {
                        haptics.confirm()
                        val cleanName = customNameInput.trim().takeIf { it.isNotEmpty() }
                        if (activeTab == CustomModelSourceTab.LOCAL_FILE && hasSelectedLocalFile) {
                            onImportLocalFile(cleanName)
                        } else {
                            onDownloadPrechecked(precheck, cleanName)
                        }
                    },
                )
            }

            // Installed Custom Models list
            if (customModels.isNotEmpty()) {
                Column {
                    SalkSectionHeader(title = "Your custom models")
                    SalkCardContainer {
                        customModels.forEachIndexed { idx, entry ->
                            if (idx > 0) SalkHairline()
                            val isSelected = selectedModelId == entry.id
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                        itemVerticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = entry.displayName,
                                            style = SalkType.bodyMedium,
                                            color = c.inkPrimary,
                                        )
                                        ExperimentalTagBadge()
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    val meta = buildString {
                                        append(entry.formattedSize)
                                        if (entry.quantization.isNotBlank()) append(" · ${entry.quantization}")
                                        if (entry.parameterEstimate.isNotBlank()) append(" · ${entry.parameterEstimate}")
                                    }
                                    Text(
                                        text = meta,
                                        style = SalkType.caption,
                                        color = c.inkSecondary,
                                    )
                                }
                                if (isSelected) {
                                    Text(
                                        text = "Active",
                                        style = SalkType.captionMedium,
                                        color = c.accent,
                                    )
                                } else {
                                    SalkInlineButton(
                                        text = "Use",
                                        emphasized = true,
                                        onClick = {
                                            haptics.tap()
                                            onSelectModel(entry.id)
                                        },
                                    )
                                }
                                SalkIconButton(
                                    icon = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Delete ${entry.displayName}",
                                    tint = c.danger,
                                    size = 36.dp,
                                    iconSize = 19.dp,
                                    onClick = {
                                        haptics.warning()
                                        pendingDelete = entry
                                    },
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }

    pendingDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = c.sheet,
            titleContentColor = c.inkPrimary,
            textContentColor = c.inkSecondary,
            title = { Text("Delete ${entry.displayName}?") },
            text = { Text("This removes ${entry.formattedSize} from this phone permanently.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        haptics.warning()
                        pendingDelete = null
                        onDeleteModel(entry.id)
                    },
                ) {
                    Text("Delete", color = c.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("Cancel", color = c.inkSecondary)
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomModelPrecheckCard(
    precheck: CustomModelPrecheckResult,
    isLocalImport: Boolean,
    isBusy: Boolean,
    customName: String,
    onCustomNameChange: (String) -> Unit,
    onInstall: () -> Unit,
) {
    val c = SalkTheme.colors
    val green = if (c.isDark) COMPATIBLE_GREEN_DARK else COMPATIBLE_GREEN_LIGHT
    val (verdictLabel, verdictColor) = when (precheck.compatibility) {
        CustomModelCompatibility.COMPATIBLE -> "Compatible" to green
        CustomModelCompatibility.TIGHT_WARNING -> "Tight — may be slow" to c.warning
        CustomModelCompatibility.INCOMPATIBLE -> "Too large / Incompatible" to c.danger
    }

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
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = precheck.suggestedName,
                    style = SalkType.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = c.inkPrimary,
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(verdictColor.copy(alpha = 0.16f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = verdictLabel,
                        style = SalkType.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = verdictColor,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            PrecheckRow(
                label = "GGUF format verified",
                ok = precheck.hasGgufHeader,
                detail = if (precheck.hasGgufHeader) "Valid GGUF" else "Not a GGUF file",
                passColor = green,
            )
            PrecheckRow(
                label = "File size & quantization",
                ok = precheck.fileSizeBytes > 0L,
                detail = buildString {
                    append(precheck.formattedFileSize)
                    if (precheck.quantization.isNotBlank()) append(" · ${precheck.quantization}")
                    if (precheck.parameterEstimate.isNotBlank()) append(" · ${precheck.parameterEstimate}")
                },
                passColor = green,
            )
            PrecheckRow(
                label = "Free storage",
                ok = precheck.freeDiskOk,
                detail = if (precheck.freeDiskOk) "Enough space" else "Not enough free space",
                passColor = green,
            )
            PrecheckRow(
                label = "Device memory fit",
                ok = precheck.compatibility != CustomModelCompatibility.INCOMPATIBLE,
                detail = precheck.ramSummary,
                passColor = if (precheck.compatibility == CustomModelCompatibility.TIGHT_WARNING) c.warning else green,
            )

            precheck.warnings.forEach { warning ->
                Text(
                    text = "• $warning",
                    style = SalkType.caption,
                    color = c.warning,
                )
            }
            precheck.blockingReasons.forEach { reason ->
                Text(
                    text = "• $reason",
                    style = SalkType.caption,
                    color = c.danger,
                )
            }

            if (precheck.isAllowedToInstall) {
                OutlinedTextField(
                    value = customName,
                    onValueChange = onCustomNameChange,
                    enabled = !isBusy,
                    singleLine = true,
                    label = { Text("Display name (optional)") },
                    placeholder = { Text(precheck.suggestedName) },
                    shape = RoundedCornerShape(SalkRadius.card),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = c.accent,
                        unfocusedBorderColor = c.hairline,
                        focusedTextColor = c.inkPrimary,
                        unfocusedTextColor = c.inkPrimary,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            SalkFilledButton(
                text = if (isLocalImport) "Import & add model" else "Download & add model",
                icon = if (isLocalImport) Icons.Rounded.UploadFile else Icons.Rounded.Download,
                enabled = precheck.isAllowedToInstall && !isBusy,
                onClick = onInstall,
            )
        }
    }
}

@Composable
private fun PrecheckRow(
    label: String,
    ok: Boolean,
    detail: String,
    passColor: Color,
) {
    val c = SalkTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.Cancel,
            contentDescription = null,
            tint = if (ok) passColor else c.danger,
            modifier = Modifier.size(16.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = SalkType.captionMedium, color = c.inkPrimary)
            Text(text = detail, style = SalkType.caption, color = c.inkSecondary)
        }
    }
}

@Composable
internal fun ExperimentalTagBadge() {
    val c = SalkTheme.colors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(c.warningSurface)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = "Experimental",
            style = SalkType.caption.copy(fontWeight = FontWeight.SemiBold),
            color = c.warning,
            maxLines = 1,
            softWrap = false,
        )
    }
}
