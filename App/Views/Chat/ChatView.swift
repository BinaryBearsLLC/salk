import AVFAudio
import SalkCore
import SwiftUI

/// The chat: what was said, and the composer to say more.
struct ChatView: View {
    @Bindable var chatViewModel: ChatViewModel
    @Bindable var voiceLoopViewModel: VoiceLoopViewModel
    @Bindable var modelManager: ModelManagerViewModel
    let preferences: AppPreferences
    var starterPool: [StarterPrompt] = StarterPromptsCatalog.fallbackPrompts
    let onToggleThinking: @MainActor () -> Void
    let onOpenVoiceMode: @MainActor () -> Void
    let onOpenModels: @MainActor () -> Void

    @State private var followsAnswer = true
    @State private var sheet: ChatSheet?
    @State private var visibleStarters: [StarterPrompt] = []
    /// What the person wanted to do when a sheet had to come first.
    @State private var pendingVoiceAction: VoiceAction?
    /// Set only by the button that says yes: closing the sheet any other way means no.
    @State private var isVoiceActionConfirmed = false
    @State private var closedSheetWasMicrophone = false
    @AppStorage("salk.voiceHintDismissed") private var isVoiceHintDismissed = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private static let bottomID = "chat-bottom"

    private enum VoiceAction { case dictate, talk }

    private enum ChatSheet: Identifiable {
        case summary(String)
        case longChat
        case microphone
        case voiceDownload([ModelDescriptor])

        var id: String {
            switch self {
            case .summary: return "summary"
            case .longChat: return "longChat"
            case .microphone: return "microphone"
            case .voiceDownload: return "voiceDownload"
            }
        }
    }

    var body: some View {
        Group {
            if chatViewModel.messages.isEmpty {
                newChat
            } else {
                transcript
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(SalkTheme.Colors.canvas)
        .safeAreaInset(edge: .bottom, spacing: 0) { footer }
        .sheet(item: $sheet, onDismiss: continueVoiceAction) { sheet in
            switch sheet {
            case .summary(let text): SummarySheet(text: text)
            case .longChat: longChatSheet
            case .microphone: MicrophoneSheet(onAccept: confirmVoiceAction, onDecline: { self.sheet = nil })
            case .voiceDownload(let models):
                VoiceDownloadSheet(
                    modelManager: modelManager,
                    models: models,
                    onReady: confirmVoiceAction,
                    onClose: { self.sheet = nil }
                )
            }
        }
    }

    // MARK: - New chat

    private var displayedStarters: [StarterPrompt] {
        if !visibleStarters.isEmpty { return visibleStarters }
        return Array(starterPool.prefix(4))
    }

    private func refreshStarters() {
        SalkHaptics.tap()
        visibleStarters = StarterPromptsCatalog.sample(from: starterPool, count: 4)
    }

    private var newChat: some View {
        GeometryReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    Spacer(minLength: 12)
                    SunView(mode: .idle, radius: min(108, proxy.size.height * 0.2))
                        .frame(maxWidth: .infinity)
                    Spacer(minLength: 24)
                    HStack(alignment: .firstTextBaseline, spacing: 10) {
                        Text("What's on your mind?")
                            .salkTitle(30)
                        Spacer(minLength: 4)
                        Button(action: refreshStarters) {
                            Label("More ideas", systemImage: "arrow.clockwise")
                                .font(SalkTheme.Typography.caption.weight(.medium))
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                                .padding(.horizontal, 10)
                                .padding(.vertical, 6)
                                .background(Capsule().fill(SalkTheme.Colors.surface))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("More ideas")
                    }
                    .padding(.bottom, 16)

                    ForEach(displayedStarters) { starter in
                        Button {
                            SalkHaptics.tap()
                            chatViewModel.draftText = starter.prompt
                        } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(starter.title)
                                    .font(SalkTheme.Typography.messageBody)
                                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                                    .multilineTextAlignment(.leading)
                                Text(starter.category)
                                    .font(SalkTheme.Typography.microBadge)
                                    .foregroundStyle(SalkTheme.Colors.inkTertiary)
                            }
                            .padding(.vertical, 10)
                            .frame(maxWidth: .infinity, minHeight: 54, alignment: .leading)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .overlay(alignment: .top) { SalkHairline() }
                    }
                }
                .padding(.horizontal, 28)
                .padding(.bottom, 16)
                .frame(minHeight: proxy.size.height)
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollDismissesKeyboard(.interactively)
            .onAppear {
                if visibleStarters.isEmpty {
                    visibleStarters = StarterPromptsCatalog.sample(from: starterPool, count: 4)
                }
            }
        }
    }

    // MARK: - Transcript

    private var transcript: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 22) {
                    ForEach(chatViewModel.messages) { turn in
                        if turn.id == chatViewModel.memory.firstRememberedID {
                            MemoryNoteRow(summary: chatViewModel.memory.summary) {
                                sheet = chatViewModel.memory.summary.map(ChatSheet.summary)
                            }
                        }
                        row(for: turn)
                    }
                    if chatViewModel.isCompacting, chatViewModel.preparation == nil {
                        Text("Summing up the oldest messages")
                            .font(SalkTheme.Typography.caption)
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                            .frame(maxWidth: .infinity)
                    }
                    Color.clear.frame(height: 1).id(Self.bottomID)
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 12)
                .frame(maxWidth: SalkTheme.Layout.messageMaxWidth)
                .frame(maxWidth: .infinity)
            }
            .scrollDismissesKeyboard(.interactively)
            .defaultScrollAnchor(.bottom, for: .initialOffset)
            .defaultScrollAnchor(.top, for: .alignment)
            .id(chatViewModel.activeConversation?.id)
            .onScrollPhaseChange { _, phase, context in
                // Scrolling back while Salk writes means "let me read"; returning to the end means "go on".
                let geometry = context.geometry
                if phase == .interacting {
                    followsAnswer = false
                } else if phase == .idle, geometry.contentSize.height - geometry.visibleRect.maxY < 80 {
                    followsAnswer = true
                }
            }
            .onScrollGeometryChange(for: CGFloat.self) { $0.visibleRect.height } action: { _, _ in
                // The keyboard or a card took some room.
                if followsAnswer { proxy.scrollTo(Self.bottomID, anchor: .bottom) }
            }
            .onChange(of: chatViewModel.messages.count) {
                followsAnswer = true
                withAnimation(reduceMotion ? nil : .snappy(duration: 0.3)) {
                    proxy.scrollTo(Self.bottomID, anchor: .bottom)
                }
            }
            .onChange(of: streamedLength) {
                if followsAnswer, chatViewModel.isGenerating {
                    proxy.scrollTo(Self.bottomID, anchor: .bottom)
                }
            }
        }
    }

    private var streamedLength: Int {
        guard let last = chatViewModel.messages.last else { return 0 }
        return last.content.utf8.count + (last.thinkingContent?.utf8.count ?? 0)
    }

    @ViewBuilder
    private func row(for turn: ChatTurn) -> some View {
        let isLast = turn.id == chatViewModel.messages.last?.id
        if turn.role == .assistant {
            AssistantMessageRow(
                turn: turn,
                canTryAgain: isLast && modelManager.hasInstalledChatModel && !chatViewModel.isGenerating,
                preparation: turn.isStreaming ? chatViewModel.preparation : nil,
                thinkingStartedAt: turn.isStreaming ? chatViewModel.thinkingStartedAt : nil,
                isLoadingReadAloud: chatViewModel.loadingReadAloudMessageID == turn.id,
                isReadingAloud: chatViewModel.speakingMessageID == turn.id,
                readingBlockID: chatViewModel.speakingMessageID == turn.id ? chatViewModel.speakingBlockID : nil,
                isCopied: chatViewModel.copiedMessageID == turn.id,
                showsSpeed: preferences.showsSpeed,
                onCopy: { chatViewModel.copyMessage(turn) },
                onReadAloud: { readAloud(turn) },
                onTryAgain: { Task { await chatViewModel.regenerateLastResponse() } }
            )
            .equatable()
        } else if turn.role == .user {
            UserMessageRow(text: turn.content)
        }
    }

    // MARK: - Footer

    private var footer: some View {
        VStack(spacing: 10) {
            notice
            if modelManager.isMissingChatModel {
                MissingModelCard(modelManager: modelManager, onOpenModels: onOpenModels)
            } else {
                composer
            }
        }
        .padding(.horizontal, 12)
        .padding(.top, 6)
        .padding(.bottom, 8)
        .frame(maxWidth: SalkTheme.Layout.messageMaxWidth)
        .frame(maxWidth: .infinity)
        .background(SalkTheme.Colors.canvas)
    }

    @ViewBuilder
    private var notice: some View {
        if let webRequest = chatViewModel.pendingWebSearchPermission {
            SalkNoticeCard(
                title: "Search the web?",
                message: "Salk wants to look up \"\(webRequest.query)\" online. Your chat stays on this iPhone; only the search query is sent."
            ) {
                Button("Allow once") {
                    SalkHaptics.tap()
                    chatViewModel.respondToWebSearchPermission(allow: true, alwaysAllow: false)
                }
                .buttonStyle(SalkInlineButtonStyle(weight: .semibold))

                Button("Always allow") {
                    SalkHaptics.confirm()
                    chatViewModel.respondToWebSearchPermission(allow: true, alwaysAllow: true)
                }

                Button("Keep offline") {
                    SalkHaptics.tap()
                    chatViewModel.respondToWebSearchPermission(allow: false)
                }
            }
        } else if let toolStatus = chatViewModel.activeToolStatus, !toolStatus.isEmpty {
            HStack(spacing: 10) {
                ProgressView()
                    .tint(SalkTheme.Colors.accent)
                    .controlSize(.small)
                Text(toolStatus)
                    .font(SalkTheme.Typography.caption)
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    .lineLimit(2)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .background(Capsule().fill(SalkTheme.Colors.bubble))
        } else if let error = chatViewModel.errorBannerMessage ?? voiceLoopViewModel.dictationErrorMessage,
           modelManager.hasInstalledChatModel {
            SalkNoticeCard(title: nil, message: error) {
                if chatViewModel.isLastMessageUnanswered {
                    Button("Try again") { Task { await chatViewModel.regenerateLastResponse() } }
                        .buttonStyle(SalkInlineButtonStyle(weight: .semibold))
                }
                Button("Close") {
                    chatViewModel.dismissErrorBanner()
                    voiceLoopViewModel.dismissDictationError()
                }
            }
        } else if chatViewModel.needsLongChatChoice, !chatViewModel.isGenerating {
            SalkNoticeCard(
                title: "This chat is almost full",
                message: "To keep going, Salk can forget the oldest messages, or you can start again."
            ) {
                Button("Forget the oldest") { Task { await chatViewModel.forgetOldestMessages() } }
                    .buttonStyle(SalkInlineButtonStyle(weight: .semibold))
                Button("Start a new chat") { _ = chatViewModel.createNewConversation() }
            }
        } else if chatViewModel.isLastMessageUnanswered, modelManager.hasInstalledChatModel {
            SalkNoticeCard(title: nil, message: "Your last message is still waiting for an answer.") {
                Button("Answer it") { Task { await chatViewModel.regenerateLastResponse() } }
                    .buttonStyle(SalkInlineButtonStyle(weight: .semibold))
            }
        } else if showsVoiceHint {
            Text("Rather talk? Tap the orange button.")
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                .frame(maxWidth: .infinity, alignment: .trailing)
                .padding(.horizontal, 10)
        }
    }

    /// Only after the very first answer.
    private var showsVoiceHint: Bool {
        !isVoiceHintDismissed
            && !chatViewModel.isGenerating
            && chatViewModel.filteredConversations.count == 1
            && chatViewModel.messages.count == 2
            && chatViewModel.draftText.isEmpty
    }

    private var composer: some View {
        ComposerBarView(
            text: $chatViewModel.draftText,
            isGenerating: chatViewModel.isGenerating,
            isDictating: voiceLoopViewModel.isPushToTalkRecording,
            isPreparingDictation: voiceLoopViewModel.isPreparingModels && voiceLoopViewModel.state == .idle,
            dictationLevel: voiceLoopViewModel.audioLevel,
            thinksLonger: preferences.enableThinking,
            canThinkLonger: preferences.resolvedChatModel.supportsThinking,
            contextFraction: chatViewModel.visibleContextFraction,
            onToggleThinking: onToggleThinking,
            onSend: {
                followsAnswer = true
                Task { await chatViewModel.sendDraft() }
            },
            onStop: { Task { await chatViewModel.cancelGeneration() } },
            onDictate: {
                if voiceLoopViewModel.isPushToTalkRecording {
                    Task { await voiceLoopViewModel.finishPushToTalk() }
                } else {
                    begin(.dictate)
                }
            },
            onTalk: { begin(.talk) },
            onShowContext: { sheet = .longChat }
        )
    }

    // MARK: - Voice

    /// Voice needs its files and the microphone. Asks for whatever is missing, one thing at a time.
    private func begin(_ action: VoiceAction, hasExplainedMicrophone: Bool = false) {
        isVoiceHintDismissed = true
        let needed: [ModelDescriptor]
        switch action {
        case .dictate: needed = [preferences.resolvedSTTModel]
        case .talk: needed = [preferences.resolvedSTTModel, preferences.resolvedTTSModel]
        }
        let missing = needed.filter { !modelManager.isInstalled($0) }
        if !missing.isEmpty {
            pendingVoiceAction = action
            sheet = .voiceDownload(missing)
        } else if !hasExplainedMicrophone, AVAudioApplication.shared.recordPermission == .undetermined {
            pendingVoiceAction = action
            sheet = .microphone
        } else {
            Task {
                await chatViewModel.stopReadAloud()
                switch action {
                case .dictate: await voiceLoopViewModel.startPushToTalk()
                case .talk: onOpenVoiceMode()
                }
            }
        }
    }

    private func confirmVoiceAction() {
        isVoiceActionConfirmed = true
        if case .microphone? = sheet { closedSheetWasMicrophone = true }
        sheet = nil
    }

    /// Runs once a sheet has closed, whatever closed it.
    private func continueVoiceAction() {
        let action = pendingVoiceAction
        let isConfirmed = isVoiceActionConfirmed
        let hasExplainedMicrophone = closedSheetWasMicrophone
        pendingVoiceAction = nil
        isVoiceActionConfirmed = false
        closedSheetWasMicrophone = false
        if let action, isConfirmed {
            begin(action, hasExplainedMicrophone: hasExplainedMicrophone)
        }
    }

    private func readAloud(_ turn: ChatTurn) {
        if chatViewModel.speakingMessageID == nil, !modelManager.isInstalled(preferences.resolvedTTSModel) {
            sheet = .voiceDownload([preferences.resolvedTTSModel])
        } else {
            Task { await chatViewModel.toggleReadAloud(for: turn) }
        }
    }

    // MARK: - Long chat

    private var longChatSheet: some View {
        SalkSheet("This chat is getting long") {
            Text("Salk can only keep so much in mind at once. When it runs out of room, it sums up the oldest messages and carries on.")
            Text("You can still read all of them.")
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
            Button("Make room now") {
                sheet = nil
                Task { await chatViewModel.makeRoom() }
            }
            .buttonStyle(SalkFilledButtonStyle(.neutral))
            .disabled(!chatViewModel.canMakeRoom)
            .padding(.top, 14)
            Button("Not now") { sheet = nil }
                .buttonStyle(SalkQuietButtonStyle())
        }
    }
}

// MARK: - Sheets

private struct SummarySheet: View {
    let text: String
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        SalkSheet("What Salk kept") {
            Text("The messages above are still here for you. Salk itself now goes by these notes:")
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
            StreamingMarkdownView(markdown: text)
            Button("Got it") { dismiss() }
                .buttonStyle(SalkFilledButtonStyle(.neutral))
                .padding(.top, 14)
        }
    }
}

private struct MicrophoneSheet: View {
    let onAccept: @MainActor () -> Void
    let onDecline: @MainActor () -> Void

    var body: some View {
        SalkSheet("Talk to Salk") {
            Text("Your iPhone will ask if Salk can use the microphone. Your voice is turned into text right here, and no audio is sent to anyone.")
            Button("Continue", action: onAccept)
                .buttonStyle(SalkFilledButtonStyle())
                .padding(.top, 14)
            Button("Keep typing", action: onDecline)
                .buttonStyle(SalkQuietButtonStyle())
        }
    }
}

/// Offers the voice files when they were never downloaded or have been deleted.
private struct VoiceDownloadSheet: View {
    @Bindable var modelManager: ModelManagerViewModel
    let models: [ModelDescriptor]
    let onReady: @MainActor () -> Void
    let onClose: @MainActor () -> Void

    private var progress: DownloadPackProgress { modelManager.progress(of: models) }
    private var isDownloading: Bool { models.contains { modelManager.state(for: $0).isActive } }
    private var size: String { ByteFormatting.formatShort(models.reduce(0) { $0 + $1.downloadSize }) }

    var body: some View {
        SalkSheet("Give Salk a voice") {
            Text("To listen and speak, Salk needs \(size) more. It stays on this iPhone, and voice works in English for now.")
            if isDownloading {
                DownloadProgressBar(fraction: progress.fraction)
                    .padding(.top, 10)
                Text(DownloadText.remaining(progress))
                    .font(SalkTheme.Typography.caption)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
                Button("Close", action: onClose)
                    .buttonStyle(SalkQuietButtonStyle())
            } else {
                if let problem = modelManager.errorMessage ?? modelManager.diskWarningMessage {
                    Text(problem).foregroundStyle(SalkTheme.Colors.danger)
                } else if modelManager.isOffline {
                    Text("You're offline. Connect to download it.").foregroundStyle(SalkTheme.Colors.danger)
                } else if modelManager.isOnMobileData {
                    Text("You're on mobile data.").foregroundStyle(SalkTheme.Colors.inkSecondary)
                }
                Button("Download \(size)") {
                    Task { await modelManager.requestDownloads(models, allowMobileData: true) }
                }
                .buttonStyle(SalkFilledButtonStyle())
                .disabled(modelManager.isOffline)
                .padding(.top, 14)
                Button("Not now", action: onClose)
                    .buttonStyle(SalkQuietButtonStyle())
            }
        }
        .onChange(of: progress.isComplete) { _, isComplete in
            if isComplete { onReady() }
        }
    }
}

/// Takes the composer's place when every chat model has been deleted.
private struct MissingModelCard: View {
    @Bindable var modelManager: ModelManagerViewModel
    let onOpenModels: @MainActor () -> Void

    private var downloading: ModelDescriptor? {
        ModelCatalog.chatModels.first { modelManager.state(for: $0).isActive }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(downloading == nil ? "Salk can't answer yet" : "Salk is on its way back")
                .font(.system(.body, weight: .semibold))
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
            if let downloading {
                let progress = modelManager.progress(of: [downloading])
                DownloadProgressBar(fraction: progress.fraction)
                    .padding(.vertical, 8)
                Text(DownloadText.remaining(progress))
                    .font(SalkTheme.Typography.label)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
                Button("See downloads", action: onOpenModels)
                    .buttonStyle(SalkInlineButtonStyle(weight: .semibold))
            } else {
                Text("There's no model on this iPhone. Your chats are still here to read. To ask something new, download one again.")
                    .font(SalkTheme.Typography.label)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                Button("Choose a model", action: onOpenModels)
                    .buttonStyle(SalkFilledButtonStyle(height: 52))
                    .padding(.vertical, 8)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 18)
        .padding(.top, 16)
        .padding(.bottom, 8)
        .background(
            RoundedRectangle(cornerRadius: SalkTheme.Layout.composerRadius, style: .continuous)
                .fill(SalkTheme.Colors.bubble)
        )
    }
}
