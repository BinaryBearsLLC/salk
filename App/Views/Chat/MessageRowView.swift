import SalkCore
import SwiftUI

/// What the person wrote.
struct UserMessageRow: View {
    let text: String

    var body: some View {
        Text(text)
            .font(SalkTheme.Typography.bubbleBody)
            .foregroundStyle(SalkTheme.Colors.inkPrimary)
            .textSelection(.enabled)
            .padding(.horizontal, 16)
            .padding(.vertical, 11)
            .background(
                UnevenRoundedRectangle(
                    topLeadingRadius: SalkTheme.Layout.bubbleRadius,
                    bottomLeadingRadius: SalkTheme.Layout.bubbleRadius,
                    bottomTrailingRadius: 6,
                    topTrailingRadius: SalkTheme.Layout.bubbleRadius,
                    style: .continuous
                )
                .fill(SalkTheme.Colors.bubble)
            )
            .frame(maxWidth: 292, alignment: .trailing)
            .frame(maxWidth: .infinity, alignment: .trailing)
            .accessibilityLabel("You said: \(text)")
    }
}

/// Salk's side of the chat: its sun, the reasoning, the answer and what can be done with it.
struct AssistantMessageRow: View, Equatable {
    let turn: ChatTurn
    let canTryAgain: Bool
    let preparation: ReplyPreparation?
    let thinkingStartedAt: Date?
    var isLoadingReadAloud: Bool = false
    let isReadingAloud: Bool
    let readingBlockID: String?
    let isCopied: Bool
    let showsSpeed: Bool
    let onCopy: @MainActor () -> Void
    let onReadAloud: @MainActor () -> Void
    let onTryAgain: @MainActor () -> Void

    nonisolated static func == (lhs: AssistantMessageRow, rhs: AssistantMessageRow) -> Bool {
        lhs.turn == rhs.turn
            && lhs.canTryAgain == rhs.canTryAgain
            && lhs.preparation == rhs.preparation
            && lhs.thinkingStartedAt == rhs.thinkingStartedAt
            && lhs.isLoadingReadAloud == rhs.isLoadingReadAloud
            && lhs.isReadingAloud == rhs.isReadingAloud
            && lhs.readingBlockID == rhs.readingBlockID
            && lhs.isCopied == rhs.isCopied
            && lhs.showsSpeed == rhs.showsSpeed
    }

    private var reasoning: String? {
        guard let text = turn.thinkingContent, !text.isEmpty else { return nil }
        return text
    }

    private var hasAnswer: Bool {
        !turn.content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private var wasStoppedEarly: Bool { !turn.isStreaming && !hasAnswer }

    private var sunMode: SunMode {
        if turn.isStreaming { return hasAnswer ? .speaking : .thinking }
        if isReadingAloud { return .speaking }
        return wasStoppedEarly ? .still : .idle
    }

    var body: some View {
        HStack(alignment: .top, spacing: 8) {
            SunView(mode: sunMode, radius: 15, isAnimated: turn.isStreaming || isReadingAloud)
                .frame(width: 36, height: 36)
                .padding(.top, 4)

            VStack(alignment: .leading, spacing: 0) {
                if turn.isStreaming && !hasAnswer {
                    waiting
                } else {
                    if let reasoning {
                        ThoughtSummaryView(reasoning: reasoning, duration: turn.thinkingDuration)
                    }
                    if hasAnswer {
                        StreamingMarkdownView(
                            markdown: turn.content,
                            isStreaming: turn.isStreaming,
                            readingBlockID: isReadingAloud ? readingBlockID : nil
                        )
                        .padding(.top, reasoning == nil ? 11 : 2)
                    } else {
                        Text("Stopped before it answered.")
                            .font(SalkTheme.Typography.caption)
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                            .frame(minHeight: SalkTheme.Layout.touchTarget)
                    }
                    if !turn.isStreaming {
                        actions
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    // MARK: - Before the answer

    @ViewBuilder
    private var waiting: some View {
        if let reasoning {
            LiveReasoningView(reasoning: reasoning, startedAt: thinkingStartedAt)
        } else {
            Text(waitingText)
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                .frame(minHeight: SalkTheme.Layout.touchTarget)
        }
    }

    private var waitingText: String {
        switch preparation {
        case .loadingModel: return "Waking up. The first answer takes a little longer."
        case .makingRoom: return "Summing up the oldest messages to make room"
        case nil: return "Thinking"
        }
    }

    // MARK: - After the answer

    @ViewBuilder
    private var actions: some View {
        if isLoadingReadAloud {
            Button(action: onReadAloud) {
                HStack(spacing: 10) {
                    ProgressView()
                        .tint(SalkTheme.Colors.loadingYellow)
                        .controlSize(.small)
                    Text("Loading")
                        .font(SalkTheme.Typography.caption.weight(.medium))
                        .foregroundStyle(SalkTheme.Colors.loadingYellow)
                }
                .padding(.leading, 14)
                .padding(.trailing, 16)
                .frame(minHeight: SalkTheme.Layout.touchTarget)
                .background(Capsule().fill(SalkTheme.Colors.loadingYellow.opacity(0.16)))
                .overlay(Capsule().strokeBorder(SalkTheme.Colors.loadingYellow.opacity(0.45), lineWidth: 1))
            }
            .buttonStyle(.plain)
            .padding(.top, 10)
            .accessibilityLabel("Loading read aloud. Tap to cancel.")
        } else if isReadingAloud {
            Button(action: onReadAloud) {
                HStack(spacing: 10) {
                    RoundedRectangle(cornerRadius: 2.5)
                        .fill(SalkTheme.Colors.accent)
                        .frame(width: 11, height: 11)
                    Text("Stop reading")
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                }
                .padding(.leading, 14)
                .padding(.trailing, 16)
                .frame(minHeight: SalkTheme.Layout.touchTarget)
                .background(Capsule().fill(SalkTheme.Colors.bubble))
            }
            .buttonStyle(.plain)
            .padding(.top, 10)
        } else {
            HStack(spacing: 0) {
                if hasAnswer {
                    Button(action: onCopy) {
                        Image(systemName: isCopied ? "checkmark" : "square.on.square")
                    }
                    .accessibilityLabel(isCopied ? "Copied" : "Copy")

                    Button(action: onReadAloud) {
                        Image(systemName: "speaker.wave.2")
                    }
                    .accessibilityLabel("Read aloud")
                }
                if canTryAgain {
                    Button(action: onTryAgain) {
                        Image(systemName: "arrow.clockwise")
                    }
                    .accessibilityLabel("Try again")
                }
                if showsSpeed, let speed = turn.stats?.formattedSpeed {
                    Text(speed)
                        .font(SalkTheme.Typography.metricMono)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        .padding(.leading, 6)
                }
            }
            .buttonStyle(SalkIconButtonStyle(foreground: SalkTheme.Colors.inkSecondary))
            .padding(.leading, -12)
            .padding(.top, hasAnswer ? 4 : 0)
        }
    }
}

/// Marks the point before which the model only has notes, or nothing.
/// Every message above it can still be read.
struct MemoryNoteRow: View {
    let summary: String?
    let onOpen: @MainActor () -> Void

    var body: some View {
        if summary != nil {
            Button(action: onOpen) {
                HStack(spacing: 6) {
                    Text("Salk summed up the messages above")
                    Image(systemName: "chevron.right")
                        .font(.system(size: 11, weight: .semibold))
                }
                .label()
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHint("Shows the summary")
        } else {
            Text("Salk no longer remembers the messages above")
                .label()
        }
    }
}

private extension View {
    func label() -> some View {
        font(SalkTheme.Typography.caption)
            .foregroundStyle(SalkTheme.Colors.inkSecondary)
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity, minHeight: SalkTheme.Layout.touchTarget)
            .overlay(alignment: .top) { SalkHairline() }
    }
}
