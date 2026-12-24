import SalkCore
import SwiftUI

/// Searchable local chat history sidebar with explicit 100% offline status badge,
/// swipe-to-delete (with KV-cache cleanup), and quick navigation to Models & Settings.
public struct ConversationSidebarView: View {
    @Bindable public var chatViewModel: ChatViewModel
    public let activeModelName: String
    public let isOfflineMode: Bool
    public let onSelectConversation: @MainActor (ConversationEntity) -> Void
    public let onNewChat: @MainActor () -> Void
    public let onOpenModels: @MainActor () -> Void
    public let onOpenSettings: @MainActor () -> Void

    public init(
        chatViewModel: ChatViewModel,
        activeModelName: String,
        isOfflineMode: Bool,
        onSelectConversation: @escaping @MainActor (ConversationEntity) -> Void,
        onNewChat: @escaping @MainActor () -> Void,
        onOpenModels: @escaping @MainActor () -> Void,
        onOpenSettings: @escaping @MainActor () -> Void
    ) {
        self.chatViewModel = chatViewModel
        self.activeModelName = activeModelName
        self.isOfflineMode = isOfflineMode
        self.onSelectConversation = onSelectConversation
        self.onNewChat = onNewChat
        self.onOpenModels = onOpenModels
        self.onOpenSettings = onOpenSettings
    }

    public var body: some View {
        VStack(spacing: 0) {
            headerSection

            searchBar
                .padding(.horizontal, 14)
                .padding(.bottom, 10)

            conversationList

            footerBar
        }
        .background(SalkTheme.Colors.canvas)
    }

    private var headerSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Salk")
                        .font(SalkTheme.Typography.editorialTitle)
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)

                    HStack(spacing: 5) {
                        Circle()
                            .fill(SalkTheme.Colors.offlineGreen)
                            .frame(width: 7, height: 7)
                        Text("100% Offline · On-Device")
                            .font(SalkTheme.Typography.microBadge)
                            .foregroundStyle(SalkTheme.Colors.offlineGreen)
                    }
                }

                Spacer()

                Button {
                    onNewChat()
                } label: {
                    Image(systemName: "square.and.pencil")
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                        .frame(width: 36, height: 36)
                        .salkGlassCircle(interactive: true)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("New chat")
            }

            if isOfflineMode {
                HStack(spacing: 6) {
                    Image(systemName: "airplane")
                        .font(.caption2.weight(.semibold))
                    Text("Offline / Airplane Mode · Installed models ready")
                        .font(SalkTheme.Typography.caption)
                }
                .foregroundStyle(SalkTheme.Colors.offlineGreen)
                .padding(.horizontal, 10)
                .padding(.vertical, 6)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(SalkTheme.Colors.offlineGreen.opacity(0.10))
                )
            }
        }
        .padding(.horizontal, 16)
        .padding(.top, 16)
        .padding(.bottom, 12)
    }

    private var searchBar: some View {
        HStack(spacing: 8) {
            Image(systemName: "magnifyingglass")
                .font(.subheadline)
                .foregroundStyle(SalkTheme.Colors.inkTertiary)

            TextField("Search local chats", text: $chatViewModel.searchQuery)
                .font(SalkTheme.Typography.label)
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()

            if !chatViewModel.searchQuery.isEmpty {
                Button {
                    chatViewModel.searchQuery = ""
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(.subheadline)
                        .foregroundStyle(SalkTheme.Colors.inkTertiary)
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .background(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(SalkTheme.Colors.surfaceSecondary)
        )
    }

    private var conversationList: some View {
        Group {
            if chatViewModel.filteredConversations.isEmpty {
                VStack(spacing: 10) {
                    Spacer()
                    Image(systemName: "bubble.left.and.text.bubble.right")
                        .font(.system(size: 28, weight: .light))
                        .foregroundStyle(SalkTheme.Colors.inkTertiary)
                    Text(chatViewModel.searchQuery.isEmpty ? "No conversations yet" : "No matching chats")
                        .font(SalkTheme.Typography.label)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    Text("All chats stay strictly on this device.")
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkTertiary)
                    Spacer()
                }
                .frame(maxWidth: .infinity)
                .padding(.horizontal, 24)
            } else {
                List {
                    ForEach(chatViewModel.filteredConversations, id: \.id) { conversation in
                        let isSelected = chatViewModel.activeConversation?.id == conversation.id
                        Button {
                            onSelectConversation(conversation)
                        } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                HStack {
                                    Text(conversation.title)
                                        .font(SalkTheme.Typography.label.weight(isSelected ? .semibold : .medium))
                                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                                        .lineLimit(1)

                                    Spacer(minLength: 6)

                                    Text(conversation.updatedAt, style: .relative)
                                        .font(SalkTheme.Typography.caption)
                                        .foregroundStyle(SalkTheme.Colors.inkTertiary)
                                }

                                Text(conversation.lastMessagePreview)
                                    .font(SalkTheme.Typography.caption)
                                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
                                    .lineLimit(1)
                            }
                            .padding(.vertical, 4)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .listRowBackground(
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .fill(isSelected ? SalkTheme.Colors.accentSoft : Color.clear)
                                .padding(.horizontal, 6)
                                .padding(.vertical, 2)
                        )
                        .listRowSeparator(.hidden)
                        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
                            Button(role: .destructive) {
                                Task { await chatViewModel.deleteConversation(conversation) }
                            } label: {
                                Label("Delete", systemImage: "trash")
                            }
                        }
                    }
                }
                .listStyle(.plain)
                .scrollContentBackground(.hidden)
            }
        }
    }

    private var footerBar: some View {
        VStack(spacing: 0) {
            Divider().overlay(SalkTheme.Colors.hairline)

            VStack(spacing: 8) {
                Button {
                    onOpenModels()
                } label: {
                    HStack(spacing: 10) {
                        Image(systemName: "cpu")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(SalkTheme.Colors.accent)
                            .frame(width: 24)

                        VStack(alignment: .leading, spacing: 1) {
                            Text("On-Device Models")
                                .font(SalkTheme.Typography.label)
                                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                            Text(activeModelName)
                                .font(SalkTheme.Typography.caption)
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        }

                        Spacer()

                        Image(systemName: "chevron.right")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(SalkTheme.Colors.inkTertiary)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .salkContentCard(cornerRadius: 12)
                }
                .buttonStyle(.plain)

                Button {
                    onOpenSettings()
                } label: {
                    HStack(spacing: 10) {
                        Image(systemName: "slider.horizontal.3")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                            .frame(width: 24)

                        Text("Settings & Diagnostics")
                            .font(SalkTheme.Typography.label)
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)

                        Spacer()

                        Image(systemName: "chevron.right")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(SalkTheme.Colors.inkTertiary)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .salkContentCard(cornerRadius: 12)
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 12)
        }
        .background(SalkTheme.Colors.canvas)
    }
}
