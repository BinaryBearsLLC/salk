import SalkCore
import SwiftUI

/// Settings in plain words with nested icon-based categories matching Android 1:1.
/// Anything technical or experimental lives cleanly under Advanced.
struct SettingsView: View {
    @Bindable var appViewModel: AppViewModel

    @Environment(\.dismiss) private var dismiss
    @State private var isDeletingChats = false

    private var models: ModelManagerViewModel { appViewModel.modelManagerViewModel }

    private var aiSpeedSubtitle: String {
        let modelName = appViewModel.resolvedChatModel.friendlyName
        let modeName = appViewModel.preferences.contextMemoryMode == .autoExtendedSsd
            ? "Extra-long chats"
            : (appViewModel.preferences.contextMemoryMode == .manual ? "Manual context" : "Fast & responsive")
        return "\(modelName) · \(modeName)"
    }

    private var voiceSubtitle: String {
        "\(appViewModel.preferences.selectedVoice.firstName) · \(appViewModel.preferences.voicePace.displayName)"
    }

    private var memorySubtitle: String {
        let memCount = appViewModel.memorySections.reduce(0) { $0 + $1.items.count }
        let packCount = appViewModel.knowledgePacks.filter(\.isEnabled).count
        return "\(memCount) saved · \(packCount) active \(packCount == 1 ? "manual" : "manuals")"
    }

    private var privacySubtitle: String {
        "Internet lookup: \(appViewModel.preferences.webSearchMode.displayName)"
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("Salk") {
                    NavigationLink {
                        AISpeedSettingsView(appViewModel: appViewModel)
                    } label: {
                        settingsCategoryRow(
                            icon: "cpu",
                            title: "AI & Speed",
                            subtitle: aiSpeedSubtitle
                        )
                    }

                    NavigationLink {
                        VoiceSettingsView(appViewModel: appViewModel)
                    } label: {
                        settingsCategoryRow(
                            icon: "waveform",
                            title: "Voice & Speech",
                            subtitle: voiceSubtitle
                        )
                    }

                    NavigationLink {
                        MemoryAndManualsSettingsView(appViewModel: appViewModel)
                    } label: {
                        settingsCategoryRow(
                            icon: "book.closed.fill",
                            title: "Memory & Manuals",
                            subtitle: memorySubtitle
                        )
                    }

                    NavigationLink {
                        PrivacySettingsView(appViewModel: appViewModel)
                    } label: {
                        settingsCategoryRow(
                            icon: "hand.raised.fill",
                            title: "Privacy & Connections",
                            subtitle: privacySubtitle
                        )
                    }
                }
                .listRowBackground(SalkTheme.Colors.surface)

                Section("Guide & System") {
                    Button {
                        SalkHaptics.tap()
                        dismiss()
                        Task { @MainActor in
                            appViewModel.openFeatureTour()
                        }
                    } label: {
                        settingsCategoryRow(
                            icon: "sparkles",
                            title: "App tour",
                            subtitle: "Quick walkthrough of offline features"
                        )
                    }
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)

                    NavigationLink {
                        AdvancedSettingsView(appViewModel: appViewModel)
                    } label: {
                        settingsCategoryRow(
                            icon: "slider.horizontal.3",
                            title: "Advanced",
                            subtitle: "Diagnostics, Eval Suite, custom GGUF, tuning"
                        )
                    }
                }
                .listRowBackground(SalkTheme.Colors.surface)

                Section {
                    Button {
                        SalkHaptics.warning()
                        isDeletingChats = true
                    } label: {
                        Text("Delete all chats")
                            .foregroundStyle(SalkTheme.Colors.danger)
                    }
                } footer: {
                    Text("Your chats exist only on this iPhone. Nobody else has a copy.")
                }
                .listRowBackground(SalkTheme.Colors.surface)
            }
            .salkForm()
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .salkSheetToolbar()
            .task {
                await appViewModel.refreshDiagnostics()
                await appViewModel.refreshKnowledgePacks()
                appViewModel.refreshMemory()
            }
            .alert("Delete all chats?", isPresented: $isDeletingChats) {
                Button("Cancel", role: .cancel) {}
                Button("Delete all chats", role: .destructive) {
                    Task { await appViewModel.chatViewModel.deleteAllConversations() }
                }
            } message: {
                Text("They exist only on this iPhone, so they can't be recovered. Your models and manuals stay.")
            }
        }
        .tint(SalkTheme.Colors.accent)
    }

    private func settingsCategoryRow(icon: String, title: String, subtitle: String) -> some View {
        HStack(spacing: 12) {
            SalkIconBadge(systemName: icon, tint: SalkTheme.Colors.accent)
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.system(.body, weight: .medium))
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                Text(subtitle)
                    .font(SalkTheme.Typography.caption)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    .lineLimit(1)
            }
        }
        .padding(.vertical, 3)
    }
}

// MARK: - 1. AI & Speed

private struct AISpeedSettingsView: View {
    @Bindable var appViewModel: AppViewModel

    private var models: ModelManagerViewModel { appViewModel.modelManagerViewModel }

    private var modelsDetail: String {
        let bytes = models.installedModels.reduce(Int64(0)) { $0 + $1.downloadSize }
        return bytes > 0 ? ByteFormatting.formatShort(bytes) : "None"
    }

    var body: some View {
        Form {
            Section {
                NavigationLink {
                    ModelManagerView(
                        viewModel: models,
                        onSelectCustomModel: { appViewModel.selectCustomModel($0) },
                        onDeleteCustomModel: { await appViewModel.deleteCustomModel(id: $0) }
                    )
                } label: {
                    LabeledContent("Models", value: modelsDetail)
                }
            } footer: {
                Text("Switch between built-in models, download voice files, or free up space.")
            }
            .listRowBackground(SalkTheme.Colors.surface)

            Section("Chat speed & length") {
                chatStyleRow(
                    title: "Fast & responsive",
                    badge: "Recommended",
                    subtitle: "Keeps your active chat in fast memory for snappy replies.",
                    isSelected: appViewModel.preferences.contextMemoryMode == .autoFastRam
                ) {
                    SalkHaptics.select()
                    appViewModel.setContextMemoryMode(.autoFastRam)
                }

                chatStyleRow(
                    title: "Extra-long chats",
                    badge: nil,
                    subtitle: "Uses disk-assisted storage for longer conversations and big manuals.",
                    isSelected: appViewModel.preferences.contextMemoryMode == .autoExtendedSsd
                ) {
                    SalkHaptics.select()
                    appViewModel.setContextMemoryMode(.autoExtendedSsd)
                }

                if appViewModel.preferences.contextMemoryMode == .manual {
                    Text("Currently using a manual context size from Advanced (\(appViewModel.preferences.contextWindow.displayName)). Tap either option above to return to automatic sizing.")
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                }
            }
            .listRowBackground(SalkTheme.Colors.surface)

            Section {
                Picker(
                    "Processing engine",
                    selection: Binding(
                        get: { appViewModel.preferences.hardwareBackendMode },
                        set: { mode in
                            SalkHaptics.select()
                            appViewModel.setHardwareBackendMode(mode)
                        }
                    )
                ) {
                    ForEach(HardwareBackendMode.allCases) { mode in
                        Text(mode.displayName).tag(mode)
                    }
                }
            } header: {
                Text("Processing engine")
            } footer: {
                Text("Automatic uses the fastest processor available on your iPhone (Apple Metal GPU).")
            }
            .listRowBackground(SalkTheme.Colors.surface)

            Section {
                Toggle("Warm up voice playback", isOn: $appViewModel.preferences.preloadTTSOnLaunch)
                Toggle("Warm up speech recognition", isOn: $appViewModel.preferences.preloadSTTOnLaunch)
                Toggle("Warm up chat model", isOn: $appViewModel.preferences.preloadLLMOnLaunch)
            } header: {
                Text("Ready on launch")
            } footer: {
                Text("Preloads selected engines in the background when Salk opens so your first turn starts faster.")
            }
            .listRowBackground(SalkTheme.Colors.surface)

            Section("Phone check") {
                if let bench = appViewModel.deviceBenchmark {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack(spacing: 8) {
                            Text(bench.tier.displayName)
                                .font(SalkTheme.Typography.microBadge)
                                .foregroundStyle(SalkTheme.Colors.onAccent)
                                .padding(.horizontal, 9)
                                .padding(.vertical, 3)
                                .background(Capsule().fill(SalkTheme.Colors.accent))
                            Text(bench.acceleratorClass.displayName)
                                .font(SalkTheme.Typography.caption)
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        }
                        Text(bench.summaryHeadline)
                            .font(.system(.callout, weight: .semibold))
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                        Text(bench.summaryBody)
                            .font(SalkTheme.Typography.caption)
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .padding(.vertical, 4)
                }

                Button {
                    SalkHaptics.tap()
                    Task { await appViewModel.runDeviceCheck() }
                } label: {
                    HStack {
                        Text(appViewModel.deviceBenchmark == nil ? "Run phone check" : "Run phone check again")
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                        Spacer()
                        if appViewModel.isRunningDeviceCheck {
                            ProgressView().controlSize(.small)
                        } else {
                            Image(systemName: "gauge.with.dots.needle.67percent")
                                .foregroundStyle(SalkTheme.Colors.accent)
                        }
                    }
                }
                .disabled(appViewModel.isRunningDeviceCheck)
            }
            .listRowBackground(SalkTheme.Colors.surface)
        }
        .salkForm()
        .navigationTitle("AI & Speed")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func chatStyleRow(
        title: String,
        badge: String?,
        subtitle: String,
        isSelected: Bool,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            HStack(alignment: .top, spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    HStack(spacing: 8) {
                        Text(title)
                            .font(.system(.body, weight: .medium))
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                        if let badge {
                            Text(badge)
                                .font(SalkTheme.Typography.microBadge)
                                .foregroundStyle(SalkTheme.Colors.onAccent)
                                .lineLimit(1)
                                .fixedSize()
                                .padding(.horizontal, 7)
                                .padding(.vertical, 2)
                                .background(Capsule().fill(SalkTheme.Colors.accent))
                        }
                    }
                    Text(subtitle)
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 8)
                Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(isSelected ? SalkTheme.Colors.accent : SalkTheme.Colors.inkTertiary)
                    .padding(.top, 2)
            }
            .padding(.vertical, 3)
        }
        .buttonStyle(.plain)
    }
}

// MARK: - 2. Voice & Speech

private struct VoiceSettingsView: View {
    @Bindable var appViewModel: AppViewModel

    @State private var isVoicePickerPresented = false

    var body: some View {
        Form {
            Section {
                Button {
                    SalkHaptics.tap()
                    isVoicePickerPresented = true
                } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Salk's voice")
                                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                            Text(appViewModel.preferences.selectedVoice.toneDescription.replacingOccurrences(of: " & ", with: " and "))
                                .font(SalkTheme.Typography.caption)
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        }
                        Spacer()
                        Text(appViewModel.preferences.selectedVoice.firstName)
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        Image(systemName: "chevron.right")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundStyle(SalkTheme.Colors.inkTertiary)
                    }
                }
                .buttonStyle(.plain)
            } footer: {
                Text("Tap Salk's voice to audition all 10 local voices without leaving Settings.")
            }
            .listRowBackground(SalkTheme.Colors.surface)

            Section {
                Picker(
                    "Speaking speed",
                    selection: Binding(
                        get: { appViewModel.preferences.voicePace },
                        set: { pace in
                            SalkHaptics.select()
                            appViewModel.setVoicePace(pace)
                        }
                    )
                ) {
                    ForEach(VoicePacePreset.allCases) { pace in
                        Text(pace.displayName).tag(pace)
                    }
                }
                .pickerStyle(.segmented)
            } header: {
                Text("Speaking speed")
            } footer: {
                Text("Choose how quickly Salk reads replies and talks in voice mode.")
            }
            .listRowBackground(SalkTheme.Colors.surface)

            Section {
                Picker(
                    "Listening pause",
                    selection: Binding(
                        get: { appViewModel.preferences.voicePauseTolerance },
                        set: { tolerance in
                            SalkHaptics.select()
                            appViewModel.setVoicePauseTolerance(tolerance)
                        }
                    )
                ) {
                    ForEach(VoicePauseTolerance.allCases) { tolerance in
                        Text(tolerance.displayName).tag(tolerance)
                    }
                }
                .pickerStyle(.segmented)
            } header: {
                Text("Listening pause")
            } footer: {
                Text("How long Salk waits during a pause before sending what you said.")
            }
            .listRowBackground(SalkTheme.Colors.surface)

            Section {
                Toggle("Save memory after talking", isOn: $appViewModel.preferences.lowMemoryVoiceMode)
            } footer: {
                Text("Unloads voice models after each turn to free RAM, though the next voice turn takes a moment longer to wake.")
            }
            .listRowBackground(SalkTheme.Colors.surface)
        }
        .salkForm()
        .navigationTitle("Voice & Speech")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $isVoicePickerPresented, onDismiss: {
            appViewModel.stopVoicePreview()
        }) {
            VoiceAuditionSheet(appViewModel: appViewModel)
        }
        .onDisappear {
            appViewModel.stopVoicePreview()
        }
    }
}

/// Interactive audition sheet for all 10 Supertonic voices — plays a live local sample without closing the sheet.
private struct VoiceAuditionSheet: View {
    @Bindable var appViewModel: AppViewModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(SupertonicVoice.allCases) { voice in
                        let isSelected = appViewModel.preferences.selectedVoice == voice
                        let isLoading = appViewModel.loadingPreviewVoice == voice
                        let isPlaying = appViewModel.playingPreviewVoice == voice

                        HStack(spacing: 12) {
                            Button {
                                SalkHaptics.select()
                                appViewModel.preferences.selectedVoice = voice
                            } label: {
                                HStack(spacing: 10) {
                                    Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                                        .foregroundStyle(isSelected ? SalkTheme.Colors.accent : SalkTheme.Colors.inkTertiary)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(voice.firstName)
                                            .font(.system(.body, weight: isSelected ? .semibold : .regular))
                                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                                        Text(voice.toneDescription.replacingOccurrences(of: " & ", with: " and "))
                                            .font(SalkTheme.Typography.caption)
                                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                                    }
                                    Spacer(minLength: 4)
                                }
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)

                            Button {
                                SalkHaptics.tap()
                                appViewModel.toggleVoicePreview(voice)
                            } label: {
                                Group {
                                    if isLoading {
                                        ProgressView()
                                            .tint(SalkTheme.Colors.loadingYellow)
                                            .controlSize(.small)
                                    } else if isPlaying {
                                        Image(systemName: "stop.fill")
                                            .font(.system(size: 13, weight: .bold))
                                            .foregroundStyle(SalkTheme.Colors.onAccent)
                                    } else {
                                        Image(systemName: "play.fill")
                                            .font(.system(size: 13, weight: .bold))
                                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                                    }
                                }
                                .frame(width: 38, height: 38)
                                .background(
                                    Circle().fill(
                                        isPlaying
                                            ? SalkTheme.Colors.accent
                                            : (isLoading ? SalkTheme.Colors.loadingYellow.opacity(0.20) : SalkTheme.Colors.surfaceSecondary)
                                    )
                                )
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(isPlaying ? "Stop \(voice.firstName) sample" : "Preview \(voice.firstName)")
                        }
                        .listRowBackground(SalkTheme.Colors.surface)
                    }
                } footer: {
                    Text("Tap any name to choose it, or tap Play to hear a quick local sample.")
                }
            }
            .scrollContentBackground(.hidden)
            .background(SalkTheme.Colors.canvas)
            .navigationTitle("Salk's voice")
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

// MARK: - 3. Memory & Manuals

private struct MemoryAndManualsSettingsView: View {
    @Bindable var appViewModel: AppViewModel

    private var memoryDetail: String {
        let count = appViewModel.memorySections.reduce(0) { $0 + $1.items.count }
        return count == 0 ? "Empty" : "\(count) saved"
    }

    private var manualsDetail: String {
        let active = appViewModel.knowledgePacks.filter(\.isEnabled).count
        let passages = appViewModel.knowledgePacks.reduce(0) { $0 + $1.chunkCount }
        return appViewModel.knowledgePacks.isEmpty ? "None" : "\(active) active · \(passages)"
    }

    var body: some View {
        Form {
            Section {
                Toggle("Personal memory", isOn: $appViewModel.preferences.enableUserMemory)
                NavigationLink {
                    MemoryInspectorView(appViewModel: appViewModel)
                } label: {
                    LabeledContent("What Salk remembers", value: memoryDetail)
                }
            } footer: {
                Text("Lets Salk remember durable preferences you share locally on this iPhone. You can inspect or delete anything anytime.")
            }
            .listRowBackground(SalkTheme.Colors.surface)

            Section {
                NavigationLink {
                    KnowledgePacksView(appViewModel: appViewModel)
                } label: {
                    LabeledContent("My manuals & guides", value: manualsDetail)
                }
            } footer: {
                Text("Import PDF, Markdown, text, or .salkpack manuals to search offline — even in Airplane Mode.")
            }
            .listRowBackground(SalkTheme.Colors.surface)

            Section {
                Toggle("Sum up long chats automatically", isOn: $appViewModel.preferences.autoTrimContext)
            } footer: {
                Text("When a chat gets long, Salk sums up the oldest messages so it can keep going. You can still read all of them.")
            }
            .listRowBackground(SalkTheme.Colors.surface)
        }
        .salkForm()
        .navigationTitle("Memory & Manuals")
        .navigationBarTitleDisplayMode(.inline)
    }
}

// MARK: - 4. Privacy & Connections

private struct PrivacySettingsView: View {
    @Bindable var appViewModel: AppViewModel
    @State private var isShowingWhyFree = false

    var body: some View {
        Form {
            Section {
                Picker("Internet lookup", selection: $appViewModel.preferences.webSearchMode) {
                    ForEach(WebSearchPermissionMode.allCases) { mode in
                        Text(mode.displayName).tag(mode)
                    }
                }
            } header: {
                Text("Optional live web search")
            } footer: {
                Text(appViewModel.preferences.webSearchMode.subtitle)
            }
            .listRowBackground(SalkTheme.Colors.surface)

            Section {
                Button("Why is Salk free?") {
                    SalkHaptics.tap()
                    isShowingWhyFree = true
                }
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
            } footer: {
                Text("Salk runs locally on your iPhone with zero cloud servers, zero accounts, and zero telemetry.")
            }
            .listRowBackground(SalkTheme.Colors.surface)
        }
        .salkForm()
        .navigationTitle("Privacy & Connections")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $isShowingWhyFree) { WhyFreeSheet() }
    }
}

// MARK: - 5. Advanced

/// For power users: diagnostics, Eval Suite, experimental custom GGUF models, speed telemetry, and tuning.
private struct AdvancedSettingsView: View {
    @Bindable var appViewModel: AppViewModel

    @State private var showCustomModelWarning = false
    @State private var isCustomModelSheetPresented = false

    private var recommendedContext: ContextWindowPreset {
        appViewModel.diagnostics.memoryProfile.recommendedMaxContext
    }

    var body: some View {
        Form {
            Section {
                NavigationLink("Diagnostics") {
                    DiagnosticsView(
                        diagnostics: appViewModel.diagnostics,
                        preferences: appViewModel.preferences,
                        memoryFactCount: appViewModel.memorySections.reduce(0) { $0 + $1.items.count },
                        knowledgePacks: appViewModel.knowledgePacks,
                        resolvedContextPreset: appViewModel.resolvedContextWindowPreset(),
                        onRefresh: { await appViewModel.refreshDiagnostics() }
                    )
                }

                NavigationLink("Quality benchmark (Eval Suite)") {
                    SalkEvalSheetView(appViewModel: appViewModel)
                }

                Button {
                    SalkHaptics.warning()
                    showCustomModelWarning = true
                } label: {
                    HStack(spacing: 8) {
                        Text("Custom model")
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                        ExperimentalTagBadge()
                        Spacer()
                        if !appViewModel.customChatModels.isEmpty {
                            Text("\(appViewModel.customChatModels.count) added")
                                .font(SalkTheme.Typography.caption)
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        }
                        Image(systemName: "chevron.right")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundStyle(SalkTheme.Colors.inkTertiary)
                    }
                }
                .buttonStyle(.plain)

                Toggle("Show answer speed (tok/s)", isOn: $appViewModel.preferences.showsSpeed)
            } footer: {
                Text("Answer speed (tok/s) is hidden by default to keep chats clean.")
            }
            .listRowBackground(SalkTheme.Colors.surface)

            Section {
                Picker(
                    "Context window",
                    selection: Binding(
                        get: { appViewModel.preferences.contextWindow },
                        set: { preset in
                            appViewModel.preferences.contextWindowAuto = false
                            appViewModel.preferences.contextWindow = preset
                        }
                    )
                ) {
                    ForEach(ContextWindowPreset.allCases) { preset in
                        Text(preset > recommendedContext ? "\(preset.displayName) (needs more memory)" : preset.displayName)
                            .tag(preset)
                    }
                }

                Toggle("Disk-assisted context (SSD)", isOn: $appViewModel.preferences.diskAssistedContext)

                Picker("KV cache compression", selection: $appViewModel.preferences.kvCacheMode) {
                    ForEach(KVCacheCompressionMode.allCases) { mode in
                        Text(mode.displayName).tag(mode)
                    }
                }
            } header: {
                Text("Context & memory")
            } footer: {
                Text("Choosing a specific Context window switches to Manual mode. \(appViewModel.preferences.kvCacheMode.summary)")
            }
            .listRowBackground(SalkTheme.Colors.surface)

            Section("Generation tuning") {
                let isCustomized = appViewModel.preferences.hasUserCustomizedBudgets
                let budgetTag = isCustomized ? "Custom" : "Auto-tuned by Phone Check"

                Stepper(
                    value: Binding(
                        get: { appViewModel.preferences.reasoningBudget },
                        set: { value in
                            SalkHaptics.select()
                            appViewModel.setCustomReasoningBudget(value)
                        }
                    ),
                    in: 256...4096,
                    step: 256
                ) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Reasoning budget: \(appViewModel.preferences.reasoningBudget) tok")
                        budgetStatusBadge(text: budgetTag, emphasized: !isCustomized)
                    }
                }

                Stepper(
                    value: Binding(
                        get: { appViewModel.preferences.maxResponseTokens },
                        set: { value in
                            SalkHaptics.select()
                            appViewModel.setCustomMaxResponseTokens(value)
                        }
                    ),
                    in: 256...4096,
                    step: 256
                ) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Max answer length: \(appViewModel.preferences.maxResponseTokens) tok")
                        budgetStatusBadge(text: budgetTag, emphasized: !isCustomized)
                    }
                }

                if isCustomized {
                    Button {
                        SalkHaptics.confirm()
                        appViewModel.resetBudgetsToPhoneCheckDefaults()
                    } label: {
                        Text("Reset to Phone Check defaults")
                            .font(.system(.callout, weight: .semibold))
                            .foregroundStyle(SalkTheme.Colors.accent)
                    }
                }

                VStack(alignment: .leading, spacing: 6) {
                    LabeledContent(
                        "Creativity (temperature)",
                        value: appViewModel.preferences.temperature.formatted(.number.precision(.fractionLength(2)))
                    )
                    Slider(value: $appViewModel.preferences.temperature, in: 0...1.2, step: 0.05)
                        .accessibilityLabel("Creativity (temperature)")
                }
            }
            .listRowBackground(SalkTheme.Colors.surface)

            Section {
                Button {
                    SalkHaptics.tap()
                    Task { await appViewModel.modelManagerViewModel.clearCaches() }
                } label: {
                    HStack {
                        Text("Clear temporary files")
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                        Spacer()
                        if appViewModel.modelManagerViewModel.isClearingCaches {
                            ProgressView().controlSize(.small)
                        } else {
                            Text(ByteFormatting.formatShort(appViewModel.diagnostics.totalCacheStorageBytes))
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        }
                    }
                }
                .disabled(appViewModel.modelManagerViewModel.isClearingCaches || appViewModel.chatViewModel.isGenerating)
            }
            .listRowBackground(SalkTheme.Colors.surface)
        }
        .salkForm()
        .navigationTitle("Advanced")
        .navigationBarTitleDisplayMode(.inline)
        .alert("Experimental feature", isPresented: $showCustomModelWarning) {
            Button("Cancel", role: .cancel) {}
            Button("I understand, continue") {
                SalkHaptics.tap()
                isCustomModelSheetPresented = true
            }
        } message: {
            Text("Third-party GGUF models are not tested by Salk. They may produce lower quality replies, use more memory, or fail to load on some iPhones. Built-in Salk models are always recommended for everyday use.")
        }
        .sheet(isPresented: $isCustomModelSheetPresented) {
            CustomModelSheetView(appViewModel: appViewModel)
        }
    }

    private func budgetStatusBadge(text: String, emphasized: Bool) -> some View {
        Text(text)
            .font(SalkTheme.Typography.microBadge)
            .foregroundStyle(emphasized ? SalkTheme.Colors.accent : SalkTheme.Colors.inkSecondary)
            .lineLimit(1)
            .fixedSize()
            .padding(.horizontal, 7)
            .padding(.vertical, 2)
            .background(
                Capsule().fill(
                    emphasized ? SalkTheme.Colors.accent.opacity(0.14) : SalkTheme.Colors.surfaceSecondary
                )
            )
    }
}

private extension View {
    func salkForm() -> some View {
        scrollContentBackground(.hidden)
            .background(SalkTheme.Colors.canvas)
            .foregroundStyle(SalkTheme.Colors.inkPrimary)
    }
}
