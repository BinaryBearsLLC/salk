package com.binarybears.salk.ui.sidebar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.binarybears.salk.persistence.ConversationRecord
import com.binarybears.salk.ui.theme.SalkHairline
import com.binarybears.salk.ui.theme.SalkIconButton
import com.binarybears.salk.ui.theme.SalkRadius
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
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

@Composable
fun ConversationSidebar(
    appViewModel: AppViewModel,
    onCloseDrawer: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    val scope = rememberCoroutineScope()
    val chatState by appViewModel.chatViewModel.uiState.collectAsState()

    var pendingDelete by remember { mutableStateOf<ConversationRecord?>(null) }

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
                    text = if (chatState.searchQuery.isNotBlank()) "No matching chats" else "Your chats live only on this phone.",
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
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isActive) c.surfaceSecondary else c.surface)
                                .clickable {
                                    appViewModel.chatViewModel.selectConversation(convo)
                                    onCloseDrawer()
                                }
                                .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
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
                Text(text = "Stored only on this phone", style = SalkType.caption, color = c.inkTertiary)
            }
            Icon(
                imageVector = Icons.Rounded.Settings,
                contentDescription = null,
                tint = c.inkSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
    }

    pendingDelete?.let { convo ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = c.sheet,
            titleContentColor = c.inkPrimary,
            textContentColor = c.inkSecondary,
            title = { Text("Delete this chat?") },
            text = { Text("\"${convo.title}\" will be removed from this phone permanently.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        scope.launch { appViewModel.chatViewModel.deleteConversation(convo) }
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

private fun groupByDate(conversations: List<ConversationRecord>): List<Pair<DateBucket, List<ConversationRecord>>> {
    val cal = Calendar.getInstance()
    cal.set(Calendar.HOUR_OF_DAY, 0)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
    val startOfToday = cal.timeInMillis
    val dayMs = 86_400_000L
    val startOfYesterday = startOfToday - dayMs
    val startOfWeek = startOfToday - 7 * dayMs
    val startOfMonth = startOfToday - 30 * dayMs

    val map = LinkedHashMap<DateBucket, MutableList<ConversationRecord>>()
    for (convo in conversations) {
        val bucket = when {
            convo.updatedAtEpochMs >= startOfToday -> DateBucket.TODAY
            convo.updatedAtEpochMs >= startOfYesterday -> DateBucket.YESTERDAY
            convo.updatedAtEpochMs >= startOfWeek -> DateBucket.LAST_WEEK
            convo.updatedAtEpochMs >= startOfMonth -> DateBucket.LAST_MONTH
            else -> DateBucket.OLDER
        }
        map.getOrPut(bucket) { ArrayList() }.add(convo)
    }
    return DateBucket.entries.mapNotNull { b -> map[b]?.let { b to it } }
}
