import SwiftUI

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
