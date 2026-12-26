import SalkCore
import SwiftUI
import UniformTypeIdentifiers

/// Experimental third-party GGUF model manager (URL pre-check + local `.gguf` import + installed list).
struct CustomModelSheetView: View {
    @Bindable var appViewModel: AppViewModel

    @Environment(\.dismiss) private var dismiss

    private enum ImportSource: String, CaseIterable, Identifiable {
        case url = "From link (URL)"
        case localFile = "Local file (.gguf)"
        var id: String { rawValue }
    }

    @State private var source: ImportSource = .url
    @State private var rawURL: String = ""
    @State private var customDisplayName: String = ""
    @State private var selectedLocalFileURL: URL?
    @State private var isFileImporterPresented = false
    @State private var modelToDelete: ModelDescriptor?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    introBanner

                    Picker("Source", selection: $source) {
                        ForEach(ImportSource.allCases) { option in
                            Text(option.rawValue).tag(option)
                        }
                    }
                    .pickerStyle(.segmented)
                    .disabled(appViewModel.isDownloadingCustomModel || appViewModel.isCheckingCustomModel)
                    .onChange(of: source) {
                        appViewModel.clearCustomModelPrecheck()
                        selectedLocalFileURL = nil
                    }

                    if source == .url {
                        urlSection
                    } else {
                        localFileSection
                    }

                    if let precheck = appViewModel.customModelPrecheck {
                        precheckCard(precheck)
                    }

                    if appViewModel.isDownloadingCustomModel {
                        downloadProgressCard
                    }

                    if let error = appViewModel.customModelError {
                        SalkNoticeCard(title: "Couldn't add custom model", message: error) {
                            Button("Dismiss") {
                                appViewModel.clearCustomModelPrecheck()
                            }
                            .buttonStyle(SalkInlineButtonStyle(weight: .semibold))
                        }
                    }

                    if !appViewModel.customChatModels.isEmpty {
                        installedCustomModelsSection
                    }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 16)
                .frame(maxWidth: SalkTheme.Layout.messageMaxWidth)
                .frame(maxWidth: .infinity)
            }
            .background(SalkTheme.Colors.canvas)
            .navigationTitle("Custom model")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
            .task {
                await appViewModel.refreshCustomModels()
            }
            .fileImporter(
                isPresented: $isFileImporterPresented,
                allowedContentTypes: [.data, .item],
                allowsMultipleSelection: false
            ) { result in
                if case .success(let urls) = result, let url = urls.first {
                    selectedLocalFileURL = url
                    Task {
                        let accessed = url.startAccessingSecurityScopedResource()
                        defer {
                            if accessed { url.stopAccessingSecurityScopedResource() }
                        }
                        await appViewModel.precheckCustomModelFile(url: url)
                        if let suggested = appViewModel.customModelPrecheck?.suggestedName {
                            customDisplayName = suggested
                        }
                    }
                }
            }
            .alert(
                "Remove \(modelToDelete?.friendlyName ?? "")?",
                isPresented: Binding(get: { modelToDelete != nil }, set: { if !$0 { modelToDelete = nil } }),
                presenting: modelToDelete
            ) { model in
                Button("Cancel", role: .cancel) {}
                Button("Remove", role: .destructive) {
                    SalkHaptics.warning()
                    Task { await appViewModel.deleteCustomModel(id: model.id) }
                }
            } message: { model in
                Text("This deletes \(model.shortSize) from this iPhone. Built-in Salk models are unaffected.")
            }
        }
        .presentationDragIndicator(.visible)
        .presentationCornerRadius(SalkTheme.Layout.sheetRadius)
        .presentationBackground(SalkTheme.Colors.sheet)
    }

    private var introBanner: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 8) {
                ExperimentalTagBadge()
                Text("Third-party GGUF")
                    .font(SalkTheme.Typography.caption.weight(.semibold))
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
            }
            Text("Salk checks the GGUF header, file size, storage, and RAM fit before downloading or importing.")
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .salkContentCard()
    }

    private var urlSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Direct HTTPS link (.gguf)")
                .font(SalkTheme.Typography.caption.weight(.semibold))
                .foregroundStyle(SalkTheme.Colors.inkSecondary)

            TextField(
                "https://huggingface.co/.../model.gguf",
                text: $rawURL,
                prompt: Text("https://huggingface.co/.../model.gguf").foregroundStyle(SalkTheme.Colors.inkTertiary)
            )
            .font(SalkTheme.Typography.metricMono)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .keyboardType(.URL)
            .padding(.horizontal, 14)
            .frame(minHeight: 48)
            .background(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(SalkTheme.Colors.surface)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .strokeBorder(SalkTheme.Colors.hairline, lineWidth: 1)
            )
            .disabled(appViewModel.isDownloadingCustomModel || appViewModel.isCheckingCustomModel)

            Button {
                SalkHaptics.tap()
                Task {
                    await appViewModel.precheckCustomModelURL(rawURL)
                    if let suggested = appViewModel.customModelPrecheck?.suggestedName {
                        customDisplayName = suggested
                    }
                }
            } label: {
                if appViewModel.isCheckingCustomModel {
                    HStack(spacing: 8) {
                        ProgressView().tint(SalkTheme.Colors.onInk)
                        Text("Checking compatibility…")
                    }
                } else {
                    Text("Check compatibility")
                }
            }
            .buttonStyle(SalkFilledButtonStyle(.neutral, height: 50))
            .disabled(
                rawURL.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                    || appViewModel.isCheckingCustomModel
                    || appViewModel.isDownloadingCustomModel
            )
        }
    }

    private var localFileSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Button {
                SalkHaptics.tap()
                isFileImporterPresented = true
            } label: {
                HStack(spacing: 8) {
                    Image(systemName: "folder.badge.plus")
                    Text(selectedLocalFileURL?.lastPathComponent ?? "Choose .gguf file from Files")
                        .lineLimit(1)
                }
            }
            .buttonStyle(SalkFilledButtonStyle(.neutral, height: 50))
            .disabled(appViewModel.isCheckingCustomModel || appViewModel.isDownloadingCustomModel)

            if appViewModel.isCheckingCustomModel {
                HStack(spacing: 8) {
                    ProgressView().controlSize(.small)
                    Text("Inspecting GGUF header & memory fit…")
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                }
            }
        }
    }

    private func precheckCard(_ precheck: CustomModelPrecheckResult) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 8) {
                compatibilityBadge(precheck.compatibility)
                Spacer()
                Text(precheck.quantization)
                    .font(SalkTheme.Typography.metricMono)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
            }

            if precheck.canProceed {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Display name")
                        .font(SalkTheme.Typography.microBadge)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    TextField("Model name", text: $customDisplayName)
                        .font(SalkTheme.Typography.label)
                        .padding(.horizontal, 12)
                        .frame(minHeight: 42)
                        .background(
                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                .fill(SalkTheme.Colors.bubble)
                        )
                }
            }

            VStack(spacing: 6) {
                checkRow(
                    title: "GGUF header",
                    value: precheck.hasGgufHeader ? "Valid" : "Missing",
                    ok: precheck.hasGgufHeader
                )
                checkRow(
                    title: "File size",
                    value: precheck.fileSizeBytes > 0 ? ByteFormatting.formatShort(precheck.fileSizeBytes) : "Unknown",
                    ok: precheck.fileSizeBytes > 0
                )
                checkRow(
                    title: "Free storage",
                    value: precheck.freeDiskOk ? "Enough space" : "Not enough space",
                    ok: precheck.freeDiskOk
                )
                checkRow(
                    title: "Memory fit",
                    value: precheck.ramSummary,
                    ok: precheck.compatibility != .incompatible
                )
            }

            if !precheck.warnings.isEmpty {
                VStack(alignment: .leading, spacing: 4) {
                    ForEach(precheck.warnings, id: \.self) { warning in
                        Text("• \(warning)")
                            .font(SalkTheme.Typography.caption)
                            .foregroundStyle(SalkTheme.Colors.loadingYellow)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }

            if !precheck.blockingReasons.isEmpty {
                VStack(alignment: .leading, spacing: 4) {
                    ForEach(precheck.blockingReasons, id: \.self) { reason in
                        Text("• \(reason)")
                            .font(SalkTheme.Typography.caption)
                            .foregroundStyle(SalkTheme.Colors.danger)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }

            Button {
                SalkHaptics.tap()
                let name = customDisplayName.trimmingCharacters(in: .whitespacesAndNewlines)
                let chosenName = name.isEmpty ? nil : name
                Task {
                    let ok: Bool
                    if source == .url {
                        ok = await appViewModel.downloadCustomModel(customDisplayName: chosenName)
                    } else if let localURL = selectedLocalFileURL {
                        let accessed = localURL.startAccessingSecurityScopedResource()
                        defer {
                            if accessed { localURL.stopAccessingSecurityScopedResource() }
                        }
                        ok = await appViewModel.importCustomModelFile(url: localURL, customDisplayName: chosenName)
                    } else {
                        ok = false
                    }
                    if ok {
                        SalkHaptics.confirm()
                        rawURL = ""
                        selectedLocalFileURL = nil
                    }
                }
            } label: {
                Text(source == .url ? "Download & add model" : "Import & add model")
            }
            .buttonStyle(SalkFilledButtonStyle())
            .disabled(!precheck.canProceed || appViewModel.isDownloadingCustomModel)
        }
        .padding(16)
        .salkContentCard()
    }

    private var downloadProgressCard: some View {
        let pct = Int((appViewModel.customModelDownloadProgress * 100).rounded())
        return VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text(source == .url ? "Downloading custom model…" : "Importing custom model…")
                    .font(.system(.callout, weight: .semibold))
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                Spacer()
                Text("\(pct)%")
                    .font(SalkTheme.Typography.metricMono)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
            }
            DownloadProgressBar(fraction: appViewModel.customModelDownloadProgress)
            if appViewModel.customModelDownloadTotalBytes > 0 {
                Text(
                    "\(ByteFormatting.formatShort(appViewModel.customModelDownloadBytes)) of \(ByteFormatting.formatShort(appViewModel.customModelDownloadTotalBytes))"
                )
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
            }
            Button("Cancel") {
                SalkHaptics.warning()
                appViewModel.cancelCustomModelDownload()
            }
            .buttonStyle(SalkInlineButtonStyle(weight: .semibold))
            .foregroundStyle(SalkTheme.Colors.danger)
        }
        .padding(16)
        .salkContentCard()
    }

    private var installedCustomModelsSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Your custom models")
                .salkTitle(20)
                .padding(.top, 4)

            ForEach(appViewModel.customChatModels) { model in
                let isSelected = appViewModel.preferences.selectedChatModelID == model.id
                VStack(alignment: .leading, spacing: 8) {
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text(model.friendlyName)
                            .font(.system(.body, weight: .semibold))
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                        ExperimentalTagBadge()
                        Spacer(minLength: 4)
                        Text(model.shortSize)
                            .font(SalkTheme.Typography.caption)
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    }
                    Text("\(model.quantization) · \(model.parameterCount)")
                        .font(SalkTheme.Typography.metricMono)
                        .foregroundStyle(SalkTheme.Colors.inkTertiary)

                    HStack(spacing: 18) {
                        if isSelected {
                            HStack(spacing: 8) {
                                Circle().fill(SalkTheme.Colors.accent).frame(width: 9, height: 9)
                                Text("In use")
                            }
                            .font(SalkTheme.Typography.label)
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                        } else {
                            Button("Use") {
                                SalkHaptics.select()
                                appViewModel.selectCustomModel(model)
                            }
                            .buttonStyle(SalkInlineButtonStyle(weight: .semibold))
                        }
                        Spacer()
                        Button("Delete") {
                            SalkHaptics.tap()
                            modelToDelete = model
                        }
                        .buttonStyle(SalkInlineButtonStyle())
                        .foregroundStyle(SalkTheme.Colors.danger)
                    }
                }
                .padding(14)
                .salkContentCard()
            }
        }
    }

    private func compatibilityBadge(_ compatibility: CustomModelCompatibility) -> some View {
        let color: Color
        switch compatibility {
        case .compatible: color = SalkTheme.Colors.success
        case .tightWarning: color = SalkTheme.Colors.loadingYellow
        case .incompatible: color = SalkTheme.Colors.danger
        }
        return Text(compatibility.displayLabel)
            .font(SalkTheme.Typography.microBadge)
            .foregroundStyle(color)
            .padding(.horizontal, 10)
            .padding(.vertical, 4)
            .background(Capsule().fill(color.opacity(0.16)))
    }

    private func checkRow(title: String, value: String, ok: Bool) -> some View {
        HStack(alignment: .top, spacing: 8) {
            Image(systemName: ok ? "checkmark.circle.fill" : "xmark.circle.fill")
                .font(.system(size: 14))
                .foregroundStyle(ok ? SalkTheme.Colors.success : SalkTheme.Colors.danger)
                .padding(.top, 2)
            Text(title)
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
            Spacer(minLength: 8)
            Text(value)
                .font(SalkTheme.Typography.caption.weight(.medium))
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                .multilineTextAlignment(.trailing)
        }
    }
}
