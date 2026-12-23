import SwiftUI
import UIKit

/// Visual design system for Salk ("Free, Private, Offline AI").
///
/// Built for iOS 18.0+ with progressive Liquid Glass enhancement on iOS 26/27+
/// using both compile-time (`#if compiler(>=6.2)`) and runtime (`#available(iOS 26.0, *)`)
/// guards so builds succeed cleanly on Xcode 16.3+ and Xcode 26/27+.
public enum SalkTheme {

    // MARK: - Color Tokens

    public enum Colors {
        /// Primary canvas background — warm alabaster in light mode, deep obsidian in dark mode.
        public static let canvas = Color.dynamic(
            light: UIColor(red: 0.984, green: 0.976, blue: 0.965, alpha: 1.0), // #FBF9F6
            dark: UIColor(red: 0.047, green: 0.051, blue: 0.059, alpha: 1.0)   // #0C0D0F
        )

        /// Elevated card / message surface.
        public static let surface = Color.dynamic(
            light: UIColor(red: 1.000, green: 1.000, blue: 1.000, alpha: 1.0), // #FFFFFF
            dark: UIColor(red: 0.086, green: 0.094, blue: 0.110, alpha: 1.0)   // #16181C
        )

        /// Subtle secondary container (user bubble, code blocks, pills).
        public static let surfaceSecondary = Color.dynamic(
            light: UIColor(red: 0.949, green: 0.937, blue: 0.918, alpha: 1.0), // #F2EFEA
            dark: UIColor(red: 0.125, green: 0.137, blue: 0.161, alpha: 1.0)   // #202329
        )

        /// Subtle hairline separator.
        public static let hairline = Color.dynamic(
            light: UIColor(red: 0.12, green: 0.11, blue: 0.10, alpha: 0.09),
            dark: UIColor(red: 1.00, green: 1.00, blue: 1.00, alpha: 0.10)
        )

        /// Primary ink.
        public static let inkPrimary = Color.dynamic(
            light: UIColor(red: 0.098, green: 0.094, blue: 0.090, alpha: 1.0), // #191817
            dark: UIColor(red: 0.953, green: 0.949, blue: 0.941, alpha: 1.0)   // #F3F2F0
        )

        /// Secondary muted ink.
        public static let inkSecondary = Color.dynamic(
            light: UIColor(red: 0.400, green: 0.384, blue: 0.365, alpha: 1.0), // #66625D
            dark: UIColor(red: 0.620, green: 0.635, blue: 0.663, alpha: 1.0)   // #9EA2A9
        )

        /// Tertiary subtle metadata ink.
        public static let inkTertiary = Color.dynamic(
            light: UIColor(red: 0.561, green: 0.541, blue: 0.518, alpha: 1.0),
            dark: UIColor(red: 0.431, green: 0.447, blue: 0.478, alpha: 1.0)
        )

        /// Salk editorial accent — warm burnt terracotta / amber.
        public static let accent = Color.dynamic(
            light: UIColor(red: 0.831, green: 0.349, blue: 0.212, alpha: 1.0), // #D45936
            dark: UIColor(red: 0.910, green: 0.459, blue: 0.310, alpha: 1.0)   // #E8754F
        )

        /// Soft accent wash for badges and active chips.
        public static let accentSoft = Color.dynamic(
            light: UIColor(red: 0.831, green: 0.349, blue: 0.212, alpha: 0.12),
            dark: UIColor(red: 0.910, green: 0.459, blue: 0.310, alpha: 0.18)
        )

        /// Offline / verified privacy sage green.
        public static let offlineGreen = Color.dynamic(
            light: UIColor(red: 0.165, green: 0.525, blue: 0.353, alpha: 1.0), // #2A865A
            dark: UIColor(red: 0.298, green: 0.749, blue: 0.518, alpha: 1.0)   // #4CBF84
        )

        /// Context or disk warning amber.
        public static let warning = Color.dynamic(
            light: UIColor(red: 0.761, green: 0.486, blue: 0.086, alpha: 1.0),
            dark: UIColor(red: 0.945, green: 0.675, blue: 0.227, alpha: 1.0)
        )

        /// Critical memory / destructive red.
        public static let danger = Color.dynamic(
            light: UIColor(red: 0.784, green: 0.196, blue: 0.196, alpha: 1.0),
            dark: UIColor(red: 0.957, green: 0.376, blue: 0.376, alpha: 1.0)
        )

        /// Code block canvas — always dark-editorial for crisp syntax legibility.
        public static let codeBackground = Color.dynamic(
            light: UIColor(red: 0.114, green: 0.122, blue: 0.141, alpha: 1.0), // #1D1F24
            dark: UIColor(red: 0.067, green: 0.075, blue: 0.090, alpha: 1.0)   // #111317
        )

        /// Code block header bar.
        public static let codeHeader = Color.dynamic(
            light: UIColor(red: 0.157, green: 0.169, blue: 0.196, alpha: 1.0),
            dark: UIColor(red: 0.106, green: 0.118, blue: 0.141, alpha: 1.0)
        )

        /// Voice speaking waveform tint (calm teal-slate).
        public static let voiceSpeaking = Color.dynamic(
            light: UIColor(red: 0.161, green: 0.494, blue: 0.565, alpha: 1.0),
            dark: UIColor(red: 0.310, green: 0.745, blue: 0.824, alpha: 1.0)
        )

        /// Voice thinking pulse tint (warm gold).
        public static let voiceThinking = Color.dynamic(
            light: UIColor(red: 0.780, green: 0.514, blue: 0.149, alpha: 1.0),
            dark: UIColor(red: 0.949, green: 0.710, blue: 0.322, alpha: 1.0)
        )
    }

    // MARK: - Typography

    public enum Typography {
        /// Editorial serif headline for Jonas Salk manifesto & empty states.
        public static let editorialHero = Font.system(.largeTitle, design: .serif, weight: .semibold)
        public static let editorialTitle = Font.system(.title2, design: .serif, weight: .semibold)
        public static let editorialSubtitle = Font.system(.title3, design: .serif, weight: .medium)

        /// Conversational UI body & headings.
        public static let messageBody = Font.system(.body, design: .default)
        public static let sectionHeader = Font.system(.headline, design: .default, weight: .semibold)
        public static let label = Font.system(.subheadline, design: .default, weight: .medium)
        public static let caption = Font.system(.caption, design: .default)
        public static let microBadge = Font.system(.caption2, design: .default, weight: .semibold)

        /// Monospace for code blocks, SHA-256 hashes, and diagnostics.
        public static let code = Font.system(.footnote, design: .monospaced)
        public static let metricMono = Font.system(.caption, design: .monospaced)
    }

    // MARK: - Radii & Spacing

    public enum Layout {
        public static let cardRadius: CGFloat = 18
        public static let composerRadius: CGFloat = 24
        public static let pillRadius: CGFloat = 999
        public static let codeRadius: CGFloat = 14
        public static let horizontalPadding: CGFloat = 16
        public static let messageMaxWidth: CGFloat = 720
    }
}

// MARK: - Dynamic Color Helper

private extension Color {
    static func dynamic(light: UIColor, dark: UIColor) -> Color {
        Color(uiColor: UIColor { traitCollection in
            traitCollection.userInterfaceStyle == .dark ? dark : light
        })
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

    /// Applies `.buttonStyle(.glassProminent)` on iOS 26/27+ and `.borderedProminent` on iOS 18–25.
    @ViewBuilder
    func salkProminentActionButtonStyle() -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            self
                .buttonStyle(.glassProminent)
                .tint(SalkTheme.Colors.accent)
        } else {
            self
                .buttonStyle(.borderedProminent)
                .tint(SalkTheme.Colors.accent)
        }
        #else
        self
            .buttonStyle(.borderedProminent)
            .tint(SalkTheme.Colors.accent)
        #endif
    }

    /// Applies `.buttonStyle(.glass)` on iOS 26/27+ and `.bordered` on iOS 18–25.
    @ViewBuilder
    func salkSecondaryActionButtonStyle() -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            self.buttonStyle(.glass)
        } else {
            self.buttonStyle(.bordered)
        }
        #else
        self.buttonStyle(.bordered)
        #endif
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
