import SalkCore
import SwiftUI

/// Talking with Salk: one big sun that listens, thinks and speaks, always the same size.
struct VoiceLoopSheetView: View {
    @Bindable var voiceLoopViewModel: VoiceLoopViewModel
    let onOpenModels: @MainActor () -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL

    private var state: VoiceLoopState { voiceLoopViewModel.state }

    private var canInterrupt: Bool {
        state == .thinking || state == .speaking || state == .transcribing
    }

    private var problem: String? {
        if case .error(let message) = state { return message }
        return nil
    }

    private var sunMode: SunMode {
        if voiceLoopViewModel.isPreparingModels { return .idle }
        switch state {
        case .idle: return .idle
        case .listening: return voiceLoopViewModel.isMicMuted ? .still : .listening
        case .transcribing, .thinking: return .thinking
        case .speaking: return .speaking
        case .error: return .still
        }
    }

    var body: some View {
        GeometryReader { proxy in
            let radius = min(132, proxy.size.width * 0.34, proxy.size.height * 0.19)
            VStack(spacing: 0) {
                topBar
                Spacer(minLength: 0)
                Button(action: tapSun) {
                    SunView(
                        mode: sunMode,
                        radius: radius,
                        level: state == .listening || state == .speaking ? voiceLoopViewModel.audioLevel : nil
                    )
                    .contentShape(Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(status)
                .accessibilityHint(sunHint)
                Spacer(minLength: 24)
                words
                    .frame(height: proxy.size.height * 0.3, alignment: .top)
                controls
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .background(SalkTheme.Colors.canvas)
        .task {
            if voiceLoopViewModel.state == .idle {
                await voiceLoopViewModel.startHandsFreeLoop()
            }
        }
        .onDisappear {
            Task { await voiceLoopViewModel.stopSession() }
        }
    }

    private func tapSun() {
        SalkHaptics.tap()
        Task {
            if canInterrupt {
                await voiceLoopViewModel.bargeIn()
            } else if state == .listening {
                await voiceLoopViewModel.finishListeningManually()
            } else if !voiceLoopViewModel.isPreparingModels {
                await voiceLoopViewModel.startHandsFreeLoop()
            }
        }
    }

    private var sunHint: String {
        if canInterrupt { return "Interrupts Salk" }
        return state == .listening ? "Sends what you said" : "Starts listening"
    }

    // MARK: - Top

    private var topBar: some View {
        HStack {
            Spacer()
            Button {
                Task { await voiceLoopViewModel.toggleSpeakerMute() }
            } label: {
                Image(systemName: voiceLoopViewModel.isSpeakerMuted ? "speaker.slash" : "speaker.wave.2")
            }
            .buttonStyle(SalkIconButtonStyle())
            .accessibilityLabel(voiceLoopViewModel.isSpeakerMuted ? "Turn Salk's voice on" : "Turn Salk's voice off")
        }
        .padding(.horizontal, 12)
        .frame(height: 52)
    }

    // MARK: - Words

    private var status: String {
        if voiceLoopViewModel.isPreparingModels { return "Waking up" }
        switch state {
        case .idle: return "Tap the sun to start"
        case .listening: return voiceLoopViewModel.isMicMuted ? "Microphone off" : "Listening"
        case .transcribing, .thinking: return "Thinking"
        case .speaking: return "Speaking"
        case .error: return "Salk stopped listening"
        }
    }

    private var spokenText: String {
        let reply = SentenceChunker.caption(for: voiceLoopViewModel.liveAssistantText)
        if !reply.isEmpty, canInterrupt { return reply }
        return voiceLoopViewModel.livePartialTranscript.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var words: some View {
        VStack(spacing: 12) {
            Text(canInterrupt ? "\(status). Tap the sun to interrupt" : status)
                .font(SalkTheme.Typography.messageBody)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                .multilineTextAlignment(.center)

            if let problem {
                Text(problem)
                    .font(SalkTheme.Typography.messageBody)
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    .multilineTextAlignment(.center)
                problemButton
            } else {
                ScrollView {
                    Text(spokenText)
                        .font(.system(.title2))
                        .tracking(-0.2)
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity)
                }
                .scrollBounceBehavior(.basedOnSize)
                .scrollIndicators(.hidden)
            }
        }
        .padding(.horizontal, 28)
    }

    @ViewBuilder
    private var problemButton: some View {
        if problem == SalkRuntimeError.audioPermissionDenied.localizedDescription {
            Button("Open Settings") {
                if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
            }
            .buttonStyle(SalkInlineButtonStyle(weight: .semibold))
        } else {
            HStack(spacing: 22) {
                Button("Try again") { Task { await voiceLoopViewModel.startHandsFreeLoop() } }
                    .buttonStyle(SalkInlineButtonStyle(weight: .semibold))
                Button("Models") {
                    dismiss()
                    onOpenModels()
                }
                .buttonStyle(SalkInlineButtonStyle())
            }
        }
    }

    // MARK: - Controls

    private var controls: some View {
        HStack(spacing: 28) {
            Button {
                SalkHaptics.tap()
                Task { await voiceLoopViewModel.toggleMicMute() }
            } label: {
                Image(systemName: voiceLoopViewModel.isMicMuted ? "mic.slash" : "mic.fill")
            }
            .buttonStyle(SalkIconButtonStyle(fill: SalkTheme.Colors.bubble, size: 64))
            .accessibilityLabel(voiceLoopViewModel.isMicMuted ? "Turn the microphone on" : "Turn the microphone off")

            Button {
                SalkHaptics.tap()
                Task {
                    await voiceLoopViewModel.stopSession()
                    dismiss()
                }
            } label: {
                Image(systemName: "xmark").fontWeight(.semibold)
            }
            .buttonStyle(
                SalkIconButtonStyle(fill: SalkTheme.Colors.accent, foreground: SalkTheme.Colors.onAccent, size: 64)
            )
            .accessibilityLabel("End conversation")
        }
        .padding(.vertical, 20)
    }
}
