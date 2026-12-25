package com.binarybears.salk.viewmodel

import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.ChatTagColor
import com.binarybears.salk.core.domain.ChatTagIcon
import com.binarybears.salk.core.domain.ChatTurn
import com.binarybears.salk.core.domain.GenerationStats
import com.binarybears.salk.core.domain.KnowledgeChunker
import com.binarybears.salk.core.domain.KnowledgeToolOutcome
import com.binarybears.salk.core.domain.MessageRole
import com.binarybears.salk.core.domain.UserMemoryFormatter
import com.binarybears.salk.core.domain.WebSearchPermissionMode
import com.binarybears.salk.core.memory.CompactionPlan
import com.binarybears.salk.core.memory.ContextBudgetStatus
import com.binarybears.salk.core.memory.ConversationCompactor
import com.binarybears.salk.core.memory.ConversationMemory
import com.binarybears.salk.core.memory.MemoryBudgetGuard
import com.binarybears.salk.core.protocols.AudioPipeline
import com.binarybears.salk.core.protocols.KnowledgeRuntime
import com.binarybears.salk.core.protocols.LLMGenerationRequest
import com.binarybears.salk.core.protocols.LLMRuntime
import com.binarybears.salk.core.protocols.LLMStreamEvent
import com.binarybears.salk.core.protocols.ModelDownloadRuntime
import com.binarybears.salk.core.protocols.SalkRuntimeError
import com.binarybears.salk.core.protocols.SaveMemoryToolOutcome
import com.binarybears.salk.core.protocols.TTSAudioChunk
import com.binarybears.salk.core.protocols.TTSRuntime
import com.binarybears.salk.core.protocols.WebSearchRuntime
import com.binarybears.salk.core.protocols.WebSearchToolOutcome
import com.binarybears.salk.core.voice.SpeechSegment
import com.binarybears.salk.persistence.ConversationRecord
import com.binarybears.salk.persistence.ConversationStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** Compact local timestamp header (~10 tokens) injected into chat & voice system prompts so Salk always knows today's exact date/time offline. */
internal fun currentLocalDateTimePromptLine(now: ZonedDateTime = ZonedDateTime.now()): String {
    val formatted = now.format(DateTimeFormatter.ofPattern("EEEE, yyyy-MM-dd HH:mm", Locale.US))
    return "Current local date/time: $formatted."
}

/** What the voice mode sends to the model along with the person's words. */
data class VoiceConversationContext(
    val conversationID: String,
    val history: List<ChatTurn>,
    val memory: ConversationMemory = ConversationMemory.full,
    val userMemoryPrompt: String? = null,
    val knowledgePromptIndex: String? = null,
)

/** Pending opt-in confirmation shown to the user before Salk queries the internet. */
data class WebSearchPermissionRequest(
    val id: String = UUID.randomUUID().toString(),
    val query: String,
)

/** What Salk is busy with before the first word of an answer. */
enum class ReplyPreparation {
    LOADING_MODEL,
    MAKING_ROOM,
}

data class ChatUiState(
    val conversations: List<ConversationRecord> = emptyList(),
    val activeConversation: ConversationRecord? = null,
    val messages: List<ChatTurn> = emptyList(),
    val draftText: String = "",
    val searchQuery: String = "",
    val selectedProjectFilter: String? = null,
    val isGenerating: Boolean = false,
    val preparation: ReplyPreparation? = null,
    val activeToolStatus: String? = null,
    val pendingWebSearchPermission: WebSearchPermissionRequest? = null,
    val thinkingStartedAtMs: Long? = null,
    val contextBudget: ContextBudgetStatus = MemoryBudgetGuard.evaluateContextBudget(0, 8192, 2048),
    val isCompacting: Boolean = false,
    val needsLongChatChoice: Boolean = false,
    val memory: ConversationMemory = ConversationMemory.full,
    val errorBannerMessage: String? = null,
    val loadingReadAloudMessageID: String? = null,
    val speakingMessageID: String? = null,
    val speakingBlockID: String? = null,
    val copiedMessageID: String? = null,
) {
    val availableProjects: List<String>
        get() = conversations
            .asSequence()
            .filter { it.messages.isNotEmpty() }
            .mapNotNull { it.projectName?.trim()?.takeIf(String::isNotEmpty) }
            .distinctBy { it.lowercase() }
            .sortedBy { it.lowercase() }
            .toList()

    val filteredConversations: List<ConversationRecord>
        get() {
            val started = conversations.filter { it.messages.isNotEmpty() }
            val byProject = if (selectedProjectFilter.isNullOrBlank()) {
                started
            } else {
                started.filter { it.projectName.equals(selectedProjectFilter, ignoreCase = true) }
            }
            val trimmed = searchQuery.trim()
            if (trimmed.isEmpty()) return byProject
            val lowered = trimmed.lowercase()
            return byProject.filter { convo ->
                convo.title.lowercase().contains(lowered) ||
                    (convo.projectName?.lowercase()?.contains(lowered) == true) ||
                    convo.messages.any { it.content.lowercase().contains(lowered) }
            }
        }

    val canSendDraft: Boolean
        get() = draftText.isNotBlank() && !isGenerating

    val canRegenerate: Boolean
        get() = !isGenerating && messages.any { it.role == MessageRole.USER }

    val isLastMessageUnanswered: Boolean
        get() = !isGenerating && messages.lastOrNull()?.role == MessageRole.USER

    val visibleContextFraction: Double?
        get() {
            val fraction = contextBudget.fractionUsed
            return if (fraction >= ConversationCompactor.noticeThreshold) minOf(1.0, fraction) else null
        }

    val canMakeRoom: Boolean
        get() = !isGenerating && !isCompacting && ConversationCompactor.plan(
            turns = ConversationCompactor.rememberedTurns(messages, memory),
            measuredTokens = contextBudget.usedTokens,
            promptLimit = contextBudget.effectivePromptLimit,
        ) != null
}

/**
 * ViewModel driving multi-turn on-device streaming chat, 40 Hz UI flushing, `<think>` capture,
 * exact `calcTokens` context budgeting, auto-compaction, Read Aloud with paragraph follow,
 * and per-conversation KV-cache cleanup.
 */
class ChatViewModel(
    private val scope: CoroutineScope,
    private val llmRuntime: LLMRuntime,
    private val ttsRuntime: TTSRuntime,
    private val downloadRuntime: ModelDownloadRuntime,
    private val audioPipeline: AudioPipeline,
    private val store: ConversationStore,
    private val preferencesProvider: () -> AppPreferences,
    private val resolvedContextTokensProvider: () -> Int = { preferencesProvider().contextWindow.tokenCount },
    private val webSearchRuntime: WebSearchRuntime? = null,
    private val isOfflineProvider: () -> Boolean = { false },
    private val onWebSearchModeChanged: ((WebSearchPermissionMode) -> Unit)? = null,
    private val onMemoryChanged: (() -> Unit)? = null,
    private val onReplyDelivered: ((conversationTitle: String, replyPreview: String) -> Unit)? = null,
    private val clipboardCopy: (String) -> Unit = {},
    private val onStatsUpdated: (suspend () -> Unit)? = null,
    private val knowledgeRuntime: KnowledgeRuntime? = null,
) {
    private val _uiState = MutableStateFlow(
        ChatUiState(contextBudget = budget(0, preferencesProvider(), resolvedContextTokensProvider())),
    )
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var generationJob: Job? = null
    private var compactionDeferred: Deferred<Boolean>? = null
    private var readAloudJob: Job? = null
    private var copiedResetJob: Job? = null
    private var pendingWebSearchDecision: CompletableDeferred<Boolean>? = null

    init {
        reloadConversations()
    }

    fun setDraftText(text: String) {
        _uiState.update { it.copy(draftText = text) }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun setProjectFilter(project: String?) {
        _uiState.update { it.copy(selectedProjectFilter = project?.trim()?.takeIf(String::isNotEmpty)) }
    }

    fun updateConversationOrganization(
        conversationId: String,
        projectName: String?,
        tagColor: ChatTagColor,
        tagIcon: ChatTagIcon,
    ) {
        val cleanProject = projectName?.trim()?.replace(Regex("\\s+"), " ")?.take(28)?.ifEmpty { null }
        val existing = _uiState.value.conversations.firstOrNull { it.id == conversationId }
            ?: store.fetchConversation(conversationId)
            ?: return
        val updated = existing.copy(
            projectName = cleanProject,
            tagColorRaw = tagColor.rawValue.takeIf { tagColor != ChatTagColor.NONE },
            tagIconRaw = tagIcon.rawValue.takeIf { tagIcon != ChatTagIcon.NONE },
        )
        store.updateConversation(updated)
        reloadConversations()
        // If the currently active filter has no remaining chats, reset back to All cleanly.
        val currentFilter = _uiState.value.selectedProjectFilter
        if (currentFilter != null && _uiState.value.availableProjects.none { it.equals(currentFilter, ignoreCase = true) }) {
            _uiState.update { it.copy(selectedProjectFilter = null) }
        }
    }

    fun reloadConversations() {
        try {
            val fetched = store.fetchConversations()
            _uiState.update { state ->
                val current = state.activeConversation
                val refreshed = current?.let { c -> fetched.firstOrNull { it.id == c.id } }
                    ?: fetched.firstOrNull()
                val msgs = if (state.isGenerating && refreshed?.id == current?.id) {
                    state.messages
                } else {
                    refreshed?.sortedMessages?.map { it.toChatTurn() }.orEmpty()
                }
                state.copy(
                    conversations = fetched,
                    activeConversation = refreshed,
                    messages = msgs,
                    memory = refreshed?.memory ?: ConversationMemory.full,
                )
            }
        } catch (error: Throwable) {
            _uiState.update { it.copy(errorBannerMessage = "Salk couldn't open your chats. ${error.message.orEmpty()}") }
        }
    }

    fun createNewConversation(): ConversationRecord? {
        val s = _uiState.value
        if (s.isGenerating || s.isCompacting) {
            scope.launch { cancelGeneration() }
        }
        _uiState.update { it.copy(errorBannerMessage = null) }
        val active = _uiState.value.activeConversation
        if (active != null && active.messages.isEmpty()) return active

        val prefs = preferencesProvider()
        return try {
            val convo = store.createConversation(
                title = "New Chat",
                modelId = prefs.selectedChatModelID,
                systemPrompt = prefs.systemPrompt,
            )
            _uiState.update {
                it.copy(
                    activeConversation = convo,
                    messages = emptyList(),
                    memory = ConversationMemory.full,
                    contextBudget = budget(0, prefs, resolvedContextTokensProvider()),
                    needsLongChatChoice = false,
                )
            }
            reloadConversations()
            convo
        } catch (error: Throwable) {
            _uiState.update { it.copy(errorBannerMessage = "Salk couldn't start a new chat. ${error.message.orEmpty()}") }
            null
        }
    }

    fun selectConversation(conversation: ConversationRecord) {
        if (_uiState.value.activeConversation?.id == conversation.id) return
        if (_uiState.value.isGenerating || _uiState.value.isCompacting) {
            scope.launch { cancelGeneration() }
        }
        val fresh = store.fetchConversation(conversation.id) ?: conversation
        _uiState.update {
            it.copy(
                activeConversation = fresh,
                messages = fresh.sortedMessages.map { m -> m.toChatTurn() },
                memory = fresh.memory,
                needsLongChatChoice = false,
                errorBannerMessage = null,
            )
        }
        scope.launch { refreshContextBudget() }
    }

    suspend fun deleteConversation(conversation: ConversationRecord) {
        val isDeletingActive = _uiState.value.activeConversation?.id == conversation.id
        if (isDeletingActive && (_uiState.value.isGenerating || _uiState.value.isCompacting)) {
            cancelGeneration()
            runCatching { compactionDeferred?.await() }
            generationJob?.join()
        }
        try {
            val deletedId = store.deleteConversation(conversation.id)
            llmRuntime.clearKVCache(deletedId)
            if (isDeletingActive) {
                _uiState.update { it.copy(activeConversation = null, messages = emptyList(), memory = ConversationMemory.full) }
            }
            reloadConversations()
            refreshContextBudget()
        } catch (error: Throwable) {
            _uiState.update { it.copy(errorBannerMessage = "Salk couldn't delete that chat. ${error.message.orEmpty()}") }
        }
    }

    suspend fun deleteAllConversations() {
        if (_uiState.value.isGenerating || _uiState.value.isCompacting) {
            cancelGeneration()
            runCatching { compactionDeferred?.await() }
            generationJob?.join()
        }
        try {
            val ids = store.deleteAllConversations()
            for (id in ids) llmRuntime.clearKVCache(id)
            llmRuntime.clearAllAutoKVCaches()
            _uiState.update { it.copy(activeConversation = null, messages = emptyList(), memory = ConversationMemory.full) }
            reloadConversations()
            refreshContextBudget()
        } catch (error: Throwable) {
            _uiState.update { it.copy(errorBannerMessage = "Salk couldn't delete your chats. ${error.message.orEmpty()}") }
        }
    }

    fun recordVoiceTurn(
        userTranscript: String,
        assistantReply: String,
        thinkingText: String? = null,
        stats: GenerationStats? = null,
    ) {
        val trimmedUser = userTranscript.trim()
        if (trimmedUser.isEmpty()) return
        val convo = ensureActiveConversation() ?: return

        try {
            val prefs = preferencesProvider()
            if (convo.title == "New Chat") {
                val titled = convo.copy(title = deriveTitle(trimmedUser), modelId = prefs.selectedChatModelID)
                store.updateConversation(titled)
                _uiState.update { it.copy(activeConversation = titled) }
            }
            val userMsg = store.appendMessage(
                conversationId = convo.id,
                role = MessageRole.USER,
                content = trimmedUser,
                isVoiceOrigin = true,
                modelId = prefs.selectedChatModelID,
            )
            val added = mutableListOf(userMsg.toChatTurn())

            val trimmedReply = assistantReply.trim()
            if (trimmedReply.isNotEmpty()) {
                val assistantMsg = store.appendMessage(
                    conversationId = convo.id,
                    role = MessageRole.ASSISTANT,
                    content = trimmedReply,
                    thinkingText = thinkingText,
                    stats = stats,
                    isVoiceOrigin = true,
                    modelId = prefs.selectedChatModelID,
                )
                added.add(assistantMsg.toChatTurn())
            }
            _uiState.update { it.copy(messages = it.messages + added) }
            reloadConversations()
            scope.launch {
                refreshContextBudget()
                compactIfNeeded()
            }
        } catch (error: Throwable) {
            _uiState.update { it.copy(errorBannerMessage = "Salk couldn't save what you said. ${error.message.orEmpty()}") }
        }
    }

    suspend fun prepareVoiceTurn(): VoiceConversationContext {
        settleCompaction()
        refreshContextBudget()
        val s = _uiState.value
        if (preferencesProvider().autoTrimContext &&
            s.contextBudget.fractionUsed >= ConversationCompactor.urgentThreshold
        ) {
            compact(isUrgent = true)
        }
        val convo = ensureActiveConversation()
        val latest = _uiState.value
        val prefs = preferencesProvider()
        val userMemoryPrompt = if (prefs.enableUserMemory) {
            UserMemoryFormatter.formatForSystemPrompt(store.fetchMemoryItems())
        } else {
            null
        }
        val knowledgePromptIndex = knowledgeRuntime?.let { runtime ->
            val enabledPacks = runCatching { runtime.listPacks().filter { it.enabled } }.getOrDefault(emptyList())
            KnowledgeChunker.formatPromptIndex(enabledPacks)
        }
        return VoiceConversationContext(
            conversationID = convo?.id ?: UUID.randomUUID().toString(),
            history = ConversationCompactor.rememberedTurns(latest.messages, latest.memory),
            memory = latest.memory,
            userMemoryPrompt = userMemoryPrompt,
            knowledgePromptIndex = knowledgePromptIndex,
        )
    }

    suspend fun sendDraft() {
        val prompt = _uiState.value.draftText.trim()
        if (prompt.isEmpty()) return
        _uiState.update { it.copy(draftText = "") }
        sendMessage(prompt, isVoiceOrigin = false)
    }

    suspend fun sendMessage(text: String, isVoiceOrigin: Boolean = false) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || _uiState.value.isGenerating) return
        _uiState.update { it.copy(errorBannerMessage = null) }

        val convo = ensureActiveConversation() ?: return
        val prefs = preferencesProvider()
        val updatedConvo = convo.copy(
            title = if (convo.title == "New Chat") deriveTitle(trimmed) else convo.title,
            modelId = prefs.selectedChatModelID,
        )
        store.updateConversation(updatedConvo)
        _uiState.update { it.copy(activeConversation = updatedConvo) }

        try {
            val userEntity = store.appendMessage(
                conversationId = updatedConvo.id,
                role = MessageRole.USER,
                content = trimmed,
                isVoiceOrigin = isVoiceOrigin,
                modelId = prefs.selectedChatModelID,
            )
            _uiState.update { it.copy(messages = it.messages + userEntity.toChatTurn()) }
            reloadConversations()
        } catch (error: Throwable) {
            _uiState.update { it.copy(errorBannerMessage = "Salk couldn't save your message. ${error.message.orEmpty()}") }
            return
        }

        streamAssistantResponse(updatedConvo, prefs, isVoiceOrigin)
    }

    suspend fun regenerateLastResponse() {
        val s = _uiState.value
        val convo = s.activeConversation ?: return
        if (s.isGenerating) return
        _uiState.update { it.copy(errorBannerMessage = null) }

        val fresh = store.fetchConversation(convo.id) ?: convo
        val sorted = fresh.sortedMessages
        if (sorted.none { it.role == MessageRole.USER }) return

        if (!downloadRuntime.isInstalled(preferencesProvider().resolvedChatModel.id)) {
            _uiState.update { it.copy(errorBannerMessage = MISSING_MODEL_MESSAGE) }
            return
        }

        val toRemove = HashSet<String>()
        for (msg in sorted.asReversed()) {
            if (msg.role == MessageRole.ASSISTANT) toRemove.add(msg.id) else break
        }
        if (toRemove.isNotEmpty()) {
            try {
                store.removeMessages(toRemove, fresh.id)
                _uiState.update { it.copy(messages = it.messages.filterNot { m -> m.id in toRemove }) }
                llmRuntime.clearKVCache(fresh.id)
                reloadConversations()
            } catch (error: Throwable) {
                _uiState.update { it.copy(errorBannerMessage = "Salk couldn't try again. ${error.message.orEmpty()}") }
                return
            }
        }

        streamAssistantResponse(fresh, preferencesProvider(), isVoiceOrigin = false)
    }

    suspend fun cancelGeneration() {
        resolveWebSearchPermission(approved = false)
        generationJob?.cancel()
        compactionDeferred?.cancel()
        llmRuntime.cancelActiveGeneration()
    }

    fun approvePendingWebSearchOnce() {
        resolveWebSearchPermission(approved = true)
    }

    fun approvePendingWebSearchAlways() {
        onWebSearchModeChanged?.invoke(WebSearchPermissionMode.ALWAYS_ALLOW)
        resolveWebSearchPermission(approved = true)
    }

    fun declinePendingWebSearch() {
        resolveWebSearchPermission(approved = false)
    }

    private fun resolveWebSearchPermission(approved: Boolean) {
        val pending = pendingWebSearchDecision
        pendingWebSearchDecision = null
        _uiState.update { it.copy(pendingWebSearchPermission = null) }
        pending?.complete(approved)
    }

    private suspend fun handleWebSearchToolCall(
        query: String,
        isTurnApproved: () -> Boolean,
        markTurnApproved: () -> Unit,
    ): WebSearchToolOutcome {
        val searchRuntime = webSearchRuntime ?: return WebSearchToolOutcome.Failed("Web search is unavailable.")
        val mode = preferencesProvider().webSearchMode
        if (mode == WebSearchPermissionMode.OFF) {
            return WebSearchToolOutcome.DeniedByUser
        }
        if (isOfflineProvider()) {
            return WebSearchToolOutcome.Offline
        }
        val approved = if (mode == WebSearchPermissionMode.ALWAYS_ALLOW || isTurnApproved()) {
            true
        } else {
            val decision = CompletableDeferred<Boolean>()
            pendingWebSearchDecision?.complete(false)
            pendingWebSearchDecision = decision
            _uiState.update {
                it.copy(
                    pendingWebSearchPermission = WebSearchPermissionRequest(query = query),
                    activeToolStatus = "Waiting for web search permission…",
                )
            }
            try {
                decision.await()
            } catch (_: CancellationException) {
                resolveWebSearchPermission(approved = false)
                return WebSearchToolOutcome.DeniedByUser
            }
        }
        if (!approved) {
            _uiState.update { it.copy(activeToolStatus = null) }
            return WebSearchToolOutcome.DeniedByUser
        }
        markTurnApproved()
        _uiState.update { it.copy(activeToolStatus = "Searching the web…") }
        return try {
            val response = searchRuntime.search(query, maxResults = 5)
            WebSearchToolOutcome.Results(response)
        } catch (error: Throwable) {
            WebSearchToolOutcome.Failed(error.message ?: "Web search failed.")
        } finally {
            _uiState.update { it.copy(activeToolStatus = null) }
        }
    }

    private fun handleSaveMemoryToolCall(section: String, fact: String): SaveMemoryToolOutcome {
        if (!preferencesProvider().enableUserMemory) {
            return SaveMemoryToolOutcome.Disabled
        }
        val cleanSection = UserMemoryFormatter.normalizeSection(section)
        val cleanFact = UserMemoryFormatter.normalizeFact(fact)
        if (cleanFact.isEmpty()) {
            return SaveMemoryToolOutcome.Failed("Memory fact must not be empty.")
        }
        return try {
            val saved = store.upsertMemoryItem(section = cleanSection, fact = cleanFact)
            _uiState.update { it.copy(activeToolStatus = "Saved to memory · ${saved.section}") }
            onMemoryChanged?.invoke()
            SaveMemoryToolOutcome.Saved(section = saved.section, fact = saved.fact)
        } catch (error: Throwable) {
            SaveMemoryToolOutcome.Failed(error.message ?: "Unable to save memory locally.")
        }
    }

    private suspend fun handleKnowledgeSearchToolCall(
        query: String,
        packName: String?,
    ): KnowledgeToolOutcome {
        val runtime = knowledgeRuntime ?: return KnowledgeToolOutcome.NoPacksEnabled
        val enabledPacks = runCatching { runtime.listPacks().filter { it.enabled } }.getOrDefault(emptyList())
        if (enabledPacks.isEmpty()) {
            return KnowledgeToolOutcome.NoPacksEnabled
        }
        _uiState.update { it.copy(activeToolStatus = "Searching knowledge packs…") }
        return try {
            val response = runtime.search(query = query, packTitleFilter = packName, maxResults = 5)
            KnowledgeToolOutcome.Results(response)
        } catch (error: Throwable) {
            KnowledgeToolOutcome.Failed(error.message ?: "Knowledge search failed.")
        } finally {
            _uiState.update { it.copy(activeToolStatus = null) }
        }
    }

    // MARK: - Long Chats

    suspend fun refreshContextBudget() {
        val prefs = preferencesProvider()
        val s = _uiState.value
        val convoId = s.activeConversation?.id
        val turns = ConversationCompactor.rememberedTurns(s.messages, s.memory)

        var usedTokens = 0
        if (turns.isNotEmpty()) {
            val system = systemPrompt(s.activeConversation, prefs, s.memory)
            val loadedId = llmRuntime.loadedChatModelID()
            usedTokens = if (loadedId != null) {
                runCatching { llmRuntime.countTokens(loadedId, turns, system) }
                    .getOrElse { MemoryBudgetGuard.estimateTokens(turns, system) }
            } else {
                MemoryBudgetGuard.estimateTokens(turns, system)
            }
        }

        if (_uiState.value.activeConversation?.id != convoId) return
        val effectiveContextTokens = llmRuntime.activeContextSize() ?: resolvedContextTokensProvider()
        val nextBudget = budget(usedTokens, prefs, effectiveContextTokens)
        val latest = _uiState.value
        val hasPlan = ConversationCompactor.plan(
            turns = ConversationCompactor.rememberedTurns(latest.messages, latest.memory),
            measuredTokens = nextBudget.usedTokens,
            promptLimit = nextBudget.effectivePromptLimit,
        ) != null
        val needsChoice = nextBudget.fractionUsed >= ConversationCompactor.compactionThreshold &&
            (latest.memory.compactionCount >= ConversationCompactor.maximumCompactions || !prefs.autoTrimContext) &&
            hasPlan

        val updatedConvo = latest.activeConversation?.copy(estimatedTokens = usedTokens)
        if (updatedConvo != null) store.updateConversation(updatedConvo)

        _uiState.update {
            it.copy(
                activeConversation = updatedConvo ?: it.activeConversation,
                contextBudget = nextBudget,
                needsLongChatChoice = needsChoice,
            )
        }
    }

    suspend fun forgetOldestMessages() {
        val s = _uiState.value
        if (s.isGenerating || s.isCompacting) return
        val convo = s.activeConversation ?: return
        val plan = compactionPlan() ?: return
        remember(ConversationMemory(firstRememberedID = plan.firstRememberedID), convo)
    }

    suspend fun makeRoom(): Boolean {
        val s = _uiState.value
        if (s.isGenerating || s.isCompacting) return false
        val prefs = preferencesProvider()
        if (!downloadRuntime.isInstalled(prefs.resolvedChatModel.id)) return false
        try {
            loadChatModelIfNeeded(prefs)
        } catch (error: Throwable) {
            _uiState.update { it.copy(errorBannerMessage = error.message ?: "Unable to start model.") }
            return false
        }
        return compact(isUrgent = false)
    }

    private suspend fun compactIfNeeded() {
        val prefs = preferencesProvider()
        val s = _uiState.value
        if (!prefs.autoTrimContext ||
            s.isGenerating ||
            s.isCompacting ||
            s.contextBudget.fractionUsed < ConversationCompactor.compactionThreshold ||
            s.memory.compactionCount >= ConversationCompactor.maximumCompactions
        ) {
            return
        }
        compact(isUrgent = false)
    }

    private suspend fun settleCompaction() {
        val deferred = compactionDeferred ?: return
        if (_uiState.value.contextBudget.fractionUsed < ConversationCompactor.urgentThreshold) {
            deferred.cancel()
            llmRuntime.cancelActiveGeneration()
        }
        runCatching { deferred.await() }
    }

    private fun compactionPlan(): CompactionPlan? {
        val s = _uiState.value
        return ConversationCompactor.plan(
            turns = ConversationCompactor.rememberedTurns(s.messages, s.memory),
            measuredTokens = s.contextBudget.usedTokens,
            promptLimit = s.contextBudget.effectivePromptLimit,
        )
    }

    private suspend fun compact(isUrgent: Boolean): Boolean {
        val s = _uiState.value
        val convo = s.activeConversation ?: return false
        val plan = compactionPlan() ?: return false
        val previous = s.memory

        _uiState.update { it.copy(isCompacting = true) }
        val deferred = scope.async {
            val notes = writeNotes(plan, previous.summary)
            if (_uiState.value.activeConversation?.id != convo.id || (notes == null && !isUrgent)) {
                return@async false
            }
            remember(
                ConversationMemory(
                    summary = notes ?: previous.summary,
                    firstRememberedID = plan.firstRememberedID,
                    compactionCount = previous.compactionCount + 1,
                ),
                convo,
            )
            true
        }
        compactionDeferred = deferred
        return try {
            deferred.await()
        } catch (_: CancellationException) {
            deferred.cancel()
            false
        } finally {
            compactionDeferred = null
            _uiState.update { it.copy(isCompacting = false) }
        }
    }

    private suspend fun remember(newMemory: ConversationMemory, conversation: ConversationRecord) {
        val updated = conversation.copy(
            memorySummary = newMemory.summary,
            memoryStartID = newMemory.firstRememberedID,
            compactionCount = newMemory.compactionCount,
        )
        _uiState.update { it.copy(memory = newMemory, activeConversation = updated) }
        try {
            store.updateConversation(updated)
        } catch (error: Throwable) {
            _uiState.update { it.copy(errorBannerMessage = "Salk couldn't save this chat. ${error.message.orEmpty()}") }
        }
        llmRuntime.clearKVCache(conversation.id)
        refreshContextBudget()
    }

    private suspend fun writeNotes(plan: CompactionPlan, previousSummary: String?): String? {
        val prefs = preferencesProvider()
        val contextTokens = llmRuntime.activeContextSize() ?: resolvedContextTokensProvider()
        val requestID = UUID.randomUUID().toString()
        val prompt = ConversationCompactor.summaryPrompt(
            turns = plan.older,
            previousSummary = previousSummary,
            tokenRatio = plan.tokenRatio,
            contextTokens = contextTokens,
        )
        val text = StringBuilder()
        var isComplete = false
        try {
            llmRuntime.streamCompletion(
                LLMGenerationRequest(
                    conversationID = requestID,
                    modelID = prefs.resolvedChatModel.id,
                    messages = listOf(ChatTurn(role = MessageRole.USER, content = prompt)),
                    systemPrompt = "",
                    maxTokens = ConversationCompactor.summaryTokenLimit,
                    temperature = 0.2,
                    topP = 0.9,
                    captureThinking = false,
                    reasoningBudget = null,
                    contextSize = contextTokens,
                ),
            ).collect { event ->
                when (event) {
                    is LLMStreamEvent.TextDelta -> text.append(event.delta)
                    is LLMStreamEvent.Completed -> isComplete = true
                    is LLMStreamEvent.ThinkingDelta, is LLMStreamEvent.ToolStatus -> Unit
                }
            }
        } catch (_: Throwable) {
            isComplete = false
        }
        llmRuntime.clearKVCache(requestID)
        return if (isComplete) ConversationCompactor.cleanSummary(text.toString()) else null
    }

    // MARK: - Message Actions (Copy & Read Aloud)

    fun copyMessage(turn: ChatTurn) {
        clipboardCopy(turn.content)
        _uiState.update { it.copy(copiedMessageID = turn.id) }
        copiedResetJob?.cancel()
        copiedResetJob = scope.launch {
            delay(2_000L)
            _uiState.update { if (it.copiedMessageID == turn.id) it.copy(copiedMessageID = null) else it }
        }
    }

    suspend fun toggleReadAloud(turn: ChatTurn) {
        val state = _uiState.value
        if (state.speakingMessageID == turn.id || state.loadingReadAloudMessageID == turn.id) {
            stopReadAloud()
            return
        }
        readAloud(turn.id, turn.content)
    }

    suspend fun readAloud(messageID: String, text: String) {
        val segments = SpeechSegment.segments(text)
        if (segments.isEmpty()) return

        stopReadAloud()
        _uiState.update {
            it.copy(
                loadingReadAloudMessageID = messageID,
                speakingMessageID = null,
                speakingBlockID = null,
                errorBannerMessage = null,
            )
        }

        val prefs = preferencesProvider()
        val ttsModel = prefs.resolvedTTSModel

        readAloudJob = scope.launch {
            try {
                if (!downloadRuntime.isInstalled(ttsModel.id)) {
                    _uiState.update {
                        it.copy(errorBannerMessage = "Salk's voice isn't on this phone. You can download it in Settings, under Models.")
                    }
                    return@launch
                }
                if (ttsRuntime.loadedTTSModelID() != ttsModel.id) {
                    ttsRuntime.loadTTSModel(ttsModel, prefs.selectedVoice)
                }

                fun prepare(index: Int): Deferred<TTSAudioChunk>? {
                    if (index >= segments.size) return null
                    val segmentText = segments[index].text
                    return scope.async { ttsRuntime.synthesize(segmentText, prefs.selectedVoice, prefs.ttsSpeed) }
                }

                var next = prepare(0)
                for ((index, segment) in segments.withIndex()) {
                    val audio = next?.await() ?: return@launch
                    next = prepare(index + 1)
                    _uiState.update {
                        it.copy(
                            loadingReadAloudMessageID = null,
                            speakingMessageID = messageID,
                            speakingBlockID = segment.blockID,
                        )
                    }
                    audioPipeline.enqueuePlayback(audio)
                    audioPipeline.waitForPlaybackCompletion()
                }
            } catch (_: CancellationException) {
                // Stopped by user
            } catch (error: Throwable) {
                _uiState.update { it.copy(errorBannerMessage = error.message ?: "Unable to read aloud.") }
            } finally {
                _uiState.update { state ->
                    if (state.speakingMessageID == messageID || state.loadingReadAloudMessageID == messageID) {
                        state.copy(
                            loadingReadAloudMessageID = null,
                            speakingMessageID = null,
                            speakingBlockID = null,
                        )
                    } else {
                        state
                    }
                }
            }
        }
    }

    suspend fun stopReadAloud() {
        readAloudJob?.cancel()
        readAloudJob = null
        _uiState.update {
            it.copy(
                loadingReadAloudMessageID = null,
                speakingMessageID = null,
                speakingBlockID = null,
            )
        }
        audioPipeline.stopPlaybackImmediately()
    }

    fun dismissErrorBanner() {
        _uiState.update { it.copy(errorBannerMessage = null) }
    }

    // MARK: - Private Streaming Pipeline

    private fun ensureActiveConversation(): ConversationRecord? =
        _uiState.value.activeConversation ?: createNewConversation()

    private suspend fun loadChatModelIfNeeded(prefs: AppPreferences) {
        val model = prefs.resolvedChatModel
        if (llmRuntime.loadedChatModelID() == model.id) return
        val targetContext = resolvedContextTokensProvider()
        _uiState.update { it.copy(preparation = ReplyPreparation.LOADING_MODEL) }
        try {
            llmRuntime.loadChatModel(model, targetContext, prefs.kvCachePolicy)
        } finally {
            _uiState.update { it.copy(preparation = null) }
        }
    }

    private suspend fun streamAssistantResponse(
        conversation: ConversationRecord,
        prefs: AppPreferences,
        isVoiceOrigin: Boolean,
    ) {
        if (!downloadRuntime.isInstalled(prefs.resolvedChatModel.id)) {
            _uiState.update { it.copy(errorBannerMessage = MISSING_MODEL_MESSAGE) }
            return
        }
        if (_uiState.value.isGenerating) return

        val assistantID = UUID.randomUUID().toString()
        val placeholder = ChatTurn(
            id = assistantID,
            role = MessageRole.ASSISTANT,
            content = "",
            isVoiceOrigin = isVoiceOrigin,
            isStreaming = true,
        )
        _uiState.update { it.copy(messages = it.messages + placeholder, isGenerating = true) }

        var wasCancelled = false
        val job = scope.launch {
            wasCancelled = runGeneration(assistantID, conversation, prefs, isVoiceOrigin)
        }
        generationJob = job
        job.join()
        generationJob = null

        if (!wasCancelled) {
            compactIfNeeded()
        }
    }

    private suspend fun runGeneration(
        assistantID: String,
        conversation: ConversationRecord,
        prefs: AppPreferences,
        isVoiceOrigin: Boolean,
    ): Boolean {
        val model = prefs.resolvedChatModel
        val content = StringBuilder()
        val thinking = StringBuilder()
        var thinkingStartMs: Long? = null
        var thinkingDurationSec: Double? = null
        var finalStats: GenerationStats? = null
        var failure: Throwable? = null
        var wasStopped = false

        try {
            loadChatModelIfNeeded(prefs)
            val contextTokens = llmRuntime.activeContextSize() ?: resolvedContextTokensProvider()
            settleCompaction()
            refreshContextBudget()

            val budgetNow = _uiState.value.contextBudget
            if (prefs.autoTrimContext && budgetNow.fractionUsed >= ConversationCompactor.urgentThreshold) {
                _uiState.update { it.copy(preparation = ReplyPreparation.MAKING_ROOM) }
                compact(isUrgent = true)
                _uiState.update { it.copy(preparation = null) }
            }

            val latest = _uiState.value
            val enableWebSearch = prefs.webSearchMode != WebSearchPermissionMode.OFF && webSearchRuntime != null
            val enableUserMemory = prefs.enableUserMemory
            val runtime = knowledgeRuntime
            val enabledKnowledgePacks = if (runtime != null) {
                runCatching { runtime.listPacks().filter { it.enabled } }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val enableKnowledgeSearch = enabledKnowledgePacks.isNotEmpty()
            val knowledgePromptIndex = if (enableKnowledgeSearch) {
                KnowledgeChunker.formatPromptIndex(enabledKnowledgePacks)
            } else {
                null
            }
            val baseSystemPrompt = systemPrompt(conversation, prefs, latest.memory)
            val savedMemoryBlock = if (enableUserMemory) {
                UserMemoryFormatter.formatForSystemPrompt(store.fetchMemoryItems())
            } else {
                null
            }
            val resolvedSystemPrompt = buildString {
                append(baseSystemPrompt)
                append("\n")
                append(currentLocalDateTimePromptLine())
                if (!savedMemoryBlock.isNullOrBlank()) {
                    append("\n\n")
                    append(savedMemoryBlock)
                }
                if (!knowledgePromptIndex.isNullOrBlank()) {
                    append("\n\n")
                    append(knowledgePromptIndex)
                    append("\nYou have a strictly local, 100% offline `search_knowledge` tool that searches the user's active Knowledge Packs on this phone (works even in Airplane Mode). ")
                    append("Whenever the user asks about topics covered by any active Knowledge Pack, call `search_knowledge` with focused keywords in the language of that pack's title/sections (plus optional `pack` title), ground your answer in the returned excerpts, cite sources inline as `[Pack · Section]`, and answer in the user's language. ")
                    append("If no matching excerpt is found, say so clearly instead of guessing.")
                }
                if (enableWebSearch) {
                    append("\n\nYou have an optional `web_search` tool for live or real-time information (such as current weather, news, prices, or recent events). ")
                    append("Only invoke `web_search` when current internet data is needed; for everything else, answer directly offline. ")
                    append("Always run a fresh `web_search` whenever the user asks about a different topic, location, date, or live metric instead of reusing earlier search results.")
                }
                if (enableUserMemory) {
                    append("\n\nYou also have a strictly local on-device `remember_fact` tool. ")
                    append("When the user shares durable personal information, preferences, or ongoing projects—or explicitly asks you to remember something—call `remember_fact` with a short `section` title (e.g. Profile, Preferences, Work, Projects, Interests, Goals) and a concise `fact`. ")
                    append("Never save temporary one-off questions. Never call `remember_fact` when the user is only asking what you already remember, or to duplicate facts already listed in Saved personal memory above.")
                }
            }
            var turnWebSearchApprovedOnce = false
            val request = LLMGenerationRequest(
                conversationID = conversation.id,
                modelID = model.id,
                messages = ConversationCompactor.rememberedTurns(latest.messages, latest.memory),
                systemPrompt = resolvedSystemPrompt,
                maxTokens = ConversationCompactor.responseTokenLimit(
                    maxResponseTokens = prefs.maxResponseTokens,
                    promptTokens = latest.contextBudget.usedTokens,
                    contextTokens = contextTokens,
                ),
                temperature = prefs.temperature,
                topP = prefs.topP,
                captureThinking = prefs.enableThinking && model.supportsThinking,
                reasoningBudget = if (prefs.enableThinking) prefs.reasoningBudget else null,
                contextSize = contextTokens,
                enableWebSearch = enableWebSearch,
                webSearchHandler = if (enableWebSearch) {
                    { query ->
                        handleWebSearchToolCall(
                            query = query,
                            isTurnApproved = { turnWebSearchApprovedOnce },
                            markTurnApproved = { turnWebSearchApprovedOnce = true },
                        )
                    }
                } else {
                    null
                },
                enableUserMemory = enableUserMemory,
                saveMemoryHandler = if (enableUserMemory) {
                    { section, fact -> handleSaveMemoryToolCall(section, fact) }
                } else {
                    null
                },
                enableKnowledgeSearch = enableKnowledgeSearch,
                knowledgeSearchHandler = if (enableKnowledgeSearch) {
                    { query, pack -> handleKnowledgeSearchToolCall(query, pack) }
                } else {
                    null
                },
            )

            var lastFlushNano = System.nanoTime() - FLUSH_INTERVAL_NS
            llmRuntime.streamCompletion(request).collect { event ->
                var isFirst = false
                when (event) {
                    is LLMStreamEvent.ThinkingDelta -> {
                        if (thinking.isEmpty()) {
                            thinkingStartMs = System.currentTimeMillis()
                            _uiState.update { it.copy(thinkingStartedAtMs = thinkingStartMs) }
                            isFirst = true
                        }
                        thinking.append(event.delta)
                    }
                    is LLMStreamEvent.TextDelta -> {
                        if (content.isEmpty()) {
                            thinkingDurationSec = thinkingStartMs?.let { (System.currentTimeMillis() - it) / 1000.0 }
                            isFirst = true
                        }
                        content.append(event.delta)
                    }
                    is LLMStreamEvent.ToolStatus -> {
                        _uiState.update { it.copy(activeToolStatus = event.statusText) }
                    }
                    is LLMStreamEvent.Completed -> {
                        finalStats = event.stats
                        isFirst = true
                    }
                }
                val now = System.nanoTime()
                if (isFirst || now - lastFlushNano >= FLUSH_INTERVAL_NS) {
                    lastFlushNano = now
                    val cStr = content.toString()
                    val tStr = thinking.toString().ifEmpty { null }
                    _uiState.update { state ->
                        val updated = state.messages.map { turn ->
                            if (turn.id == assistantID) {
                                turn.copy(content = cStr, thinkingContent = tStr, thinkingDuration = thinkingDurationSec)
                            } else {
                                turn
                            }
                        }
                        state.copy(messages = updated)
                    }
                }
            }
        } catch (_: CancellationException) {
            wasStopped = true
        } catch (error: Throwable) {
            failure = error
        }

        val finalContent = content.toString()
        val finalThinking = thinking.toString().ifEmpty { null }
        val hasAnswer = finalContent.isNotBlank()
        if (thinkingDurationSec == null) {
            thinkingDurationSec = thinkingStartMs?.let { (System.currentTimeMillis() - it) / 1000.0 }
        }

        val bannerError = when {
            failure != null && !wasStopped -> {
                if (failure is SalkRuntimeError.ContextOverflow) {
                    "That's more than Salk can read at once. Try a shorter message, or start a new chat."
                } else {
                    failure.message ?: "Salk had a problem while answering."
                }
            }
            !hasAnswer && !wasStopped -> "Salk didn't find the words this time."
            else -> null
        }

        _uiState.update { state ->
            val nextMsgs = if (hasAnswer || wasStopped) {
                state.messages.map { turn ->
                    if (turn.id == assistantID) {
                        turn.copy(
                            content = finalContent,
                            thinkingContent = finalThinking,
                            thinkingDuration = thinkingDurationSec,
                            isStreaming = false,
                            stats = finalStats,
                        )
                    } else {
                        turn
                    }
                }
            } else {
                state.messages.filterNot { it.id == assistantID }
            }
            state.copy(
                messages = nextMsgs,
                thinkingStartedAtMs = null,
                preparation = null,
                activeToolStatus = null,
                pendingWebSearchPermission = null,
                isGenerating = false,
                errorBannerMessage = bannerError ?: state.errorBannerMessage,
            )
        }

        if (hasAnswer || wasStopped) {
            try {
                store.appendMessage(
                    conversationId = conversation.id,
                    id = assistantID,
                    role = MessageRole.ASSISTANT,
                    content = finalContent,
                    thinkingText = finalThinking,
                    thinkingSeconds = thinkingDurationSec,
                    stats = finalStats,
                    isVoiceOrigin = isVoiceOrigin,
                    modelId = model.id,
                )
            } catch (error: Throwable) {
                _uiState.update {
                    it.copy(errorBannerMessage = "Salk couldn't save this answer. ${error.message.orEmpty()}")
                }
            }
        }

        reloadConversations()
        refreshContextBudget()
        onStatsUpdated?.invoke()
        if (hasAnswer && !wasStopped) {
            onReplyDelivered?.invoke(conversation.title, finalContent)
        }
        return wasStopped
    }

    companion object {
        private const val FLUSH_INTERVAL_NS = 25_000_000L // ~40 Hz
        private const val MISSING_MODEL_MESSAGE =
            "Salk needs its model to answer, and it's not downloaded on this phone."

        private fun budget(
            usedTokens: Int,
            prefs: AppPreferences,
            maxTokens: Int = prefs.contextWindow.tokenCount,
        ): ContextBudgetStatus {
            return MemoryBudgetGuard.evaluateContextBudget(
                usedTokens = usedTokens,
                maxContextTokens = maxTokens,
                reservedResponseTokens = ConversationCompactor.reservedResponseTokens(
                    maxResponseTokens = prefs.maxResponseTokens,
                    contextTokens = maxTokens,
                ),
            )
        }

        private fun systemPrompt(
            conversation: ConversationRecord?,
            prefs: AppPreferences,
            memory: ConversationMemory,
        ): String {
            val base = conversation?.systemPrompt?.takeIf { it.isNotEmpty() } ?: prefs.systemPrompt
            return ConversationCompactor.systemPrompt(base, memory)
        }

        internal fun deriveTitle(prompt: String): String {
            val singleLine = prompt.replace("\n", " ").trim()
            if (singleLine.length <= 44) return singleLine
            val prefix = singleLine.take(44)
            val lastSpace = prefix.lastIndexOf(' ')
            return if (lastSpace > 16) "${prefix.substring(0, lastSpace)}…" else "$prefix…"
        }
    }
}
