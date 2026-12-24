import SalkCore
import SwiftUI

/// Immersive hands-free offline Voice Loop sheet with animated audio-reactive orb,
/// tap-anywhere instant barge-in interrupt, live streaming transcript (even when muted),
/// prominent Speaker Mute & Mic Mute controls, and Core ML / Metal / Local TTS status pills.
public struct VoiceLoopSheetView: View {
    @Bindable public var voiceLoopViewModel: VoiceLoopViewModel
    public let selectedVoice: SupertonicVoice
    public let onOpenModels: @MainActor () -> Void

    @Environment(\.dismiss) private var dismiss

    public init(
        voiceLoopViewModel: VoiceLoopViewModel,
        selectedVoice: SupertonicVoice,
        onOpenModels: @escaping @MainActor () -> Void
    ) {
        self.voiceLoopViewModel = voiceLoopViewModel
        self.selectedVoice = selectedVoice
        self.onOpenModels = onOpenModels
    }

    private var canBargeIn: Bool {
        voiceLoopViewModel.state == .thinking
            || voiceLoopViewModel.state == .speaking
            || voiceLoopViewModel.state == .transcribing
    }

    public var body: some View {
        ZStack {
            SalkTheme.Colors.canvas
                .ignoresSafeArea()

            VStack(spacing: 0) {
                topBar

                // Main tap-anywhere barge-in interactive stage
                VStack(spacing: 22) {
                    Spacer(minLength: 12)

                    WaveformVisualizerView(
                        mode: voiceLoopViewModel.waveformMode,
                        audioLevel: voiceLoopViewModel.audioLevel,
                        size: 215
                    )

                    phaseInstructionView

                    liveTranscriptCard

                    Spacer(minLength: 12)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .contentShape(Rectangle())
                .onTapGesture {
                    if canBargeIn {
                        Task { await voiceLoopViewModel.bargeIn() }
                    } else if voiceLoopViewModel.state == .idle || isErrorState {
                        Task { await voiceLoopViewModel.startHandsFreeLoop() }
                    }
                }

                controlDock
            }
        }
        .task {
            if voiceLoopViewModel.state == .idle {
                await voiceLoopViewModel.startHandsFreeLoop()
            }
        }
        .onDisappear {
            Task { await voiceLoopViewModel.stopSession() }
        }
    }

    private var isErrorState: Bool {
        if case .error = voiceLoopViewModel.state { return true }
        return false
    }

    // MARK: - Top Status Pill Bar

    private var topBar: some View {
        HStack(spacing: 10) {
            HStack(spacing: 6) {
                Circle()
                    .fill(statusDotColor)
                    .frame(width: 8, height: 8)
                Text(voiceLoopViewModel.statusBadgeText)
                    .font(SalkTheme.Typography.microBadge)
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    .lineLimit(1)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 7)
            .salkGlassCapsule()

            Spacer()

            Text(selectedVoice.displayName)
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)

            Button {
                Task {
                    await voiceLoopViewModel.stopSession()
                    dismiss()
                }
            } label: {
                Image(systemName: "xmark")
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    .frame(width: 34, height: 34)
                    .salkGlassCircle(interactive: true)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Close voice mode")
        }
        .padding(.horizontal, 18)
        .padding(.top, 16)
        .padding(.bottom, 8)
    }

    private var statusDotColor: Color {
        switch voiceLoopViewModel.state {
        case .idle: return SalkTheme.Colors.inkTertiary
        case .listening: return voiceLoopViewModel.isMicMuted ? SalkTheme.Colors.inkTertiary : SalkTheme.Colors.accent
        case .transcribing: return SalkTheme.Colors.accent
        case .thinking: return SalkTheme.Colors.voiceThinking
        case .speaking: return SalkTheme.Colors.voiceSpeaking
        case .error: return SalkTheme.Colors.danger
        }
    }

    // MARK: - Phase Guidance

    private var phaseInstructionView: some View {
        VStack(spacing: 4) {
            if voiceLoopViewModel.isPreparingModels {
                HStack(spacing: 8) {
                    ProgressView().controlSize(.small)
                    Text(voiceLoopViewModel.preparationStatus ?? "Preparing local voice engines…")
                        .font(SalkTheme.Typography.label)
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                }
            } else if case .error(let message) = voiceLoopViewModel.state {
                Text(message)
                    .font(SalkTheme.Typography.label)
                    .foregroundStyle(SalkTheme.Colors.danger)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 24)

                HStack(spacing: 12) {
                    Button("Retry") {
                        Task { await voiceLoopViewModel.startHandsFreeLoop() }
                    }
                    .salkProminentActionButtonStyle()

                    Button("Models") {
                        dismiss()
                        onOpenModels()
                    }
                    .salkSecondaryActionButtonStyle()
                }
                .padding(.top, 6)
            } else {
                Text(primaryHintText)
                    .font(SalkTheme.Typography.editorialSubtitle)
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)

                Text(secondaryHintText)
                    .font(SalkTheme.Typography.caption)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
            }
        }
    }

    private var primaryHintText: String {
        if voiceLoopViewModel.isSpeakerMuted && (voiceLoopViewModel.state == .thinking || voiceLoopViewModel.state == .speaking) {
            return "Speaker Muted · Streaming Silently"
        }
        switch voiceLoopViewModel.state {
        case .idle: return "Tap orb to start speaking"
        case .listening: return voiceLoopViewModel.isMicMuted ? "Microphone muted" : "Listening…"
        case .transcribing: return "Transcribing on-device…"
        case .thinking: return "Thinking locally…"
        case .speaking: return "Speaking…"
        case .error: return "Voice paused"
        }
    }

    private var secondaryHintText: String {
        if canBargeIn {
            return "Tap anywhere to interrupt"
        }
        if voiceLoopViewModel.state == .listening {
            return "100% offline · Pause when done or tap Done Speaking"
        }
        return "Zero cloud audio · Parakeet + Qwen 3.5 + Supertonic"
    }

    // MARK: - Live Transcript Card

    @ViewBuilder
    private var liveTranscriptCard: some View {
        let userText = voiceLoopViewModel.livePartialTranscript.trimmingCharacters(in: .whitespacesAndNewlines)
        let replyText = voiceLoopViewModel.liveAssistantText.trimmingCharacters(in: .whitespacesAndNewlines)

        if !userText.isEmpty || !replyText.isEmpty {
            ScrollView {
                VStack(alignment: .leading, spacing: 10) {
                    if !userText.isEmpty {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("YOU")
                                .font(SalkTheme.Typography.microBadge)
                                .foregroundStyle(SalkTheme.Colors.inkTertiary)
                            Text(userText)
                                .font(SalkTheme.Typography.label)
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        }
                    }

                    if !replyText.isEmpty {
                        VStack(alignment: .leading, spacing: 2) {
                            HStack(spacing: 6) {
                                Text("SALK")
                                    .font(SalkTheme.Typography.microBadge)
                                    .foregroundStyle(SalkTheme.Colors.accent)
                                if voiceLoopViewModel.isSpeakerMuted {
                                    Text("· Silent Transcript")
                                        .font(SalkTheme.Typography.microBadge)
                                        .foregroundStyle(SalkTheme.Colors.inkTertiary)
                                }
                            }
                            Text(replyText)
                                .font(SalkTheme.Typography.messageBody)
                                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(14)
            }
            .frame(maxHeight: 165)
            .salkContentCard(cornerRadius: 18)
            .padding(.horizontal, 20)
        }
    }

    // MARK: - Bottom Control Dock

    private var controlDock: some View {
        SalkGlassContainer(spacing: 14) {
            HStack(spacing: 18) {
                // Speaker Mute Toggle (keeps transcript streaming silently!)
                Button {
                    Task { await voiceLoopViewModel.toggleSpeakerMute() }
                } label: {
                    VStack(spacing: 5) {
                        Image(systemName: voiceLoopViewModel.isSpeakerMuted ? "speaker.slash.fill" : "speaker.wave.2.fill")
                            .font(.system(size: 20, weight: .semibold))
                            .foregroundStyle(voiceLoopViewModel.isSpeakerMuted ? SalkTheme.Colors.warning : SalkTheme.Colors.inkPrimary)
                            .frame(width: 58, height: 58)
                            .salkGlassCircle(
                                tint: voiceLoopViewModel.isSpeakerMuted ? SalkTheme.Colors.warning : nil,
                                interactive: true
                            )
                        Text(voiceLoopViewModel.isSpeakerMuted ? "Unmute" : "Mute")
                            .font(SalkTheme.Typography.caption)
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    }
                }
                .buttonStyle(.plain)
                .accessibilityLabel(voiceLoopViewModel.isSpeakerMuted ? "Unmute assistant speaker" : "Mute assistant speaker")

                // Primary center control: Finish Turn / Barge-In / Start
                if voiceLoopViewModel.state == .listening && !voiceLoopViewModel.isMicMuted {
                    Button {
                        Task { await voiceLoopViewModel.finishListeningManually() }
                    } label: {
                        VStack(spacing: 5) {
                            Image(systemName: "arrow.up.circle.fill")
                                .font(.system(size: 26, weight: .semibold))
                                .foregroundStyle(.white)
                                .frame(width: 66, height: 66)
                                .background(Circle().fill(SalkTheme.Colors.accent))
                            Text("Send Now")
                                .font(SalkTheme.Typography.caption.weight(.medium))
                                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                        }
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Finish speaking and send now")
                } else if canBargeIn {
                    Button {
                        Task { await voiceLoopViewModel.bargeIn() }
                    } label: {
                        VStack(spacing: 5) {
                            Image(systemName: "hand.raised.fill")
                                .font(.system(size: 22, weight: .semibold))
                                .foregroundStyle(.white)
                                .frame(width: 66, height: 66)
                                .background(Circle().fill(SalkTheme.Colors.accent))
                            Text("Interrupt")
                                .font(SalkTheme.Typography.caption.weight(.medium))
                                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                        }
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Interrupt response and speak")
                } else {
                    Button {
                        Task { await voiceLoopViewModel.toggleMicMute() }
                    } label: {
                        VStack(spacing: 5) {
                            Image(systemName: voiceLoopViewModel.isMicMuted ? "mic.slash.fill" : "mic.fill")
                                .font(.system(size: 22, weight: .semibold))
                                .foregroundStyle(voiceLoopViewModel.isMicMuted ? SalkTheme.Colors.danger : SalkTheme.Colors.inkPrimary)
                                .frame(width: 66, height: 66)
                                .salkGlassCircle(
                                    tint: voiceLoopViewModel.isMicMuted ? SalkTheme.Colors.danger : nil,
                                    interactive: true
                                )
                            Text(voiceLoopViewModel.isMicMuted ? "Mic Off" : "Mic On")
                                .font(SalkTheme.Typography.caption)
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        }
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(voiceLoopViewModel.isMicMuted ? "Unmute microphone" : "Mute microphone")
                }

                // Mic Mute (when listening/speaking) or Stop Session
                if voiceLoopViewModel.state == .listening || canBargeIn {
                    Button {
                        Task { await voiceLoopViewModel.toggleMicMute() }
                    } label: {
                        VStack(spacing: 5) {
                            Image(systemName: voiceLoopViewModel.isMicMuted ? "mic.slash.fill" : "mic.fill")
                                .font(.system(size: 20, weight: .semibold))
                                .foregroundStyle(voiceLoopViewModel.isMicMuted ? SalkTheme.Colors.danger : SalkTheme.Colors.inkPrimary)
                                .frame(width: 58, height: 58)
                                .salkGlassCircle(
                                    tint: voiceLoopViewModel.isMicMuted ? SalkTheme.Colors.danger : nil,
                                    interactive: true
                                )
                            Text(voiceLoopViewModel.isMicMuted ? "Mic Off" : "Mic")
                                .font(SalkTheme.Typography.caption)
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        }
                    }
                    .buttonStyle(.plain)
                }

                // End Voice Session
                Button {
                    Task {
                        await voiceLoopViewModel.stopSession()
                        dismiss()
                    }
                } label: {
                    VStack(spacing: 5) {
                        Image(systemName: "xmark")
                            .font(.system(size: 20, weight: .bold))
                            .foregroundStyle(.white)
                            .frame(width: 58, height: 58)
                            .background(Circle().fill(SalkTheme.Colors.danger))
                        Text("End")
                            .font(SalkTheme.Typography.caption)
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    }
                }
                .buttonStyle(.plain)
                .accessibilityLabel("End voice loop")
            }
        }
        .padding(.horizontal, 20)
        .padding(.top, 10)
        .padding(.bottom, 26)
    }
}
