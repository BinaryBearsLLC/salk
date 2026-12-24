import SalkCore
import SwiftUI

/// Model Manager sheet organizing curated Chat LLM, Parakeet STT, and Supertonic TTS models
/// with live storage breakdown, cache cleanup, and Airplane Mode awareness.
public struct ModelManagerView: View {
    @Bindable public var viewModel: ModelManagerViewModel

    @Environment(\.dismiss) private var dismiss

    public init(viewModel: ModelManagerViewModel) {
        self.viewModel = viewModel
    }

    public var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    if viewModel.isOffline {
                        offlineBanner
                    }

                    if let warning = viewModel.diskWarningMessage ?? viewModel.errorMessage {
                        alertBanner(message: warning)
                    }

                    storageOverviewCard

                    ForEach(ModelCategory.allCases) { category in
                        categorySection(category)
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 16)
            }
            .background(SalkTheme.Colors.canvas)
            .salkSoftScrollEdge()
            .navigationTitle("On-Device Models")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") {
                        dismiss()
                    }
                    .fontWeight(.semibold)
                }
            }
            .task {
                await viewModel.refresh()
            }
            .refreshable {
                await viewModel.refresh()
            }
        }
    }

    // MARK: - Banners

    private var offlineBanner: some View {
        HStack(spacing: 10) {
            Image(systemName: "airplane")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(SalkTheme.Colors.offlineGreen)
            VStack(alignment: .leading, spacing: 2) {
                Text("Offline / Airplane Mode")
                    .font(SalkTheme.Typography.label.weight(.semibold))
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                Text("Installed models run 100% locally. Reconnect to download additional models.")
                    .font(SalkTheme.Typography.caption)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
            }
            Spacer()
        }
        .padding(14)
        .background(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .fill(SalkTheme.Colors.offlineGreen.opacity(0.10))
        )
        .overlay(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .strokeBorder(SalkTheme.Colors.offlineGreen.opacity(0.25), lineWidth: 1)
        )
    }

    private func alertBanner(message: String) -> some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill")
                .foregroundStyle(SalkTheme.Colors.warning)
            Text(message)
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
            Spacer()
            Button {
                viewModel.dismissMessages()
            } label: {
                Image(systemName: "xmark")
                    .font(.caption2.weight(.bold))
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
            }
            .buttonStyle(.plain)
        }
        .padding(14)
        .salkContentCard(cornerRadius: 14)
    }

    // MARK: - Storage Breakdown

    private var storageOverviewCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Label("Local Storage", systemImage: "internaldrive")
                    .font(SalkTheme.Typography.sectionHeader)
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)

                Spacer()

                Button {
                    Task { await viewModel.clearCaches() }
                } label: {
                    HStack(spacing: 5) {
                        if viewModel.isClearingCaches {
                            ProgressView().controlSize(.mini)
                        } else {
                            Image(systemName: "sparkles")
                                .font(.caption2)
                        }
                        Text("Clear Cache")
                            .font(SalkTheme.Typography.microBadge)
                    }
                }
                .salkSecondaryActionButtonStyle()
                .disabled(viewModel.isClearingCaches)
            }

            HStack(spacing: 12) {
                storageMetric(
                    title: "Models",
                    value: ByteFormatting.formatBytes(viewModel.storageSummary.modelsBytes),
                    tint: SalkTheme.Colors.accent
                )
                storageMetric(
                    title: "KV Cache",
                    value: ByteFormatting.formatBytes(viewModel.storageSummary.kvCacheBytes),
                    tint: SalkTheme.Colors.voiceSpeaking
                )
                storageMetric(
                    title: "Free Disk",
                    value: viewModel.storageSummary.freeDiskBytes > 0
                        ? ByteFormatting.formatBytes(viewModel.storageSummary.freeDiskBytes)
                        : "—",
                    tint: SalkTheme.Colors.offlineGreen
                )
            }
        }
        .padding(16)
        .salkContentCard(cornerRadius: SalkTheme.Layout.cardRadius)
    }

    private func storageMetric(title: String, value: String, tint: Color) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(title)
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
            Text(value)
                .font(SalkTheme.Typography.metricMono.weight(.semibold))
                .foregroundStyle(tint)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(10)
        .background(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(SalkTheme.Colors.surfaceSecondary.opacity(0.6))
        )
    }

    // MARK: - Curated Model Category Section

    private func categorySection(_ category: ModelCategory) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 8) {
                Image(systemName: category.systemImage)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(SalkTheme.Colors.accent)
                Text(category.displayName)
                    .font(SalkTheme.Typography.sectionHeader)
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
            }
            .padding(.horizontal, 2)

            ForEach(ModelCatalog.models(in: category)) { model in
                ModelCardView(
                    model: model,
                    downloadState: viewModel.state(for: model),
                    isSelected: viewModel.isSelected(model),
                    isLoadedInMemory: viewModel.isLoadedInMemory(model),
                    diskAssessment: viewModel.storageSummary.freeDiskBytes > 0
                        ? viewModel.diskAssessment(for: model)
                        : nil,
                    isOffline: viewModel.isOffline,
                    onDownload: {
                        Task { await viewModel.startDownload(model) }
                    },
                    onPause: {
                        Task { await viewModel.pauseDownload(model) }
                    },
                    onResume: {
                        Task { await viewModel.resumeDownload(model) }
                    },
                    onCancel: {
                        Task { await viewModel.cancelDownload(model, clearPartialData: true) }
                    },
                    onDelete: {
                        Task { await viewModel.deleteModel(model) }
                    },
                    onSelect: {
                        Task { await viewModel.selectModel(model) }
                    }
                )
            }
        }
    }
}
