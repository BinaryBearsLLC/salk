import SalkCore
import SwiftUI

/// Minimalist Jonas Salk onboarding manifesto with hardware RAM capability check
/// and one-tap Starter Pack download (`Qwen3.5-4B` + optional offline Voice Pack).
public struct OnboardingView: View {
    @Bindable public var modelManager: ModelManagerViewModel
    public let memoryProfile: DeviceMemoryProfile
    public let onComplete: @MainActor () -> Void

    @State private var includeVoicePack: Bool = true
    @State private var didTriggerDownload: Bool = false

    public init(
        modelManager: ModelManagerViewModel,
        memoryProfile: DeviceMemoryProfile,
        onComplete: @escaping @MainActor () -> Void
    ) {
        self.modelManager = modelManager
        self.memoryProfile = memoryProfile
        self.onComplete = onComplete
    }

    private var recommendedChatModel: ModelDescriptor {
        ModelCatalog.model(id: memoryProfile.recommendedChatModelID) ?? ModelCatalog.defaultChatModel
    }

    private var totalPackSizeBytes: Int64 {
        let voiceBytes = includeVoicePack
            ? ModelCatalog.voicePack.reduce(Int64(0)) { $0 + $1.expectedSize }
            : 0
        return recommendedChatModel.expectedSize + voiceBytes
    }

    private var packModels: [ModelDescriptor] {
        includeVoicePack ? ([recommendedChatModel] + ModelCatalog.voicePack) : [recommendedChatModel]
    }

    public var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 26) {
                manifestoHeader

                privacyPillars

                hardwareCheckCard

                starterPackCard

                if didTriggerDownload || modelManager.anyActiveDownload || modelManager.hasInstalledChatModel {
                    liveProgressCard
                }

                footerActions
            }
            .padding(.horizontal, 22)
            .padding(.vertical, 28)
            .frame(maxWidth: 560)
            .frame(maxWidth: .infinity)
        }
        .background(SalkTheme.Colors.canvas.ignoresSafeArea())
        .task {
            await modelManager.refresh()
        }
    }

    // MARK: - Editorial Header

    private var manifestoHeader: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 8) {
                ZStack {
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(SalkTheme.Colors.accent)
                        .frame(width: 40, height: 40)
                    Text("S")
                        .font(.system(size: 23, weight: .bold, design: .serif))
                        .foregroundStyle(.white)
                }

                VStack(alignment: .leading, spacing: 1) {
                    Text("Salk")
                        .font(SalkTheme.Typography.editorialTitle)
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    Text("Free · Private · Offline AI")
                        .font(SalkTheme.Typography.microBadge)
                        .foregroundStyle(SalkTheme.Colors.accent)
                }
            }

            Text("Intelligence that belongs solely to you.")
                .font(SalkTheme.Typography.editorialHero)
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                .fixedSize(horizontal: false, vertical: true)

            Text("Named after Jonas Salk, who gifted the polio vaccine to the world without a patent. Salk runs open-weight AI models entirely on your iPhone—zero servers, zero accounts, zero tracking.")
                .font(SalkTheme.Typography.messageBody)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                .lineSpacing(3.5)
        }
    }

    // MARK: - Privacy Guarantees

    private var privacyPillars: some View {
        VStack(alignment: .leading, spacing: 12) {
            pillarRow(
                icon: "airplane",
                title: "Works in Airplane Mode",
                subtitle: "Chat and voice run locally on Apple Silicon Metal & Core ML Neural Engine."
            )
            pillarRow(
                icon: "lock.shield.fill",
                title: "Zero Cloud, Zero Telemetry",
                subtitle: "Conversations stay in local-only SwiftData storage. No iCloud sync, no analytics."
            )
            pillarRow(
                icon: "checkmark.seal.fill",
                title: "Cryptographically Verified Weights",
                subtitle: "Every downloaded open-weight model is SHA-256 verified before execution."
            )
        }
        .padding(16)
        .salkContentCard(cornerRadius: SalkTheme.Layout.cardRadius)
    }

    private func pillarRow(icon: String, title: String, subtitle: String) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: icon)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(SalkTheme.Colors.offlineGreen)
                .frame(width: 24, height: 24)
                .background(Circle().fill(SalkTheme.Colors.offlineGreen.opacity(0.12)))

            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(SalkTheme.Typography.label.weight(.semibold))
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                Text(subtitle)
                    .font(SalkTheme.Typography.caption)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
            }
        }
    }

    // MARK: - RAM Capability Check

    private var hardwareCheckCard: some View {
        let isOptimal = !memoryProfile.isBelowRecommendedRAM
        let tint = isOptimal ? SalkTheme.Colors.offlineGreen : SalkTheme.Colors.warning

        return HStack(alignment: .top, spacing: 12) {
            Image(systemName: isOptimal ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
                .font(.title3)
                .foregroundStyle(tint)

            VStack(alignment: .leading, spacing: 4) {
                Text(isOptimal ? "Device Optimal (\(memoryProfile.formattedPhysicalMemory) RAM)" : "Compact Memory Profile (\(memoryProfile.formattedPhysicalMemory) RAM)")
                    .font(SalkTheme.Typography.label.weight(.semibold))
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)

                Text(
                    isOptimal
                        ? "Ready for \(recommendedChatModel.displayName) + offline Core ML voice with \(memoryProfile.recommendedMaxContext.displayName) max context."
                        : "Devices under 8 GB RAM run smoothest with \(recommendedChatModel.displayName). You can switch models anytime in Model Manager."
                )
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
            }
        }
        .padding(14)
        .background(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(tint.opacity(0.10))
        )
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .strokeBorder(tint.opacity(0.25), lineWidth: 1)
        )
    }

    // MARK: - Starter Pack Selection

    private var starterPackCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text("Offline Starter Pack")
                    .font(SalkTheme.Typography.sectionHeader)
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                Spacer()
                Text(ByteFormatting.formatBytes(totalPackSizeBytes))
                    .font(SalkTheme.Typography.metricMono.weight(.semibold))
                    .foregroundStyle(SalkTheme.Colors.accent)
            }

            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(recommendedChatModel.displayName)
                        .font(SalkTheme.Typography.label.weight(.semibold))
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    Text("Local Chat & Reasoning · \(recommendedChatModel.formattedSize)")
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                }
                Spacer()
                Image(systemName: "checkmark.circle.fill")
                    .foregroundStyle(SalkTheme.Colors.accent)
            }

            Divider().overlay(SalkTheme.Colors.hairline)

            Toggle(isOn: $includeVoicePack) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Include Offline Voice Pack")
                        .font(SalkTheme.Typography.label.weight(.semibold))
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    Text("Parakeet TranscribePsy (Core ML) + Supertonic 3 TTS · ~434 MB")
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                }
            }
            .tint(SalkTheme.Colors.accent)
        }
        .padding(16)
        .salkContentCard(cornerRadius: SalkTheme.Layout.cardRadius)
    }

    // MARK: - Live Download Progress

    private var liveProgressCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Download Progress")
                .font(SalkTheme.Typography.label.weight(.semibold))
                .foregroundStyle(SalkTheme.Colors.inkPrimary)

            ForEach(packModels) { model in
                let state = modelManager.state(for: model)
                VStack(alignment: .leading, spacing: 5) {
                    HStack {
                        Text(model.shortName)
                            .font(SalkTheme.Typography.caption.weight(.semibold))
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                        Spacer()
                        Text(state.formattedProgressSummary)
                            .font(SalkTheme.Typography.metricMono)
                            .foregroundStyle(state.isInstalled ? SalkTheme.Colors.offlineGreen : SalkTheme.Colors.inkSecondary)
                            .lineLimit(1)
                    }

                    if state.isActive || state.isPaused {
                        ProgressView(value: state.fractionCompleted)
                            .tint(state.isPaused ? SalkTheme.Colors.warning : SalkTheme.Colors.accent)
                    }
                }
            }
        }
        .padding(16)
        .salkContentCard(cornerRadius: SalkTheme.Layout.cardRadius)
    }

    // MARK: - Actions

    private var footerActions: some View {
        VStack(spacing: 12) {
            if modelManager.hasInstalledChatModel {
                Button {
                    onComplete()
                } label: {
                    Text("Start Chatting Offline")
                        .font(SalkTheme.Typography.label.weight(.semibold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 6)
                }
                .salkProminentActionButtonStyle()
            } else {
                Button {
                    didTriggerDownload = true
                    Task {
                        await modelManager.downloadStarterPack(
                            recommendedChatModel: recommendedChatModel,
                            includeVoicePack: includeVoicePack
                        )
                    }
                } label: {
                    Label(
                        modelManager.anyActiveDownload ? "Downloading Starter Pack…" : "Download Starter Pack",
                        systemImage: "arrow.down.circle.fill"
                    )
                    .font(SalkTheme.Typography.label.weight(.semibold))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 6)
                }
                .salkProminentActionButtonStyle()
                .disabled(modelManager.anyActiveDownload || modelManager.isOffline)

                Button {
                    onComplete()
                } label: {
                    Text("Skip for Now")
                        .font(SalkTheme.Typography.label)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.top, 4)
    }
}
