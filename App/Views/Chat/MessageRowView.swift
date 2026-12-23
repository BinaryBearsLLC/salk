import SalkCore
import SwiftUI

/// Renders an individual user or assistant message row in a clean, editorial ChatGPT-style layout.
public struct MessageRowView: View {
    public let turn: ChatTurn
    public let isLastAssistantMessage: Bool
    public let canRegenerate: Bool
    public let isCopied: Bool
    public let isSpeaking: Bool
    public let onCopy: @MainActor () -> Void
    public let onReadAloud: @MainActor () -> Void
    public let onRegenerate: @MainActor () -> Void

    public init(
        turn: ChatTurn,
        isLastAssistantMessage: Bool,
        canRegenerate: Bool,
        isCopied: Bool,
        isSpeaking: Bool,
        onCopy: @escaping @MainActor () -> Void,
        onReadAloud: @escaping @MainActor () -> Void,
        onRegenerate: @escaping @MainActor () -> Void
    ) {
        self.turn = turn
        self.isLastAssistantMessage = isLastAssistantMessage
        self.canRegenerate = canRegenerate
        self.isCopied = isCopied
        self.isSpeaking = isSpeaking
        self.onCopy = onCopy
        self.onReadAloud = onReadAloud
        self.onRegenerate = onRegenerate
    }

    public var body: some View {
        Group {
            if turn.role == .user {
                userMessageRow
            } else {
                assistantMessageRow
            }
        }
        .frame(maxWidth: SalkTheme.Layout.messageMaxWidth, alignment: .leading)
        .frame(maxWidth: .infinity)
    }

    // MARK: - User Message Bubble

    private var userMessageRow: some View {
        HStack {
            Spacer(minLength: 48)

            VStack(alignment: .trailing, spacing: 4) {
                Text(turn.content)
                    .font(SalkTheme.Typography.messageBody)
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    .textSelection(.enabled)
                    .padding(.horizontal, 15)
                    .padding(.vertical, 11)
                    .background(
                        RoundedRectangle(cornerRadius: 20, style: .continuous)
                            .fill(SalkTheme.Colors.surfaceSecondary)
                    )
                    .contextMenu {
                        Button {
                            onCopy()
                        } label: {
                            Label("Copy", systemImage: "doc.on.doc")
                        }
                    }

                if turn.isVoiceOrigin {
                    HStack(spacing: 4) {
                        Image(systemName: "waveform")
                            .font(.caption2)
                        Text("Voice")
                            .font(SalkTheme.Typography.caption)
                    }
                    .foregroundStyle(SalkTheme.Colors.inkTertiary)
                    .padding(.trailing, 4)
                }
            }
        }
    }

    // MARK: - Assistant Editorial Flow

    private var assistantMessageRow: some View {
        VStack(alignment: .leading, spacing: 10) {
            // Subtle assistant header mark
            HStack(spacing: 8) {
                ZStack {
                    Circle()
                        .fill(SalkTheme.Colors.accentSoft)
                        .frame(width: 24, height: 24)
                    Text("S")
                        .font(.system(size: 13, weight: .bold, design: .serif))
                        .foregroundStyle(SalkTheme.Colors.accent)
                }

                Text("Salk")
                    .font(SalkTheme.Typography.label.weight(.semibold))
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)

                if turn.isVoiceOrigin {
                    Label("Voice", systemImage: "waveform")
                        .font(SalkTheme.Typography.microBadge)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        .padding(.horizontal, 7)
                        .padding(.vertical, 2)
                        .background(Capsule().fill(SalkTheme.Colors.surfaceSecondary))
                }

                Spacer()

                if let stats = turn.stats, !turn.isStreaming {
                    Text("\(stats.formattedSpeed) · \(stats.backendDevice)")
                        .font(SalkTheme.Typography.metricMono)
                        .foregroundStyle(SalkTheme.Colors.inkTertiary)
                }
            }

            // Collapsible Qwen3.5 thinking section
            if let thinking = turn.thinkingContent,
               !thinking.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                ThinkingDisclosureView(
                    thinkingText: thinking,
                    isActivelyThinking: turn.isStreaming && turn.content.isEmpty
                )
            }

            // Streaming Markdown response body
            StreamingMarkdownView(
                markdown: turn.content,
                isStreaming: turn.isStreaming
            )

            // Action strip once streaming finishes
            if !turn.isStreaming && !turn.content.isEmpty {
                actionStrip
            }
        }
        .padding(.vertical, 4)
    }

    private var actionStrip: some View {
        HStack(spacing: 14) {
            Button {
                onCopy()
            } label: {
                Label(isCopied ? "Copied" : "Copy", systemImage: isCopied ? "checkmark" : "doc.on.doc")
                    .font(SalkTheme.Typography.caption.weight(.medium))
                    .foregroundStyle(isCopied ? SalkTheme.Colors.offlineGreen : SalkTheme.Colors.inkSecondary)
            }
            .buttonStyle(.plain)

            Button {
                onReadAloud()
            } label: {
                Label(
                    isSpeaking ? "Stop" : "Read Aloud",
                    systemImage: isSpeaking ? "stop.circle.fill" : "speaker.wave.2"
                )
                .font(SalkTheme.Typography.caption.weight(.medium))
                .foregroundStyle(isSpeaking ? SalkTheme.Colors.accent : SalkTheme.Colors.inkSecondary)
            }
            .buttonStyle(.plain)

            if isLastAssistantMessage && canRegenerate {
                Button {
                    onRegenerate()
                } label: {
                    Label("Regenerate", systemImage: "arrow.clockwise")
                        .font(SalkTheme.Typography.caption.weight(.medium))
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                }
                .buttonStyle(.plain)
            }

            Spacer()

            if let kv = turn.stats?.activeKVFormat, !kv.isEmpty, kv != "Not Loaded" {
                Text(kv)
                    .font(SalkTheme.Typography.microBadge)
                    .foregroundStyle(SalkTheme.Colors.inkTertiary)
            }
        }
        .padding(.top, 2)
    }
}
