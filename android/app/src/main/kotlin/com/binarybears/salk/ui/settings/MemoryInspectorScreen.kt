package com.binarybears.salk.ui.settings

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.binarybears.salk.core.domain.UserMemorySection
import com.binarybears.salk.ui.theme.SalkButtonStyle
import com.binarybears.salk.ui.theme.SalkCardContainer
import com.binarybears.salk.ui.theme.SalkFilledButton
import com.binarybears.salk.ui.theme.SalkHairline
import com.binarybears.salk.ui.theme.SalkIconButton
import com.binarybears.salk.ui.theme.SalkSpace
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import com.binarybears.salk.ui.theme.rememberSalkHaptics
import com.binarybears.salk.viewmodel.AppViewModel

/**
 * Read-only / delete-only inspector for strictly local user memory.
 *
 * The on-device LLM automatically organizes remembered user facts into sections; the user never
 * has to manually maintain or edit a text document, and can remove any individual item, delete
 * an entire section in one tap, or clear all memory.
 */
@Composable
fun MemoryInspectorScreen(
    appViewModel: AppViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    val haptics = rememberSalkHaptics()
    val appState by appViewModel.uiState.collectAsState()
    val sections = appState.memorySections
    val totalItems = sections.sumOf { it.items.size }
    var confirmClearAll by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        appViewModel.refreshMemory()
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
                Column {
                    Text(text = "Inspect memory", style = SalkType.title, color = c.inkPrimary)
                    Text(
                        text = if (totalItems == 0) {
                            "Stored only on this phone"
                        } else {
                            "${sections.size} ${if (sections.size == 1) "section" else "sections"} · $totalItems ${if (totalItems == 1) "memory" else "memories"} · On this phone"
                        },
                        style = SalkType.caption,
                        color = c.inkTertiary,
                    )
                }
            }
        }
        SalkHairline()

        if (sections.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = SalkSpace.pageHorizontal),
                contentAlignment = Alignment.Center,
            ) {
                SalkCardContainer {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Nothing remembered yet",
                            style = SalkType.sectionTitle,
                            color = c.inkPrimary,
                        )
                        Text(
                            text = "As you chat, Salk automatically organizes lasting details about you into sections here—like your preferences, projects, or goals. You never need to edit anything by hand; come back anytime to delete a section or remove a detail.",
                            style = SalkType.subbody,
                            color = c.inkSecondary,
                        )
                        if (!appState.preferences.enableUserMemory) {
                            Text(
                                text = "Personal memory is currently turned off in Settings.",
                                style = SalkType.caption.copy(fontWeight = FontWeight.Medium),
                                color = c.accent,
                            )
                        }
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = SalkSpace.pageHorizontal, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Text(
                    text = "Salk created these sections locally from your chats. Remove any item or delete an entire section anytime.",
                    style = SalkType.subbody,
                    color = c.inkSecondary,
                )

                for (section in sections) {
                    MemorySectionCard(
                        section = section,
                        onDeleteSection = {
                            haptics.warning()
                            appViewModel.deleteMemorySection(section.title)
                        },
                        onDeleteItem = { itemId ->
                            haptics.tap()
                            appViewModel.deleteMemoryItem(itemId)
                        },
                    )
                }

                SalkFilledButton(
                    text = "Clear all memory",
                    onClick = { confirmClearAll = true },
                    style = SalkButtonStyle.OUTLINE,
                )

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            containerColor = c.sheet,
            titleContentColor = c.inkPrimary,
            textContentColor = c.inkSecondary,
            title = { Text("Clear all memory?", style = SalkType.sectionTitle) },
            text = {
                Text(
                    "All remembered sections and details will be permanently removed from this phone. Your chat history won't be affected.",
                    style = SalkType.subbody,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearAll = false
                        appViewModel.deleteAllMemory()
                    },
                ) {
                    Text("Clear all", color = c.danger, style = SalkType.bodyMedium)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearAll = false }) {
                    Text("Cancel", color = c.inkSecondary, style = SalkType.bodyMedium)
                }
            },
        )
    }
}

@Composable
private fun MemorySectionCard(
    section: UserMemorySection,
    onDeleteSection: () -> Unit,
    onDeleteItem: (String) -> Unit,
) {
    val c = SalkTheme.colors
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = section.title.uppercase(),
                    style = SalkType.overline,
                    color = c.inkTertiary,
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(c.surfaceSecondary)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = "${section.items.size}",
                        style = SalkType.caption,
                        color = c.inkSecondary,
                    )
                }
            }
            TextButton(onClick = onDeleteSection) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Delete section ${section.title}",
                    tint = c.danger,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.size(4.dp))
                Text(
                    text = "Delete section",
                    style = SalkType.caption.copy(fontWeight = FontWeight.Medium),
                    color = c.danger,
                )
            }
        }

        SalkCardContainer {
            section.items.forEachIndexed { index, item ->
                if (index > 0) SalkHairline()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = item.fact,
                        style = SalkType.subbody,
                        color = c.inkPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = { onDeleteItem(item.id) },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Remove memory",
                            tint = c.inkTertiary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}
