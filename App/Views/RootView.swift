import SalkCore
import SwiftUI

/// Root view coordinating adaptive iPhone slide-over drawer / iPad `NavigationSplitView`,
/// Onboarding gate, memory pressure banner, Voice Loop sheet, Model Manager, and Settings.
public struct RootView: View {
    @Bindable public var appViewModel: AppViewModel

    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @State private var columnVisibility: NavigationSplitViewVisibility = .automatic

    public init(appViewModel: AppViewModel) {
        self.appViewModel = appViewModel
    }

    public var body: some View {
        Group {
            if appViewModel.showOnboarding {
                OnboardingView(
                    modelManager: appViewModel.modelManagerViewModel,
                    memoryProfile: appViewModel.diagnostics.memoryProfile,
                    onComplete: {
                        appViewModel.completeOnboarding()
                    }
                )
            } else if horizontalSizeClass == .regular {
                regularSplitLayout
            } else {
                compactDrawerLayout
            }
        }
        .tint(SalkTheme.Colors.accent)
        .task {
            await appViewModel.bootstrap()
        }
        .sheet(isPresented: $appViewModel.isVoiceSheetPresented) {
            VoiceLoopSheetView(
                voiceLoopViewModel: appViewModel.voiceLoopViewModel,
                selectedVoice: appViewModel.preferences.selectedVoice,
                onOpenModels: {
                    appViewModel.isModelManagerPresented = true
                }
            )
            .presentationDetents([.large])
            .presentationDragIndicator(.visible)
        }
        .sheet(isPresented: $appViewModel.isModelManagerPresented) {
            ModelManagerView(viewModel: appViewModel.modelManagerViewModel)
        }
        .sheet(isPresented: $appViewModel.isSettingsPresented) {
            SettingsView(
                preferences: $appViewModel.preferences,
                diagnostics: appViewModel.diagnostics,
                onRefreshDiagnostics: {
                    await appViewModel.refreshDiagnostics()
                },
                onReloadModel: {
                    await appViewModel.reloadActiveChatModel()
                },
                onClearCaches: {
                    await appViewModel.modelManagerViewModel.clearCaches()
                },
                onClearAllChats: {
                    await appViewModel.chatViewModel.deleteAllConversations()
                },
                onOpenModels: {
                    appViewModel.isModelManagerPresented = true
                }
            )
        }
    }

    // MARK: - Compact iPhone Layout with Smooth Slide-Over Drawer

    private var compactDrawerLayout: some View {
        ZStack(alignment: .leading) {
            NavigationStack {
                chatContentContainer
                    .toolbar {
                        ToolbarItem(placement: .topBarLeading) {
                            Button {
                                withAnimation(.snappy(duration: 0.28)) {
                                    appViewModel.isSidebarPresented.toggle()
                                }
                            } label: {
                                Image(systemName: "line.3.horizontal")
                                    .font(.system(size: 16, weight: .semibold))
                            }
                            .accessibilityLabel("Open conversation history")
                        }

                        ToolbarItem(placement: .principal) {
                            modelStatusTitleButton
                        }

                        ToolbarItemGroup(placement: .topBarTrailing) {
                            Button {
                                _ = appViewModel.chatViewModel.createNewConversation()
                            } label: {
                                Image(systemName: "square.and.pencil")
                            }
                            .accessibilityLabel("New chat")

                            Button {
                                appViewModel.isSettingsPresented = true
                            } label: {
                                Image(systemName: "slider.horizontal.3")
                            }
                            .accessibilityLabel("Settings and diagnostics")
                        }
                    }
                    .navigationBarTitleDisplayMode(.inline)
            }

            // Dimmed backdrop & slide-over sidebar drawer
            if appViewModel.isSidebarPresented {
                Color.black.opacity(0.35)
                    .ignoresSafeArea()
                    .onTapGesture {
                        withAnimation(.snappy(duration: 0.25)) {
                            appViewModel.isSidebarPresented = false
                        }
                    }
                    .transition(.opacity)

                sidebarContent
                    .frame(width: 304)
                    .background(SalkTheme.Colors.canvas)
                    .shadow(color: Color.black.opacity(0.24), radius: 24, x: 6, y: 0)
                    .transition(.move(edge: .leading))
                    .zIndex(2)
            }
        }
        .animation(.snappy(duration: 0.28), value: appViewModel.isSidebarPresented)
    }

    // MARK: - Regular Width Split Layout

    private var regularSplitLayout: some View {
        NavigationSplitView(columnVisibility: $columnVisibility) {
            sidebarContent
                .navigationSplitViewColumnWidth(min: 270, ideal: 300, max: 350)
        } detail: {
            NavigationStack {
                chatContentContainer
                    .toolbar {
                        ToolbarItem(placement: .principal) {
                            modelStatusTitleButton
                        }

                        ToolbarItemGroup(placement: .topBarTrailing) {
                            Button {
                                _ = appViewModel.chatViewModel.createNewConversation()
                            } label: {
                                Image(systemName: "square.and.pencil")
                            }
                            .accessibilityLabel("New chat")

                            Button {
                                appViewModel.isSettingsPresented = true
                            } label: {
                                Image(systemName: "slider.horizontal.3")
                            }
                            .accessibilityLabel("Settings and diagnostics")
                        }
                    }
                    .navigationBarTitleDisplayMode(.inline)
            }
        }
    }

    // MARK: - Shared Subviews

    private var sidebarContent: some View {
        ConversationSidebarView(
            chatViewModel: appViewModel.chatViewModel,
            activeModelName: appViewModel.preferences.resolvedChatModel.shortName,
            isOfflineMode: appViewModel.isOffline,
            onSelectConversation: { conversation in
                appViewModel.chatViewModel.selectConversation(conversation)
                withAnimation(.snappy(duration: 0.25)) {
                    appViewModel.isSidebarPresented = false
                }
            },
            onNewChat: {
                _ = appViewModel.chatViewModel.createNewConversation()
                withAnimation(.snappy(duration: 0.25)) {
                    appViewModel.isSidebarPresented = false
                }
            },
            onOpenModels: {
                appViewModel.isSidebarPresented = false
                appViewModel.isModelManagerPresented = true
            },
            onOpenSettings: {
                appViewModel.isSidebarPresented = false
                appViewModel.isSettingsPresented = true
            }
        )
    }

    private var chatContentContainer: some View {
        VStack(spacing: 0) {
            if let memBanner = appViewModel.memoryWarningBanner {
                memoryPressureBanner(message: memBanner)
            }

            ChatView(
                chatViewModel: appViewModel.chatViewModel,
                voiceLoopViewModel: appViewModel.voiceLoopViewModel,
                hasInstalledChatModel: appViewModel.modelManagerViewModel.hasInstalledChatModel,
                thinkingEnabled: appViewModel.preferences.enableThinking,
                supportsThinking: appViewModel.preferences.resolvedChatModel.supportsThinking,
                isOfflineMode: appViewModel.isOffline,
                onToggleThinking: {
                    appViewModel.toggleThinking()
                },
                onOpenVoiceLoop: {
                    appViewModel.isVoiceSheetPresented = true
                },
                onOpenModels: {
                    appViewModel.isModelManagerPresented = true
                }
            )
        }
    }

    private var modelStatusTitleButton: some View {
        Button {
            appViewModel.isModelManagerPresented = true
        } label: {
            HStack(spacing: 6) {
                Circle()
                    .fill(
                        appViewModel.modelManagerViewModel.hasInstalledChatModel
                            ? SalkTheme.Colors.offlineGreen
                            : SalkTheme.Colors.warning
                    )
                    .frame(width: 7, height: 7)

                Text(appViewModel.preferences.resolvedChatModel.shortName)
                    .font(SalkTheme.Typography.label.weight(.semibold))
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)

                if appViewModel.isOffline {
                    Image(systemName: "airplane")
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(SalkTheme.Colors.offlineGreen)
                }

                Image(systemName: "chevron.down")
                    .font(.system(size: 10, weight: .bold))
                    .foregroundStyle(SalkTheme.Colors.inkTertiary)
            }
            .padding(.horizontal, 11)
            .padding(.vertical, 5)
            .salkGlassCapsule(interactive: true)
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Active model \(appViewModel.preferences.resolvedChatModel.displayName). Open Model Manager.")
    }

    private func memoryPressureBanner(message: String) -> some View {
        HStack(alignment: .top, spacing: 8) {
            Image(systemName: "memorychip")
                .font(.caption.weight(.semibold))
                .foregroundStyle(SalkTheme.Colors.warning)
                .padding(.top, 2)

            Text(message)
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                .fixedSize(horizontal: false, vertical: true)

            Spacer(minLength: 6)

            Button {
                appViewModel.dismissMemoryWarningBanner()
            } label: {
                Image(systemName: "xmark")
                    .font(.caption2.weight(.bold))
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Dismiss memory notice")
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 9)
        .background(SalkTheme.Colors.warning.opacity(0.12))
        .overlay(alignment: .bottom) {
            Divider().overlay(SalkTheme.Colors.warning.opacity(0.28))
        }
    }
}
