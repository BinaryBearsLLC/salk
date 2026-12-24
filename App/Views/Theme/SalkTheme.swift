import SwiftUI
import UIKit

/// Visual design system for Salk.
///
/// Built for iOS 18.0+ with progressive Liquid Glass enhancement on iOS 26/27+
/// using both compile-time (`#if compiler(>=6.2)`) and runtime (`#available(iOS 26.0, *)`)
/// guards so builds succeed cleanly on Xcode 16.3+ and Xcode 26/27+.
public enum SalkTheme {

    // MARK: - Color Tokens

    /// Two themes: Obsidian (dark, the one Salk is drawn for) and Bone (light).
    public enum Colors {
        /// Page background.
        public static let canvas = Color.dynamic(light: 0xF4F3EE, dark: 0x070708)

        /// Cards, fields and list rows.
        public static let surface = Color.dynamic(light: 0xEAE8E0, dark: 0x121215)

        /// The person's own messages, sheets and drawers.
        public static let bubble = Color.dynamic(light: 0xE2E0D6, dark: 0x1B1B1F)

        /// Selected rows, pills and chips.
        public static let surfaceSecondary = Color.dynamic(light: 0xD8D5C9, dark: 0x26262B)

        /// Background of bottom sheets.
        public static let sheet = Color.dynamic(light: 0xF4F3EE, dark: 0x1B1B1F)

        /// Thin separators and outlines.
        public static let hairline = Color.dynamic(
            light: 0x111113, dark: 0xF4F3EE, alpha: 0.14
        )

        /// Main text.
        public static let inkPrimary = Color.dynamic(light: 0x111113, dark: 0xF4F3EE)

        /// Supporting text. At least 4.5:1 on every surface above.
        public static let inkSecondary = Color.dynamic(light: 0x55534D, dark: 0xB4B2AA)

        /// Quietest readable text: past reasoning, paragraphs not being read aloud.
        public static let inkTertiary = Color.dynamic(light: 0x65635C, dark: 0x93918A)

        /// The orange of the sun. Used for fills; text on top of it is always `onAccent`.
        public static let accent = Color.dynamic(light: 0xFF4D1C, dark: 0xFF4D1C)

        /// Text and icons on `accent`.
        public static let onAccent = Color.dynamic(light: 0x070708, dark: 0x070708)

        /// Text on a filled `inkPrimary` surface.
        public static let onInk = Color.dynamic(light: 0xF4F3EE, dark: 0x070708)

        /// Problems and destructive actions, readable as text on both themes.
        public static let danger = Color.dynamic(light: 0xA62A05, dark: 0xFF8A66)

        /// Code blocks stay dark in both themes.
        public static let codeBackground = Color.dynamic(light: 0x18181B, dark: 0x121215)
        public static let codeHeader = Color.dynamic(light: 0x26262B, dark: 0x1B1B1F)
    }

    // MARK: - Typography

    public enum Typography {
        /// First line of the onboarding screens.
        public static let hero = Font.system(size: 38, weight: .semibold)
        public static let title = Font.system(.title, weight: .semibold)
        public static let sheetTitle = Font.system(size: 28, weight: .semibold)

        public static let messageBody = Font.system(.body)
        public static let bubbleBody = Font.system(.callout)
        public static let sectionHeader = Font.system(.headline, weight: .semibold)
        public static let label = Font.system(.callout)
        public static let caption = Font.system(.subheadline)
        public static let microBadge = Font.system(.caption, weight: .medium)

        /// Monospace is only for code, file names and measurements.
        public static let code = Font.system(.footnote, design: .monospaced)
        public static let metricMono = Font.system(.footnote, design: .monospaced)
    }

    // MARK: - Radii & Spacing

    public enum Layout {
        public static let cardRadius: CGFloat = 16
        public static let bubbleRadius: CGFloat = 20
        public static let composerRadius: CGFloat = 28
        public static let sheetRadius: CGFloat = 32
        public static let codeRadius: CGFloat = 16
        public static let horizontalPadding: CGFloat = 16
        public static let messageMaxWidth: CGFloat = 720
        /// Smallest comfortable touch target.
        public static let touchTarget: CGFloat = 44
    }
}

// MARK: - Dynamic Color Helper

private extension Color {
    static func dynamic(light: UInt32, dark: UInt32, alpha: CGFloat = 1) -> Color {
        Color(uiColor: UIColor { traits in
            UIColor(rgb: traits.userInterfaceStyle == .dark ? dark : light, alpha: alpha)
        })
    }
}

private extension UIColor {
    convenience init(rgb: UInt32, alpha: CGFloat) {
        self.init(
            red: CGFloat((rgb >> 16) & 0xFF) / 255,
            green: CGFloat((rgb >> 8) & 0xFF) / 255,
            blue: CGFloat(rgb & 0xFF) / 255,
            alpha: alpha
        )
    }
}

// MARK: - Buttons

/// Full-width button of the main action on a screen.
public struct SalkFilledButtonStyle: ButtonStyle {
    public enum Role: Sendable {
        /// Orange: the one thing to do next.
        case primary
        /// Ink: closes or confirms without being the main path.
        case neutral
        /// Outline only.
        case outline
    }

    private let role: Role
    private let height: CGFloat
    @Environment(\.isEnabled) private var isEnabled

    public init(_ role: Role = .primary, height: CGFloat = 56) {
        self.role = role
        self.height = height
    }

    public func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(.body, weight: .semibold))
            .multilineTextAlignment(.center)
            .foregroundStyle(foreground)
            .padding(.horizontal, 16)
            .frame(maxWidth: .infinity, minHeight: height)
            .background(
                RoundedRectangle(cornerRadius: SalkTheme.Layout.cardRadius, style: .continuous)
                    .fill(background)
            )
            .overlay {
                if role == .outline {
                    RoundedRectangle(cornerRadius: SalkTheme.Layout.cardRadius, style: .continuous)
                        .strokeBorder(SalkTheme.Colors.hairline, lineWidth: 1)
                }
            }
            .contentShape(RoundedRectangle(cornerRadius: SalkTheme.Layout.cardRadius, style: .continuous))
            .opacity(isEnabled ? (configuration.isPressed ? 0.82 : 1) : 0.4)
    }

    private var foreground: Color {
        switch role {
        case .primary: return SalkTheme.Colors.onAccent
        case .neutral: return SalkTheme.Colors.onInk
        case .outline: return SalkTheme.Colors.inkPrimary
        }
    }

    private var background: Color {
        switch role {
        case .primary: return SalkTheme.Colors.accent
        case .neutral: return SalkTheme.Colors.inkPrimary
        case .outline: return .clear
        }
    }
}

/// Text-only button under a main action.
public struct SalkQuietButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled

    public init() {}

    public func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(SalkTheme.Typography.label)
            .foregroundStyle(SalkTheme.Colors.inkPrimary)
            .frame(maxWidth: .infinity, minHeight: 48)
            .contentShape(Rectangle())
            .opacity(isEnabled ? (configuration.isPressed ? 0.6 : 1) : 0.4)
    }
}

/// Round 44-point icon button used in headers and the composer.
public struct SalkIconButtonStyle: ButtonStyle {
    private let fill: Color
    private let foreground: Color
    private let size: CGFloat
    @Environment(\.isEnabled) private var isEnabled

    public init(
        fill: Color = .clear,
        foreground: Color = SalkTheme.Colors.inkPrimary,
        size: CGFloat = SalkTheme.Layout.touchTarget
    ) {
        self.fill = fill
        self.foreground = foreground
        self.size = size
    }

    public func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: size * 0.41, weight: .medium))
            .foregroundStyle(foreground)
            .frame(width: size, height: size)
            .background(Circle().fill(fill))
            .contentShape(Circle())
            .opacity(isEnabled ? (configuration.isPressed ? 0.6 : 1) : 0.35)
    }
}

// MARK: - Adaptive Glass & Surface Modifiers (iOS 18 Baseline -> iOS 26/27+ Liquid Glass)

public struct SalkGlassSurfaceModifier<S: InsettableShape>: ViewModifier {
    private let shape: S
    private let tint: Color?
    private let interactive: Bool

    public init(shape: S, tint: Color? = nil, interactive: Bool = false) {
        self.shape = shape
        self.tint = tint
        self.interactive = interactive
    }

    public func body(content: Content) -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            content.glassEffect(resolvedGlass, in: shape)
        } else {
            fallbackSurface(content)
        }
        #else
        fallbackSurface(content)
        #endif
    }

    #if compiler(>=6.2)
    @available(iOS 26.0, *)
    private var resolvedGlass: Glass {
        var glass = Glass.regular
        if let tint {
            glass = glass.tint(tint)
        }
        if interactive {
            glass = glass.interactive()
        }
        return glass
    }
    #endif

    private func fallbackSurface(_ content: Content) -> some View {
        content
            .background {
                ZStack {
                    shape.fill(.ultraThinMaterial)
                    if let tint {
                        shape.fill(tint.opacity(0.14))
                    }
                }
            }
            .overlay {
                shape.strokeBorder(SalkTheme.Colors.hairline, lineWidth: 1)
            }
    }
}

/// Groups adjacent glass controls into a `GlassEffectContainer` on iOS 26/27+
/// and passes content straight through on iOS 18–25.
public struct SalkGlassContainer<Content: View>: View {
    private let spacing: CGFloat?
    private let content: () -> Content

    public init(spacing: CGFloat? = nil, @ViewBuilder content: @escaping () -> Content) {
        self.spacing = spacing
        self.content = content
    }

    public var body: some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            GlassEffectContainer(spacing: spacing) {
                content()
            }
        } else {
            content()
        }
        #else
        content()
        #endif
    }
}

public extension View {
    /// Applies Liquid Glass on iOS 26/27+ and falls back to `.ultraThinMaterial` + hairline stroke on iOS 18–25.
    func salkGlassSurface<S: InsettableShape>(
        in shape: S,
        tint: Color? = nil,
        interactive: Bool = false
    ) -> some View {
        modifier(SalkGlassSurfaceModifier(shape: shape, tint: tint, interactive: interactive))
    }

    /// Rounded-rectangle chrome surface (composer bar, floating banners, modal chrome).
    func salkGlassRoundedRect(
        cornerRadius: CGFloat = SalkTheme.Layout.composerRadius,
        tint: Color? = nil,
        interactive: Bool = false
    ) -> some View {
        salkGlassSurface(
            in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous),
            tint: tint,
            interactive: interactive
        )
    }

    /// Capsule chrome surface (status pills, chips, compact action bars).
    func salkGlassCapsule(tint: Color? = nil, interactive: Bool = false) -> some View {
        salkGlassSurface(in: Capsule(), tint: tint, interactive: interactive)
    }

    /// Circular chrome control (voice actions, composer icons).
    func salkGlassCircle(tint: Color? = nil, interactive: Bool = true) -> some View {
        salkGlassSurface(in: Circle(), tint: tint, interactive: interactive)
    }

    /// Clean content card surface (non-glass content layer per Apple HIG).
    func salkContentCard(cornerRadius: CGFloat = SalkTheme.Layout.cardRadius) -> some View {
        self
            .background(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .fill(SalkTheme.Colors.surface)
            )
            .overlay(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .strokeBorder(SalkTheme.Colors.hairline, lineWidth: 1)
            )
    }

    /// Soft scroll edge dissolve under glass bars on iOS 26/27+, no-op on iOS 18–25.
    @ViewBuilder
    func salkSoftScrollEdge() -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            self.scrollEdgeEffectStyle(.soft, for: .all)
        } else {
            self
        }
        #else
        self
        #endif
    }
}
