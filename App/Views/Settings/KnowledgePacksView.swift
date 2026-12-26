import SalkCore
import SwiftUI
import UniformTypeIdentifiers

/// Manage strictly offline Knowledge Packs (PDF, Markdown, TXT, and portable `.salkpack` bundles).
struct KnowledgePacksView: View {
    @Bindable var appViewModel: AppViewModel

    @State private var isImporterPresented = false
    @State private var inspectedPack: KnowledgePack?
    @State private var inspectedChunks: [KnowledgeChunk] = []
    @State private var isLoadingChunks = false
    @State private var packToDelete: KnowledgePack?
    @State private var shareFileURL: URL?
    @State private var shareError: String?
    @State private var isExportingPackID: String?

    private var activeCount: Int {
        appViewModel.knowledgePacks.filter(\.isEnabled).count
    }

    private var totalPassages: Int {
        appViewModel.knowledgePacks.reduce(0) { $0 + $1.chunkCount }
    }

    private var totalBytes: Int64 {
        appViewModel.knowledgePacks.reduce(Int64(0)) { $0 + Int64($1.totalChars) }
    }

    private var allowedTypes: [UTType] {
        var types: [UTType] = [.pdf, .plainText, .json]
        if let md = UTType(filenameExtension: "md") {
            types.append(md)
        }
        if let salkpack = UTType("com.binarybears.salk.salkpack") ?? UTType(filenameExtension: "salkpack") {
            types.append(salkpack)
        }
        types.append(.data)
        return types
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                summaryHeader

                Button {
                    SalkHaptics.tap()
                    isImporterPresented = true
                } label: {
                    HStack(spacing: 8) {
                        Image(systemName: "plus.circle.fill")
                        Text("Add manual (.pdf, .md, .txt, .salkpack)")
                    }
                }
                .buttonStyle(SalkFilledButtonStyle())
                .disabled(appViewModel.isImportingKnowledgePack)

                if appViewModel.isImportingKnowledgePack {
                    HStack(spacing: 12) {
                        ProgressView()
                            .tint(SalkTheme.Colors.accent)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Digesting manual locally…")
                                .font(.system(.callout, weight: .semibold))
                                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                            Text("Indexing sections on this iPhone for offline search.")
                                .font(SalkTheme.Typography.caption)
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        }
                    }
                    .padding(16)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .salkContentCard()
                }

                if let error = appViewModel.knowledgeImportError ?? shareError {
                    SalkNoticeCard(title: "Couldn't complete that", message: error) {
                        Button("Dismiss") {
                            shareError = nil
                            Task { await appViewModel.refreshKnowledgePacks() }
                        }
                        .buttonStyle(SalkInlineButtonStyle(weight: .semibold))
                    }
                }

                if appViewModel.knowledgePacks.isEmpty {
                    emptyState
                } else {
                    VStack(spacing: 12) {
                        ForEach(appViewModel.knowledgePacks) { pack in
                            packCard(pack)
                        }
                    }
                }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 16)
            .frame(maxWidth: SalkTheme.Layout.messageMaxWidth)
            .frame(maxWidth: .infinity)
        }
        .background(SalkTheme.Colors.canvas)
        .navigationTitle("My manuals & guides")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            await appViewModel.refreshKnowledgePacks()
        }
        .fileImporter(
            isPresented: $isImporterPresented,
            allowedContentTypes: allowedTypes,
            allowsMultipleSelection: false
        ) { result in
            switch result {
            case .success(let urls):
                guard let url = urls.first else { return }
                Task {
                    let accessed = url.startAccessingSecurityScopedResource()
                    defer {
                        if accessed { url.stopAccessingSecurityScopedResource() }
                    }
                    await appViewModel.importKnowledgePack(from: url)
                    if appViewModel.knowledgeImportError == nil {
                        SalkHaptics.confirm()
                    }
                }
            case .failure(let error):
                shareError = error.localizedDescription
            }
        }
        .sheet(item: $inspectedPack) { pack in
            KnowledgePackSectionsSheet(
                pack: pack,
                chunks: inspectedChunks,
                isLoading: isLoadingChunks
            )
        }
        .sheet(
            isPresented: Binding(get: { shareFileURL != nil }, set: { if !$0 { shareFileURL = nil } })
        ) {
            if let shareFileURL {
                SalkShareSheet(items: [shareFileURL])
            }
        }
        .alert(
            "Delete \"\(packToDelete?.title ?? "")\"?",
            isPresented: Binding(get: { packToDelete != nil }, set: { if !$0 { packToDelete = nil } }),
            presenting: packToDelete
        ) { pack in
            Button("Cancel", role: .cancel) {}
            Button("Delete", role: .destructive) {
                SalkHaptics.warning()
                Task { await appViewModel.deleteKnowledgePack(packId: pack.id) }
            }
        } message: { _ in
            Text("This removes the indexed sections from Salk. Your original file stays wherever you saved it.")
        }
    }

    private var summaryHeader: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(
                appViewModel.knowledgePacks.isEmpty
                    ? "0 active · On this iPhone"
                    : "\(activeCount) active · \(totalPassages) passages · \(ByteFormatting.formatBytes(totalBytes)) · On this iPhone"
            )
            .font(SalkTheme.Typography.caption)
            .foregroundStyle(SalkTheme.Colors.inkSecondary)

            Text("Import field guides, PDFs, notes, or .salkpack bundles. Salk searches them offline — even in Airplane Mode.")
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkTertiary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private var emptyState: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 12) {
                SalkIconBadge(systemName: "book.closed.fill", tint: SalkTheme.Colors.accent)
                Text("Offline reference library")
                    .font(SalkTheme.Typography.sectionHeader)
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
            }
            Text("Add a first-aid manual, trail guide, recipe book, or study notes. Whenever you ask a related question, Salk looks up the exact passages locally and cites them.")
                .font(SalkTheme.Typography.label)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                .fixedSize(horizontal: false, vertical: true)
            Text("100% private · Zero cloud · Share any pack with friends as a portable .salkpack file.")
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkTertiary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(18)
        .frame(maxWidth: .infinity, alignment: .leading)
        .salkContentCard()
    }

    private func packCard(_ pack: KnowledgePack) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .top, spacing: 12) {
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 8) {
                        Text(pack.title)
                            .font(.system(.body, weight: .semibold))
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                            .lineLimit(2)
                        sourceBadge(pack.sourceType)
                    }
                    Text("\(pack.chunkCount) \(pack.chunkCount == 1 ? "section" : "sections") · \(ByteFormatting.formatBytes(Int64(pack.totalChars)))")
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                }
                Spacer(minLength: 8)
                Toggle(
                    "Enable \(pack.title)",
                    isOn: Binding(
                        get: { pack.isEnabled },
                        set: { enabled in
                            SalkHaptics.select()
                            Task { await appViewModel.toggleKnowledgePack(packId: pack.id, enabled: enabled) }
                        }
                    )
                )
                .labelsHidden()
                .tint(SalkTheme.Colors.accent)
            }

            SalkHairline()

            HStack(spacing: 14) {
                Button {
                    SalkHaptics.tap()
                    inspectedPack = pack
                    inspectedChunks = []
                    isLoadingChunks = true
                    Task {
                        inspectedChunks = await appViewModel.chunksForKnowledgePack(packId: pack.id)
                        isLoadingChunks = false
                    }
                } label: {
                    Label("Inspect sections", systemImage: "doc.text.magnifyingglass")
                        .font(SalkTheme.Typography.caption.weight(.medium))
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                }
                .buttonStyle(.plain)

                Spacer(minLength: 0)

                Button {
                    SalkHaptics.tap()
                    exportPack(pack)
                } label: {
                    if isExportingPackID == pack.id {
                        ProgressView().controlSize(.small)
                    } else {
                        Image(systemName: "square.and.arrow.up")
                            .font(.system(size: 16, weight: .medium))
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    }
                }
                .frame(width: 36, height: 36)
                .contentShape(Circle())
                .buttonStyle(.plain)
                .disabled(isExportingPackID != nil)
                .accessibilityLabel("Share \(pack.title) as .salkpack")

                Button {
                    SalkHaptics.tap()
                    packToDelete = pack
                } label: {
                    Image(systemName: "trash")
                        .font(.system(size: 15, weight: .medium))
                        .foregroundStyle(SalkTheme.Colors.danger)
                }
                .frame(width: 36, height: 36)
                .contentShape(Circle())
                .buttonStyle(.plain)
                .accessibilityLabel("Delete \(pack.title)")
            }
        }
        .padding(16)
        .salkContentCard()
    }

    private func sourceBadge(_ rawType: String) -> some View {
        let label: String
        switch rawType.lowercased() {
        case "pdf": label = "PDF"
        case "md", "markdown": label = "MD"
        case "salkpack": label = "PACK"
        default: label = "TXT"
        }
        return Text(label)
            .font(SalkTheme.Typography.microBadge)
            .foregroundStyle(SalkTheme.Colors.inkSecondary)
            .padding(.horizontal, 7)
            .padding(.vertical, 2)
            .background(Capsule().fill(SalkTheme.Colors.surfaceSecondary))
            .fixedSize()
    }

    private func exportPack(_ pack: KnowledgePack) {
        isExportingPackID = pack.id
        shareError = nil
        Task {
            defer { isExportingPackID = nil }
            do {
                let url = try await appViewModel.exportKnowledgePackShareURL(packId: pack.id)
                SalkHaptics.confirm()
                shareFileURL = url
            } catch {
                shareError = error.localizedDescription
            }
        }
    }
}

private struct KnowledgePackSectionsSheet: View {
    let pack: KnowledgePack
    let chunks: [KnowledgeChunk]
    let isLoading: Bool

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    Text("\(pack.chunkCount) indexed sections · Read-only preview")
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)

                    if isLoading {
                        HStack(spacing: 10) {
                            ProgressView()
                            Text("Loading sections…")
                                .font(SalkTheme.Typography.label)
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        }
                        .padding(.vertical, 20)
                    } else {
                        ForEach(chunks) { chunk in
                            VStack(alignment: .leading, spacing: 6) {
                                HStack(alignment: .firstTextBaseline, spacing: 8) {
                                    Text(chunk.sectionTitle.isEmpty ? "Section \(chunk.orderIndex + 1)" : chunk.sectionTitle)
                                        .font(.system(.callout, weight: .semibold))
                                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                                    Spacer(minLength: 4)
                                    if let page = chunk.pageNumber {
                                        Text("p. \(page)")
                                            .font(SalkTheme.Typography.microBadge)
                                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                                            .padding(.horizontal, 7)
                                            .padding(.vertical, 2)
                                            .background(Capsule().fill(SalkTheme.Colors.surfaceSecondary))
                                    }
                                }
                                Text(String(chunk.content.prefix(320)) + (chunk.content.count > 320 ? "…" : ""))
                                    .font(SalkTheme.Typography.caption)
                                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            .padding(14)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .salkContentCard()
                        }
                    }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 14)
            }
            .background(SalkTheme.Colors.canvas)
            .navigationTitle(pack.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
        .presentationDragIndicator(.visible)
        .presentationCornerRadius(SalkTheme.Layout.sheetRadius)
        .presentationBackground(SalkTheme.Colors.sheet)
    }
}
