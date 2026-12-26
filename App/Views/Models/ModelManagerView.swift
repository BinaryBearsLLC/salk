import SalkCore
import SwiftUI

/// What Salk has downloaded: use, delete, download again.
struct ModelManagerView: View {
    @Bindable var viewModel: ModelManagerViewModel
    var onSelectCustomModel: (@MainActor (ModelDescriptor) -> Void)? = nil
    var onDeleteCustomModel: (@MainActor (String) async -> Void)? = nil

    @State private var modelToDelete: ModelDescriptor?
    @State private var modelForMobileData: ModelDescriptor?
    @State private var isDeletingAll = false

    private var installedBytes: Int64 {
        viewModel.installedModels.reduce(0) { $0 + $1.downloadSize }
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 30) {
                VStack(alignment: .leading, spacing: 12) {
                    Text(storageText)
                        .font(SalkTheme.Typography.messageBody)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                    if viewModel.isOffline {
                        Text("You're offline. What's already here works. Connect to download more.")
                            .font(SalkTheme.Typography.label)
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    } else if viewModel.isWaitingForWiFi {
                        Text("Waiting for Wi-Fi to carry on with the download.")
                            .font(SalkTheme.Typography.label)
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    }
                    if let problem = viewModel.diskWarningMessage ?? viewModel.errorMessage {
                        Text(problem)
                            .font(SalkTheme.Typography.label)
                            .foregroundStyle(SalkTheme.Colors.danger)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }

                ForEach(ModelCategory.allCases) { category in
                    section(for: category)
                }

                if !viewModel.installedModels.isEmpty {
                    VStack(alignment: .leading, spacing: 0) {
                        Button("Delete all models") { isDeletingAll = true }
                            .buttonStyle(SalkInlineButtonStyle(weight: .semibold))
                            .foregroundStyle(SalkTheme.Colors.danger)
                        Text("Your chats stay on this iPhone, and you can download everything again.")
                            .font(SalkTheme.Typography.caption)
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 16)
            .frame(maxWidth: SalkTheme.Layout.messageMaxWidth)
            .frame(maxWidth: .infinity)
        }
        .background(SalkTheme.Colors.canvas)
        .navigationTitle("Models")
        .navigationBarTitleDisplayMode(.inline)
        .task { await viewModel.refresh() }
        .alert(
            "Delete \(modelToDelete?.friendlyName ?? "")?",
            isPresented: isPresented($modelToDelete),
            presenting: modelToDelete
        ) { model in
            Button("Cancel", role: .cancel) {}
            Button("Delete", role: .destructive) {
                Task {
                    if model.isCustom, let onDeleteCustomModel {
                        await onDeleteCustomModel(model.id)
                    } else {
                        await viewModel.deleteModel(model)
                    }
                }
            }
        } message: { model in
            Text(deletionMessage(for: model))
        }
        .alert(
            "Delete all models?",
            isPresented: $isDeletingAll
        ) {
            Button("Cancel", role: .cancel) {}
            Button("Delete all", role: .destructive) { Task { await viewModel.deleteAllModels() } }
        } message: {
            Text("This frees \(ByteFormatting.formatShort(installedBytes)). Your chats stay, but Salk can't answer until you download a model again.")
        }
        .alert(
            "Use mobile data?",
            isPresented: isPresented($modelForMobileData),
            presenting: modelForMobileData
        ) { model in
            Button("Cancel", role: .cancel) {}
            Button("Wait for Wi-Fi") { Task { await viewModel.requestDownloads([model]) } }
            Button("Use mobile data") { Task { await viewModel.requestDownloads([model], allowMobileData: true) } }
        } message: { model in
            Text("\(model.friendlyName) is a \(model.shortSize) download.")
        }
    }

    private var storageText: String {
        let free = viewModel.storageSummary.freeDiskBytes
        let freeText = free > 0 ? " \(ByteFormatting.formatShort(free)) free." : ""
        guard installedBytes > 0 else { return "Nothing downloaded yet.\(freeText)" }
        return "Salk uses \(ByteFormatting.formatShort(installedBytes)) of this iPhone.\(freeText)"
    }

    private func deletionMessage(for model: ModelDescriptor) -> String {
        let others = viewModel.installedModels.filter { $0.category == model.category && $0.id != model.id }
        let consequence: String
        if let next = others.first {
            consequence = viewModel.isSelected(model) ? "Salk switches to \(next.friendlyName)." : ""
        } else {
            switch model.category {
            case .chat: consequence = "Salk can't answer until you download a model again. Your chats stay."
            case .stt: consequence = "You won't be able to talk or dictate until you download it again."
            case .tts: consequence = "Salk won't be able to speak until you download it again."
            }
        }
        return "This frees \(model.shortSize). \(consequence)".trimmingCharacters(in: .whitespaces)
    }

    private func isPresented(_ model: Binding<ModelDescriptor?>) -> Binding<Bool> {
        Binding(get: { model.wrappedValue != nil }, set: { if !$0 { model.wrappedValue = nil } })
    }

    // MARK: - Sections

    private func section(for category: ModelCategory) -> some View {
        let models = category == .chat ? viewModel.availableChatModels : ModelCatalog.models(in: category)
        return VStack(alignment: .leading, spacing: 4) {
            Text(category.displayName)
                .salkTitle(20)
                .padding(.bottom, 8)
            ForEach(models) { model in
                ModelRow(
                    model: model,
                    state: viewModel.state(for: model),
                    progress: viewModel.progress(of: [model]),
                    isInUse: viewModel.isSelected(model) && viewModel.isInstalled(model),
                    hasRoom: viewModel.hasRoom(for: [model]),
                    isOffline: viewModel.isOffline,
                    onDownload: { download(model) },
                    onPause: { Task { await viewModel.pauseDownload(model) } },
                    onCancel: { Task { await viewModel.cancelDownload(model) } },
                    onUse: {
                        SalkHaptics.select()
                        if model.isCustom, let onSelectCustomModel {
                            onSelectCustomModel(model)
                        } else {
                            Task { await viewModel.selectModel(model) }
                        }
                    },
                    onDelete: { modelToDelete = model }
                )
            }
        }
    }

    private func download(_ model: ModelDescriptor) {
        if viewModel.isOnMobileData && !viewModel.allowsMobileData {
            modelForMobileData = model
        } else {
            Task { await viewModel.requestDownloads([model]) }
        }
    }
}

/// One model, with the actions that make sense in its current state.
private struct ModelRow: View {
    let model: ModelDescriptor
    let state: DownloadState
    let progress: DownloadPackProgress
    let isInUse: Bool
    let hasRoom: Bool
    let isOffline: Bool
    let onDownload: @MainActor () -> Void
    let onPause: @MainActor () -> Void
    let onCancel: @MainActor () -> Void
    let onUse: @MainActor () -> Void
    let onDelete: @MainActor () -> Void

    private var isHalfDownloaded: Bool { !state.isActive && !state.isInstalled && state.bytesDownloaded > 0 }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text(model.friendlyName)
                    .font(.system(.body, weight: .semibold))
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                if model.isCustom {
                    ExperimentalTagBadge()
                }
                Spacer(minLength: 0)
                Text(model.shortSize)
                    .font(SalkTheme.Typography.messageBody)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
            }
            Text(model.summary)
                .font(SalkTheme.Typography.label)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                .fixedSize(horizontal: false, vertical: true)
            Text(model.displayName)
                .font(SalkTheme.Typography.metricMono)
                .foregroundStyle(SalkTheme.Colors.inkTertiary)

            if state.isActive || isHalfDownloaded {
                VStack(alignment: .leading, spacing: 6) {
                    DownloadProgressBar(fraction: progress.fraction, isPaused: !state.isActive)
                    Text(progressText)
                        .font(SalkTheme.Typography.caption)
                        .monospacedDigit()
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                }
                .padding(.top, 10)
            }

            HStack(spacing: 22) { actions }
                .buttonStyle(SalkInlineButtonStyle())
        }
        .padding(.top, 14)
        .padding(.bottom, 4)
        .overlay(alignment: .top) { SalkHairline() }
    }

    private var progressText: String {
        let percent = "\(min(99, Int(progress.fraction * 100)))%"
        if !state.isActive { return "\(percent). Paused, nothing is lost." }
        return "\(percent). \(DownloadText.remaining(progress))"
    }

    @ViewBuilder
    private var actions: some View {
        if state.isInstalled {
            if isInUse {
                HStack(spacing: 9) {
                    Circle().fill(SalkTheme.Colors.accent).frame(width: 9, height: 9)
                    Text("In use")
                }
                .font(SalkTheme.Typography.label)
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                .frame(minHeight: SalkTheme.Layout.touchTarget)
            } else {
                Button("Use this one", action: onUse)
                    .buttonStyle(SalkInlineButtonStyle(weight: .semibold))
            }
            Spacer(minLength: 0)
            Button("Delete", action: onDelete)
                .accessibilityLabel("Delete \(model.friendlyName)")
        } else if state.isActive {
            if state.canPause { Button("Pause", action: onPause) }
            if state.canCancel { Button("Cancel", action: onCancel) }
        } else if isHalfDownloaded {
            Button("Resume", action: onDownload)
                .buttonStyle(SalkInlineButtonStyle(weight: .semibold))
                .disabled(isOffline)
            Button("Cancel", action: onCancel)
        } else if hasRoom {
            Button("Download", action: onDownload)
                .buttonStyle(SalkInlineButtonStyle(weight: .semibold))
                .disabled(isOffline)
                .opacity(isOffline ? 0.4 : 1)
                .accessibilityLabel("Download \(model.friendlyName)")
        } else {
            Text("Not enough room on this iPhone")
                .font(SalkTheme.Typography.label)
                .foregroundStyle(SalkTheme.Colors.danger)
                .frame(minHeight: SalkTheme.Layout.touchTarget)
        }
    }
}
