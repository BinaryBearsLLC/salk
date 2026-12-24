import SalkCore
import SwiftUI

/// Salk's reasoning while it happens: the last lines, with the current sentence in full colour.
struct LiveReasoningView: View {
    let reasoning: String
    let startedAt: Date?

    @State private var textHeight: CGFloat = 0

    private static let maximumHeight: CGFloat = 176
    /// Enough to fill the visible area. Laying out the whole reasoning on every token would be wasteful.
    private static let visibleCharacters = 900

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 12) {
                Text("Thinking")
                    .font(.system(.callout, weight: .semibold))
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                Spacer(minLength: 0)
                if let startedAt {
                    TimelineView(.periodic(from: startedAt, by: 1)) { timeline in
                        Text(Self.clock(timeline.date.timeIntervalSince(startedAt)))
                            .font(SalkTheme.Typography.caption)
                            .monospacedDigit()
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    }
                    .accessibilityHidden(true)
                }
            }
            .frame(minHeight: SalkTheme.Layout.touchTarget)

            let parts = Self.split(reasoning)
            if !(parts.past + parts.current).isEmpty {
                (Text(parts.past).foregroundStyle(SalkTheme.Colors.inkTertiary)
                    + Text(parts.current).foregroundStyle(SalkTheme.Colors.inkPrimary))
                    .font(SalkTheme.Typography.caption)
                    .lineSpacing(4)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .fixedSize(horizontal: false, vertical: true)
                    .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { textHeight = $0 }
                    .frame(height: min(max(textHeight, 1), Self.maximumHeight), alignment: .bottom)
                    .clipped()
                    .mask {
                        LinearGradient(
                            stops: [
                                .init(color: textHeight > Self.maximumHeight ? .clear : .black, location: 0),
                                .init(color: .black, location: 0.3)
                            ],
                            startPoint: .top,
                            endPoint: .bottom
                        )
                    }
                    .accessibilityHidden(true)
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("Thinking")
    }

    static func clock(_ seconds: TimeInterval) -> String {
        let total = max(0, Int(seconds))
        return total < 60 ? "\(total)s" : "\(total / 60)m \(total % 60)s"
    }

    /// Separates the sentence being written from the ones already finished.
    static func split(_ reasoning: String) -> (past: String, current: String) {
        let clean = reasoning.replacingOccurrences(of: "**", with: "")
        let isCut = clean.count > visibleCharacters
        var visible = String(clean.suffix(visibleCharacters))
        if isCut, let space = visible.firstIndex(where: \.isWhitespace) {
            visible = String(visible[visible.index(after: space)...])
        }
        visible = String(visible.drop(while: \.isWhitespace))

        let end = visible.lastIndex { !$0.isWhitespace } ?? visible.startIndex
        var boundary = visible.startIndex
        var index = visible.startIndex
        while index < end {
            let next = visible.index(after: index)
            let character = visible[index]
            if character.isNewline || (".!?".contains(character) && next < end && visible[next].isWhitespace) {
                boundary = next
            }
            index = next
        }
        return (String(visible[..<boundary]), String(visible[boundary...]))
    }
}

/// "Thought for 9 seconds". A tap shows the whole reasoning.
struct ThoughtSummaryView: View {
    let reasoning: String
    let duration: TimeInterval?

    @State private var isOpen = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Button {
                withAnimation(reduceMotion ? nil : .snappy(duration: 0.25)) { isOpen.toggle() }
            } label: {
                HStack(spacing: 8) {
                    Text(Self.title(duration))
                    Image(systemName: "chevron.right")
                        .font(.system(size: 12, weight: .semibold))
                        .rotationEffect(.degrees(isOpen ? 90 : 0))
                }
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                .frame(minHeight: SalkTheme.Layout.touchTarget)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHint(isOpen ? "Hides the reasoning" : "Shows the reasoning")

            if isOpen {
                Text(reasoning.replacingOccurrences(of: "**", with: "").trimmingCharacters(in: .whitespacesAndNewlines))
                    .font(SalkTheme.Typography.caption)
                    .lineSpacing(4)
                    .foregroundStyle(SalkTheme.Colors.inkTertiary)
                    .textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.bottom, 20)
                    .transition(.opacity)
            }
        }
    }

    static func title(_ duration: TimeInterval?) -> String {
        guard let duration else { return "Thought about it" }
        let seconds = max(1, Int(duration.rounded()))
        if seconds < 60 { return "Thought for \(seconds) \(seconds == 1 ? "second" : "seconds")" }
        let minutes = Int((duration / 60).rounded())
        return "Thought for \(minutes) \(minutes == 1 ? "minute" : "minutes")"
    }
}
