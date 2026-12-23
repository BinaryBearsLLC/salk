import Foundation
import Observation
import SalkCore
import UIKit

/// Main-actor observable ViewModel driving multi-turn on-device streaming chat,
/// throttled UI token flushing, `<think>` capture, exact `calcTokens` context budgeting,
/// Read Aloud local TTS, and per-conversation KV-cache cleanup.
@MainActor
@Observable
public final class ChatViewModel {

    // MARK: - Observable State

    public private(set) var conversations: [ConversationEntity] = []
    public private(set) var activeConversation: ConversationEntity?
    public private(set) var messages: [ChatTurn] = []

    public var draftText: String = ""
    public var searchQuery: String = ""

    public private(set) var isGenerating: Bool = false
    public private(set) var isLoadingModel: Bool = false
    public private(set) var loadingStatusText: String?

    public private(set) var contextBudget: ContextBudgetStatus
    public private(set) var statusBannerMessage: String?
    public private(set) var errorBannerMessage: String?

    public private(set) var speakingMessageID: UUID?
    public private(set) var copiedMessageID: UUID?

    // MARK: - Dependencies

    private let llmRuntime: any LLMRuntimeProtocol
    private let ttsRuntime: any TTSRuntimeProtocol
    private let downloadRuntime: any ModelDownloadRuntimeProtocol
    private let audioPipeline: any AudioPipelineProtocol
    private let store: LocalConversationStore
    private let preferencesProvider: @MainActor () -> AppPreferences
    private let onStatsUpdated: (@MainActor () async -> Void)?

    // MARK: - Task & Throttle State

    private var generationTask: Task<Void, Never>?
    private var readAloudTask: Task<Void, Never>?
    private var copiedResetTask: Task<Void, Never>?
    private let flushInterval: Duration = .milliseconds(25) // ~40 Hz smooth UI updates

    // MARK: - Init

    public init(
        llmRuntime: any LLMRuntimeProtocol,
        ttsRuntime: any TTSRuntimeProtocol,
        downloadRuntime: any ModelDownloadRuntimeProtocol,
        audioPipeline: any AudioPipelineProtocol,
        store: LocalConversationStore,
        preferencesProvider: @escaping @MainActor () -> AppPreferences,
        onStatsUpdated: (@MainActor () async -> Void)? = nil
    ) {
        self.llmRuntime = llmRuntime
        self.ttsRuntime = ttsRuntime
        self.downloadRuntime = downloadRuntime
        self.audioPipeline = audioPipeline
        self.store = store
        self.preferencesProvider = preferencesProvider
        self.onStatsUpdated = onStatsUpdated
        let initialCtx = preferencesProvider().contextWindow.tokenCount
        self.contextBudget = MemoryBudgetGuard.evaluateContextBudget(
            usedTokens: 0,
            maxContextTokens: initialCtx
        )
        reloadConversations()
    }

    // MARK: - Computed Helpers

    public var filteredConversations: [ConversationEntity] {
        let trimmed = searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return conversations }
        let lowered = trimmed.lowercased()
        return conversations.filter { convo in
            if convo.title.lowercased().contains(lowered) { return true }
            return convo.messages.contains { $0.content.lowercased().contains(lowered) }
        }
    }

    public var canSendDraft: Bool {
        !draftText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && !isGenerating
    }

    public var canRegenerate: Bool {
        !isGenerating && messages.contains(where: { $0.role == .user })
    }

    public var activeModelDisplayName: String {
        preferencesProvider().resolvedChatModel.shortName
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
        } catch {
            errorBannerMessage = "Failed to load local chat history: \(error.localizedDescription)"
        }
    }

    @discardableResult
    public func createNewConversation() -> ConversationEntity? {
        if isGenerating {
            Task { await cancelGeneration() }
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
            statusBannerMessage = nil
            errorBannerMessage = nil
            reloadConversations()
            contextBudget = MemoryBudgetGuard.evaluateContextBudget(
                usedTokens: 0,
                maxContextTokens: prefs.contextWindow.tokenCount
            )
            return conversation
        } catch {
            errorBannerMessage = "Could not create local conversation: \(error.localizedDescription)"
            return nil
        }
    }

    public func selectConversation(_ conversation: ConversationEntity) {
        guard activeConversation?.id != conversation.id else { return }
        if isGenerating {
            Task { await cancelGeneration() }
        }
        activeConversation = conversation
        messages = conversation.sortedMessages.map { $0.toChatTurn() }
        statusBannerMessage = nil
        errorBannerMessage = nil
        Task { await refreshContextBudget() }
    }

    public func deleteConversation(_ conversation: ConversationEntity) async {
        let isDeletingActive = (activeConversation?.id == conversation.id)
        if isDeletingActive && isGenerating {
            await cancelGeneration()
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
            errorBannerMessage = "Could not delete conversation: \(error.localizedDescription)"
        }
    }

    public func deleteAllConversations() async {
        if isGenerating {
            await cancelGeneration()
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
            errorBannerMessage = "Could not clear conversations: \(error.localizedDescription)"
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
            Task { await refreshContextBudget() }
        } catch {
            errorBannerMessage = "Could not save voice transcript locally: \(error.localizedDescription)"
        }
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
        statusBannerMessage = nil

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
            errorBannerMessage = "Failed to save message locally: \(error.localizedDescription)"
            return
        }

        await streamAssistantResponse(for: conversation, preferences: prefs, isVoiceOrigin: isVoiceOrigin)
    }

    public func regenerateLastResponse() async {
        guard !isGenerating, let conversation = activeConversation else { return }
        let sorted = conversation.sortedMessages
        guard sorted.contains(where: { $0.role == .user }) else { return }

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
                errorBannerMessage = "Could not prepare regeneration: \(error.localizedDescription)"
                return
            }
        }

        await streamAssistantResponse(
            for: conversation,
            preferences: preferencesProvider(),
            isVoiceOrigin: false
        )
    }

    public func cancelGeneration() async {
        generationTask?.cancel()
        generationTask = nil
        await llmRuntime.cancelActiveGeneration()
    }

    // MARK: - Context Budget & Trimming

    public func refreshContextBudget() async {
        let prefs = preferencesProvider()
        let maxTokens = prefs.contextWindow.tokenCount
        let systemPrompt = activeConversation?.systemPrompt ?? prefs.systemPrompt

        let historyTurns = messages.filter { !$0.isStreaming && $0.errorMessage == nil }
        guard !historyTurns.isEmpty else {
            contextBudget = MemoryBudgetGuard.evaluateContextBudget(
                usedTokens: 0,
                maxContextTokens: maxTokens
            )
            return
        }

        let usedTokens: Int
        if let loadedID = await llmRuntime.loadedChatModelID(),
           let exact = try? await llmRuntime.countTokens(
               modelID: loadedID,
               messages: historyTurns,
               systemPrompt: systemPrompt
           ) {
            usedTokens = exact
        } else {
            usedTokens = MemoryBudgetGuard.estimateTokens(
                for: historyTurns,
                systemPrompt: systemPrompt
            )
        }

        contextBudget = MemoryBudgetGuard.evaluateContextBudget(
            usedTokens: usedTokens,
            maxContextTokens: maxTokens
        )
        activeConversation?.estimatedTokens = usedTokens
    }

    /// Trims oldest turns from the active conversation when context usage is high.
    /// Returns the number of dropped turns.
    @discardableResult
    public func trimActiveConversationHistory() async -> Int {
        guard let conversation = activeConversation else { return 0 }
        let prefs = preferencesProvider()
        let systemPrompt = conversation.systemPrompt.isEmpty ? prefs.systemPrompt : conversation.systemPrompt
        let budget = MemoryBudgetGuard.evaluateContextBudget(
            usedTokens: contextBudget.usedTokens,
            maxContextTokens: prefs.contextWindow.tokenCount
        )
        let targetLimit = Int(Double(budget.effectivePromptLimit) * 0.72)

        let trimResult = MemoryBudgetGuard.trimHistory(
            messages.filter { !$0.isStreaming },
            systemPrompt: systemPrompt,
            maxPromptTokens: max(512, targetLimit),
            minimumRecentTurns: 2
        )

        guard trimResult.didTrim else { return 0 }

        let keptIDs = Set(trimResult.keptTurns.map(\.id))
        let dropIDs = Set(messages.map(\.id)).subtracting(keptIDs)
        do {
            try store.removeMessages(withIDs: dropIDs, from: conversation)
            messages = trimResult.keptTurns
            await llmRuntime.clearKVCache(conversationID: conversation.id)
            reloadConversations()
            await refreshContextBudget()
            statusBannerMessage = "Trimmed \(trimResult.droppedTurnCount) older \(trimResult.droppedTurnCount == 1 ? "turn" : "turns") to keep context fast and safe."
            return trimResult.droppedTurnCount
        } catch {
            errorBannerMessage = "Failed to trim conversation history: \(error.localizedDescription)"
            return 0
        }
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

    public func readAloud(messageID: UUID, text: String) async {
        let cleanText = SentenceChunker.cleanForSpeech(text)
        guard !cleanText.isEmpty else { return }

        await stopReadAloud()
        speakingMessageID = messageID
        errorBannerMessage = nil

        let prefs = preferencesProvider()
        let ttsModel = prefs.resolvedTTSModel

        readAloudTask = Task { @MainActor [weak self] in
            guard let self else { return }
            defer {
                if self.speakingMessageID == messageID {
                    self.speakingMessageID = nil
                }
            }

            do {
                let installed = await self.downloadRuntime.isInstalled(modelID: ttsModel.id)
                guard installed else {
                    self.errorBannerMessage = "Install \(ttsModel.shortName) in Models to enable offline Read Aloud."
                    return
                }

                if await self.ttsRuntime.loadedTTSModelID() != ttsModel.id {
                    try await self.ttsRuntime.loadTTSModel(ttsModel, voice: prefs.selectedVoice)
                }

                guard !Task.isCancelled else { return }
                let audioChunk = try await self.ttsRuntime.synthesize(
                    text: cleanText,
                    voice: prefs.selectedVoice,
                    speed: prefs.ttsSpeed
                )
                guard !Task.isCancelled else { return }
                try await self.audioPipeline.enqueuePlayback(audioChunk)
                await self.audioPipeline.waitForPlaybackCompletion()
            } catch is CancellationError {
                // Expected on user stop
            } catch {
                self.errorBannerMessage = error.localizedDescription
            }
        }
    }

    public func stopReadAloud() async {
        readAloudTask?.cancel()
        readAloudTask = nil
        speakingMessageID = nil
        await audioPipeline.stopPlaybackImmediately()
    }

    public func dismissErrorBanner() {
        errorBannerMessage = nil
    }

    public func dismissStatusBanner() {
        statusBannerMessage = nil
    }

    // MARK: - Private Streaming Pipeline

    private func ensureActiveConversation() -> ConversationEntity? {
        if let active = activeConversation {
            return active
        }
        return createNewConversation()
    }

    private func streamAssistantResponse(
        for conversation: ConversationEntity,
        preferences prefs: AppPreferences,
        isVoiceOrigin: Bool
    ) async {
        let model = prefs.resolvedChatModel

        // Ensure chat model is installed before attempting load.
        let installed = await downloadRuntime.isInstalled(modelID: model.id)
        guard installed else {
            errorBannerMessage = "\(model.displayName) is not downloaded yet. Open Models to download it for 100% offline chat."
            return
        }

        // Load model on-demand if needed.
        if await llmRuntime.loadedChatModelID() != model.id {
            isLoadingModel = true
            loadingStatusText = "Loading \(model.shortName) on Apple Silicon…"
            defer {
                isLoadingModel = false
                loadingStatusText = nil
            }
            do {
                _ = try await llmRuntime.loadChatModel(
                    model,
                    contextSize: prefs.contextWindow.tokenCount,
                    kvPolicy: prefs.kvCachePolicy
                )
            } catch {
                errorBannerMessage = error.localizedDescription
                return
            }
        }

        // Refresh exact token budget & apply auto-trim at >= 90% if enabled.
        await refreshContextBudget()
        if prefs.autoTrimContext && (contextBudget.level == .critical || contextBudget.level == .overflow) {
            _ = await trimActiveConversationHistory()
        }

        let systemPrompt = conversation.systemPrompt.isEmpty ? prefs.systemPrompt : conversation.systemPrompt
        let promptMessages = messages.filter { !$0.isStreaming && $0.errorMessage == nil }

        let assistantID = UUID()
        let placeholder = ChatTurn(
            id: assistantID,
            role: .assistant,
            content: "",
            thinkingContent: nil,
            createdAt: Date(),
            stats: nil,
            isVoiceOrigin: isVoiceOrigin,
            isStreaming: true
        )
        messages.append(placeholder)
        isGenerating = true

        let request = LLMGenerationRequest(
            conversationID: conversation.id,
            modelID: model.id,
            messages: promptMessages,
            systemPrompt: systemPrompt,
            maxTokens: prefs.maxResponseTokens,
            temperature: prefs.temperature,
            topP: prefs.topP,
            captureThinking: prefs.enableThinking && model.supportsThinking,
            reasoningBudget: prefs.enableThinking ? prefs.reasoningBudget : nil,
            contextSize: prefs.contextWindow.tokenCount
        )

        let task = Task { @MainActor [weak self] in
            guard let self else { return }

            var accumulatedContent = ""
            var accumulatedThinking = ""
            var finalStats: GenerationStats?
            var streamError: Error?

            let clock = ContinuousClock()
            var lastFlush = clock.now - self.flushInterval

            let stream = await self.llmRuntime.streamCompletion(request)
            do {
                for try await event in stream {
                    if Task.isCancelled { break }
                    switch event {
                    case .thinkingDelta(let delta):
                        let isFirst = accumulatedThinking.isEmpty
                        accumulatedThinking += delta
                        self.flushStreamingUpdateIfNeeded(
                            assistantID: assistantID,
                            content: accumulatedContent,
                            thinking: accumulatedThinking,
                            clock: clock,
                            lastFlush: &lastFlush,
                            force: isFirst
                        )
                    case .textDelta(let delta):
                        let isFirst = accumulatedContent.isEmpty
                        accumulatedContent += delta
                        self.flushStreamingUpdateIfNeeded(
                            assistantID: assistantID,
                            content: accumulatedContent,
                            thinking: accumulatedThinking,
                            clock: clock,
                            lastFlush: &lastFlush,
                            force: isFirst
                        )
                    case .completed(let stats):
                        finalStats = stats
                        self.flushStreamingUpdateIfNeeded(
                            assistantID: assistantID,
                            content: accumulatedContent,
                            thinking: accumulatedThinking,
                            clock: clock,
                            lastFlush: &lastFlush,
                            force: true
                        )
                    }
                }
            } catch is CancellationError {
                // Cancellation keeps any already-streamed tokens.
            } catch {
                streamError = error
            }

            self.flushStreamingUpdateIfNeeded(
                assistantID: assistantID,
                content: accumulatedContent,
                thinking: accumulatedThinking,
                clock: clock,
                lastFlush: &lastFlush,
                force: true
            )
            self.isGenerating = false

            if let idx = self.messages.firstIndex(where: { $0.id == assistantID }) {
                self.messages[idx].isStreaming = false
                self.messages[idx].stats = finalStats
            }

            if let streamError {
                if let runtimeErr = streamError as? SalkRuntimeError,
                   case .contextOverflow = runtimeErr {
                    self.errorBannerMessage = "Context window full. Trim older turns or start a new chat to continue."
                } else {
                    self.errorBannerMessage = streamError.localizedDescription
                }

                if accumulatedContent.isEmpty {
                    self.messages.removeAll { $0.id == assistantID }
                } else {
                    self.persistAssistantMessage(
                        id: assistantID,
                        conversation: conversation,
                        content: accumulatedContent,
                        thinking: accumulatedThinking.isEmpty ? nil : accumulatedThinking,
                        stats: finalStats,
                        isVoiceOrigin: isVoiceOrigin,
                        modelID: model.id
                    )
                }
            } else if !accumulatedContent.isEmpty || !accumulatedThinking.isEmpty {
                self.persistAssistantMessage(
                    id: assistantID,
                    conversation: conversation,
                    content: accumulatedContent,
                    thinking: accumulatedThinking.isEmpty ? nil : accumulatedThinking,
                    stats: finalStats,
                    isVoiceOrigin: isVoiceOrigin,
                    modelID: model.id
                )
            } else {
                self.messages.removeAll { $0.id == assistantID }
            }

            self.reloadConversations()
            await self.refreshContextBudget()
            await self.onStatsUpdated?()
        }

        generationTask = task
        await task.value
        generationTask = nil
    }

    private func flushStreamingUpdateIfNeeded(
        assistantID: UUID,
        content: String,
        thinking: String,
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
    }

    private func persistAssistantMessage(
        id: UUID,
        conversation: ConversationEntity,
        content: String,
        thinking: String?,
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
                stats: stats,
                isVoiceOrigin: isVoiceOrigin,
                modelId: modelID
            )
        } catch {
            errorBannerMessage = "Response generated, but local save failed: \(error.localizedDescription)"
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
