import Foundation
import Observation
import SalkCore
import UIKit

/// What the voice mode sends to the model along with the person's words.
public struct VoiceConversationContext: Sendable {
    public let conversationID: UUID
    public let history: [ChatTurn]
    public let memory: ConversationMemory
    public let userMemoryPrompt: String?
    public let knowledgePromptIndex: String?

    public init(
        conversationID: UUID,
        history: [ChatTurn],
        memory: ConversationMemory = .full,
        userMemoryPrompt: String? = nil,
        knowledgePromptIndex: String? = nil
    ) {
        self.conversationID = conversationID
        self.history = history
        self.memory = memory
        self.userMemoryPrompt = userMemoryPrompt
        self.knowledgePromptIndex = knowledgePromptIndex
    }
}

/// Pending opt-in confirmation shown to the user before Salk queries the live internet.
public struct WebSearchPermissionRequest: Identifiable, Sendable, Hashable {
    public let id: UUID
    public let query: String

    public init(id: UUID = UUID(), query: String) {
        self.id = id
        self.query = query
    }
}

/// What Salk is busy with before the first word of an answer.
public enum ReplyPreparation: Sendable, Hashable {
    case loadingModel
    case makingRoom
}

/// Main-actor observable ViewModel driving multi-turn on-device streaming chat,
/// throttled UI token flushing, `<think>` capture, exact `calcTokens` context budgeting,
/// summing up long chats, Read Aloud, and per-conversation KV-cache cleanup.
@MainActor
@Observable
public final class ChatViewModel {

    // MARK: - Observable State

    public private(set) var conversations: [ConversationEntity] = []
    public private(set) var activeConversation: ConversationEntity?
    public private(set) var messages: [ChatTurn] = []

    public var draftText: String = ""
    public var searchQuery: String = ""
    public var selectedProjectFilter: String?

    /// True from the moment a message is sent until its answer is complete or stopped.
    public private(set) var isGenerating: Bool = false
    public private(set) var preparation: ReplyPreparation?
    public private(set) var activeToolStatus: String?
    public private(set) var pendingWebSearchPermission: WebSearchPermissionRequest?
    public private(set) var thinkingStartedAt: Date?

    public private(set) var contextBudget: ContextBudgetStatus
    /// True while the oldest messages are being summed up.
    public private(set) var isCompacting: Bool = false
    /// The chat is almost full and summing it up again would lose too much: the person decides.
    public private(set) var needsLongChatChoice: Bool = false
    /// Notes standing in for the messages before `memory.firstRememberedID`.
    public private(set) var memory: ConversationMemory = .full
    public private(set) var errorBannerMessage: String?

    public private(set) var loadingReadAloudMessageID: UUID?
    public private(set) var speakingMessageID: UUID?
    /// Paragraph being read aloud right now.
    public private(set) var speakingBlockID: String?
    public private(set) var copiedMessageID: UUID?

    // MARK: - Dependencies

    private let llmRuntime: any LLMRuntimeProtocol
    private let ttsRuntime: any TTSRuntimeProtocol
    private let downloadRuntime: any ModelDownloadRuntimeProtocol
    private let audioPipeline: any AudioPipelineProtocol
    private let store: LocalConversationStore
    private let preferencesProvider: @MainActor () -> AppPreferences
    private let resolvedChatModelProvider: @MainActor () -> ModelDescriptor
    private let resolvedContextTokensProvider: @MainActor () -> Int
    private let webSearchRuntime: (any WebSearchRuntimeProtocol)?
    private let knowledgeRuntime: (any KnowledgeRuntimeProtocol)?
    private let isOfflineProvider: @MainActor () -> Bool
    private let onWebSearchModeChanged: (@MainActor (WebSearchPermissionMode) -> Void)?
    private let onMemoryChanged: (@MainActor () -> Void)?
    private let onStatsUpdated: (@MainActor () async -> Void)?

    // MARK: - Task & Throttle State

    private var generationTask: Task<Void, Never>?
    private var compactionTask: Task<Bool, Never>?
    private var readAloudTask: Task<Void, Never>?
    private var copiedResetTask: Task<Void, Never>?
    private var pendingWebSearchContinuation: CheckedContinuation<Bool, Never>?
    private let flushInterval: Duration = .milliseconds(25) // ~40 Hz smooth UI updates

    // MARK: - Init

    public init(
        llmRuntime: any LLMRuntimeProtocol,
        ttsRuntime: any TTSRuntimeProtocol,
        downloadRuntime: any ModelDownloadRuntimeProtocol,
        audioPipeline: any AudioPipelineProtocol,
        store: LocalConversationStore,
        preferencesProvider: @escaping @MainActor () -> AppPreferences,
        resolvedChatModelProvider: (@MainActor () -> ModelDescriptor)? = nil,
        resolvedContextTokensProvider: (@MainActor () -> Int)? = nil,
        webSearchRuntime: (any WebSearchRuntimeProtocol)? = nil,
        knowledgeRuntime: (any KnowledgeRuntimeProtocol)? = nil,
        isOfflineProvider: @escaping @MainActor () -> Bool = { false },
        onWebSearchModeChanged: (@MainActor (WebSearchPermissionMode) -> Void)? = nil,
        onMemoryChanged: (@MainActor () -> Void)? = nil,
        onStatsUpdated: (@MainActor () async -> Void)? = nil
    ) {
        self.llmRuntime = llmRuntime
        self.ttsRuntime = ttsRuntime
        self.downloadRuntime = downloadRuntime
        self.audioPipeline = audioPipeline
        self.store = store
        self.preferencesProvider = preferencesProvider
        self.resolvedChatModelProvider = resolvedChatModelProvider ?? { preferencesProvider().resolvedChatModel }
        self.resolvedContextTokensProvider = resolvedContextTokensProvider ?? { preferencesProvider().contextWindow.tokenCount }
        self.webSearchRuntime = webSearchRuntime
        self.knowledgeRuntime = knowledgeRuntime
        self.isOfflineProvider = isOfflineProvider
        self.onWebSearchModeChanged = onWebSearchModeChanged
        self.onMemoryChanged = onMemoryChanged
        self.onStatsUpdated = onStatsUpdated
        self.contextBudget = Self.budget(usedTokens: 0, preferences: preferencesProvider())
        reloadConversations()
    }

    // MARK: - Computed Helpers

    public var availableProjects: [String] {
        var seen = Set<String>()
        var result: [String] = []
        for convo in conversations where !convo.messages.isEmpty {
            guard let raw = convo.projectName?.trimmingCharacters(in: .whitespacesAndNewlines), !raw.isEmpty else {
                continue
            }
            let key = raw.lowercased()
            if seen.insert(key).inserted {
                result.append(raw)
            }
        }
        return result.sorted { $0.localizedCaseInsensitiveCompare($1) == .orderedAscending }
    }

    /// Chats with something in them, narrowed down by optional project filter and search field.
    public var filteredConversations: [ConversationEntity] {
        let started = conversations.filter { !$0.messages.isEmpty }
        let byProject: [ConversationEntity]
        if let filter = selectedProjectFilter?.trimmingCharacters(in: .whitespacesAndNewlines), !filter.isEmpty {
            byProject = started.filter { $0.projectName?.caseInsensitiveCompare(filter) == .orderedSame }
        } else {
            byProject = started
        }
        let trimmed = searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return byProject }
        let lowered = trimmed.lowercased()
        return byProject.filter { convo in
            if convo.title.lowercased().contains(lowered) { return true }
            if convo.projectName?.lowercased().contains(lowered) == true { return true }
            return convo.messages.contains { $0.content.lowercased().contains(lowered) }
        }
    }

    public func setProjectFilter(_ project: String?) {
        let trimmed = project?.trimmingCharacters(in: .whitespacesAndNewlines)
        selectedProjectFilter = (trimmed?.isEmpty == false) ? trimmed : nil
    }

    public func updateConversationOrganization(
        conversationId: UUID,
        projectName: String?,
        tagColor: ChatTagColor,
        tagIcon: ChatTagIcon
    ) {
        guard let convo = conversations.first(where: { $0.id == conversationId })
            ?? (try? store.fetchConversation(id: conversationId)) else {
            return
        }
        do {
            try store.updateOrganization(
                conversation: convo,
                projectName: projectName,
                tagColor: tagColor,
                tagIcon: tagIcon
            )
            reloadConversations()
            if let currentFilter = selectedProjectFilter,
               !availableProjects.contains(where: { $0.caseInsensitiveCompare(currentFilter) == .orderedSame })
            {
                selectedProjectFilter = nil
            }
        } catch {
            errorBannerMessage = "Couldn't update chat organization. \(error.localizedDescription)"
        }
    }

    public func respondToWebSearchPermission(allow: Bool, alwaysAllow: Bool = false) {
        if allow && alwaysAllow {
            onWebSearchModeChanged?(.alwaysAllow)
        }
        pendingWebSearchPermission = nil
        let cont = pendingWebSearchContinuation
        pendingWebSearchContinuation = nil
        cont?.resume(returning: allow)
    }

    public var canSendDraft: Bool {
        !draftText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && !isGenerating
    }

    public var canRegenerate: Bool {
        !isGenerating && messages.contains(where: { $0.role == .user })
    }

    /// The last message has no answer: it failed, or the app was closed before one arrived.
    public var isLastMessageUnanswered: Bool {
        !isGenerating && messages.last?.role == .user
    }

    /// How full the model's memory of this chat is, worth showing only once the chat gets long.
    public var visibleContextFraction: Double? {
        let fraction = contextBudget.fractionUsed
        return fraction >= ConversationCompactor.noticeThreshold ? min(1, fraction) : nil
    }

    /// Whether there is anything old enough to sum up or forget.
    public var canMakeRoom: Bool {
        guard !isGenerating, !isCompacting else { return false }
        return compactionPlan() != nil
    }

    // MARK: - Conversation Management

    public func reloadConversations() {
        do {
            conversations = try store.fetchConversations()
            if let current = activeConversation,
               let refreshed = conversations.first(where: { $0.id == current.id }) {
                activeConversation = refreshed
                messages = refreshed.sortedMessages.map { $0.toChatTurn() }
            } else if activeConversation == nil, let first = conversations.first {
                activeConversation = first
                messages = first.sortedMessages.map { $0.toChatTurn() }
            } else if conversations.isEmpty {
                activeConversation = nil
                messages = []
            }
            memory = activeConversation?.memory ?? .full
        } catch {
            errorBannerMessage = "Salk couldn't open your chats. \(error.localizedDescription)"
        }
    }

    @discardableResult
    public func createNewConversation() -> ConversationEntity? {
        if isGenerating || isCompacting {
            Task { await cancelGeneration() }
        }
        errorBannerMessage = nil
        // An empty chat is already a new chat.
        if let active = activeConversation, active.messages.isEmpty {
            return active
        }
        let prefs = preferencesProvider()
        do {
            let conversation = try store.createConversation(
                title: "New Chat",
                modelId: prefs.selectedChatModelID,
                systemPrompt: prefs.systemPrompt
            )
            activeConversation = conversation
            messages = []
            reloadConversations()
            contextBudget = Self.budget(usedTokens: 0, preferences: prefs)
            needsLongChatChoice = false
            return conversation
        } catch {
            errorBannerMessage = "Salk couldn't start a new chat. \(error.localizedDescription)"
            return nil
        }
    }

    public func selectConversation(_ conversation: ConversationEntity) {
        guard activeConversation?.id != conversation.id else { return }
        if isGenerating || isCompacting {
            Task { await cancelGeneration() }
        }
        activeConversation = conversation
        messages = conversation.sortedMessages.map { $0.toChatTurn() }
        memory = conversation.memory
        needsLongChatChoice = false
        errorBannerMessage = nil
        Task { await refreshContextBudget() }
    }

    public func deleteConversation(_ conversation: ConversationEntity) async {
        let isDeletingActive = (activeConversation?.id == conversation.id)
        if isDeletingActive && (isGenerating || isCompacting) {
            await cancelGeneration()
            _ = await compactionTask?.value
            await generationTask?.value
        }
        do {
            let deletedID = try store.deleteConversation(conversation)
            await llmRuntime.clearKVCache(conversationID: deletedID)
            if isDeletingActive {
                activeConversation = nil
                messages = []
            }
            reloadConversations()
            await refreshContextBudget()
        } catch {
            errorBannerMessage = "Salk couldn't delete that chat. \(error.localizedDescription)"
        }
    }

    public func deleteAllConversations() async {
        if isGenerating || isCompacting {
            await cancelGeneration()
            _ = await compactionTask?.value
            await generationTask?.value
        }
        do {
            let ids = try store.deleteAllConversations()
            for id in ids {
                await llmRuntime.clearKVCache(conversationID: id)
            }
            await llmRuntime.clearAllAutoKVCaches()
            activeConversation = nil
            messages = []
            reloadConversations()
            await refreshContextBudget()
        } catch {
            errorBannerMessage = "Salk couldn't delete your chats. \(error.localizedDescription)"
        }
    }

    /// Appends a completed turn pair from Voice Loop directly into the active conversation
    /// so hands-free voice turns remain seamlessly visible in local chat history.
    public func recordVoiceTurn(
        userTranscript: String,
        assistantReply: String,
        thinkingText: String? = nil,
        stats: GenerationStats? = nil
    ) {
        let trimmedUser = userTranscript.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedUser.isEmpty else { return }

        let conversation = ensureActiveConversation()
        guard let conversation else { return }

        do {
            let prefs = preferencesProvider()
            if conversation.title == "New Chat" {
                conversation.title = Self.deriveTitle(from: trimmedUser)
            }
            let userEntity = try store.appendMessage(
                to: conversation,
                role: .user,
                content: trimmedUser,
                isVoiceOrigin: true,
                modelId: prefs.selectedChatModelID
            )
            messages.append(userEntity.toChatTurn())

            let trimmedReply = assistantReply.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmedReply.isEmpty {
                let assistantEntity = try store.appendMessage(
                    to: conversation,
                    role: .assistant,
                    content: trimmedReply,
                    thinkingText: thinkingText,
                    stats: stats,
                    isVoiceOrigin: true,
                    modelId: prefs.selectedChatModelID
                )
                messages.append(assistantEntity.toChatTurn())
            }
            reloadConversations()
            Task {
                await refreshContextBudget()
                await compactIfNeeded()
            }
        } catch {
            errorBannerMessage = "Salk couldn't save what you said. \(error.localizedDescription)"
        }
    }

    /// Everything the voice mode needs to answer inside this chat, with room made first if it's full.
    public func prepareVoiceTurn() async -> VoiceConversationContext {
        await settleCompaction()
        await refreshContextBudget()
        if preferencesProvider().autoTrimContext,
           contextBudget.fractionUsed >= ConversationCompactor.urgentThreshold {
            await compact(isUrgent: true)
        }
        let conversation = ensureActiveConversation()
        let prefs = preferencesProvider()
        let userMemoryPrompt = prefs.enableUserMemory
            ? UserMemoryFormatter.formatForSystemPrompt((try? store.fetchMemoryItems()) ?? [])
            : nil
        let activePacks = await knowledgeRuntime?.listActivePacks() ?? []
        let knowledgeIndex = KnowledgeChunker.formatPromptIndex(activePacks)
        return VoiceConversationContext(
            conversationID: conversation?.id ?? UUID(),
            history: ConversationCompactor.rememberedTurns(in: messages, memory: memory),
            memory: memory,
            userMemoryPrompt: userMemoryPrompt,
            knowledgePromptIndex: knowledgeIndex
        )
    }

    // MARK: - Sending & Streaming Chat

    public func sendDraft() async {
        let prompt = draftText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !prompt.isEmpty else { return }
        draftText = ""
        await sendMessage(prompt, isVoiceOrigin: false)
    }

    public func sendMessage(_ text: String, isVoiceOrigin: Bool = false) async {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, !isGenerating else { return }

        errorBannerMessage = nil

        guard let conversation = ensureActiveConversation() else { return }
        let prefs = preferencesProvider()

        if conversation.title == "New Chat" {
            conversation.title = Self.deriveTitle(from: trimmed)
        }
        conversation.modelId = prefs.selectedChatModelID

        do {
            let userEntity = try store.appendMessage(
                to: conversation,
                role: .user,
                content: trimmed,
                isVoiceOrigin: isVoiceOrigin,
                modelId: prefs.selectedChatModelID
            )
            messages.append(userEntity.toChatTurn())
            reloadConversations()
        } catch {
            errorBannerMessage = "Salk couldn't save your message. \(error.localizedDescription)"
            return
        }

        await streamAssistantResponse(for: conversation, preferences: prefs, isVoiceOrigin: isVoiceOrigin)
    }

    public func regenerateLastResponse() async {
        guard !isGenerating, let conversation = activeConversation else { return }
        errorBannerMessage = nil
        let sorted = conversation.sortedMessages
        guard sorted.contains(where: { $0.role == .user }) else { return }
        // Never throw away an answer that can't be replaced.
        guard await downloadRuntime.isInstalled(modelID: preferencesProvider().resolvedChatModel.id) else {
            errorBannerMessage = Self.missingModelMessage
            return
        }

        // Remove trailing assistant response(s) after the latest user message.
        var toRemoveIDs = Set<UUID>()
        for msg in sorted.reversed() {
            if msg.role == .assistant {
                toRemoveIDs.insert(msg.id)
            } else {
                break
            }
        }

        if !toRemoveIDs.isEmpty {
            do {
                try store.removeMessages(withIDs: toRemoveIDs, from: conversation)
                messages.removeAll { toRemoveIDs.contains($0.id) }
                await llmRuntime.clearKVCache(conversationID: conversation.id)
                reloadConversations()
            } catch {
                errorBannerMessage = "Salk couldn't try again. \(error.localizedDescription)"
                return
            }
        }

        await streamAssistantResponse(
            for: conversation,
            preferences: preferencesProvider(),
            isVoiceOrigin: false
        )
    }

    /// Stops the answer being written and any summary in progress.
    public func cancelGeneration() async {
        generationTask?.cancel()
        compactionTask?.cancel()
        await llmRuntime.cancelActiveGeneration()
    }

    // MARK: - Long Chats

    private static func budget(usedTokens: Int, preferences prefs: AppPreferences) -> ContextBudgetStatus {
        let maxTokens = prefs.contextWindow.tokenCount
        return MemoryBudgetGuard.evaluateContextBudget(
            usedTokens: usedTokens,
            maxContextTokens: maxTokens,
            reservedResponseTokens: ConversationCompactor.reservedResponseTokens(
                maxResponseTokens: prefs.maxResponseTokens,
                contextTokens: maxTokens
            )
        )
    }

    private func systemPrompt(for conversation: ConversationEntity?, preferences prefs: AppPreferences) -> String {
        let base = conversation.map(\.systemPrompt).flatMap { $0.isEmpty ? nil : $0 } ?? prefs.systemPrompt
        return ConversationCompactor.systemPrompt(base, memory: memory)
    }

    public func refreshContextBudget() async {
        let prefs = preferencesProvider()
        let conversationID = activeConversation?.id
        let turns = ConversationCompactor.rememberedTurns(in: messages, memory: memory)

        var usedTokens = 0
        if !turns.isEmpty {
            let system = systemPrompt(for: activeConversation, preferences: prefs)
            if let loadedID = await llmRuntime.loadedChatModelID(),
               let exact = try? await llmRuntime.countTokens(modelID: loadedID, messages: turns, systemPrompt: system) {
                usedTokens = exact
            } else {
                usedTokens = MemoryBudgetGuard.estimateTokens(for: turns, systemPrompt: system)
            }
        }

        // The person may have opened another chat while the tokens were being counted.
        guard activeConversation?.id == conversationID else { return }
        contextBudget = Self.budget(usedTokens: usedTokens, preferences: prefs)
        activeConversation?.estimatedTokens = usedTokens
        needsLongChatChoice = contextBudget.fractionUsed >= ConversationCompactor.compactionThreshold
            && (memory.compactionCount >= ConversationCompactor.maximumCompactions || !prefs.autoTrimContext)
            && compactionPlan() != nil
    }

    /// Lets the model drop the oldest messages without keeping notes about them.
    /// They stay in the chat for the person to read.
    public func forgetOldestMessages() async {
        guard !isGenerating, !isCompacting, let conversation = activeConversation,
              let plan = compactionPlan() else { return }
        await remember(ConversationMemory(firstRememberedID: plan.firstRememberedID), in: conversation)
    }

    /// Sums up the oldest messages now.
    /// Returns `false` when there was nothing to sum up or it didn't work out.
    @discardableResult
    public func makeRoom() async -> Bool {
        guard !isGenerating, !isCompacting else { return false }
        let prefs = preferencesProvider()
        guard await downloadRuntime.isInstalled(modelID: prefs.resolvedChatModel.id) else { return false }
        do {
            try await loadChatModelIfNeeded(preferences: prefs)
        } catch {
            errorBannerMessage = error.localizedDescription
            return false
        }
        return await compact(isUrgent: false)
    }

    private func compactIfNeeded() async {
        guard preferencesProvider().autoTrimContext,
              !isGenerating, !isCompacting,
              contextBudget.fractionUsed >= ConversationCompactor.compactionThreshold,
              memory.compactionCount < ConversationCompactor.maximumCompactions
        else { return }
        await compact(isUrgent: false)
    }

    /// A new message matters more than a summary: drop it if there is still room, otherwise let it finish.
    private func settleCompaction() async {
        guard let compactionTask else { return }
        if contextBudget.fractionUsed < ConversationCompactor.urgentThreshold {
            compactionTask.cancel()
            await llmRuntime.cancelActiveGeneration()
        }
        _ = await compactionTask.value
    }

    private func compactionPlan() -> CompactionPlan? {
        ConversationCompactor.plan(
            for: ConversationCompactor.rememberedTurns(in: messages, memory: memory),
            measuredTokens: contextBudget.usedTokens,
            promptLimit: contextBudget.effectivePromptLimit
        )
    }

    /// - Parameter isUrgent: There is no room for the next answer, so the oldest messages go
    ///   even if the notes about them can't be written.
    @discardableResult
    private func compact(isUrgent: Bool) async -> Bool {
        guard let conversation = activeConversation, let plan = compactionPlan() else { return false }
        let previous = memory
        isCompacting = true
        let task = Task { @MainActor [weak self] () -> Bool in
            guard let self else { return false }
            let notes = await self.writeNotes(for: plan, previousSummary: previous.summary)
            guard !Task.isCancelled, self.activeConversation?.id == conversation.id,
                  notes != nil || isUrgent
            else { return false }
            await self.remember(
                ConversationMemory(
                    summary: notes ?? previous.summary,
                    firstRememberedID: plan.firstRememberedID,
                    compactionCount: previous.compactionCount + 1
                ),
                in: conversation
            )
            return true
        }
        compactionTask = task
        // A stop during an answer also has to reach the summary that answer is waiting for.
        let didCompact = await withTaskCancellationHandler {
            await task.value
        } onCancel: {
            task.cancel()
        }
        compactionTask = nil
        isCompacting = false
        return didCompact
    }

    private func remember(_ newMemory: ConversationMemory, in conversation: ConversationEntity) async {
        memory = newMemory
        conversation.memory = newMemory
        do {
            try store.save()
        } catch {
            errorBannerMessage = "Salk couldn't save this chat. \(error.localizedDescription)"
        }
        await llmRuntime.clearKVCache(conversationID: conversation.id)
        await refreshContextBudget()
    }

    /// Asks the model for notes about the older messages. `nil` if it was interrupted or wrote nothing useful.
    private func writeNotes(for plan: CompactionPlan, previousSummary: String?) async -> String? {
        let prefs = preferencesProvider()
        let contextTokens = prefs.contextWindow.tokenCount
        let requestID = UUID()
        let prompt = ConversationCompactor.summaryPrompt(
            for: plan.older,
            previousSummary: previousSummary,
            tokenRatio: plan.tokenRatio,
            contextTokens: contextTokens
        )
        let stream = await llmRuntime.streamCompletion(
            LLMGenerationRequest(
                conversationID: requestID,
                modelID: prefs.resolvedChatModel.id,
                messages: [ChatTurn(role: .user, content: prompt)],
                systemPrompt: "",
                maxTokens: ConversationCompactor.summaryTokenLimit,
                temperature: 0.2,
                topP: 0.9,
                captureThinking: false,
                reasoningBudget: nil,
                contextSize: contextTokens
            )
        )
        var text = ""
        var isComplete = false
        do {
            for try await event in stream {
                if Task.isCancelled { break }
                switch event {
                case .textDelta(let delta): text += delta
                case .completed: isComplete = true
                case .thinkingDelta, .toolStatus: break
                }
            }
        } catch {
            isComplete = false
        }
        await llmRuntime.clearKVCache(conversationID: requestID)
        return isComplete ? ConversationCompactor.cleanSummary(text) : nil
    }

    // MARK: - Message Actions (Copy & Read Aloud)

    public func copyMessage(_ turn: ChatTurn) {
        UIPasteboard.general.string = turn.content
        copiedMessageID = turn.id
        copiedResetTask?.cancel()
        copiedResetTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(2))
            guard !Task.isCancelled else { return }
            if self?.copiedMessageID == turn.id {
                self?.copiedMessageID = nil
            }
        }
    }

    public func toggleReadAloud(for turn: ChatTurn) async {
        if speakingMessageID == turn.id {
            await stopReadAloud()
            return
        }
        await readAloud(messageID: turn.id, text: turn.content)
    }

    /// Reads an answer paragraph by paragraph, so the first words come quickly and the screen can follow.
    public func readAloud(messageID: UUID, text: String) async {
        let segments = SpeechSegment.segments(from: text)
        guard !segments.isEmpty else { return }

        await stopReadAloud()
        loadingReadAloudMessageID = messageID
        speakingMessageID = messageID
        errorBannerMessage = nil

        let prefs = preferencesProvider()
        let ttsModel = prefs.resolvedTTSModel
        let tts = ttsRuntime

        readAloudTask = Task { @MainActor [weak self] in
            guard let self else { return }
            defer {
                if self.loadingReadAloudMessageID == messageID {
                    self.loadingReadAloudMessageID = nil
                }
                if self.speakingMessageID == messageID, !Task.isCancelled {
                    self.speakingMessageID = nil
                    self.speakingBlockID = nil
                }
            }

            do {
                guard await self.downloadRuntime.isInstalled(modelID: ttsModel.id) else {
                    self.errorBannerMessage = "Salk's voice isn't on this iPhone. You can download it in Settings, under Models."
                    return
                }
                if await tts.loadedTTSModelID() != ttsModel.id {
                    try await tts.loadTTSModel(ttsModel, voice: prefs.selectedVoice)
                }

                // The next paragraph is prepared while the current one plays.
                func prepare(_ index: Int) -> Task<TTSAudioChunk, Error>? {
                    guard index < segments.count else { return nil }
                    let segment = segments[index].text
                    return Task {
                        try await tts.synthesize(text: segment, voice: prefs.selectedVoice, speed: prefs.ttsSpeed)
                    }
                }
                var next = prepare(0)
                for (index, segment) in segments.enumerated() {
                    guard let audio = try await next?.value else { return }
                    try Task.checkCancellation()
                    if self.loadingReadAloudMessageID == messageID {
                        self.loadingReadAloudMessageID = nil
                    }
                    next = prepare(index + 1)
                    self.speakingBlockID = segment.blockID
                    try await self.audioPipeline.enqueuePlayback(audio)
                    await self.audioPipeline.waitForPlaybackCompletion()
                    if Task.isCancelled {
                        next?.cancel()
                        return
                    }
                }
            } catch is CancellationError {
                // The person tapped stop.
            } catch {
                self.errorBannerMessage = error.localizedDescription
            }
        }
    }

    public func stopReadAloud() async {
        readAloudTask?.cancel()
        readAloudTask = nil
        loadingReadAloudMessageID = nil
        speakingMessageID = nil
        speakingBlockID = nil
        await audioPipeline.stopPlaybackImmediately()
    }

    public func dismissErrorBanner() {
        errorBannerMessage = nil
    }

    // MARK: - Private Streaming Pipeline

    private static let missingModelMessage = "Salk needs its model to answer, and it's not downloaded on this iPhone."

    private func ensureActiveConversation() -> ConversationEntity? {
        if let active = activeConversation {
            return active
        }
        return createNewConversation()
    }

    private func loadChatModelIfNeeded(preferences prefs: AppPreferences) async throws {
        let model = resolvedChatModelProvider()
        guard await llmRuntime.loadedChatModelID() != model.id else { return }
        preparation = .loadingModel
        defer { preparation = nil }
        _ = try await llmRuntime.loadChatModel(
            model,
            contextSize: resolvedContextTokensProvider(),
            kvPolicy: prefs.kvCachePolicy
        )
    }

    private func streamAssistantResponse(
        for conversation: ConversationEntity,
        preferences prefs: AppPreferences,
        isVoiceOrigin: Bool
    ) async {
        let model = resolvedChatModelProvider()
        let isModelInstalled: Bool
        if model.isCustom {
            isModelInstalled = true
        } else {
            isModelInstalled = await downloadRuntime.isInstalled(modelID: model.id)
        }
        guard isModelInstalled else {
            errorBannerMessage = Self.missingModelMessage
            return
        }
        guard !isGenerating else { return }

        let assistantID = UUID()
        messages.append(
            ChatTurn(
                id: assistantID,
                role: .assistant,
                content: "",
                createdAt: Date(),
                isVoiceOrigin: isVoiceOrigin,
                isStreaming: true
            )
        )
        isGenerating = true

        let task = Task { @MainActor [weak self] in
            guard let self else { return }
            await self.runGeneration(
                assistantID: assistantID,
                conversation: conversation,
                preferences: prefs,
                isVoiceOrigin: isVoiceOrigin
            )
        }
        generationTask = task
        await task.value
        generationTask = nil

        // Stop means stop: the summary can wait for the next message.
        if !task.isCancelled {
            await compactIfNeeded()
        }
    }

    private func runGeneration(
        assistantID: UUID,
        conversation: ConversationEntity,
        preferences prefs: AppPreferences,
        isVoiceOrigin: Bool
    ) async {
        let model = resolvedChatModelProvider()
        let contextTokens = resolvedContextTokensProvider()
        var content = ""
        var thinking = ""
        var thinkingDuration: TimeInterval?
        var finalStats: GenerationStats?
        var failure: Error?

        do {
            try await loadChatModelIfNeeded(preferences: prefs)
            try Task.checkCancellation()

            await settleCompaction()
            await refreshContextBudget()
            if prefs.autoTrimContext, contextBudget.fractionUsed >= ConversationCompactor.urgentThreshold {
                preparation = .makingRoom
                await compact(isUrgent: true)
                preparation = nil
            }
            try Task.checkCancellation()

            let activePacks = await knowledgeRuntime?.listActivePacks() ?? []
            let canSearchKnowledge = knowledgeRuntime != nil && !activePacks.isEmpty
            let canWebSearch = webSearchRuntime != nil && prefs.webSearchMode != .off && !isOfflineProvider()
            let canRemember = prefs.enableUserMemory

            let fullSystemPrompt = buildEnrichedSystemPrompt(
                conversation: conversation,
                preferences: prefs,
                activePacks: activePacks,
                canWebSearch: canWebSearch,
                canRemember: canRemember
            )

            var webHandler: (@Sendable (String) async -> WebSearchToolOutcome)?
            if canWebSearch {
                webHandler = { [weak self] query in
                    guard let self else { return .denied }
                    return await self.handleWebSearchToolCall(query: query)
                }
            }

            var memoryHandler: (@Sendable (String, String) async -> SaveMemoryToolOutcome)?
            if canRemember {
                memoryHandler = { [weak self] section, fact in
                    guard let self else { return .disabled }
                    return await self.handleSaveMemoryToolCall(section: section, fact: fact)
                }
            }

            var knowledgeHandler: (@Sendable (String, String?) async -> KnowledgeToolOutcome)?
            if canSearchKnowledge, let kr = knowledgeRuntime {
                knowledgeHandler = { query, packFilter in
                    let response = await kr.search(query: query, packTitleFilter: packFilter, limit: 5)
                    return .results(response)
                }
            }

            let request = LLMGenerationRequest(
                conversationID: conversation.id,
                modelID: model.id,
                messages: ConversationCompactor.rememberedTurns(in: messages, memory: memory),
                systemPrompt: fullSystemPrompt,
                maxTokens: ConversationCompactor.responseTokenLimit(
                    maxResponseTokens: prefs.maxResponseTokens,
                    promptTokens: contextBudget.usedTokens,
                    contextTokens: contextTokens
                ),
                temperature: prefs.temperature,
                topP: prefs.topP,
                captureThinking: prefs.enableThinking && model.supportsThinking,
                reasoningBudget: prefs.enableThinking ? prefs.reasoningBudget : nil,
                contextSize: contextTokens,
                enableWebSearch: canWebSearch,
                webSearchHandler: webHandler,
                enableUserMemory: canRemember,
                saveMemoryHandler: memoryHandler,
                enableKnowledgeSearch: canSearchKnowledge,
                knowledgeSearchHandler: knowledgeHandler
            )

            let clock = ContinuousClock()
            var lastFlush = clock.now - flushInterval
            for try await event in await llmRuntime.streamCompletion(request) {
                if Task.isCancelled { break }
                var isFirst = false
                switch event {
                case .thinkingDelta(let delta):
                    if thinking.isEmpty {
                        thinkingStartedAt = Date()
                        isFirst = true
                    }
                    thinking += delta
                case .textDelta(let delta):
                    if content.isEmpty {
                        thinkingDuration = thinkingStartedAt.map { Date().timeIntervalSince($0) }
                        isFirst = true
                    }
                    content += delta
                case .toolStatus(let status):
                    activeToolStatus = status
                    continue
                case .completed(let stats):
                    finalStats = stats
                    isFirst = true
                }
                flushStreamingUpdateIfNeeded(
                    assistantID: assistantID,
                    content: content,
                    thinking: thinking,
                    thinkingDuration: thinkingDuration,
                    clock: clock,
                    lastFlush: &lastFlush,
                    force: isFirst
                )
            }
        } catch is CancellationError {
            // Stopped by the person: whatever was written stays.
        } catch {
            failure = error
        }

        let wasStopped = Task.isCancelled
        let hasAnswer = !content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        if thinkingDuration == nil {
            thinkingDuration = thinkingStartedAt.map { Date().timeIntervalSince($0) }
        }
        thinkingStartedAt = nil
        activeToolStatus = nil
        preparation = nil
        isGenerating = false

        if let index = messages.firstIndex(where: { $0.id == assistantID }) {
            messages[index].content = content
            messages[index].thinkingContent = thinking.isEmpty ? nil : thinking
            messages[index].thinkingDuration = thinkingDuration
            messages[index].isStreaming = false
            messages[index].stats = finalStats
        }

        if let failure, !wasStopped {
            if case .contextOverflow? = failure as? SalkRuntimeError {
                errorBannerMessage = "That's more than Salk can read at once. Try a shorter message, or start a new chat."
            } else {
                errorBannerMessage = failure.localizedDescription
            }
        } else if !hasAnswer, !wasStopped {
            errorBannerMessage = "Salk didn't find the words this time."
        }

        if hasAnswer || wasStopped {
            persistAssistantMessage(
                id: assistantID,
                conversation: conversation,
                content: content,
                thinking: thinking.isEmpty ? nil : thinking,
                thinkingDuration: thinkingDuration,
                stats: finalStats,
                isVoiceOrigin: isVoiceOrigin,
                modelID: model.id
            )
        } else {
            messages.removeAll { $0.id == assistantID }
        }

        reloadConversations()
        await refreshContextBudget()
        await onStatsUpdated?()
    }

    private func flushStreamingUpdateIfNeeded(
        assistantID: UUID,
        content: String,
        thinking: String,
        thinkingDuration: TimeInterval?,
        clock: ContinuousClock,
        lastFlush: inout ContinuousClock.Instant,
        force: Bool
    ) {
        let now = clock.now
        guard force || (now - lastFlush) >= flushInterval else { return }
        lastFlush = now
        guard let idx = messages.firstIndex(where: { $0.id == assistantID }) else { return }
        messages[idx].content = content
        messages[idx].thinkingContent = thinking.isEmpty ? nil : thinking
        messages[idx].thinkingDuration = thinkingDuration
    }

    private func persistAssistantMessage(
        id: UUID,
        conversation: ConversationEntity,
        content: String,
        thinking: String?,
        thinkingDuration: TimeInterval?,
        stats: GenerationStats?,
        isVoiceOrigin: Bool,
        modelID: String
    ) {
        do {
            _ = try store.appendMessage(
                to: conversation,
                id: id,
                role: .assistant,
                content: content,
                thinkingText: thinking,
                thinkingSeconds: thinkingDuration,
                stats: stats,
                isVoiceOrigin: isVoiceOrigin,
                modelId: modelID
            )
        } catch {
            errorBannerMessage = "Salk couldn't save this answer. \(error.localizedDescription)"
        }
    }

    private func buildEnrichedSystemPrompt(
        conversation: ConversationEntity,
        preferences prefs: AppPreferences,
        activePacks: [KnowledgePack],
        canWebSearch: Bool,
        canRemember: Bool
    ) -> String {
        var prompt = systemPrompt(for: conversation, preferences: prefs)
        if prefs.enableUserMemory,
           let memBlock = UserMemoryFormatter.formatForSystemPrompt((try? store.fetchMemoryItems()) ?? [])
        {
            prompt += "\n\n\(memBlock)"
        }
        if let packIndex = KnowledgeChunker.formatPromptIndex(activePacks) {
            prompt += "\n\n\(packIndex)\n"
            prompt += "You have a strictly local, 100% offline `search_knowledge` tool that searches the user's active Knowledge Packs on this iPhone. Whenever the user asks about topics covered by any active Knowledge Pack, call `search_knowledge`, cite sources inline as `[Pack · Section]`, and say clearly if no matching excerpt is found."
        }
        if canWebSearch {
            prompt += "\n\nYou have an optional `web_search` tool for live or real-time information (such as current weather, news, prices, or recent events). Only invoke `web_search` when current internet data is needed; for everything else, answer directly offline."
        }
        if canRemember {
            prompt += "\n\nYou also have a strictly local on-device `remember_fact` tool. When the user shares durable personal information, preferences, or ongoing projects—or explicitly asks you to remember something—call `remember_fact` with a short `section` title and concise `fact`. Never duplicate facts already listed in Saved personal memory above."
        }
        return prompt
    }

    private func handleWebSearchToolCall(query: String) async -> WebSearchToolOutcome {
        guard !isOfflineProvider() else { return .offline }
        let mode = preferencesProvider().webSearchMode
        switch mode {
        case .off:
            return .denied
        case .ask:
            let approved = await withCheckedContinuation { continuation in
                pendingWebSearchContinuation = continuation
                pendingWebSearchPermission = WebSearchPermissionRequest(query: query)
            }
            guard approved else { return .denied }
        case .alwaysAllow:
            break
        }
        guard let webSearchRuntime else { return .offline }
        do {
            let response = try await webSearchRuntime.search(query: query, maxResults: 5)
            return .results(response)
        } catch {
            return .error(error.localizedDescription)
        }
    }

    private func handleSaveMemoryToolCall(section: String, fact: String) async -> SaveMemoryToolOutcome {
        guard preferencesProvider().enableUserMemory else { return .disabled }
        do {
            let outcome = try store.upsertMemoryItem(section: section, fact: fact)
            onMemoryChanged?()
            return outcome
        } catch {
            return .error(error.localizedDescription)
        }
    }

    private static func deriveTitle(from prompt: String) -> String {
        let singleLine = prompt
            .replacingOccurrences(of: "\n", with: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard singleLine.count > 44 else { return singleLine }
        let prefix = String(singleLine.prefix(44))
        if let lastSpace = prefix.lastIndex(of: " "), prefix.distance(from: prefix.startIndex, to: lastSpace) > 16 {
            return String(prefix[..<lastSpace]) + "…"
        }
        return prefix + "…"
    }
}
