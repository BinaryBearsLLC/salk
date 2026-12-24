import SalkCore
import SwiftUI

/// Where the person writes, dictates or starts talking.
struct ComposerBarView: View {
    @Binding var text: String
    let isGenerating: Bool
    let isDictating: Bool
    let isPreparingDictation: Bool
    let dictationLevel: Double
    let thinksLonger: Bool
    let canThinkLonger: Bool
    /// `nil` while the chat is still short.
    let contextFraction: Double?
    let onToggleThinking: @MainActor () -> Void
    let onSend: @MainActor () -> Void
    let onStop: @MainActor () -> Void
    let onDictate: @MainActor () -> Void
    let onTalk: @MainActor () -> Void
    let onShowContext: @MainActor () -> Void

    @FocusState private var isFocused: Bool

    private var hasDraft: Bool {
        !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var body: some View {
        Group {
            if isDictating || isPreparingDictation {
                dictation
            } else {
                writing
            }
        }
        .padding(.horizontal, 8)
        .padding(.top, 4)
        .padding(.bottom, 8)
        .frame(minHeight: 112)
        .background(
            RoundedRectangle(cornerRadius: SalkTheme.Layout.composerRadius, style: .continuous)
                .fill(SalkTheme.Colors.surface)
        )
        .overlay(
            RoundedRectangle(cornerRadius: SalkTheme.Layout.composerRadius, style: .continuous)
                .strokeBorder(SalkTheme.Colors.hairline, lineWidth: 1)
        )
    }

    // MARK: - Writing

    private var writing: some View {
        VStack(spacing: 0) {
            TextField(
                "Message Salk",
                text: $text,
                prompt: Text("Message Salk").foregroundStyle(SalkTheme.Colors.inkTertiary),
                axis: .vertical
            )
            .lineLimit(1...6)
            .focused($isFocused)
            .font(SalkTheme.Typography.messageBody)
            .foregroundStyle(SalkTheme.Colors.inkPrimary)
            .tint(SalkTheme.Colors.accent)
            .padding(.horizontal, 12)
            .padding(.vertical, 14)
            .frame(maxWidth: .infinity, minHeight: 52, alignment: .leading)
            .contentShape(Rectangle())
            .onTapGesture { isFocused = true }

            HStack(spacing: 6) {
                if canThinkLonger { thinkPill }
                if let contextFraction { contextButton(contextFraction) }
                Spacer(minLength: 0)
                trailingButtons
            }
        }
    }

    private var thinkPill: some View {
        Button(action: onToggleThinking) {
            HStack(spacing: 9) {
                Circle()
                    .fill(thinksLonger ? SalkTheme.Colors.accent : .clear)
                    .overlay {
                        if !thinksLonger {
                            Circle().strokeBorder(SalkTheme.Colors.inkSecondary, lineWidth: 1.5)
                        }
                    }
                    .frame(width: 9, height: 9)
                Text("Think longer")
                    .font(SalkTheme.Typography.caption)
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
            }
            .padding(.leading, 13)
            .padding(.trailing, 16)
            .frame(minHeight: SalkTheme.Layout.touchTarget)
            .background(Capsule().fill(thinksLonger ? SalkTheme.Colors.surfaceSecondary : .clear))
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(thinksLonger ? .isSelected : [])
        .accessibilityHint("Salk reasons before answering. Better for hard questions, slower for easy ones.")
    }

    private func contextButton(_ fraction: Double) -> some View {
        Button(action: onShowContext) {
            ContextDiscView(fraction: fraction)
        }
        .buttonStyle(SalkIconButtonStyle())
        .accessibilityLabel("This chat is getting long")
        .accessibilityValue("\(Int((fraction * 100).rounded())) percent full")
    }

    @ViewBuilder
    private var trailingButtons: some View {
        if isGenerating {
            Button(action: onStop) {
                RoundedRectangle(cornerRadius: 3)
                    .fill(SalkTheme.Colors.onInk)
                    .frame(width: 14, height: 14)
            }
            .buttonStyle(SalkIconButtonStyle(fill: SalkTheme.Colors.inkPrimary))
            .accessibilityLabel("Stop")
        } else {
            Button(action: onDictate) {
                Image(systemName: "mic")
            }
            .buttonStyle(SalkIconButtonStyle())
            .accessibilityLabel("Dictate")

            if hasDraft {
                Button {
                    isFocused = false
                    onSend()
                } label: {
                    Image(systemName: "arrow.up").fontWeight(.bold)
                }
                .buttonStyle(accentIcon)
                .accessibilityLabel("Send")
            } else {
                Button {
                    isFocused = false
                    onTalk()
                } label: {
                    Image(systemName: "waveform").fontWeight(.semibold)
                }
                .buttonStyle(accentIcon)
                .accessibilityLabel("Talk to Salk")
            }
        }
    }

    private var accentIcon: SalkIconButtonStyle {
        SalkIconButtonStyle(fill: SalkTheme.Colors.accent, foreground: SalkTheme.Colors.onAccent)
    }

    // MARK: - Dictation

    private var dictation: some View {
        HStack(spacing: 12) {
            SunView(mode: isDictating ? .listening : .thinking, radius: 15, level: isDictating ? dictationLevel : nil)
                .frame(width: 36, height: 36)
            VStack(alignment: .leading, spacing: 2) {
                Text(isDictating ? "Listening" : "Getting ready")
                    .font(.system(.body, weight: .semibold))
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                Text("Tap stop and it becomes text")
                    .font(SalkTheme.Typography.caption)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
            }
            Spacer(minLength: 0)
            if isDictating {
                Button(action: onDictate) {
                    RoundedRectangle(cornerRadius: 3.5)
                        .fill(SalkTheme.Colors.onInk)
                        .frame(width: 16, height: 16)
                }
                .buttonStyle(SalkIconButtonStyle(fill: SalkTheme.Colors.inkPrimary, size: 52))
                .accessibilityLabel("Stop dictating")
            }
        }
        .padding(.leading, 12)
        .padding(.trailing, 6)
        .frame(minHeight: 100)
    }
}
