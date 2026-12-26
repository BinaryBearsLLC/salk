import SalkCore
import SwiftUI
import UIKit

// MARK: - Haptics & Solar Accents

@MainActor
enum SalkHaptics {
    static func tap() {
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
    }

    static func select() {
        UISelectionFeedbackGenerator().selectionChanged()
    }

    static func confirm() {
        UINotificationFeedbackGenerator().notificationOccurred(.success)
    }

    static func warning() {
        UINotificationFeedbackGenerator().notificationOccurred(.warning)
    }
}

extension SalkTheme.Colors {
    /// Warm amber-yellow used for loading voice/read-aloud states and tight-fit warnings.
    static let loadingYellow = Color(red: 0.96, green: 0.77, blue: 0.25)
    /// Soft emerald-sage used for verified compatibility and passing eval checks.
    static let success = Color(red: 0.24, green: 0.72, blue: 0.48)
}

extension ChatTagColor {
    var solarColor: Color {
        switch self {
        case .none: return SalkTheme.Colors.inkTertiary
        case .amber: return Color(red: 0.95, green: 0.68, blue: 0.20)
        case .coral: return SalkTheme.Colors.accent
        case .sage: return Color(red: 0.36, green: 0.72, blue: 0.52)
        case .sky: return Color(red: 0.30, green: 0.65, blue: 0.92)
        case .violet: return Color(red: 0.64, green: 0.46, blue: 0.92)
        case .rose: return Color(red: 0.90, green: 0.40, blue: 0.56)
        }
    }
}

/// Circular Solar icon badge matching Android's nested Settings and Tour cards.
struct SalkIconBadge: View {
    let systemName: String
    var tint: Color = SalkTheme.Colors.inkPrimary
    var background: Color = SalkTheme.Colors.surfaceSecondary
    var size: CGFloat = 34

    var body: some View {
        Image(systemName: systemName)
            .font(.system(size: size * 0.44, weight: .semibold))
            .foregroundStyle(tint)
            .frame(width: size, height: size)
            .background(Circle().fill(background))
            .accessibilityHidden(true)
    }
}

/// Compact pill badge marking experimental custom GGUF models.
struct ExperimentalTagBadge: View {
    var label: String = "Experimental"

    var body: some View {
        Text(label)
            .font(SalkTheme.Typography.microBadge)
            .foregroundStyle(SalkTheme.Colors.loadingYellow)
            .lineLimit(1)
            .fixedSize()
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(
                Capsule()
                    .fill(SalkTheme.Colors.loadingYellow.opacity(0.16))
            )
            .overlay(
                Capsule()
                    .strokeBorder(SalkTheme.Colors.loadingYellow.opacity(0.45), lineWidth: 1)
            )
    }
}

/// Native iOS UIActivityViewController wrapper for sharing `.salkpack` files or Eval JSON reports.
struct SalkShareSheet: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}

// MARK: - Titles

/// Large titles that still follow the text size chosen in iOS Settings.
private struct ScaledTitleModifier: ViewModifier {
    @ScaledMetric private var size: CGFloat

    init(size: CGFloat) {
        _size = ScaledMetric(wrappedValue: size, relativeTo: .title)
    }

    func body(content: Content) -> some View {
        content
            .font(.system(size: size, weight: .semibold))
            .tracking(-size * 0.022)
            .foregroundStyle(SalkTheme.Colors.inkPrimary)
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityAddTraits(.isHeader)
    }
}

extension View {
    func salkTitle(_ size: CGFloat) -> some View {
        modifier(ScaledTitleModifier(size: size))
    }
}

// MARK: - Hairline

struct SalkHairline: View {
    var body: some View {
        Rectangle()
            .fill(SalkTheme.Colors.hairline)
            .frame(height: 1)
            .accessibilityHidden(true)
    }
}

// MARK: - Bottom Sheet

/// A sheet as tall as its content: a title, a few lines, one or two buttons.
struct SalkSheet<Content: View>: View {
    private let title: String
    private let content: Content
    @State private var height: CGFloat = 340

    init(_ title: String, @ViewBuilder content: () -> Content) {
        self.title = title
        self.content = content()
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Text(title)
                    .salkTitle(28)
                    .padding(.bottom, 2)
                content
            }
            .font(SalkTheme.Typography.messageBody)
            .foregroundStyle(SalkTheme.Colors.inkPrimary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 28)
            .padding(.top, 34)
            .padding(.bottom, 12)
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
        }
        .scrollBounceBehavior(.basedOnSize)
        .presentationDetents([.height(height)])
        .presentationDragIndicator(.visible)
        .presentationCornerRadius(SalkTheme.Layout.sheetRadius)
        .presentationBackground(SalkTheme.Colors.sheet)
    }
}

/// "Why is it free?", shown by the onboarding and by Settings.
struct WhyFreeSheet: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        SalkSheet("Why is it free?") {
            Text("Because there are no servers to pay for. Salk thinks on your iPhone's own chip.")
            Text("No ads, no subscription, no data to sell. The code is public, so anyone can check.")
            Text("The name comes from Jonas Salk, who never patented his polio vaccine. “Could you patent the sun?” he said.")
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
            Button("Got it") { dismiss() }
                .buttonStyle(SalkFilledButtonStyle(.neutral))
                .padding(.top, 14)
        }
    }
}

// MARK: - Notice Card

/// Card above the composer for something the person has to decide or know.
struct SalkNoticeCard<Actions: View>: View {
    let title: String?
    let message: String
    @ViewBuilder let actions: Actions

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            if let title {
                Text(title)
                    .font(.system(.body, weight: .semibold))
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
            }
            Text(message)
                .font(SalkTheme.Typography.label)
                .foregroundStyle(title == nil ? SalkTheme.Colors.inkPrimary : SalkTheme.Colors.inkSecondary)
                .fixedSize(horizontal: false, vertical: true)
            HStack(spacing: 22) { actions }
                .buttonStyle(SalkInlineButtonStyle())
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 18)
        .padding(.top, 16)
        .padding(.bottom, 8)
        .background(
            RoundedRectangle(cornerRadius: 24, style: .continuous)
                .fill(SalkTheme.Colors.bubble)
        )
    }
}

/// Text button inside a card. The first one of a row is usually bold.
struct SalkInlineButtonStyle: ButtonStyle {
    var weight: Font.Weight = .regular

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(.callout, weight: weight))
            .foregroundStyle(SalkTheme.Colors.inkPrimary)
            .multilineTextAlignment(.leading)
            .padding(.vertical, 6)
            .frame(minHeight: SalkTheme.Layout.touchTarget)
            .contentShape(Rectangle())
            .opacity(configuration.isPressed ? 0.6 : 1)
    }
}
