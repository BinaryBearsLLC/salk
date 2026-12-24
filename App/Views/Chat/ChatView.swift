import SalkCore
import SwiftUI

/// Primary conversational chat screen with smooth streaming auto-scroll,
/// Jonas Salk editorial empty state, offline readiness banner, and floating glass composer.
public struct ChatView: View {
    @Bindable public var chatViewModel: ChatViewModel
    @Bindable public var voiceLoopViewModel: VoiceLoopViewModel
    public let hasInstalledChatModel: Bool
    public let thinkingEnabled: Bool
    public let supportsThinking: Bool
    public let isOfflineMode: Bool
    public let onToggleThinking: @MainActor () -> Void
    public let onOpenVoiceLoop: @MainActor () -> Void
    public let onOpenModels: @MainActor () -> Void

    @State private var shouldAutoScroll = true

    private let bottomAnchorID = "salk-chat-bottom-anchor"

    private let starterPrompts: [(icon: String, title: String, prompt: String)] = [
        ("sparkles", "Explain clearly", "Explain how Apple Silicon unified memory helps local AI models run fast on an iPhone."),
        ("chevron.left.forwardslash.chevron.right", "Write Swift code", "Write a clean Swift 6 actor that debounces async search queries with cancellation support."),
        ("text.alignleft", "Draft privately", "Help me structure a concise technical design memo for an offline-first mobile app."),
        ("lightbulb", "Think step by step", "Give me a 5-day study plan to understand quantized neural networks and KV-cache compression.")
    ]

    public init(
        chatViewModel: ChatViewModel,
        voiceLoopViewModel: VoiceLoopViewModel,
        hasInstalledChatModel: Bool,
        thinkingEnabled: Bool,
        supportsThinking: Bool,
        isOfflineMode: Bool,
        onToggleThinking: @escaping @MainActor () -> Void,
        onOpenVoiceLoop: @escaping @MainActor () -> Void,
        onOpenModels: @escaping @MainActor () -> Void
    ) {
        self.chatViewModel = chatViewModel
        self.voiceLoopViewModel = voiceLoopViewModel
        self.hasInstalledChatModel = hasInstalledChatModel
        self.thinkingEnabled = thinkingEnabled
        self.supportsThinking = supportsThinking
        self.isOfflineMode = isOfflineMode
        self.onToggleThinking = onToggleThinking
        self.onOpenVoiceLoop = onOpenVoiceLoop
        self.onOpenModels = onOpenModels
    }

    private var lastAssistantMessageID: UUID? {
        chatViewModel.messages.last(where: { $0.role == .assistant })?.id
    }

    public var body: some View {
        ZStack(alignment: .top) {
            SalkTheme.Colors.canvas
                .ignoresSafeArea()

            VStack(spacing: 0) {
                topBanners

                if chatViewModel.messages.isEmpty {
                    emptyStateScroll
                } else {
                    transcriptScroll
                }
            }
        }
        .safeAreaInset(edge: .bottom) {
            ComposerBarView(
                text: $chatViewModel.draftText,
                isGenerating: chatViewModel.isGenerating,
                isLoadingModel: chatViewModel.isLoadingModel,
                isDictating: voiceLoopViewModel.isPushToTalkRecording,
                dictationAudioLevel: voiceLoopViewModel.audioLevel,
                contextBudget: chatViewModel.contextBudget,
                thinkingEnabled: thinkingEnabled,
                supportsThinking: supportsThinking,
                onToggleThinking: onToggleThinking,
                onSend: {
                    shouldAutoScroll = true
                    Task { await chatViewModel.sendDraft() }
                },
                onStop: {
                    Task { await chatViewModel.cancelGeneration() }
                },
                onTogglePushToTalk: {
                    Task { await voiceLoopViewModel.togglePushToTalk() }
                },
                onOpenVoiceLoop: onOpenVoiceLoop,
                onTrimContext: {
                    Task { _ = await chatViewModel.trimActiveConversationHistory() }
                }
            )
        }
    }

    // MARK: - Top Inline Status & Error Banners

    @ViewBuilder
    private var topBanners: some View {
        VStack(spacing: 6) {
            if chatViewModel.isLoadingModel, let status = chatViewModel.loadingStatusText {
                HStack(spacing: 10) {
                    ProgressView()
                        .controlSize(.small)
                        .tint(SalkTheme.Colors.accent)
                    Text(status)
                        .font(SalkTheme.Typography.caption.weight(.medium))
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    Spacer()
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
                .salkGlassCapsule()
                .padding(.horizontal, 16)
                .padding(.top, 6)
            }

            if let statusMessage = chatViewModel.statusBannerMessage {
                HStack(spacing: 8) {
                    Image(systemName: "info.circle.fill")
                        .foregroundStyle(SalkTheme.Colors.accent)
                    Text(statusMessage)
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    Spacer()
                    Button {
                        chatViewModel.dismissStatusBanner()
                    } label: {
                        Image(systemName: "xmark")
                            .font(.caption2.weight(.bold))
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    }
                    .buttonStyle(.plain)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 9)
                .salkContentCard(cornerRadius: 12)
                .padding(.horizontal, 16)
                .padding(.top, 6)
            }

            if let err = chatViewModel.errorBannerMessage ?? voiceLoopViewModel.errorMessage {
                HStack(alignment: .top, spacing: 8) {
                    Image(systemName: "exclamationmark.triangle.fill")
                        .foregroundStyle(SalkTheme.Colors.danger)
                        .padding(.top, 2)

                    Text(err)
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                        .fixedSize(horizontal: false, vertical: true)

                    Spacer(minLength: 6)

                    if !hasInstalledChatModel {
                        Button("Models") {
                            onOpenModels()
                        }
                        .font(SalkTheme.Typography.microBadge)
                        .foregroundStyle(SalkTheme.Colors.accent)
                        .buttonStyle(.plain)
                    }

                    Button {
                        chatViewModel.dismissErrorBanner()
                        Task { await voiceLoopViewModel.clearError() }
                    } label: {
                        Image(systemName: "xmark")
                            .font(.caption2.weight(.bold))
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    }
                    .buttonStyle(.plain)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
                .background(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(SalkTheme.Colors.danger.opacity(0.10))
                )
                .overlay(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .strokeBorder(SalkTheme.Colors.danger.opacity(0.28), lineWidth: 1)
                )
                .padding(.horizontal, 16)
                .padding(.top, 6)
            }
        }
    }

    // MARK: - Message List

    private var transcriptScroll: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(spacing: 22) {
                    ForEach(chatViewModel.messages) { turn in
                        MessageRowView(
                            turn: turn,
                            isLastAssistantMessage: turn.id == lastAssistantMessageID,
                            canRegenerate: chatViewModel.canRegenerate,
                            isCopied: chatViewModel.copiedMessageID == turn.id,
                            isSpeaking: chatViewModel.speakingMessageID == turn.id,
                            onCopy: {
                                chatViewModel.copyMessage(turn)
                            },
                            onReadAloud: {
                                Task { await chatViewModel.toggleReadAloud(for: turn) }
                            },
                            onRegenerate: {
                                shouldAutoScroll = true
                                Task { await chatViewModel.regenerateLastResponse() }
                            }
                        )
                        .id(turn.id)
                    }

                    Color.clear
                        .frame(height: 14)
                        .id(bottomAnchorID)
                }
                .padding(.horizontal, SalkTheme.Layout.horizontalPadding)
                .padding(.top, 14)
            }
            .salkSoftScrollEdge()
            .scrollDismissesKeyboard(.interactively)
            .onChange(of: chatViewModel.messages.count) { _, _ in
                guard shouldAutoScroll else { return }
                withAnimation(.easeOut(duration: 0.2)) {
                    proxy.scrollTo(bottomAnchorID, anchor: .bottom)
                }
            }
            .onChange(
                of: (chatViewModel.messages.last?.content.count ?? 0)
                    + (chatViewModel.messages.last?.thinkingContent?.count ?? 0)
            ) { _, _ in
                guard shouldAutoScroll && chatViewModel.isGenerating else { return }
                proxy.scrollTo(bottomAnchorID, anchor: .bottom)
            }
        }
    }

    // MARK: - Editorial Empty State

    private var emptyStateScroll: some View {
        ScrollView {
            VStack(spacing: 24) {
                Spacer(minLength: 28)

                VStack(spacing: 12) {
                    HStack(spacing: 6) {
                        Circle()
                            .fill(SalkTheme.Colors.offlineGreen)
                            .frame(width: 7, height: 7)
                        Text(isOfflineMode ? "Airplane Mode · 100% On-Device" : "Free · Private · 100% Offline AI")
                            .font(SalkTheme.Typography.microBadge)
                            .foregroundStyle(SalkTheme.Colors.offlineGreen)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(
                        Capsule()
                            .fill(SalkTheme.Colors.offlineGreen.opacity(0.11))
                    )

                    Text("What can I help with?")
                        .font(SalkTheme.Typography.editorialHero)
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                        .multilineTextAlignment(.center)

                    Text("Every word stays on your iPhone. Powered locally by \(chatViewModel.activeModelDisplayName) on Apple Silicon.")
                        .font(SalkTheme.Typography.label)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: 340)
                }

                if !hasInstalledChatModel {
                    missingModelCard
                } else {
                    starterGrid
                }

                Spacer(minLength: 20)
            }
            .padding(.horizontal, 20)
            .frame(maxWidth: SalkTheme.Layout.messageMaxWidth)
            .frame(maxWidth: .infinity)
        }
        .salkSoftScrollEdge()
        .scrollDismissesKeyboard(.interactively)
    }

    private var missingModelCard: some View {
        VStack(spacing: 14) {
            Image(systemName: "arrow.down.circle")
                .font(.system(size: 32, weight: .light))
                .foregroundStyle(SalkTheme.Colors.accent)

            Text("Download a local model to begin")
                .font(SalkTheme.Typography.sectionHeader)
                .foregroundStyle(SalkTheme.Colors.inkPrimary)

            Text("Install Qwen 3.5 4B once (~2.74 GB), then chat and think completely offline—even in Airplane Mode.")
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                .multilineTextAlignment(.center)

            Button {
                onOpenModels()
            } label: {
                Label("Open Model Manager", systemImage: "cpu")
                    .font(SalkTheme.Typography.label.weight(.semibold))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 4)
            }
            .salkProminentActionButtonStyle()
        }
        .padding(20)
        .salkContentCard(cornerRadius: 20)
        .frame(maxWidth: 420)
    }

    private var starterGrid: some View {
        LazyVGrid(
            columns: [GridItem(.adaptive(minimum: 155), spacing: 10)],
            spacing: 10
        ) {
            ForEach(starterPrompts, id: \.title) { item in
                Button {
                    shouldAutoScroll = true
                    Task { await chatViewModel.sendMessage(item.prompt) }
                } label: {
                    VStack(alignment: .leading, spacing: 8) {
                        Image(systemName: item.icon)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(SalkTheme.Colors.accent)

                        Text(item.title)
                            .font(SalkTheme.Typography.label.weight(.semibold))
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)

                        Text(item.prompt)
                            .font(SalkTheme.Typography.caption)
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                            .lineLimit(2)
                            .multilineTextAlignment(.leading)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(14)
                    .salkContentCard(cornerRadius: 16)
                }
                .buttonStyle(.plain)
            }
        }
    }
}
