package com.binarybears.salk.ui.chat

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.binarybears.salk.core.catalog.ByteFormatting
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.MessageRole
import com.binarybears.salk.core.domain.StarterPrompts
import com.binarybears.salk.core.protocols.SalkRuntimeError
import com.binarybears.salk.core.sun.SunMode
import com.binarybears.salk.ui.models.DownloadProgressBar
import com.binarybears.salk.ui.models.DownloadText
import com.binarybears.salk.ui.theme.SalkButtonStyle
import com.binarybears.salk.ui.theme.SalkFilledButton
import com.binarybears.salk.ui.theme.SalkHairline
import com.binarybears.salk.ui.theme.SalkInlineButton
import com.binarybears.salk.ui.theme.SalkNoticeCard
import com.binarybears.salk.ui.theme.SalkQuietButton
import com.binarybears.salk.ui.theme.SalkRadius
import com.binarybears.salk.ui.theme.SalkSheet
import com.binarybears.salk.ui.theme.SalkSpace
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import com.binarybears.salk.ui.theme.SunView
import com.binarybears.salk.ui.theme.rememberReduceMotion
import com.binarybears.salk.ui.theme.rememberSalkHaptics
import com.binarybears.salk.viewmodel.AppViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

@Composable
fun ChatScreen(
    appViewModel: AppViewModel,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    val haptics = rememberSalkHaptics()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val appState by appViewModel.uiState.collectAsState()
    val chatState by appViewModel.chatViewModel.uiState.collectAsState()
    val modelState by appViewModel.modelManagerViewModel.uiState.collectAsState()
    val voiceState by appViewModel.voiceLoopViewModel.uiState.collectAsState()

    var showSummarySheet by remember { mutableStateOf(false) }
    var showLongChatSheet by remember { mutableStateOf(false) }
    var showVoiceDownloadSheet by remember { mutableStateOf(false) }
    var showMicPermissionSheet by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val messages = chatState.messages
    val lastAssistantIndex = remember(messages) {
        messages.indexOfLast { it.role == MessageRole.ASSISTANT }
    }

    // Smart auto-scroll while streaming and upon completion when the user is near the bottom.
    val lastContentLen = messages.lastOrNull()?.content?.length ?: 0
    val lastThinkingLen = messages.lastOrNull()?.thinkingContent?.length ?: 0
    LaunchedEffect(messages.size, lastContentLen, lastThinkingLen, chatState.isGenerating) {
        if (messages.isEmpty()) return@LaunchedEffect
        val total = listState.layoutInfo.totalItemsCount
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        val nearBottom = total <= 1 || lastVisible >= total - 3
        if (nearBottom) {
            listState.scrollToItem(index = maxOf(0, total - 1), scrollOffset = Int.MAX_VALUE / 2)
        }
    }

    // Open mic sheet if dictation hit permission denied.
    LaunchedEffect(voiceState.dictationErrorMessage) {
        if (voiceState.dictationErrorMessage == SalkRuntimeError.AudioPermissionDenied.message) {
            showMicPermissionSheet = true
            appViewModel.voiceLoopViewModel.dismissDictationError()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(c.canvas),
    ) {
        Box(modifier = Modifier.weight(1f)) {
            if (messages.isEmpty()) {
                EmptyChatState(
                    conversationKey = chatState.activeConversation?.id ?: "new",
                    isMissingChatModel = modelState.isMissingChatModel,
                    isUserTyping = chatState.draftText.isNotBlank(),
                    onOpenModels = { appViewModel.setModelManagerPresented(true) },
                    onSelectStarter = { prompt ->
                        scope.launch { appViewModel.chatViewModel.sendMessage(prompt) }
                    },
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = SalkSpace.pageHorizontal,
                        end = SalkSpace.pageHorizontal,
                        top = 12.dp,
                        bottom = 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    itemsIndexed(
                        items = messages,
                        key = { _, turn -> turn.id },
                    ) { index, turn ->
                        if (chatState.memory.firstRememberedID == turn.id) {
                            MemoryNoteRow(
                                hasSummary = !chatState.memory.summary.isNullOrBlank(),
                                onTapSummary = { showSummarySheet = true },
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                        }

                        if (turn.role == MessageRole.USER) {
                            UserMessageRow(turn = turn)
                        } else {
                            AssistantMessageRow(
                                turn = turn,
                                preparation = if (turn.isStreaming) chatState.preparation else null,
                                toolStatus = if (turn.isStreaming) chatState.activeToolStatus else null,
                                thinkingStartedAtMs = if (turn.isStreaming) chatState.thinkingStartedAtMs else null,
                                isLastAssistantMessage = index == lastAssistantIndex,
                                canRegenerate = chatState.canRegenerate,
                                isLoadingReadAloud = chatState.loadingReadAloudMessageID == turn.id,
                                isSpeaking = chatState.speakingMessageID == turn.id,
                                speakingBlockID = chatState.speakingBlockID,
                                isCopied = chatState.copiedMessageID == turn.id,
                                showsSpeed = appState.preferences.showsSpeed,
                                onCopy = {
                                    haptics.confirm()
                                    appViewModel.chatViewModel.copyMessage(turn)
                                },
                                onToggleReadAloud = {
                                    haptics.tap()
                                    if (!modelState.hasInstalledTTSModel) {
                                        showVoiceDownloadSheet = true
                                    } else {
                                        scope.launch { appViewModel.chatViewModel.toggleReadAloud(turn) }
                                    }
                                },
                                onRegenerate = {
                                    haptics.tap()
                                    scope.launch { appViewModel.chatViewModel.regenerateLastResponse() }
                                },
                            )
                        }
                    }

                    if (chatState.isCompacting) {
                        item(key = "compacting_row") {
                            Text(
                                text = "Summing up earlier messages to keep this chat nimble…",
                                style = SalkType.caption,
                                color = c.inkTertiary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    if (chatState.isLastMessageUnanswered) {
                        item(key = "unanswered_notice") {
                            SalkNoticeCard(
                                body = "Salk didn't finish answering your last message.",
                                actions = {
                                    SalkInlineButton(
                                        text = "Try again",
                                        emphasized = true,
                                        onClick = { scope.launch { appViewModel.chatViewModel.regenerateLastResponse() } },
                                    )
                                },
                            )
                        }
                    }

                    if (chatState.needsLongChatChoice) {
                        item(key = "long_chat_notice") {
                            SalkNoticeCard(
                                title = "This chat is getting long",
                                body = "You can start a fresh chat or let Salk drop the oldest messages so replies stay sharp.",
                                actions = {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        SalkInlineButton(
                                            text = "New chat",
                                            emphasized = true,
                                            onClick = { appViewModel.chatViewModel.createNewConversation() },
                                        )
                                        SalkInlineButton(
                                            text = "Manage",
                                            onClick = { showLongChatSheet = true },
                                        )
                                    }
                                },
                            )
                        }
                    }

                    if (!appState.isVoiceHintDismissed &&
                        messages.size >= 2 &&
                        !chatState.isGenerating &&
                        !modelState.hasInstalledVoicePack
                    ) {
                        item(key = "voice_hint_notice") {
                            SalkNoticeCard(
                                title = "You can also talk to Salk",
                                body = "Download Salk's offline voice pack (${ByteFormatting.formatShort(ModelCatalog.voicePack.sumOf { it.downloadSize })}) to dictate or have hands-free voice conversations.",
                                onDismiss = { appViewModel.dismissVoiceHint() },
                                actions = {
                                    SalkInlineButton(
                                        text = "Set up voice",
                                        emphasized = true,
                                        onClick = {
                                            appViewModel.dismissVoiceHint()
                                            showVoiceDownloadSheet = true
                                        },
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }

        val bannerError = chatState.errorBannerMessage ?: voiceState.dictationErrorMessage
        if (!bannerError.isNullOrBlank()) {
            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                SalkNoticeCard(
                    body = bannerError,
                    isDanger = true,
                    onDismiss = {
                        appViewModel.chatViewModel.dismissErrorBanner()
                        appViewModel.voiceLoopViewModel.dismissDictationError()
                    },
                )
            }
        }

        ComposerBar(
            draftText = chatState.draftText,
            onDraftChange = appViewModel.chatViewModel::setDraftText,
            isGenerating = chatState.isGenerating,
            enableThinking = appState.preferences.enableThinking,
            supportsThinking = appState.preferences.resolvedChatModel.supportsThinking,
            visibleContextFraction = chatState.visibleContextFraction,
            isPushToTalkRecording = voiceState.isPushToTalkRecording,
            audioLevel = voiceState.audioLevel,
            hasInstalledChatModel = modelState.hasInstalledChatModel,
            onSend = { scope.launch { appViewModel.chatViewModel.sendDraft() } },
            onStop = { scope.launch { appViewModel.chatViewModel.cancelGeneration() } },
            onToggleThinking = appViewModel::toggleThinking,
            onTapContextDisc = { showLongChatSheet = true },
            onStartDictation = {
                if (!modelState.hasInstalledSTTModel) {
                    showVoiceDownloadSheet = true
                } else {
                    scope.launch { appViewModel.voiceLoopViewModel.startPushToTalk() }
                }
            },
            onFinishDictation = { scope.launch { appViewModel.voiceLoopViewModel.finishPushToTalk() } },
            onCancelDictation = { scope.launch { appViewModel.voiceLoopViewModel.cancelPushToTalk() } },
            onOpenVoiceLoop = {
                if (!modelState.hasInstalledVoicePack) {
                    showVoiceDownloadSheet = true
                } else {
                    appViewModel.setVoiceSheetPresented(true)
                }
            },
        )
    }

    // Bottom sheet: what Salk remembers from earlier in a compacted chat.
    if (showSummarySheet) {
        SalkSheet(
            onDismissRequest = { showSummarySheet = false },
            title = "What Salk remembers",
        ) {
            Text(
                text = "To keep long chats fast on your phone, Salk wrote down these notes from the earlier messages above.",
                style = SalkType.subbody,
                color = c.inkSecondary,
            )
            Spacer(modifier = Modifier.height(14.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(SalkRadius.card))
                    .background(c.surface)
                    .border(1.dp, c.hairline, RoundedCornerShape(SalkRadius.card))
                    .padding(14.dp),
            ) {
                Text(
                    text = chatState.memory.summary.orEmpty(),
                    style = SalkType.body,
                    color = c.inkPrimary,
                )
            }
            Spacer(modifier = Modifier.height(18.dp))
            SalkFilledButton(text = "Done", onClick = { showSummarySheet = false })
        }
    }

    // Bottom sheet: long-chat controls when tapping the context disc or notice.
    if (showLongChatSheet) {
        val pct = (chatState.contextBudget.fractionUsed * 100.0).toInt().coerceIn(0, 100)
        SalkSheet(
            onDismissRequest = { showLongChatSheet = false },
            title = "Chat memory ($pct% full)",
        ) {
            Text(
                text = "Salk reads this conversation directly in your phone's memory. Starting a fresh chat or summing up older messages keeps answers quick.",
                style = SalkType.subbody,
                color = c.inkSecondary,
            )
            Spacer(modifier = Modifier.height(18.dp))
            SalkFilledButton(
                text = "Start a new chat",
                onClick = {
                    showLongChatSheet = false
                    appViewModel.chatViewModel.createNewConversation()
                },
            )
            if (chatState.canMakeRoom) {
                Spacer(modifier = Modifier.height(10.dp))
                SalkFilledButton(
                    text = "Sum up earlier messages",
                    style = SalkButtonStyle.NEUTRAL,
                    onClick = {
                        showLongChatSheet = false
                        scope.launch { appViewModel.chatViewModel.makeRoom() }
                    },
                )
                Spacer(modifier = Modifier.height(10.dp))
                SalkFilledButton(
                    text = "Forget oldest messages",
                    style = SalkButtonStyle.OUTLINE,
                    onClick = {
                        showLongChatSheet = false
                        scope.launch { appViewModel.chatViewModel.forgetOldestMessages() }
                    },
                )
            }
        }
    }

    // Bottom sheet: microphone permission explanation + Android Settings shortcut.
    if (showMicPermissionSheet) {
        SalkSheet(
            onDismissRequest = { showMicPermissionSheet = false },
            title = "Microphone access is off",
        ) {
            Text(
                text = "Salk listens entirely on this phone and never sends audio anywhere. Allow microphone access in Android Settings to dictate or talk.",
                style = SalkType.body,
                color = c.inkSecondary,
            )
            Spacer(modifier = Modifier.height(18.dp))
            SalkFilledButton(
                text = "Open Android Settings",
                onClick = {
                    showMicPermissionSheet = false
                    val intent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null),
                    )
                    context.startActivity(intent)
                },
            )
            Spacer(modifier = Modifier.height(8.dp))
            SalkQuietButton(
                text = "Not now",
                onClick = { showMicPermissionSheet = false },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    // Compact confirmation pop-up before sending any live search query over HTTPS.
    chatState.pendingWebSearchPermission?.let { req ->
        AlertDialog(
            onDismissRequest = { appViewModel.chatViewModel.declinePendingWebSearch() },
            containerColor = c.sheet,
            iconContentColor = c.accent,
            titleContentColor = c.inkPrimary,
            textContentColor = c.inkSecondary,
            icon = {
                Icon(
                    imageVector = Icons.Rounded.Public,
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                )
            },
            title = {
                Text(
                    text = "Allow web search?",
                    style = SalkType.title,
                    color = c.inkPrimary,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Salk wants to search the web for live information:",
                        style = SalkType.subbody,
                        color = c.inkSecondary,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(SalkRadius.card))
                            .background(c.surface)
                            .border(1.dp, c.hairline, RoundedCornerShape(SalkRadius.card))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = "“${req.query}”",
                            style = SalkType.bodyMedium,
                            color = c.inkPrimary,
                        )
                    }
                    Text(
                        text = "Only this search query is sent over HTTPS. Your chat history stays on this phone.",
                        style = SalkType.caption,
                        color = c.inkTertiary,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    SalkFilledButton(
                        text = "Allow once",
                        onClick = { appViewModel.chatViewModel.approvePendingWebSearchOnce() },
                    )
                    SalkFilledButton(
                        text = "Always allow",
                        style = SalkButtonStyle.NEUTRAL,
                        onClick = { appViewModel.chatViewModel.approvePendingWebSearchAlways() },
                    )
                    SalkQuietButton(
                        text = "Keep offline",
                        onClick = { appViewModel.chatViewModel.declinePendingWebSearch() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {},
        )
    }

    // Bottom sheet: one-tap offline Voice Pack download.
    if (showVoiceDownloadSheet) {
        VoiceDownloadSheet(
            appViewModel = appViewModel,
            onDismiss = { showVoiceDownloadSheet = false },
            onReadyToTalk = {
                showVoiceDownloadSheet = false
                appViewModel.setVoiceSheetPresented(true)
            },
        )
    }
}

@Composable
private fun EmptyChatState(
    conversationKey: String,
    isMissingChatModel: Boolean,
    isUserTyping: Boolean,
    onOpenModels: () -> Unit,
    onSelectStarter: (String) -> Unit,
) {
    val c = SalkTheme.colors
    val haptics = rememberSalkHaptics()
    val reduceMotion = rememberReduceMotion()
    val shuffledPool = remember(conversationKey) { StarterPrompts.all.shuffled(Random(System.nanoTime())) }
    var rotationIndex by remember(conversationKey) { mutableIntStateOf(0) }

    // Rotate smoothly through the 120-prompt library every 7 seconds while idle on an empty chat.
    LaunchedEffect(conversationKey, isMissingChatModel, isUserTyping, reduceMotion) {
        if (isMissingChatModel || isUserTyping || reduceMotion) return@LaunchedEffect
        while (true) {
            delay(7_000L)
            rotationIndex = (rotationIndex + 3) % shuffledPool.size
        }
    }

    val visibleStarters = remember(shuffledPool, rotationIndex) {
        StarterPrompts.slice(offset = rotationIndex, count = 3, pool = shuffledPool)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = SalkSpace.pageHorizontal, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        SunView(
            mode = if (isMissingChatModel) SunMode.STILL else SunMode.IDLE,
            modifier = Modifier.size(116.dp),
            accessibilityLabel = "Salk",
        )
        Spacer(modifier = Modifier.height(18.dp))
        Text(
            text = if (isMissingChatModel) "Salk isn't on this phone yet" else "What's on your mind?",
            style = SalkType.display,
            color = c.inkPrimary,
            textAlign = TextAlign.Center,
        )

        Spacer(modifier = Modifier.height(24.dp))

        if (isMissingChatModel) {
            SalkNoticeCard(
                body = "Download a chat model once so Salk can answer right here on your phone—even in Airplane Mode.",
                actions = {
                    SalkFilledButton(
                        text = "Choose a model",
                        onClick = onOpenModels,
                    )
                },
            )
        } else {
            AnimatedContent(
                targetState = visibleStarters,
                transitionSpec = { fadeIn(tween(350)) togetherWith fadeOut(tween(250)) },
                label = "rotating_starters",
            ) { starters ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(SalkRadius.card))
                        .background(c.surface)
                        .border(1.dp, c.hairline, RoundedCornerShape(SalkRadius.card)),
                ) {
                    starters.forEachIndexed { idx, prompt ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    haptics.tap()
                                    onSelectStarter(prompt)
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = prompt,
                                style = SalkType.subbody,
                                color = c.inkPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                contentDescription = null,
                                tint = c.inkTertiary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        if (idx < starters.lastIndex) {
                            SalkHairline()
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(SalkRadius.pill))
                    .clickable {
                        haptics.tick()
                        rotationIndex = (rotationIndex + 3) % shuffledPool.size
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "More ideas",
                    tint = c.inkTertiary,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "More ideas",
                    style = SalkType.caption,
                    color = c.inkTertiary,
                )
            }
        }
    }
}

@Composable
private fun VoiceDownloadSheet(
    appViewModel: AppViewModel,
    onDismiss: () -> Unit,
    onReadyToTalk: () -> Unit,
) {
    val c = SalkTheme.colors
    val haptics = rememberSalkHaptics()
    val scope = rememberCoroutineScope()
    val modelState by appViewModel.modelManagerViewModel.uiState.collectAsState()
    val voiceModels = ModelCatalog.voicePack
    val pack = modelState.progress(voiceModels)
    val totalSize = ByteFormatting.formatShort(voiceModels.sumOf { it.downloadSize })

    SalkSheet(
        onDismissRequest = onDismiss,
        title = "Talk to Salk offline",
    ) {
        Text(
            text = "To listen and speak back without the internet, Salk downloads two small voice files ($totalSize total) once.",
            style = SalkType.body,
            color = c.inkSecondary,
        )
        Spacer(modifier = Modifier.height(16.dp))

        if (pack.isComplete) {
            SalkFilledButton(text = "Start talking", onClick = onReadyToTalk)
        } else if (modelState.anyActiveDownload || pack.downloadedBytes > 0L) {
            DownloadProgressBar(fraction = pack.fraction, isPaused = pack.isStopped)
            Spacer(modifier = Modifier.height(8.dp))
            val eta = DownloadText.remaining(pack.secondsRemaining)
            val status = when {
                modelState.isOffline -> "You're offline. It will pick up when you reconnect."
                modelState.isWaitingForWiFi -> "Waiting for Wi-Fi."
                pack.isStopped -> "Paused · ${(pack.fraction * 100).toInt()}%"
                eta != null -> "${(pack.fraction * 100).toInt()}% · $eta"
                else -> "Downloading… ${(pack.fraction * 100).toInt()}%"
            }
            Text(text = status, style = SalkType.caption, color = c.inkSecondary)
            Spacer(modifier = Modifier.height(16.dp))
            if (modelState.isWaitingForWiFi) {
                SalkFilledButton(
                    text = "Use mobile data",
                    onClick = {
                        scope.launch {
                            appViewModel.modelManagerViewModel.requestDownloads(voiceModels, allowMobileData = true)
                        }
                    },
                )
            } else {
                SalkFilledButton(
                    text = "Keep downloading in background",
                    style = SalkButtonStyle.NEUTRAL,
                    onClick = onDismiss,
                )
            }
        } else {
            val needMobileConfirm = modelState.isOnMobileData && !modelState.allowsMobileData
            if (modelState.isOffline) {
                Text(
                    text = "Connect to the internet once to download Salk's voice files.",
                    style = SalkType.caption,
                    color = c.danger,
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
            SalkFilledButton(
                text = if (needMobileConfirm) "Download on mobile data ($totalSize)" else "Download voice ($totalSize)",
                enabled = !modelState.isOffline,
                onClick = {
                    scope.launch {
                        appViewModel.modelManagerViewModel.requestDownloads(
                            voiceModels,
                            allowMobileData = needMobileConfirm,
                        )
                    }
                },
            )
            Spacer(modifier = Modifier.height(8.dp))
            SalkQuietButton(
                text = "Not now",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
