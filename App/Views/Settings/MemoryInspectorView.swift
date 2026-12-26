import SalkCore
import SwiftUI

/// Read & delete-only inspector for strictly local personal facts remembered across chats.
struct MemoryInspectorView: View {
    @Bindable var appViewModel: AppViewModel

    @State private var sectionToDelete: String?
    @State private var isClearingAll = false

    private var totalFacts: Int {
        appViewModel.memorySections.reduce(0) { $0 + $1.items.count }
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                summaryHeader

                if appViewModel.memorySections.isEmpty {
                    emptyState
                } else {
                    ForEach(appViewModel.memorySections) { section in
                        sectionCard(section)
                    }

                    Button {
                        SalkHaptics.warning()
                        isClearingAll = true
                    } label: {
                        Text("Clear all memory")
                            .font(.system(.callout, weight: .semibold))
                            .foregroundStyle(SalkTheme.Colors.danger)
                            .frame(maxWidth: .infinity, minHeight: 48)
                    }
                    .buttonStyle(.plain)
                    .padding(.top, 6)
                }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 16)
            .frame(maxWidth: SalkTheme.Layout.messageMaxWidth)
            .frame(maxWidth: .infinity)
        }
        .background(SalkTheme.Colors.canvas)
        .navigationTitle("What Salk remembers")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            appViewModel.refreshMemory()
        }
        .alert(
            "Delete \"\(sectionToDelete ?? "")\"?",
            isPresented: Binding(get: { sectionToDelete != nil }, set: { if !$0 { sectionToDelete = nil } }),
            presenting: sectionToDelete
        ) { title in
            Button("Cancel", role: .cancel) {}
            Button("Delete section", role: .destructive) {
                SalkHaptics.warning()
                appViewModel.deleteMemorySection(title: title)
            }
        } message: { _ in
            Text("All saved details in this section will be removed from this iPhone.")
        }
        .alert("Clear all saved memory?", isPresented: $isClearingAll) {
            Button("Cancel", role: .cancel) {}
            Button("Clear all", role: .destructive) {
                SalkHaptics.warning()
                appViewModel.deleteAllMemory()
            }
        } message: {
            Text("Salk will forget every personal detail it saved. Your chats and manuals stay untouched.")
        }
    }

    private var summaryHeader: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(
                totalFacts == 0
                    ? "Nothing saved yet · On this iPhone"
                    : "\(totalFacts) \(totalFacts == 1 ? "detail" : "details") across \(appViewModel.memorySections.count) \(appViewModel.memorySections.count == 1 ? "section" : "sections") · On this iPhone"
            )
            .font(SalkTheme.Typography.caption)
            .foregroundStyle(SalkTheme.Colors.inkSecondary)

            Text("Salk only saves things you share when Personal memory is on. Nothing is ever synced to a cloud.")
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkTertiary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private var emptyState: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 12) {
                SalkIconBadge(systemName: "brain.head.profile", tint: SalkTheme.Colors.accent)
                Text("Your private notebook")
                    .font(SalkTheme.Typography.sectionHeader)
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
            }
            Text("Tell Salk something about yourself — like your job, dietary preferences, or an ongoing project — or simply say \"Remember that I prefer short bullet points.\"")
                .font(SalkTheme.Typography.label)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                .fixedSize(horizontal: false, vertical: true)
            Text("Every detail appears right here so you can review or remove it anytime.")
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkTertiary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(18)
        .frame(maxWidth: .infinity, alignment: .leading)
        .salkContentCard()
    }

    private func sectionCard(_ section: UserMemorySection) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 10) {
                Text(section.title)
                    .font(SalkTheme.Typography.sectionHeader)
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                Spacer(minLength: 8)
                Button {
                    SalkHaptics.tap()
                    sectionToDelete = section.title
                } label: {
                    Image(systemName: "trash")
                        .font(.system(size: 14, weight: .medium))
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        .frame(width: 36, height: 36)
                        .contentShape(Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Delete \(section.title) section")
            }

            ForEach(section.items) { item in
                VStack(spacing: 0) {
                    SalkHairline()
                    HStack(alignment: .top, spacing: 10) {
                        Text(item.fact)
                            .font(SalkTheme.Typography.label)
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                            .fixedSize(horizontal: false, vertical: true)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.vertical, 10)

                        Button {
                            SalkHaptics.tap()
                            appViewModel.deleteMemoryItem(id: item.id)
                        } label: {
                            Image(systemName: "xmark")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                                .frame(width: 34, height: 34)
                                .contentShape(Circle())
                        }
                        .buttonStyle(.plain)
                        .padding(.top, 3)
                        .accessibilityLabel("Remove \(item.fact)")
                    }
                }
            }
        }
        .padding(16)
        .salkContentCard()
    }
}
