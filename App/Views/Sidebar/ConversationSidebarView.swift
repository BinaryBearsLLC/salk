import SalkCore
import SwiftUI

/// The drawer with every chat on this iPhone.
struct ConversationSidebarView: View {
    @Bindable var chatViewModel: ChatViewModel
    let onSelect: @MainActor (ConversationEntity) -> Void
    let onOpenSettings: @MainActor () -> Void

    @State private var chatToDelete: ConversationEntity?

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            search
            if chatViewModel.filteredConversations.isEmpty {
                Text(chatViewModel.searchQuery.isEmpty ? "Your chats will appear here." : "No chat mentions that.")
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
        .alert(
            "Delete this chat?",
            isPresented: Binding(get: { chatToDelete != nil }, set: { if !$0 { chatToDelete = nil } }),
            presenting: chatToDelete
        ) { chat in
            Button("Cancel", role: .cancel) {}
            Button("Delete", role: .destructive) {
                Task { await chatViewModel.deleteConversation(chat) }
            }
        } message: { _ in
            Text("It exists only on this iPhone, so it can't be recovered.")
        }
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
        .environment(\.defaultMinListRowHeight, 46)
    }

    private func row(for chat: ConversationEntity) -> some View {
        let isOpen = chat.id == chatViewModel.activeConversation?.id
        return Button {
            onSelect(chat)
        } label: {
            Text(chat.title)
                .font(SalkTheme.Typography.messageBody)
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                .lineLimit(1)
                .padding(.horizontal, 12)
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
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            Button("Delete") { chatToDelete = chat }
                .tint(Color(uiColor: .systemRed))
        }
        .contextMenu {
            Button("Delete", systemImage: "trash", role: .destructive) { chatToDelete = chat }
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
            Button(action: onOpenSettings) {
                Text("Settings")
                    .font(SalkTheme.Typography.messageBody)
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    .frame(maxWidth: .infinity, minHeight: 50, alignment: .leading)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
        .padding(.horizontal, 24)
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
