import SwiftUI

/// Collapsible disclosure card displaying Qwen3.5 `<think>` reasoning traces.
public struct ThinkingDisclosureView: View {
    public let thinkingText: String
    public let isActivelyThinking: Bool

    @State private var isExpanded: Bool = false

    public init(thinkingText: String, isActivelyThinking: Bool = false) {
        self.thinkingText = thinkingText
        self.isActivelyThinking = isActivelyThinking
    }

    private var trimmedThinking: String {
        thinkingText.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var wordCount: Int {
        trimmedThinking.split { $0.isWhitespace || $0.isNewline }.count
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Button {
                withAnimation(.snappy(duration: 0.24)) {
                    isExpanded.toggle()
                }
            } label: {
                HStack(spacing: 8) {
                    if isActivelyThinking {
                        ProgressView()
                            .controlSize(.mini)
                            .tint(SalkTheme.Colors.accent)
                    } else {
                        Image(systemName: "brain.head.profile")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(SalkTheme.Colors.accent)
                    }

                    Text(isActivelyThinking ? "Thinking on-device…" : "Thought process")
                        .font(SalkTheme.Typography.caption.weight(.semibold))
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)

                    if wordCount > 0 {
                        Text("· \(wordCount) words")
                            .font(SalkTheme.Typography.caption)
                            .foregroundStyle(SalkTheme.Colors.inkTertiary)
                    }

                    Spacer()

                    Image(systemName: "chevron.right")
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        .rotationEffect(.degrees(isExpanded ? 90 : 0))
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 9)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(isExpanded ? "Hide thought process" : "Show thought process")

            if isExpanded && !trimmedThinking.isEmpty {
                Divider()
                    .overlay(SalkTheme.Colors.hairline)

                Text(trimmedThinking)
                    .font(SalkTheme.Typography.caption)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    .textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .transition(.opacity.combined(with: .move(edge: .top)))
            }
        }
        .background(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(SalkTheme.Colors.surfaceSecondary.opacity(0.75))
        )
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .strokeBorder(SalkTheme.Colors.hairline, lineWidth: 1)
        )
    }
}
