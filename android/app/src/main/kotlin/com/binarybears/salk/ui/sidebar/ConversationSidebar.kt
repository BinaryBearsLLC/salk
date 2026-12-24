package com.binarybears.salk.ui.sidebar

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Work
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.binarybears.salk.core.domain.ChatTagColor
import com.binarybears.salk.core.domain.ChatTagIcon
import com.binarybears.salk.persistence.ConversationRecord
import com.binarybears.salk.ui.theme.SalkButtonStyle
import com.binarybears.salk.ui.theme.SalkFilledButton
import com.binarybears.salk.ui.theme.SalkHairline
import com.binarybears.salk.ui.theme.SalkIconButton
import com.binarybears.salk.ui.theme.SalkRadius
import com.binarybears.salk.ui.theme.SalkSheet
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import com.binarybears.salk.ui.theme.rememberSalkHaptics
import com.binarybears.salk.viewmodel.AppViewModel
import kotlinx.coroutines.launch
import java.util.Calendar

private enum class DateBucket(val label: String) {
    TODAY("Today"),
    YESTERDAY("Yesterday"),
    LAST_WEEK("Last week"),
    LAST_MONTH("Last month"),
    OLDER("Older"),
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ConversationSidebar(
    appViewModel: AppViewModel,
    onCloseDrawer: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val chatState by appViewModel.chatViewModel.uiState.collectAsState()

    var pendingDelete by remember { mutableStateOf<ConversationRecord?>(null) }
    var organizingConvo by remember { mutableStateOf<ConversationRecord?>(null) }

    val grouped = remember(chatState.filteredConversations) {
        groupByDate(chatState.filteredConversations)
    }

    Column(
        modifier = modifier
            .fillMaxHeight()
            .width(308.dp)
            .background(c.surface)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Top header: Search pill + New Chat button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(SalkRadius.pill))
                    .background(c.canvas)
                    .border(1.dp, c.hairline, RoundedCornerShape(SalkRadius.pill))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = c.inkTertiary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (chatState.searchQuery.isEmpty()) {
                        Text(
                            text = "Search chats",
                            style = SalkType.subbody,
                            color = c.inkTertiary,
                        )
                    }
                    BasicTextField(
                        value = chatState.searchQuery,
                        onValueChange = appViewModel.chatViewModel::setSearchQuery,
                        singleLine = true,
                        textStyle = SalkType.subbody.copy(color = c.inkPrimary),
                        cursorBrush = SolidColor(c.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (chatState.searchQuery.isNotEmpty()) {
                    SalkIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "Clear search",
                        onClick = { appViewModel.chatViewModel.setSearchQuery("") },
                        tint = c.inkTertiary,
                        size = 24.dp,
                        iconSize = 15.dp,
                    )
                }
            }

            SalkIconButton(
                icon = Icons.Rounded.Add,
                contentDescription = "New chat",
                onClick = {
                    appViewModel.chatViewModel.createNewConversation()
                    onCloseDrawer()
                },
                tint = c.onInk,
                background = c.inkPrimary,
                size = 40.dp,
                iconSize = 20.dp,
            )
        }

        // Compact Project / Category filter strip (appears only once at least one project is assigned)
        if (chatState.availableProjects.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item(key = "filter_all") {
                    ProjectFilterPill(
                        label = "All",
                        selected = chatState.selectedProjectFilter == null,
                        onClick = { appViewModel.chatViewModel.setProjectFilter(null) },
                    )
                }
                items(items = chatState.availableProjects, key = { "filter_$it" }) { project ->
                    ProjectFilterPill(
                        label = project,
                        selected = chatState.selectedProjectFilter.equals(project, ignoreCase = true),
                        onClick = { appViewModel.chatViewModel.setProjectFilter(project) },
                    )
                }
            }
        }

        // Conversation list
        if (grouped.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = when {
                        chatState.searchQuery.isNotBlank() -> "No matching chats"
                        chatState.selectedProjectFilter != null -> "No chats in ${chatState.selectedProjectFilter}"
                        else -> "Your chats live only on this phone."
                    },
                    style = SalkType.subbody,
                    color = c.inkTertiary,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                for ((bucket, convos) in grouped) {
                    item(key = "header_${bucket.name}") {
                        Text(
                            text = bucket.label.uppercase(),
                            style = SalkType.overline,
                            color = c.inkTertiary,
                            modifier = Modifier.padding(start = 10.dp, top = 14.dp, bottom = 6.dp),
                        )
                    }
                    items(items = convos, key = { it.id }) { convo ->
                        val isActive = chatState.activeConversation?.id == convo.id
                        val tagTint = resolveChatTagColor(convo.tagColor, c.isDark)
                        val tagVector = resolveChatTagIcon(convo.tagIcon)
                        val hasTagVisual = tagTint != null || tagVector != null

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isActive) c.surfaceSecondary else c.surface)
                                .combinedClickable(
                                    onClick = {
                                        appViewModel.chatViewModel.selectConversation(convo)
                                        onCloseDrawer()
                                    },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        organizingConvo = convo
                                    },
                                )
                                .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (hasTagVisual) {
                                val badgeTint = tagTint ?: c.inkSecondary
                                Box(
                                    modifier = Modifier
                                        .size(24.dp)
                                        .clip(CircleShape)
                                        .background(badgeTint.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (tagVector != null) {
                                        Icon(
                                            imageVector = tagVector,
                                            contentDescription = convo.tagIcon.displayName,
                                            tint = badgeTint,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(badgeTint),
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                            }

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = convo.title,
                                    style = SalkType.subbody.copy(
                                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                    color = c.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!convo.projectName.isNullOrBlank()) {
                                    Text(
                                        text = convo.projectName,
                                        style = SalkType.caption,
                                        color = tagTint ?: c.inkTertiary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            SalkIconButton(
                                icon = Icons.Rounded.DeleteOutline,
                                contentDescription = "Delete ${convo.title}",
                                onClick = { pendingDelete = convo },
                                tint = c.inkTertiary,
                                size = 32.dp,
                                iconSize = 17.dp,
                            )
                        }
                    }
                }
            }
        }

        SalkHairline()

        // Privacy footer + Settings
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    onCloseDrawer()
                    onOpenSettings()
                }
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(text = "Settings", style = SalkType.bodyMedium, color = c.inkPrimary)
                Text(text = "Long-press a chat to tag or group", style = SalkType.caption, color = c.inkTertiary)
            }
            Icon(
                imageVector = Icons.Rounded.Settings,
                contentDescription = null,
                tint = c.inkSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
    }

    organizingConvo?.let { convo ->
        OrganizeChatSheet(
            conversation = convo,
            existingProjects = chatState.availableProjects,
            onDismiss = { organizingConvo = null },
            onSave = { project, color, icon ->
                appViewModel.chatViewModel.updateConversationOrganization(
                    conversationId = convo.id,
                    projectName = project,
                    tagColor = color,
                    tagIcon = icon,
                )
                organizingConvo = null
            },
        )
    }

    pendingDelete?.let { convo ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = c.sheet,
            titleContentColor = c.inkPrimary,
            textContentColor = c.inkSecondary,
            title = { Text("Delete this chat?") },
            text = { Text("“${convo.title}” will be removed from this phone permanently.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        val toDelete = convo
                        pendingDelete = null
                        scope.launch { appViewModel.chatViewModel.deleteConversation(toDelete) }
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

@Composable
private fun ProjectFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val c = SalkTheme.colors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(SalkRadius.pill))
            .background(if (selected) c.inkPrimary else c.canvas)
            .border(1.dp, if (selected) c.inkPrimary else c.hairline, RoundedCornerShape(SalkRadius.pill))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            style = SalkType.captionMedium,
            color = if (selected) c.onInk else c.inkSecondary,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OrganizeChatSheet(
    conversation: ConversationRecord,
    existingProjects: List<String>,
    onDismiss: () -> Unit,
    onSave: (projectName: String?, color: ChatTagColor, icon: ChatTagIcon) -> Unit,
) {
    val c = SalkTheme.colors
    val haptics = rememberSalkHaptics()
    var projectText by remember(conversation.id) { mutableStateOf(conversation.projectName.orEmpty()) }
    var selectedColor by remember(conversation.id) { mutableStateOf(conversation.tagColor) }
    var selectedIcon by remember(conversation.id) { mutableStateOf(conversation.tagIcon) }

    val quickSuggestions = remember(existingProjects) {
        (existingProjects + listOf("Work", "Personal", "Ideas"))
            .distinctBy { it.lowercase() }
            .take(6)
    }

    SalkSheet(onDismissRequest = onDismiss, title = "Organize chat") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Project / Category input + quick pills
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = "PROJECT OR CATEGORY", style = SalkType.overline, color = c.inkTertiary)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.surface)
                        .border(1.dp, c.hairline, RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        if (projectText.isEmpty()) {
                            Text(
                                text = "Optional (e.g. Work, Study, Travel)",
                                style = SalkType.subbody,
                                color = c.inkTertiary,
                            )
                        }
                        BasicTextField(
                            value = projectText,
                            onValueChange = { projectText = it.take(28) },
                            singleLine = true,
                            textStyle = SalkType.subbody.copy(color = c.inkPrimary),
                            cursorBrush = SolidColor(c.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (projectText.isNotEmpty()) {
                        SalkIconButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = "Clear project",
                            onClick = { projectText = "" },
                            tint = c.inkTertiary,
                            size = 24.dp,
                            iconSize = 15.dp,
                        )
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (suggestion in quickSuggestions) {
                        val isChosen = projectText.trim().equals(suggestion, ignoreCase = true)
                        ProjectFilterPill(
                            label = suggestion,
                            selected = isChosen,
                            onClick = {
                                haptics.tick()
                                projectText = if (isChosen) "" else suggestion
                            },
                        )
                    }
                }
            }

            // Simple Solar color picker
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(text = "COLOR", style = SalkType.overline, color = c.inkTertiary)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (option in ChatTagColor.entries) {
                        val isSelected = selectedColor == option
                        val swatch = resolveChatTagColor(option, c.isDark)
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(swatch ?: c.surfaceSecondary)
                                .border(
                                    width = if (isSelected) 2.5.dp else 1.dp,
                                    color = if (isSelected) c.inkPrimary else c.hairline,
                                    shape = CircleShape,
                                )
                                .clickable {
                                    haptics.tick()
                                    selectedColor = option
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            when {
                                option == ChatTagColor.NONE -> Icon(
                                    imageVector = Icons.Rounded.Block,
                                    contentDescription = option.displayName,
                                    tint = c.inkTertiary,
                                    modifier = Modifier.size(16.dp),
                                )
                                isSelected -> Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = option.displayName,
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Simple icon picker
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(text = "ICON", style = SalkType.overline, color = c.inkTertiary)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val activeTint = resolveChatTagColor(selectedColor, c.isDark) ?: c.inkPrimary
                    for (option in ChatTagIcon.entries) {
                        val isSelected = selectedIcon == option
                        val vector = resolveChatTagIcon(option) ?: Icons.Rounded.Block
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isSelected) activeTint.copy(alpha = 0.18f) else c.surface,
                                )
                                .border(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) activeTint else c.hairline,
                                    shape = CircleShape,
                                )
                                .clickable {
                                    haptics.tick()
                                    selectedIcon = option
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = vector,
                                contentDescription = option.displayName,
                                tint = if (isSelected) activeTint else c.inkSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (projectText.isNotBlank() || selectedColor != ChatTagColor.NONE || selectedIcon != ChatTagIcon.NONE) {
                    Box(modifier = Modifier.weight(1f)) {
                        SalkFilledButton(
                            text = "Clear",
                            style = SalkButtonStyle.OUTLINE,
                            onClick = {
                                haptics.warning()
                                onSave(null, ChatTagColor.NONE, ChatTagIcon.NONE)
                            },
                        )
                    }
                }
                Box(modifier = Modifier.weight(1.4f)) {
                    SalkFilledButton(
                        text = "Save",
                        style = SalkButtonStyle.PRIMARY,
                        onClick = {
                            haptics.confirm()
                            onSave(
                                projectText.trim().ifEmpty { null },
                                selectedColor,
                                selectedIcon,
                            )
                        },
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

internal fun resolveChatTagColor(color: ChatTagColor, isDark: Boolean): Color? = when (color) {
    ChatTagColor.NONE -> null
    ChatTagColor.SOLAR -> Color(0xFFFF4D1C)
    ChatTagColor.AMBER -> if (isDark) Color(0xFFF0B429) else Color(0xFFC27D0E)
    ChatTagColor.SAGE -> if (isDark) Color(0xFF4FB286) else Color(0xFF2F7D5A)
    ChatTagColor.SLATE -> if (isDark) Color(0xFF5B9BD5) else Color(0xFF336B9E)
    ChatTagColor.PLUM -> if (isDark) Color(0xFFB388D9) else Color(0xFF7B4F9E)
}

internal fun resolveChatTagIcon(icon: ChatTagIcon): ImageVector? = when (icon) {
    ChatTagIcon.NONE -> null
    ChatTagIcon.FOLDER -> Icons.Rounded.Folder
    ChatTagIcon.WORK -> Icons.Rounded.Work
    ChatTagIcon.CODE -> Icons.Rounded.Code
    ChatTagIcon.IDEA -> Icons.Rounded.Lightbulb
    ChatTagIcon.STUDY -> Icons.Rounded.School
    ChatTagIcon.HOME -> Icons.Rounded.Home
    ChatTagIcon.STAR -> Icons.Rounded.Star
}

private fun groupByDate(conversations: List<ConversationRecord>): List<Pair<DateBucket, List<ConversationRecord>>> {
    val cal = Calendar.getInstance()
    cal.set(Calendar.HOUR_OF_DAY, 0)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
    val startOfToday = cal.timeInMillis
    val dayMs = 86_400_000L
    val startOfYesterday = startOfToday - dayMs
    val startOfWeek = startOfToday - 7L * dayMs
    val startOfMonth = startOfToday - 30L * dayMs

    val buckets = linkedMapOf<DateBucket, MutableList<ConversationRecord>>()
    for (convo in conversations) {
        val bucket = when {
            convo.updatedAtEpochMs >= startOfToday -> DateBucket.TODAY
            convo.updatedAtEpochMs >= startOfYesterday -> DateBucket.YESTERDAY
            convo.updatedAtEpochMs >= startOfWeek -> DateBucket.LAST_WEEK
            convo.updatedAtEpochMs >= startOfMonth -> DateBucket.LAST_MONTH
            else -> DateBucket.OLDER
        }
        buckets.getOrPut(bucket) { mutableListOf() }.add(convo)
    }
    return buckets.entries.map { it.key to it.value }
}
