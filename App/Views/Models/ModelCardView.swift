import SalkCore
import SwiftUI

/// Card representing an individual curated on-device model with download progress,
/// Pause/Resume/Cancel/Delete controls, SHA-256 verification badge, and active selection state.
public struct ModelCardView: View {
    public let model: ModelDescriptor
    public let downloadState: DownloadState
    public let isSelected: Bool
    public let isLoadedInMemory: Bool
    public let diskAssessment: DiskSpaceAssessment?
    public let isOffline: Bool
    public let onDownload: @MainActor () -> Void
    public let onPause: @MainActor () -> Void
    public let onResume: @MainActor () -> Void
    public let onCancel: @MainActor () -> Void
    public let onDelete: @MainActor () -> Void
    public let onSelect: @MainActor () -> Void

    @State private var showDeleteConfirmation = false

    public init(
        model: ModelDescriptor,
        downloadState: DownloadState,
        isSelected: Bool,
        isLoadedInMemory: Bool,
        diskAssessment: DiskSpaceAssessment?,
        isOffline: Bool,
        onDownload: @escaping @MainActor () -> Void,
        onPause: @escaping @MainActor () -> Void,
        onResume: @escaping @MainActor () -> Void,
        onCancel: @escaping @MainActor () -> Void,
        onDelete: @escaping @MainActor () -> Void,
        onSelect: @escaping @MainActor () -> Void
    ) {
        self.model = model
        self.downloadState = downloadState
        self.isSelected = isSelected
        self.isLoadedInMemory = isLoadedInMemory
        self.diskAssessment = diskAssessment
        self.isOffline = isOffline
        self.onDownload = onDownload
        self.onPause = onPause
        self.onResume = onResume
        self.onCancel = onCancel
        self.onDelete = onDelete
        self.onSelect = onSelect
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            headerRow

            Text(model.summary)
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                .fixedSize(horizontal: false, vertical: true)

            capabilityChips

            if let diskAssessment, !diskAssessment.hasSufficientSpace, !downloadState.isInstalled {
                HStack(spacing: 6) {
                    Image(systemName: "externaldrive.badge.exclamationmark")
                        .font(.caption)
                    Text("Needs \(ByteFormatting.formatBytes(diskAssessment.requiredFreeBytes)) free (short by \(ByteFormatting.formatBytes(diskAssessment.shortfallBytes)))")
                        .font(SalkTheme.Typography.caption)
                }
                .foregroundStyle(SalkTheme.Colors.warning)
            }

            stateSection
        }
        .padding(16)
        .salkContentCard(cornerRadius: SalkTheme.Layout.cardRadius)
        .overlay(
            RoundedRectangle(cornerRadius: SalkTheme.Layout.cardRadius, style: .continuous)
                .strokeBorder(
                    isSelected && downloadState.isInstalled ? SalkTheme.Colors.accent.opacity(0.65) : Color.clear,
                    lineWidth: 1.5
                )
        )
        .confirmationDialog(
            "Delete \(model.displayName)?",
            isPresented: $showDeleteConfirmation,
            titleVisibility: .visible
        ) {
            Button("Delete Model (\(model.formattedSize))", role: .destructive) {
                onDelete()
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Removes the local GGUF weights from this device to reclaim storage. You can re-download anytime when online.")
        }
    }

    // MARK: - Header

    private var headerRow: some View {
        HStack(alignment: .top, spacing: 10) {
            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 6) {
                    Text(model.displayName)
                        .font(SalkTheme.Typography.sectionHeader)
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)

                    if model.isDefault {
                        Text("DEFAULT")
                            .font(.system(size: 9, weight: .bold))
                            .foregroundStyle(SalkTheme.Colors.accent)
                            .padding(.horizontal, 6)
                            .padding(.vertical, 2)
                            .background(Capsule().fill(SalkTheme.Colors.accentSoft))
                    }
                }

                Text(model.tagline)
                    .font(SalkTheme.Typography.caption)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
            }

            Spacer(minLength: 8)

            VStack(alignment: .trailing, spacing: 3) {
                Text(model.formattedSize)
                    .font(SalkTheme.Typography.metricMono.weight(.semibold))
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)

                if isLoadedInMemory {
                    HStack(spacing: 4) {
                        Circle()
                            .fill(SalkTheme.Colors.offlineGreen)
                            .frame(width: 6, height: 6)
                        Text("Loaded")
                            .font(SalkTheme.Typography.microBadge)
                            .foregroundStyle(SalkTheme.Colors.offlineGreen)
                    }
                }
            }
        }
    }

    // MARK: - Capability & Checksum Chips

    private var capabilityChips: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                chip(text: model.quantization.uppercased(), tint: SalkTheme.Colors.inkSecondary)

                if !model.parameterCount.isEmpty {
                    chip(text: model.parameterCount, tint: SalkTheme.Colors.inkSecondary)
                }

                if model.supportsCoreMLANE {
                    chip(text: "Core ML ANE", icon: "cpu", tint: SalkTheme.Colors.offlineGreen)
                }

                if model.supportsThinking {
                    chip(text: "Thinking", icon: "brain.head.profile", tint: SalkTheme.Colors.accent)
                }

                if case .installed(_, let verified, _) = downloadState, verified {
                    chip(
                        text: "SHA-256 Verified · \(model.shortChecksum)",
                        icon: "checkmark.seal.fill",
                        tint: SalkTheme.Colors.offlineGreen
                    )
                } else {
                    chip(
                        text: "SHA-256 \(model.shortChecksum)",
                        icon: "lock.shield",
                        tint: SalkTheme.Colors.inkTertiary
                    )
                }
            }
        }
    }

    private func chip(text: String, icon: String? = nil, tint: Color) -> some View {
        HStack(spacing: 4) {
            if let icon {
                Image(systemName: icon)
                    .font(.caption2)
            }
            Text(text)
                .font(SalkTheme.Typography.microBadge)
        }
        .foregroundStyle(tint)
        .padding(.horizontal, 8)
        .padding(.vertical, 4)
        .background(
            Capsule()
                .fill(tint.opacity(0.10))
        )
    }

    // MARK: - Download State & Actions

    @ViewBuilder
    private var stateSection: some View {
        switch downloadState {
        case .notInstalled:
            HStack {
                Button {
                    onDownload()
                } label: {
                    Label("Download (\(model.formattedSize))", systemImage: "arrow.down.circle.fill")
                        .font(SalkTheme.Typography.label.weight(.semibold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 4)
                }
                .salkProminentActionButtonStyle()
                .disabled(isOffline)
            }

        case .queued:
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    ProgressView().controlSize(.small)
                    Text("Preparing download…")
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    Spacer()
                    Button("Cancel", role: .destructive) {
                        onCancel()
                    }
                    .font(SalkTheme.Typography.caption.weight(.semibold))
                }
            }

        case .downloading:
            VStack(alignment: .leading, spacing: 8) {
                ProgressView(value: downloadState.fractionCompleted)
                    .tint(SalkTheme.Colors.accent)

                HStack {
                    Text(downloadState.formattedProgressSummary)
                        .font(SalkTheme.Typography.metricMono)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        .lineLimit(1)

                    Spacer()

                    Text("\(downloadState.percentCompleted)%")
                        .font(SalkTheme.Typography.metricMono.weight(.semibold))
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                }

                HStack(spacing: 10) {
                    Button {
                        onPause()
                    } label: {
                        Label("Pause", systemImage: "pause.fill")
                            .font(SalkTheme.Typography.caption.weight(.semibold))
                            .frame(maxWidth: .infinity)
                    }
                    .salkSecondaryActionButtonStyle()

                    Button(role: .destructive) {
                        onCancel()
                    } label: {
                        Label("Cancel", systemImage: "xmark")
                            .font(SalkTheme.Typography.caption.weight(.semibold))
                    }
                    .salkSecondaryActionButtonStyle()
                }
            }

        case .paused:
            VStack(alignment: .leading, spacing: 8) {
                ProgressView(value: downloadState.fractionCompleted)
                    .tint(SalkTheme.Colors.warning)

                Text(downloadState.formattedProgressSummary)
                    .font(SalkTheme.Typography.metricMono)
                    .foregroundStyle(SalkTheme.Colors.warning)

                HStack(spacing: 10) {
                    Button {
                        onResume()
                    } label: {
                        Label("Resume", systemImage: "play.fill")
                            .font(SalkTheme.Typography.caption.weight(.semibold))
                            .frame(maxWidth: .infinity)
                    }
                    .salkProminentActionButtonStyle()
                    .disabled(isOffline)

                    Button(role: .destructive) {
                        onCancel()
                    } label: {
                        Label("Discard", systemImage: "trash")
                            .font(SalkTheme.Typography.caption.weight(.semibold))
                    }
                    .salkSecondaryActionButtonStyle()
                }
            }

        case .verifying:
            VStack(alignment: .leading, spacing: 8) {
                ProgressView()
                    .progressViewStyle(.linear)
                    .tint(SalkTheme.Colors.offlineGreen)

                HStack(spacing: 6) {
                    Image(systemName: "checkmark.shield")
                        .foregroundStyle(SalkTheme.Colors.offlineGreen)
                    Text("Verifying SHA-256 integrity checksum…")
                        .font(SalkTheme.Typography.caption.weight(.medium))
                        .foregroundStyle(SalkTheme.Colors.offlineGreen)
                }
            }

        case .installed:
            HStack(spacing: 10) {
                if isSelected {
                    Label("Active \(model.category.shortName) Model", systemImage: "checkmark.circle.fill")
                        .font(SalkTheme.Typography.caption.weight(.semibold))
                        .foregroundStyle(SalkTheme.Colors.accent)
                } else {
                    Button {
                        onSelect()
                    } label: {
                        Text("Use as Active")
                            .font(SalkTheme.Typography.caption.weight(.semibold))
                    }
                    .salkProminentActionButtonStyle()
                }

                Spacer()

                Button(role: .destructive) {
                    showDeleteConfirmation = true
                } label: {
                    Label("Delete", systemImage: "trash")
                        .font(SalkTheme.Typography.caption.weight(.medium))
                }
                .salkSecondaryActionButtonStyle()
            }

        case .failed(let message, let resumableBytes, _):
            VStack(alignment: .leading, spacing: 8) {
                Text(message)
                    .font(SalkTheme.Typography.caption)
                    .foregroundStyle(SalkTheme.Colors.danger)

                HStack(spacing: 10) {
                    Button {
                        if resumableBytes > 0 {
                            onResume()
                        } else {
                            onDownload()
                        }
                    } label: {
                        Label(resumableBytes > 0 ? "Resume Download" : "Retry Download", systemImage: "arrow.clockwise")
                            .font(SalkTheme.Typography.caption.weight(.semibold))
                            .frame(maxWidth: .infinity)
                    }
                    .salkProminentActionButtonStyle()
                    .disabled(isOffline)

                    if resumableBytes > 0 {
                        Button(role: .destructive) {
                            onCancel()
                        } label: {
                            Text("Clear")
                                .font(SalkTheme.Typography.caption.weight(.semibold))
                        }
                        .salkSecondaryActionButtonStyle()
                    }
                }
            }
        }
    }
}
