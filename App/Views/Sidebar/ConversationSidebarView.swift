import SalkCore
import SwiftUI

/// The drawer with every chat on this iPhone, plus local project filters and Solar color/icon organization.
struct ConversationSidebarView: View {
    @Bindable var chatViewModel: ChatViewModel
    let onSelect: @MainActor (ConversationEntity) -> Void
    let onOpenSettings: @MainActor () -> Void

    @State private var chatToDelete: ConversationEntity?
    @State private var chatToOrganize: ConversationEntity?

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            search

            if !chatViewModel.availableProjects.isEmpty {
                projectFilterBar
            }

            if chatViewModel.filteredConversations.isEmpty {
                Text(emptyMessage)
                    .font(SalkTheme.Typography.label)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    .padding(.horizontal, 24)
                    .padding(.top, 12)
                Spacer(minLength: 0)
            } else {
                chats
            }
            footer
        }
        .sheet(item: $chatToOrganize) { chat in
            OrganizeChatSheet(
                chat: chat,
                existingProjects: chatViewModel.availableProjects,
                onSave: { project, color, icon in
                    chatViewModel.updateConversationOrganization(
                        conversationId: chat.id,
                        projectName: project,
                        tagColor: color,
                        tagIcon: icon
                    )
                }
            )
        }
        .alert(
            "Delete this chat?",
            isPresented: Binding(get: { chatToDelete != nil }, set: { if !$0 { chatToDelete = nil } }),
            presenting: chatToDelete
        ) { chat in
            Button("Cancel", role: .cancel) {}
            Button("Delete", role: .destructive) {
                SalkHaptics.warning()
                Task { await chatViewModel.deleteConversation(chat) }
            }
        } message: { _ in
            Text("It exists only on this iPhone, so it can't be recovered.")
        }
    }

    private var emptyMessage: String {
        if !chatViewModel.searchQuery.isEmpty {
            return "No chat mentions that."
        }
        if let project = chatViewModel.selectedProjectFilter {
            return "No chats in \"\(project)\" yet."
        }
        return "Your chats will appear here."
    }

    private var search: some View {
        TextField(
            "Search your chats",
            text: $chatViewModel.searchQuery,
            prompt: Text("Search your chats").foregroundStyle(SalkTheme.Colors.inkTertiary)
        )
        .font(SalkTheme.Typography.label)
        .foregroundStyle(SalkTheme.Colors.inkPrimary)
        .tint(SalkTheme.Colors.accent)
        .submitLabel(.search)
        .padding(.horizontal, 16)
        .frame(minHeight: 46)
        .background(Capsule().fill(SalkTheme.Colors.bubble))
        .padding(.horizontal, 16)
        .padding(.top, 8)
        .padding(.bottom, 6)
    }

    private var projectFilterBar: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                projectChip(title: "All", isSelected: chatViewModel.selectedProjectFilter == nil) {
                    SalkHaptics.select()
                    chatViewModel.setProjectFilter(nil)
                }
                ForEach(chatViewModel.availableProjects, id: \.self) { project in
                    projectChip(
                        title: project,
                        isSelected: chatViewModel.selectedProjectFilter?.caseInsensitiveCompare(project) == .orderedSame
                    ) {
                        SalkHaptics.select()
                        chatViewModel.setProjectFilter(project)
                    }
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 6)
        }
    }

    private func projectChip(title: String, isSelected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(SalkTheme.Typography.microBadge)
                .foregroundStyle(isSelected ? SalkTheme.Colors.onAccent : SalkTheme.Colors.inkPrimary)
                .lineLimit(1)
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(
                    Capsule().fill(isSelected ? SalkTheme.Colors.accent : SalkTheme.Colors.bubble)
                )
        }
        .buttonStyle(.plain)
    }

    private var chats: some View {
        List {
            ForEach(ChatDay.group(chatViewModel.filteredConversations)) { day in
                Section {
                    ForEach(day.chats) { chat in
                        row(for: chat)
                    }
                } header: {
                    Text(day.title)
                        .font(.system(.footnote))
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        .textCase(nil)
                        .listRowInsets(EdgeInsets(top: 8, leading: 24, bottom: 4, trailing: 24))
                }
            }
        }
        .listStyle(.plain)
        .listSectionSpacing(6)
        .scrollContentBackground(.hidden)
        .environment(\.defaultMinListRowHeight, 48)
    }

    private func row(for chat: ConversationEntity) -> some View {
        let isOpen = chat.id == chatViewModel.activeConversation?.id
        let project = chat.projectName?.trimmingCharacters(in: .whitespacesAndNewlines)

        return Button {
            SalkHaptics.tap()
            onSelect(chat)
        } label: {
            HStack(spacing: 10) {
                if let symbol = chat.tagIcon.sfSymbolName {
                    Image(systemName: symbol)
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(chat.tagColor == .none ? SalkTheme.Colors.accent : chat.tagColor.solarColor)
                        .frame(width: 18)
                } else if chat.tagColor != .none {
                    Circle()
                        .fill(chat.tagColor.solarColor)
                        .frame(width: 9, height: 9)
                        .frame(width: 18)
                }

                VStack(alignment: .leading, spacing: 2) {
                    Text(chat.title)
                        .font(SalkTheme.Typography.messageBody)
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                        .lineLimit(1)

                    if let project, !project.isEmpty {
                        Text(project)
                            .font(SalkTheme.Typography.microBadge)
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                            .lineLimit(1)
                    }
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .frame(maxWidth: .infinity, minHeight: 46, alignment: .leading)
            .background(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(isOpen ? SalkTheme.Colors.surfaceSecondary : .clear)
            )
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isOpen ? .isSelected : [])
        .listRowInsets(EdgeInsets(top: 0, leading: 12, bottom: 0, trailing: 12))
        .listRowSeparator(.hidden)
        .listRowBackground(Color.clear)
        .swipeActions(edge: .leading, allowsFullSwipe: false) {
            Button {
                SalkHaptics.tap()
                chatToOrganize = chat
            } label: {
                Label("Organize", systemImage: "folder.badge.gearshape")
            }
            .tint(SalkTheme.Colors.accent)
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            Button("Delete") { chatToDelete = chat }
                .tint(Color(uiColor: .systemRed))
        }
        .contextMenu {
            Button("Organize chat", systemImage: "folder") {
                SalkHaptics.tap()
                chatToOrganize = chat
            }
            Button("Delete", systemImage: "trash", role: .destructive) {
                chatToDelete = chat
            }
        }
    }

    private var footer: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text("These chats exist only on this iPhone. Delete one and it's gone.")
                .font(.system(.footnote))
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.vertical, 10)
            SalkHairline()
            Button {
                SalkHaptics.tap()
                onOpenSettings()
            } label: {
                HStack(spacing: 10) {
                    Image(systemName: "gearshape")
                        .font(.system(size: 16, weight: .medium))
                    Text("Settings")
                        .font(SalkTheme.Typography.messageBody)
                }
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                .frame(maxWidth: .infinity, minHeight: 50, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
        .padding(.horizontal, 24)
    }
}

/// Sheet to organize a chat into a local Project with a Solar color & SF Symbol icon.
private struct OrganizeChatSheet: View {
    let chat: ConversationEntity
    let existingProjects: [String]
    let onSave: @MainActor (String?, ChatTagColor, ChatTagIcon) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var projectName: String
    @State private var selectedColor: ChatTagColor
    @State private var selectedIcon: ChatTagIcon

    init(
        chat: ConversationEntity,
        existingProjects: [String],
        onSave: @escaping @MainActor (String?, ChatTagColor, ChatTagIcon) -> Void
    ) {
        self.chat = chat
        self.existingProjects = existingProjects
        self.onSave = onSave
        _projectName = State(initialValue: chat.projectName ?? "")
        _selectedColor = State(initialValue: chat.tagColor)
        _selectedIcon = State(initialValue: chat.tagIcon)
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Project folder")
                            .font(SalkTheme.Typography.caption.weight(.semibold))
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        TextField(
                            "e.g. Travel, Work, Study",
                            text: $projectName,
                            prompt: Text("e.g. Travel, Work, Study").foregroundStyle(SalkTheme.Colors.inkTertiary)
                        )
                        .font(SalkTheme.Typography.label)
                        .padding(.horizontal, 14)
                        .frame(minHeight: 46)
                        .background(
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .fill(SalkTheme.Colors.surface)
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .strokeBorder(SalkTheme.Colors.hairline, lineWidth: 1)
                        )

                        if !existingProjects.isEmpty {
                            ScrollView(.horizontal, showsIndicators: false) {
                                HStack(spacing: 8) {
                                    ForEach(existingProjects, id: \.self) { proj in
                                        Button(proj) {
                                            SalkHaptics.select()
                                            projectName = proj
                                        }
                                        .font(SalkTheme.Typography.microBadge)
                                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                                        .padding(.horizontal, 10)
                                        .padding(.vertical, 6)
                                        .background(Capsule().fill(SalkTheme.Colors.surfaceSecondary))
                                        .buttonStyle(.plain)
                                    }
                                }
                            }
                        }
                    }

                    VStack(alignment: .leading, spacing: 10) {
                        Text("Color accent")
                            .font(SalkTheme.Typography.caption.weight(.semibold))
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        HStack(spacing: 12) {
                            ForEach(ChatTagColor.allCases) { color in
                                let isSelected = selectedColor == color
                                Button {
                                    SalkHaptics.select()
                                    selectedColor = color
                                } label: {
                                    ZStack {
                                        if color == .none {
                                            Circle()
                                                .strokeBorder(SalkTheme.Colors.hairline, lineWidth: 1.5)
                                                .overlay(
                                                    Image(systemName: "slash.circle")
                                                        .font(.system(size: 14))
                                                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                                                )
                                        } else {
                                            Circle().fill(color.solarColor)
                                        }
                                        if isSelected {
                                            Circle()
                                                .strokeBorder(SalkTheme.Colors.inkPrimary, lineWidth: 2.5)
                                                .padding(-3)
                                        }
                                    }
                                    .frame(width: 30, height: 30)
                                }
                                .buttonStyle(.plain)
                                .accessibilityLabel(color.displayName)
                            }
                        }
                    }

                    VStack(alignment: .leading, spacing: 10) {
                        Text("Icon")
                            .font(SalkTheme.Typography.caption.weight(.semibold))
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 64), spacing: 10)], spacing: 10) {
                            ForEach(ChatTagIcon.allCases) { icon in
                                let isSelected = selectedIcon == icon
                                Button {
                                    SalkHaptics.select()
                                    selectedIcon = icon
                                } label: {
                                    VStack(spacing: 5) {
                                        if let symbol = icon.sfSymbolName {
                                            Image(systemName: symbol)
                                                .font(.system(size: 16, weight: .semibold))
                                        } else {
                                            Image(systemName: "nosign")
                                                .font(.system(size: 15))
                                        }
                                        Text(icon.displayName)
                                            .font(SalkTheme.Typography.microBadge)
                                            .lineLimit(1)
                                    }
                                    .foregroundStyle(isSelected ? SalkTheme.Colors.onAccent : SalkTheme.Colors.inkPrimary)
                                    .frame(maxWidth: .infinity, minHeight: 54)
                                    .background(
                                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                                            .fill(isSelected ? SalkTheme.Colors.accent : SalkTheme.Colors.surface)
                                    )
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }

                    Button("Save changes") {
                        SalkHaptics.confirm()
                        let trimmed = projectName.trimmingCharacters(in: .whitespacesAndNewlines)
                        onSave(trimmed.isEmpty ? nil : trimmed, selectedColor, selectedIcon)
                        dismiss()
                    }
                    .buttonStyle(SalkFilledButtonStyle())
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 16)
            }
            .background(SalkTheme.Colors.canvas)
            .navigationTitle("Organize chat")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
        }
        .presentationDragIndicator(.visible)
        .presentationCornerRadius(SalkTheme.Layout.sheetRadius)
        .presentationBackground(SalkTheme.Colors.sheet)
    }
}

/// Chats of the same period, newest first.
struct ChatDay: Identifiable {
    let title: String
    var chats: [ConversationEntity]
    var id: String { title }

    @MainActor
    static func group(_ chats: [ConversationEntity], now: Date = Date(), calendar: Calendar = .current) -> [ChatDay] {
        var days: [ChatDay] = []
        for chat in chats {
            let title = title(for: chat.updatedAt, now: now, calendar: calendar)
            if let index = days.firstIndex(where: { $0.title == title }) {
                days[index].chats.append(chat)
            } else {
                days.append(ChatDay(title: title, chats: [chat]))
            }
        }
        return days
    }

    static func title(for date: Date, now: Date, calendar: Calendar) -> String {
        let days = calendar.dateComponents(
            [.day], from: calendar.startOfDay(for: date), to: calendar.startOfDay(for: now)
        ).day ?? 0
        switch days {
        case ..<1: return "Today"
        case 1: return "Yesterday"
        case 2...7: return "Last week"
        case 8...31: return "Last month"
        default: return "Older"
        }
    }
}
