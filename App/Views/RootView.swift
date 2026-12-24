import SalkCore
import SwiftUI

/// Decides between the onboarding and the chat, and holds the header, the drawer and the sheets.
public struct RootView: View {
    @Bindable public var appViewModel: AppViewModel

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    public init(appViewModel: AppViewModel) {
        self.appViewModel = appViewModel
    }

    private var keepsScreenOn: Bool {
        appViewModel.modelManagerViewModel.anyActiveDownload || appViewModel.isVoiceSheetPresented
    }

    public var body: some View {
        Group {
            if appViewModel.showOnboarding {
                OnboardingView(
                    modelManager: appViewModel.modelManagerViewModel,
                    recommendedChatModel: appViewModel.preferences.resolvedChatModel,
                    onComplete: { question in
                        appViewModel.completeOnboarding(firstQuestion: question)
                    }
                )
                .transition(.opacity)
            } else {
                main
                    .transition(.opacity)
            }
        }
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.35), value: appViewModel.showOnboarding)
        .tint(SalkTheme.Colors.inkPrimary)
        .task {
            await appViewModel.bootstrap()
        }
        .onChange(of: keepsScreenOn, initial: true) { _, isOn in
            UIApplication.shared.isIdleTimerDisabled = isOn
        }
        .fullScreenCover(isPresented: $appViewModel.isVoiceSheetPresented) {
            VoiceLoopSheetView(
                voiceLoopViewModel: appViewModel.voiceLoopViewModel,
                onOpenModels: { appViewModel.isModelManagerPresented = true }
            )
        }
        .sheet(isPresented: $appViewModel.isModelManagerPresented) {
            NavigationStack {
                ModelManagerView(viewModel: appViewModel.modelManagerViewModel)
                    .salkSheetToolbar()
            }
        }
        .sheet(isPresented: $appViewModel.isSettingsPresented) {
            SettingsView(appViewModel: appViewModel)
        }
    }

    // MARK: - Chat and drawer

    private var main: some View {
        GeometryReader { proxy in
            let drawerWidth = min(318, proxy.size.width * 0.86)
            ZStack(alignment: .leading) {
                ChatView(
                    chatViewModel: appViewModel.chatViewModel,
                    voiceLoopViewModel: appViewModel.voiceLoopViewModel,
                    modelManager: appViewModel.modelManagerViewModel,
                    preferences: appViewModel.preferences,
                    onToggleThinking: { appViewModel.toggleThinking() },
                    onOpenVoiceMode: { appViewModel.isVoiceSheetPresented = true },
                    onOpenModels: { appViewModel.isModelManagerPresented = true }
                )
                .safeAreaInset(edge: .top, spacing: 0) {
                    VStack(spacing: 0) {
                        header
                        if let notice = appViewModel.memoryWarningBanner {
                            memoryNotice(notice)
                        }
                    }
                    .background(SalkTheme.Colors.canvas)
                }
                .accessibilityHidden(appViewModel.isSidebarPresented)

                if appViewModel.isSidebarPresented {
                    Color(red: 7 / 255, green: 7 / 255, blue: 8 / 255).opacity(0.62)
                        .ignoresSafeArea()
                        .onTapGesture { showDrawer(false) }
                        .accessibilityLabel("Close your chats")
                        .accessibilityAddTraits(.isButton)
                        .transition(.opacity)

                    drawer
                        .frame(width: drawerWidth)
                        .transition(.move(edge: .leading))
                        .gesture(
                            DragGesture(minimumDistance: 24).onEnded { drag in
                                if drag.translation.width < -60 { showDrawer(false) }
                            }
                        )
                        .zIndex(1)
                }
            }
        }
    }

    private func showDrawer(_ isShown: Bool) {
        withAnimation(reduceMotion ? nil : .snappy(duration: 0.3)) {
            appViewModel.isSidebarPresented = isShown
        }
        if isShown {
            UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
        } else {
            appViewModel.chatViewModel.searchQuery = ""
        }
    }

    private var header: some View {
        HStack {
            Button { showDrawer(true) } label: { MenuGlyph() }
                .accessibilityLabel("Your chats")
            Spacer()
            VStack(spacing: 0) {
                Text("Salk")
                    .font(.system(.body, weight: .semibold))
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                Text("On this iPhone")
                    .font(.system(.footnote))
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
            }
            .accessibilityElement(children: .combine)
            Spacer()
            Button {
                _ = appViewModel.chatViewModel.createNewConversation()
            } label: {
                Image(systemName: "square.and.pencil")
            }
            .accessibilityLabel("New chat")
        }
        .buttonStyle(SalkIconButtonStyle())
        .padding(.horizontal, 8)
        .frame(minHeight: 52)
    }

    private var drawer: some View {
        ConversationSidebarView(
            chatViewModel: appViewModel.chatViewModel,
            onSelect: { chat in
                appViewModel.chatViewModel.selectConversation(chat)
                showDrawer(false)
            },
            onOpenSettings: {
                showDrawer(false)
                appViewModel.isSettingsPresented = true
            }
        )
        .background {
            UnevenRoundedRectangle(
                bottomTrailingRadius: SalkTheme.Layout.sheetRadius,
                topTrailingRadius: SalkTheme.Layout.sheetRadius,
                style: .continuous
            )
            .fill(SalkTheme.Colors.surface)
            .ignoresSafeArea()
        }
    }

    private func memoryNotice(_ message: String) -> some View {
        HStack(alignment: .top, spacing: 4) {
            Text(message)
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, minHeight: SalkTheme.Layout.touchTarget, alignment: .leading)
            Button {
                appViewModel.dismissMemoryWarningBanner()
            } label: {
                Image(systemName: "xmark").font(.system(size: 13, weight: .semibold))
            }
            .buttonStyle(SalkIconButtonStyle(foreground: SalkTheme.Colors.inkSecondary))
            .accessibilityLabel("Close")
        }
        .padding(.leading, 20)
        .padding(.trailing, 8)
    }
}

/// Two uneven lines, lighter than the usual three.
private struct MenuGlyph: View {
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Capsule().frame(width: 20, height: 2)
            Capsule().frame(width: 13, height: 2)
        }
    }
}

extension View {
    /// Same bar for every sheet that is a full screen of its own.
    func salkSheetToolbar() -> some View {
        modifier(SheetToolbarModifier())
    }
}

private struct SheetToolbarModifier: ViewModifier {
    @Environment(\.dismiss) private var dismiss

    func body(content: Content) -> some View {
        content.toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button("Done") { dismiss() }
            }
        }
    }
}
