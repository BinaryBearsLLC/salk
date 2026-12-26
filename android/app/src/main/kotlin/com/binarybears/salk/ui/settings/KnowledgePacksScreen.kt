package com.binarybears.salk.ui.settings

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.binarybears.salk.BuildConfig
import com.binarybears.salk.core.catalog.ByteFormatting
import com.binarybears.salk.core.domain.KnowledgeChunk
import com.binarybears.salk.core.domain.KnowledgePack
import com.binarybears.salk.ui.theme.SalkCardContainer
import com.binarybears.salk.ui.theme.SalkFilledButton
import com.binarybears.salk.ui.theme.SalkHairline
import com.binarybears.salk.ui.theme.SalkIconButton
import com.binarybears.salk.ui.theme.SalkInlineButton
import com.binarybears.salk.ui.theme.SalkNoticeCard
import com.binarybears.salk.ui.theme.SalkSectionHeader
import com.binarybears.salk.ui.theme.SalkSheet
import com.binarybears.salk.ui.theme.SalkSpace
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import com.binarybears.salk.ui.theme.rememberSalkHaptics
import com.binarybears.salk.viewmodel.AppViewModel
import kotlinx.coroutines.launch
import java.util.Locale

private val KNOWLEDGE_DOCUMENT_MIME_TYPES = arrayOf(
    "application/pdf",
    "text/plain",
    "text/markdown",
    "application/json",
    "*/*",
)

/**
 * Offline Knowledge Packs manager: import local PDF, Markdown, or text manuals via Android's
 * Storage Access Framework (SAF), enable/disable packs for local `search_knowledge` lookup,
 * inspect digested sections read-only, or remove packs permanently from this phone.
 */
@Composable
fun KnowledgePacksScreen(
    appViewModel: AppViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    val context = LocalContext.current
    val haptics = rememberSalkHaptics()
    val scope = rememberCoroutineScope()
    val appState by appViewModel.uiState.collectAsState()
    val packs = appState.knowledgePacks
    val activeCount = packs.count { it.enabled }
    val totalBytes = packs.sumOf { it.sizeBytes }

    var inspectingPack by remember { mutableStateOf<KnowledgePack?>(null) }
    var inspectedChunks by remember { mutableStateOf<List<KnowledgeChunk>>(emptyList()) }
    var isLoadingChunks by remember { mutableStateOf(false) }
    var packPendingDelete by remember { mutableStateOf<KnowledgePack?>(null) }
    var shareError by remember { mutableStateOf<String?>(null) }

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val imported = appViewModel.importKnowledgeUri(uri)
                if (imported != null) {
                    haptics.confirm()
                } else {
                    haptics.warning()
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        appViewModel.refreshKnowledgePacks()
    }

    LaunchedEffect(inspectingPack?.id) {
        val target = inspectingPack
        if (target == null) {
            inspectedChunks = emptyList()
            isLoadingChunks = false
        } else {
            isLoadingChunks = true
            inspectedChunks = appViewModel.loadKnowledgeChunks(target.id)
            isLoadingChunks = false
        }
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
                    onClick = {
                        haptics.tap()
                        onBack()
                    },
                )
                Column {
                    Text(text = "My manuals & guides", style = SalkType.title, color = c.inkPrimary)
                    Text(
                        text = if (packs.isEmpty()) {
                            "Offline manuals · On this phone"
                        } else {
                            "$activeCount active · ${ByteFormatting.formatBytes(totalBytes)} · On this phone"
                        },
                        style = SalkType.caption,
                        color = c.inkTertiary,
                    )
                }
            }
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
            SalkFilledButton(
                text = if (appState.isImportingKnowledgePack) {
                    "Preparing manual…"
                } else {
                    "Add manual (.pdf, .md, .txt, .salkpack)"
                },
                icon = Icons.Rounded.UploadFile,
                enabled = !appState.isImportingKnowledgePack,
                onClick = {
                    haptics.tap()
                    documentPickerLauncher.launch(KNOWLEDGE_DOCUMENT_MIME_TYPES)
                },
            )

            if (appState.isImportingKnowledgePack) {
                SalkCardContainer {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        CircularProgressIndicator(
                            color = c.accent,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(20.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Preparing manual locally…",
                                style = SalkType.bodyMedium,
                                color = c.inkPrimary,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Reading pages and organizing sections privately on this phone.",
                                style = SalkType.caption,
                                color = c.inkSecondary,
                            )
                        }
                    }
                }
            }

            val importError = appState.knowledgeImportError
            if (!importError.isNullOrBlank()) {
                SalkNoticeCard(
                    title = "Couldn't add manual",
                    body = importError,
                    isDanger = true,
                    onDismiss = {
                        haptics.tap()
                        appViewModel.dismissKnowledgeImportError()
                    },
                )
            }

            if (!shareError.isNullOrBlank()) {
                SalkNoticeCard(
                    title = "Couldn't share manual",
                    body = shareError!!,
                    isDanger = true,
                    onDismiss = {
                        haptics.tap()
                        shareError = null
                    },
                )
            }

            if (packs.isEmpty()) {
                SalkCardContainer {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Offline manuals & guides",
                            style = SalkType.sectionTitle,
                            color = c.inkPrimary,
                        )
                        Text(
                            text = "Add PDF, Markdown, or text guides—like mountain survival handbooks, first aid manuals, or field references. Salk organizes every section locally on this phone so answers stay grounded and cite your manuals even in Airplane Mode, with zero cloud.",
                            style = SalkType.subbody,
                            color = c.inkSecondary,
                        )
                    }
                }
            } else {
                Text(
                    text = "Active manuals are searched privately on this phone whenever you ask about their topics—even in Airplane Mode.",
                    style = SalkType.subbody,
                    color = c.inkSecondary,
                )

                Column {
                    SalkSectionHeader(title = "Saved manuals")
                    SalkCardContainer {
                        packs.forEachIndexed { index, pack ->
                            if (index > 0) SalkHairline()
                            KnowledgePackRow(
                                pack = pack,
                                onToggleEnabled = { next ->
                                    haptics.tick()
                                    scope.launch {
                                        appViewModel.setKnowledgePackEnabled(pack.id, next)
                                    }
                                },
                                onInspect = {
                                    haptics.tap()
                                    inspectingPack = pack
                                },
                                onShare = {
                                    haptics.tap()
                                    shareError = null
                                    scope.launch {
                                        val exported = appViewModel.exportKnowledgePackFile(pack.id, context.cacheDir)
                                        exported.onSuccess { file ->
                                            runCatching {
                                                val authority = "${BuildConfig.APPLICATION_ID}.fileprovider"
                                                val uri = FileProvider.getUriForFile(context, authority, file)
                                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                    type = "application/octet-stream"
                                                    putExtra(Intent.EXTRA_STREAM, uri)
                                                    putExtra(Intent.EXTRA_SUBJECT, "${pack.title} (.salkpack)")
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                val chooser = Intent.createChooser(shareIntent, "Share ${pack.title}").apply {
                                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                }
                                                context.startActivity(chooser)
                                            }.onFailure { err ->
                                                shareError = err.message ?: "Unable to open Android share sheet."
                                            }
                                        }.onFailure { err ->
                                            shareError = err.message ?: "Couldn't export this manual."
                                        }
                                    }
                                },
                                onRequestDelete = {
                                    haptics.warning()
                                    packPendingDelete = pack
                                },
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    val currentInspectPack = inspectingPack
    if (currentInspectPack != null) {
        SalkSheet(
            onDismissRequest = {
                haptics.tap()
                inspectingPack = null
            },
            title = currentInspectPack.title,
        ) {
            val badge = formatSourceBadge(currentInspectPack.sourceType)
            val sectionCount = currentInspectPack.sectionTitles.size
            val summary = buildString {
                append(badge)
                append(" · ")
                append("${currentInspectPack.chunkCount} ${if (currentInspectPack.chunkCount == 1) "passage" else "passages"}")
                if (sectionCount > 0) {
                    append(" · ")
                    append("$sectionCount ${if (sectionCount == 1) "section" else "sections"}")
                }
                append(" · ")
                append(ByteFormatting.formatBytes(currentInspectPack.sizeBytes))
            }
            Text(
                text = summary,
                style = SalkType.caption,
                color = c.inkTertiary,
            )
            Spacer(modifier = Modifier.height(12.dp))

            if (isLoadingChunks) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = c.accent,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(24.dp),
                    )
                }
            } else if (inspectedChunks.isEmpty()) {
                Text(
                    text = "No indexed passages found in this pack.",
                    style = SalkType.subbody,
                    color = c.inkSecondary,
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    inspectedChunks.forEachIndexed { idx, chunk ->
                        if (idx > 0) SalkHairline()
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = chunk.sectionHeading.ifBlank { "Passage ${idx + 1}" },
                                    style = SalkType.subbody.copy(fontWeight = FontWeight.SemiBold),
                                    color = c.inkPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                chunk.pageNumber?.let { page ->
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(c.surfaceSecondary)
                                            .padding(horizontal = 7.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = "p. $page",
                                            style = SalkType.caption,
                                            color = c.inkSecondary,
                                        )
                                    }
                                }
                            }
                            Text(
                                text = chunk.content,
                                style = SalkType.caption,
                                color = c.inkSecondary,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    val pendingDelete = packPendingDelete
    if (pendingDelete != null) {
        AlertDialog(
            onDismissRequest = { packPendingDelete = null },
            containerColor = c.sheet,
            titleContentColor = c.inkPrimary,
            textContentColor = c.inkSecondary,
            title = { Text("Delete \"${pendingDelete.title}\"?", style = SalkType.sectionTitle) },
            text = {
                Text(
                    "This knowledge pack and all ${pendingDelete.chunkCount} indexed ${if (pendingDelete.chunkCount == 1) "passage" else "passages"} will be permanently removed from this phone.",
                    style = SalkType.subbody,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        haptics.warning()
                        val targetId = pendingDelete.id
                        packPendingDelete = null
                        if (inspectingPack?.id == targetId) inspectingPack = null
                        scope.launch { appViewModel.deleteKnowledgePack(targetId) }
                    },
                ) {
                    Text("Delete", color = c.danger, style = SalkType.bodyMedium)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        haptics.tap()
                        packPendingDelete = null
                    },
                ) {
                    Text("Cancel", color = c.inkSecondary, style = SalkType.bodyMedium)
                }
            },
        )
    }
}

@Composable
private fun KnowledgePackRow(
    pack: KnowledgePack,
    onToggleEnabled: (Boolean) -> Unit,
    onInspect: () -> Unit,
    onShare: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val c = SalkTheme.colors
    val badgeText = formatSourceBadge(pack.sourceType)
    val chunkLabel = "${pack.chunkCount} ${if (pack.chunkCount == 1) "passage" else "passages"}"
    val sectionCount = pack.sectionTitles.size
    val metaText = buildString {
        append(chunkLabel)
        if (sectionCount > 0) {
            append(" · $sectionCount ${if (sectionCount == 1) "section" else "sections"}")
        }
        append(" · ${ByteFormatting.formatBytes(pack.sizeBytes)}")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onInspect)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = pack.title,
                        style = SalkType.bodyMedium,
                        color = if (pack.enabled) c.inkPrimary else c.inkSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (pack.enabled) c.accent.copy(alpha = 0.14f) else c.surfaceSecondary)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = badgeText,
                            style = SalkType.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = if (pack.enabled) c.accent else c.inkTertiary,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = metaText,
                    style = SalkType.caption,
                    color = c.inkSecondary,
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
                checked = pack.enabled,
                onCheckedChange = onToggleEnabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = c.onAccent,
                    checkedTrackColor = c.accent,
                    uncheckedThumbColor = c.inkSecondary,
                    uncheckedTrackColor = c.surfaceSecondary,
                    uncheckedBorderColor = c.hairline,
                ),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SalkInlineButton(
                text = "Inspect sections",
                onClick = onInspect,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SalkIconButton(
                    icon = Icons.Rounded.Share,
                    contentDescription = "Share ${pack.title}",
                    onClick = onShare,
                    tint = c.inkSecondary,
                    size = 36.dp,
                    iconSize = 19.dp,
                )
                SalkIconButton(
                    icon = Icons.Rounded.DeleteOutline,
                    contentDescription = "Delete ${pack.title}",
                    onClick = onRequestDelete,
                    tint = c.danger,
                    size = 36.dp,
                    iconSize = 19.dp,
                )
            }
        }
    }
}

private fun formatSourceBadge(sourceType: String): String {
    val clean = sourceType.trim().lowercase(Locale.ROOT)
    return when (clean) {
        "pdf" -> "PDF"
        "md", "markdown" -> "MD"
        "txt", "text" -> "TXT"
        "salkpack", "json" -> "PACK"
        else -> clean.uppercase(Locale.ROOT).ifEmpty { "TXT" }
    }
}
