import SalkCore
import SwiftUI

/// Floating ChatGPT-style composer bar with multiline input, live context usage pill,
/// Qwen3.5 thinking toggle, Push-to-Talk dictation, Voice Loop launcher, and Stop Generation button.
public struct ComposerBarView: View {
    @Binding public var text: String
    public let isGenerating: Bool
    public let isLoadingModel: Bool
    public let isDictating: Bool
    public let dictationAudioLevel: Double
    public let contextBudget: ContextBudgetStatus
    public let thinkingEnabled: Bool
    public let supportsThinking: Bool
    public let onToggleThinking: @MainActor () -> Void
    public let onSend: @MainActor () -> Void
    public let onStop: @MainActor () -> Void
    public let onTogglePushToTalk: @MainActor () -> Void
    public let onOpenVoiceLoop: @MainActor () -> Void
    public let onTrimContext: @MainActor () -> Void

    @FocusState private var isInputFocused: Bool

    public init(
        text: Binding<String>,
        isGenerating: Bool,
        isLoadingModel: Bool,
        isDictating: Bool,
        dictationAudioLevel: Double,
        contextBudget: ContextBudgetStatus,
        thinkingEnabled: Bool,
        supportsThinking: Bool,
        onToggleThinking: @escaping @MainActor () -> Void,
        onSend: @escaping @MainActor () -> Void,
        onStop: @escaping @MainActor () -> Void,
        onTogglePushToTalk: @escaping @MainActor () -> Void,
        onOpenVoiceLoop: @escaping @MainActor () -> Void,
        onTrimContext: @escaping @MainActor () -> Void
    ) {
        self._text = text
        self.isGenerating = isGenerating
        self.isLoadingModel = isLoadingModel
        self.isDictating = isDictating
        self.dictationAudioLevel = dictationAudioLevel
        self.contextBudget = contextBudget
        self.thinkingEnabled = thinkingEnabled
        self.supportsThinking = supportsThinking
        self.onToggleThinking = onToggleThinking
        self.onSend = onSend
        self.onStop = onStop
        self.onTogglePushToTalk = onTogglePushToTalk
        self.onOpenVoiceLoop = onOpenVoiceLoop
        self.onTrimContext = onTrimContext
    }

    private var trimmedEmpty: Bool {
        text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private var contextBadgeTint: Color {
        switch contextBudget.level {
        case .normal: return SalkTheme.Colors.inkSecondary
        case .warning: return SalkTheme.Colors.warning
        case .critical, .overflow: return SalkTheme.Colors.danger
        }
    }

    public var body: some View {
        VStack(spacing: 8) {
            // Context warning banner when approaching limit
            if contextBudget.shouldOfferTrim {
                contextWarningStrip
            }

            // Main glass composer surface
            VStack(spacing: 8) {
                if isDictating {
                    dictationStrip
                } else {
                    TextField("Ask Salk anything offline…", text: $text, axis: .vertical)
                        .font(SalkTheme.Typography.messageBody)
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                        .lineLimit(1...6)
                        .focused($isInputFocused)
                        .submitLabel(.send)
                        .onSubmit {
                            if !trimmedEmpty && !isGenerating {
                                onSend()
                            }
                        }
                        .padding(.horizontal, 4)
                        .padding(.top, 2)
                }

                HStack(spacing: 8) {
                    // Thinking toggle pill (Qwen3.5)
                    if supportsThinking {
                        Button {
                            onToggleThinking()
                        } label: {
                            HStack(spacing: 4) {
                                Image(systemName: "brain.head.profile")
                                    .font(.caption2.weight(.semibold))
                                Text("Think")
                                    .font(SalkTheme.Typography.microBadge)
                            }
                            .foregroundStyle(thinkingEnabled ? SalkTheme.Colors.accent : SalkTheme.Colors.inkSecondary)
                            .padding(.horizontal, 9)
                            .padding(.vertical, 5)
                            .background(
                                Capsule()
                                    .fill(thinkingEnabled ? SalkTheme.Colors.accentSoft : SalkTheme.Colors.surfaceSecondary.opacity(0.7))
                            )
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(thinkingEnabled ? "Disable deep thinking" : "Enable deep thinking")
                    }

                    // Live context budget pill
                    if contextBudget.usedTokens > 0 {
                        contextPill
                    }

                    Spacer()

                    SalkGlassContainer(spacing: 6) {
                        HStack(spacing: 6) {
                            // Push-to-Talk dictation mic button
                            Button {
                                onTogglePushToTalk()
                            } label: {
                                Image(systemName: isDictating ? "stop.circle.fill" : "mic.fill")
                                    .font(.system(size: 15, weight: .semibold))
                                    .foregroundStyle(isDictating ? SalkTheme.Colors.danger : SalkTheme.Colors.inkSecondary)
                                    .frame(width: 34, height: 34)
                                    .background(
                                        Circle()
                                            .fill(isDictating ? SalkTheme.Colors.danger.opacity(0.14) : SalkTheme.Colors.surfaceSecondary.opacity(0.7))
                                    )
                            }
                            .buttonStyle(.plain)
                            .disabled(isGenerating || isLoadingModel)
                            .accessibilityLabel(isDictating ? "Stop dictation" : "Dictate message")

                            // Primary action: Stop / Send / Voice Loop
                            if isGenerating {
                                Button {
                                    onStop()
                                } label: {
                                    Image(systemName: "stop.fill")
                                        .font(.system(size: 13, weight: .bold))
                                        .foregroundStyle(.white)
                                        .frame(width: 34, height: 34)
                                        .background(Circle().fill(SalkTheme.Colors.inkPrimary))
                                }
                                .buttonStyle(.plain)
                                .accessibilityLabel("Stop generation")
                            } else if !trimmedEmpty {
                                Button {
                                    isInputFocused = false
                                    onSend()
                                } label: {
                                    Image(systemName: "arrow.up")
                                        .font(.system(size: 15, weight: .bold))
                                        .foregroundStyle(.white)
                                        .frame(width: 34, height: 34)
                                        .background(Circle().fill(SalkTheme.Colors.accent))
                                }
                                .buttonStyle(.plain)
                                .disabled(isLoadingModel)
                                .accessibilityLabel("Send message")
                            } else {
                                Button {
                                    isInputFocused = false
                                    onOpenVoiceLoop()
                                } label: {
                                    Image(systemName: "waveform")
                                        .font(.system(size: 15, weight: .bold))
                                        .foregroundStyle(.white)
                                        .frame(width: 34, height: 34)
                                        .background(Circle().fill(SalkTheme.Colors.accent))
                                }
                                .buttonStyle(.plain)
                                .disabled(isLoadingModel)
                                .accessibilityLabel("Start hands-free voice conversation")
                            }
                        }
                    }
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .salkGlassRoundedRect(cornerRadius: SalkTheme.Layout.composerRadius)
        }
        .padding(.horizontal, 12)
        .padding(.bottom, 8)
    }

    private var dictationStrip: some View {
        HStack(spacing: 10) {
            CompactAudioBarsView(audioLevel: dictationAudioLevel, tint: SalkTheme.Colors.accent)
            Text("Listening locally via Parakeet… Tap stop to transcribe")
                .font(SalkTheme.Typography.label)
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                .lineLimit(1)
            Spacer()
        }
        .padding(.vertical, 6)
        .padding(.horizontal, 4)
    }

    private var contextPill: some View {
        HStack(spacing: 4) {
            Circle()
                .fill(contextBadgeTint)
                .frame(width: 6, height: 6)
            Text("\(contextBudget.percentUsed)% ctx")
                .font(SalkTheme.Typography.metricMono)
                .foregroundStyle(contextBadgeTint)
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 4)
        .background(
            Capsule()
                .fill(contextBadgeTint.opacity(0.10))
        )
        .accessibilityLabel("Context window \(contextBudget.percentUsed) percent used")
    }

    private var contextWarningStrip: some View {
        HStack(spacing: 8) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.caption)
                .foregroundStyle(contextBadgeTint)

            Text(
                contextBudget.level == .overflow || contextBudget.level == .critical
                    ? "Context at \(contextBudget.percentUsed)% (\(contextBudget.usedTokens)/\(contextBudget.effectivePromptLimit) tokens)"
                    : "Context nearing limit (\(contextBudget.percentUsed)%)"
            )
            .font(SalkTheme.Typography.caption)
            .foregroundStyle(SalkTheme.Colors.inkPrimary)

            Spacer()

            Button("Trim Older") {
                onTrimContext()
            }
            .font(SalkTheme.Typography.microBadge)
            .foregroundStyle(SalkTheme.Colors.accent)
            .buttonStyle(.plain)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .salkGlassCapsule(tint: contextBadgeTint)
    }
}
