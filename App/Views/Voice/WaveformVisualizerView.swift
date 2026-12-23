import SwiftUI

/// Visual rendering mode for Salk's audio-reactive orb & bar visualizer.
public enum WaveformVisualMode: Equatable, Sendable {
    case idle
    case listening
    case transcribing
    case thinking
    case speaking
    case muted
    case error
}

/// Modern audio-reactive orb & harmonic frequency bars for Voice Loop & Push-to-Talk.
///
/// Uses `TimelineView(.animation)` for smooth 60 fps motion while keeping state mutations minimal.
public struct WaveformVisualizerView: View {
    public let mode: WaveformVisualMode
    /// Normalized RMS audio energy in `0.0 ... 1.0`.
    public let audioLevel: Double
    public let size: CGFloat

    public init(
        mode: WaveformVisualMode,
        audioLevel: Double,
        size: CGFloat = 210
    ) {
        self.mode = mode
        self.audioLevel = min(max(audioLevel, 0.0), 1.0)
        self.size = size
    }

    private var primaryTint: Color {
        switch mode {
        case .idle:
            return SalkTheme.Colors.inkSecondary
        case .listening:
            return SalkTheme.Colors.accent
        case .transcribing:
            return SalkTheme.Colors.accent.opacity(0.85)
        case .thinking:
            return SalkTheme.Colors.voiceThinking
        case .speaking:
            return SalkTheme.Colors.voiceSpeaking
        case .muted:
            return SalkTheme.Colors.inkTertiary
        case .error:
            return SalkTheme.Colors.danger
        }
    }

    private var secondaryTint: Color {
        switch mode {
        case .speaking:
            return SalkTheme.Colors.offlineGreen
        case .thinking:
            return SalkTheme.Colors.accent
        default:
            return primaryTint.opacity(0.65)
        }
    }

    private var isPaused: Bool {
        mode == .idle || mode == .error
    }

    public var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 60.0, paused: isPaused)) { timeline in
            let time = timeline.date.timeIntervalSinceReferenceDate
            let clampedLevel = CGFloat(audioLevel)
            let energy: CGFloat = {
                switch mode {
                case .listening:
                    return max(0.14, clampedLevel)
                case .speaking:
                    return max(0.28, clampedLevel > 0.02 ? clampedLevel : CGFloat(0.35 + 0.25 * sin(time * 5.2)))
                case .transcribing:
                    return 0.24
                case .thinking:
                    return CGFloat(0.20 + 0.10 * sin(time * 3.0))
                case .muted:
                    return 0.10
                case .idle, .error:
                    return 0.06
                }
            }()

            ZStack {
                // Soft outer ambient halo
                Circle()
                    .fill(
                        RadialGradient(
                            colors: [
                                primaryTint.opacity(0.28 + Double(energy) * 0.22),
                                secondaryTint.opacity(0.10),
                                Color.clear
                            ],
                            center: .center,
                            startRadius: size * 0.16,
                            endRadius: size * (0.56 + energy * 0.16)
                        )
                    )
                    .frame(width: size * 1.32, height: size * 1.32)
                    .scaleEffect(1.0 + energy * 0.12)

                // Concentric breathing rings
                ForEach(0..<2, id: \.self) { ringIndex in
                    let phaseOffset = Double(ringIndex) * 1.4
                    let wave = CGFloat((sin(time * 2.4 + phaseOffset) + 1.0) * 0.5)
                    Circle()
                        .strokeBorder(
                            primaryTint.opacity(0.22 - Double(ringIndex) * 0.08),
                            lineWidth: 1.5
                        )
                        .frame(
                            width: size * (0.72 + CGFloat(ringIndex) * 0.18 + energy * 0.12 + wave * 0.04),
                            height: size * (0.72 + CGFloat(ringIndex) * 0.18 + energy * 0.12 + wave * 0.04)
                        )
                }

                // Core orb
                Circle()
                    .fill(
                        LinearGradient(
                            colors: [
                                primaryTint.opacity(0.92),
                                secondaryTint.opacity(0.82)
                            ],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing
                        )
                    )
                    .frame(width: size * 0.58, height: size * 0.58)
                    .scaleEffect(1.0 + energy * 0.09)
                    .shadow(color: primaryTint.opacity(0.32), radius: 22, y: 8)
                    .overlay {
                        harmonicBars(time: time, energy: energy)
                            .padding(.horizontal, 22)
                    }
            }
            .frame(width: size * 1.25, height: size * 1.25)
            .animation(.easeOut(duration: 0.14), value: audioLevel)
            .animation(.easeInOut(duration: 0.25), value: mode)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(accessibilityDescription)
    }

    private func harmonicBars(time: TimeInterval, energy: CGFloat) -> some View {
        HStack(spacing: 5) {
            ForEach(0..<7, id: \.self) { index in
                let centerDistance = abs(CGFloat(index) - 3.0) / 3.0
                let envelope = 1.0 - centerDistance * 0.52
                let speed = mode == .thinking ? 2.6 : 6.2
                let osc = CGFloat((sin(time * speed + Double(index) * 0.85) + 1.0) * 0.5)
                let heightRatio: CGFloat = {
                    switch mode {
                    case .idle, .error:
                        return 0.14 * envelope
                    case .muted:
                        return 0.12
                    case .thinking:
                        return (0.18 + 0.24 * osc) * envelope
                    case .transcribing:
                        return (0.22 + 0.30 * osc) * envelope
                    case .listening, .speaking:
                        return min(1.0, (0.20 + energy * 0.85 * (0.45 + 0.55 * osc)) * envelope)
                    }
                }()

                Capsule()
                    .fill(Color.white.opacity(mode == .muted ? 0.45 : 0.94))
                    .frame(width: 4.5, height: max(8, size * 0.26 * heightRatio))
            }
        }
    }

    private var accessibilityDescription: String {
        switch mode {
        case .idle: return "Voice assistant idle"
        case .listening: return "Listening to microphone"
        case .transcribing: return "Transcribing speech on-device"
        case .thinking: return "Generating response on-device"
        case .speaking: return "Speaking response locally"
        case .muted: return "Speaker muted, transcript active"
        case .error: return "Voice session error"
        }
    }
}

/// Compact inline audio level bars used in the chat composer bar during Push-to-Talk dictation.
public struct CompactAudioBarsView: View {
    public let audioLevel: Double
    public let tint: Color

    public init(audioLevel: Double, tint: Color = SalkTheme.Colors.accent) {
        self.audioLevel = min(max(audioLevel, 0.0), 1.0)
        self.tint = tint
    }

    public var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30.0)) { timeline in
            let t = timeline.date.timeIntervalSinceReferenceDate
            HStack(spacing: 3) {
                ForEach(0..<5, id: \.self) { index in
                    let wave = (sin(t * 7.5 + Double(index) * 1.1) + 1.0) * 0.5
                    let normalized = max(0.18, audioLevel * (0.5 + 0.5 * wave))
                    Capsule()
                        .fill(tint)
                        .frame(width: 3, height: 6 + CGFloat(normalized) * 16)
                }
            }
            .frame(height: 22)
        }
    }
}
