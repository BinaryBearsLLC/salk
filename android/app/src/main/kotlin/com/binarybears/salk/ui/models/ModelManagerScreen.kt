package com.binarybears.salk.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.binarybears.salk.core.catalog.ByteFormatting
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.catalog.ModelCategory
import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.downloads.DownloadState
import com.binarybears.salk.ui.settings.ExperimentalTagBadge
import com.binarybears.salk.ui.theme.SalkButtonStyle
import com.binarybears.salk.ui.theme.SalkCardContainer
import com.binarybears.salk.ui.theme.SalkFilledButton
import com.binarybears.salk.ui.theme.SalkHairline
import com.binarybears.salk.ui.theme.SalkIconButton
import com.binarybears.salk.ui.theme.SalkInlineButton
import com.binarybears.salk.ui.theme.SalkNoticeCard
import com.binarybears.salk.ui.theme.SalkRadius
import com.binarybears.salk.ui.theme.SalkSectionHeader
import com.binarybears.salk.ui.theme.SalkSpace
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import com.binarybears.salk.viewmodel.AppViewModel
import com.binarybears.salk.viewmodel.ModelManagerUiState
import kotlinx.coroutines.launch

@Composable
fun ModelManagerScreen(
    appViewModel: AppViewModel,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    val scope = rememberCoroutineScope()
    val state by appViewModel.modelManagerViewModel.uiState.collectAsState()

    var pendingMobileDataModel by remember { mutableStateOf<ModelDescriptor?>(null) }
    var pendingDeleteModel by remember { mutableStateOf<ModelDescriptor?>(null) }
    var confirmDeleteAll by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        appViewModel.modelManagerViewModel.refresh()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(c.canvas)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = SalkSpace.pageHorizontal, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = "Models", style = SalkType.title, color = c.inkPrimary)
            SalkIconButton(
                icon = Icons.Rounded.Close,
                contentDescription = "Close models",
                onClick = onClose,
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
            // Storage overview card
            SalkCardContainer {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text(text = "Models on this phone", style = SalkType.caption, color = c.inkSecondary)
                            Text(
                                text = ByteFormatting.formatShort(state.storageSummary.modelsBytes),
                                style = SalkType.title,
                                color = c.inkPrimary,
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(text = "Free space", style = SalkType.caption, color = c.inkSecondary)
                            Text(
                                text = ByteFormatting.formatShort(state.storageSummary.freeDiskBytes),
                                style = SalkType.title,
                                color = c.inkPrimary,
                            )
                        }
                    }
                    if (state.storageSummary.kvCacheBytes > 0L) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Temporary cache: ${ByteFormatting.formatBytes(state.storageSummary.kvCacheBytes)}",
                            style = SalkType.caption,
                            color = c.inkTertiary,
                        )
                    }
                }
            }

            if (state.isOffline) {
                SalkNoticeCard(
                    title = "You're offline",
                    body = "Installed models keep working normally. Connect to the internet to download new ones.",
                )
            } else if (state.isWaitingForWiFi) {
                SalkNoticeCard(
                    title = "Waiting for Wi-Fi",
                    body = "Downloads are paused on mobile data to protect your plan.",
                    actions = {
                        SalkInlineButton(
                            text = "Use mobile data",
                            emphasized = true,
                            onClick = {
                                val models = state.pendingDownloadIDs.mapNotNull { ModelCatalog.model(it) }
                                scope.launch {
                                    appViewModel.modelManagerViewModel.requestDownloads(models, allowMobileData = true)
                                }
                            },
                        )
                    },
                )
            }

            val err = state.errorMessage ?: state.diskWarningMessage
            if (!err.isNullOrBlank()) {
                SalkNoticeCard(
                    body = err,
                    isDanger = true,
                    onDismiss = { appViewModel.modelManagerViewModel.dismissMessages() },
                )
            }

            // Grouped categories
            for (category in ModelCategory.entries) {
                Column {
                    SalkSectionHeader(title = category.displayName)
                    SalkCardContainer {
                        val models = if (category == ModelCategory.CHAT) {
                            state.allChatModels
                        } else {
                            ModelCatalog.models(category)
                        }
                        models.forEachIndexed { idx, model ->
                            ModelRow(
                                model = model,
                                state = state,
                                onDownload = {
                                    if (state.isOnMobileData && !state.allowsMobileData) {
                                        pendingMobileDataModel = model
                                    } else {
                                        scope.launch { appViewModel.modelManagerViewModel.startDownload(model) }
                                    }
                                },
                                onPause = { scope.launch { appViewModel.modelManagerViewModel.pauseDownload(model) } },
                                onResume = {
                                    if (state.isOnMobileData && !state.allowsMobileData) {
                                        pendingMobileDataModel = model
                                    } else {
                                        scope.launch { appViewModel.modelManagerViewModel.resumeDownload(model) }
                                    }
                                },
                                onCancel = { scope.launch { appViewModel.modelManagerViewModel.cancelDownload(model) } },
                                onUse = {
                                    scope.launch {
                                        if (model.isCustom) {
                                            appViewModel.selectCustomModel(model.id)
                                        } else {
                                            appViewModel.modelManagerViewModel.selectModel(model)
                                        }
                                    }
                                },
                                onDelete = { pendingDeleteModel = model },
                            )
                            if (idx < models.lastIndex) SalkHairline()
                        }
                    }
                }
            }

            if (state.installedModels.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                SalkFilledButton(
                    text = "Remove all downloaded models",
                    style = SalkButtonStyle.OUTLINE,
                    onClick = { confirmDeleteAll = true },
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    pendingMobileDataModel?.let { model ->
        AlertDialog(
            onDismissRequest = { pendingMobileDataModel = null },
            containerColor = c.sheet,
            titleContentColor = c.inkPrimary,
            textContentColor = c.inkSecondary,
            title = { Text("Download over mobile data?") },
            text = {
                Text("${model.friendlyName} is ${model.shortSize}. Downloading without Wi-Fi will use your mobile data plan.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingMobileDataModel = null
                        scope.launch {
                            appViewModel.modelManagerViewModel.requestDownloads(listOf(model), allowMobileData = true)
                        }
                    },
                ) {
                    Text("Download", color = c.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingMobileDataModel = null }) {
                    Text("Wait for Wi-Fi", color = c.inkSecondary)
                }
            },
        )
    }

    pendingDeleteModel?.let { model ->
        AlertDialog(
            onDismissRequest = { pendingDeleteModel = null },
            containerColor = c.sheet,
            titleContentColor = c.inkPrimary,
            textContentColor = c.inkSecondary,
            title = { Text("Remove ${model.friendlyName}?") },
            text = {
                Text("This frees ${model.shortSize} on your phone. You can download it again anytime.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteModel = null
                        scope.launch {
                            if (model.isCustom) {
                                appViewModel.deleteCustomModel(model.id)
                            } else {
                                appViewModel.modelManagerViewModel.deleteModel(model)
                            }
                        }
                    },
                ) {
                    Text("Remove", color = c.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteModel = null }) {
                    Text("Cancel", color = c.inkSecondary)
                }
            },
        )
    }

    if (confirmDeleteAll) {
        AlertDialog(
            onDismissRequest = { confirmDeleteAll = false },
            containerColor = c.sheet,
            titleContentColor = c.inkPrimary,
            textContentColor = c.inkSecondary,
            title = { Text("Remove all downloaded models?") },
            text = {
                Text("Your chats stay saved on this phone, but you'll need to download a model again to send new messages.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDeleteAll = false
                        scope.launch { appViewModel.modelManagerViewModel.deleteAllModels() }
                    },
                ) {
                    Text("Remove all", color = c.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteAll = false }) {
                    Text("Cancel", color = c.inkSecondary)
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelRow(
    model: ModelDescriptor,
    state: ModelManagerUiState,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onUse: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = SalkTheme.colors
    val dlState = state.state(model)
    val isSelected = state.isSelected(model)
    val isLoaded = state.loadedChatModelID == model.id ||
        state.loadedSTTModelID == model.id ||
        state.loadedTTSModelID == model.id

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = model.friendlyName,
                        style = SalkType.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = c.inkPrimary,
                    )
                    if (model.isCustom) {
                        ExperimentalTagBadge()
                    }
                    if (isSelected && dlState.isInstalled) {
                        Text(
                            text = if (isLoaded) "In memory" else "Active",
                            style = SalkType.overline,
                            color = c.accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(SalkRadius.pill))
                                .background(c.accent.copy(alpha = 0.14f))
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${model.displayName} · ${model.shortSize}",
                    style = SalkType.caption,
                    color = c.inkTertiary,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = model.summary,
                    style = SalkType.subbody,
                    color = c.inkSecondary,
                )
            }
        }

        if (dlState is DownloadState.Downloading || dlState is DownloadState.Paused || dlState is DownloadState.Verifying || dlState is DownloadState.Queued) {
            Spacer(modifier = Modifier.height(12.dp))
            DownloadProgressBar(
                fraction = dlState.fractionCompleted,
                isPaused = dlState is DownloadState.Paused,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = dlState.formattedProgressSummary,
                style = SalkType.caption,
                color = c.inkSecondary,
            )
        } else if (dlState is DownloadState.Failed) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = dlState.message,
                style = SalkType.caption,
                color = c.danger,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (dlState) {
                is DownloadState.NotInstalled -> {
                    SalkInlineButton(
                        text = "Download",
                        emphasized = true,
                        enabled = !state.isOffline,
                        onClick = onDownload,
                    )
                }
                is DownloadState.Queued, is DownloadState.Downloading -> {
                    SalkInlineButton(text = "Pause", onClick = onPause)
                    SalkInlineButton(text = "Cancel", destructive = true, onClick = onCancel)
                }
                is DownloadState.Paused -> {
                    SalkInlineButton(
                        text = "Resume",
                        emphasized = true,
                        enabled = !state.isOffline,
                        onClick = onResume,
                    )
                    SalkInlineButton(text = "Cancel", destructive = true, onClick = onCancel)
                }
                is DownloadState.Verifying -> {
                    Text(text = "Checking file…", style = SalkType.caption, color = c.inkSecondary)
                }
                is DownloadState.Failed -> {
                    SalkInlineButton(
                        text = if (dlState.canResume) "Resume" else "Retry",
                        emphasized = true,
                        enabled = !state.isOffline,
                        onClick = onResume,
                    )
                    if (dlState.resumableBytes > 0L) {
                        SalkInlineButton(text = "Cancel", destructive = true, onClick = onCancel)
                    }
                }
                is DownloadState.Installed -> {
                    if (!isSelected) {
                        SalkInlineButton(text = "Use", emphasized = true, onClick = onUse)
                    }
                    SalkInlineButton(text = "Remove", destructive = true, onClick = onDelete)
                }
            }
        }
    }
}
