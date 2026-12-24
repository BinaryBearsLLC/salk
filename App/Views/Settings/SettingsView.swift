import SalkCore
import SwiftUI

/// Settings in plain words. Anything technical lives under Advanced.
struct SettingsView: View {
    @Bindable var appViewModel: AppViewModel

    @Environment(\.dismiss) private var dismiss
    @State private var isDeletingChats = false
    @State private var isShowingWhyFree = false

    private var models: ModelManagerViewModel { appViewModel.modelManagerViewModel }

    private var modelsDetail: String {
        let bytes = models.installedModels.reduce(Int64(0)) { $0 + $1.downloadSize }
        return bytes > 0 ? ByteFormatting.formatShort(bytes) : "None"
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    NavigationLink {
                        ModelManagerView(viewModel: models)
                    } label: {
                        LabeledContent("Models", value: modelsDetail)
                    }
                    NavigationLink {
                        VoiceSettingsView(preferences: $appViewModel.preferences)
                    } label: {
                        LabeledContent("Voice", value: appViewModel.preferences.selectedVoice.firstName)
                    }
                } footer: {
                    Text("Delete models to free up space, or download them again.")
                }
                .listRowBackground(SalkTheme.Colors.surface)

                Section {
                    Toggle("Sum up long chats by itself", isOn: $appViewModel.preferences.autoTrimContext)
                } footer: {
                    Text("When a chat gets long, Salk sums up the oldest messages so it can keep going. You can still read all of them.")
                }
                .listRowBackground(SalkTheme.Colors.surface)

                Section {
                    Button("Why is it free?") { isShowingWhyFree = true }
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    NavigationLink("Advanced") {
                        AdvancedSettingsView(appViewModel: appViewModel)
                    }
                }
                .listRowBackground(SalkTheme.Colors.surface)

                Section {
                    Button("Delete all chats") { isDeletingChats = true }
                        .foregroundStyle(SalkTheme.Colors.danger)
                } footer: {
                    Text("Your chats exist only on this iPhone. Nobody else has a copy.")
                }
                .listRowBackground(SalkTheme.Colors.surface)
            }
            .salkForm()
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .salkSheetToolbar()
            .task { await appViewModel.refreshDiagnostics() }
            .sheet(isPresented: $isShowingWhyFree) { WhyFreeSheet() }
            .alert("Delete all chats?", isPresented: $isDeletingChats) {
                Button("Cancel", role: .cancel) {}
                Button("Delete all chats", role: .destructive) {
                    Task { await appViewModel.chatViewModel.deleteAllConversations() }
                }
            } message: {
                Text("They exist only on this iPhone, so they can't be recovered. Your models stay.")
            }
        }
        .tint(SalkTheme.Colors.accent)
    }
}

private struct VoiceSettingsView: View {
    @Binding var preferences: AppPreferences

    var body: some View {
        Form {
            Section {
                Picker("Salk's voice", selection: $preferences.selectedVoice) {
                    ForEach(SupertonicVoice.allCases) { voice in
                        VStack(alignment: .leading, spacing: 2) {
                            Text(voice.firstName)
                            Text(voice.toneDescription.replacingOccurrences(of: " & ", with: " and "))
                                .font(SalkTheme.Typography.caption)
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        }
                        .tag(voice)
                    }
                }
                .pickerStyle(.inline)
                .labelsHidden()
            }
            .listRowBackground(SalkTheme.Colors.surface)

            Section {
                Slider(value: $preferences.ttsSpeed, in: 0.75...1.4, step: 0.05) {
                    Text("Speed")
                } minimumValueLabel: {
                    Text("Slower").font(SalkTheme.Typography.caption)
                } maximumValueLabel: {
                    Text("Faster").font(SalkTheme.Typography.caption)
                }
            } header: {
                Text("Speed").textCase(nil)
            }
            .listRowBackground(SalkTheme.Colors.surface)
        }
        .salkForm()
        .navigationTitle("Voice")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// For people who know what a token is.
private struct AdvancedSettingsView: View {
    @Bindable var appViewModel: AppViewModel

    private var recommendedContext: ContextWindowPreset {
        appViewModel.diagnostics.memoryProfile.recommendedMaxContext
    }

    var body: some View {
        Form {
            Section {
                Toggle("Show speed under answers", isOn: $appViewModel.preferences.showsSpeed)
                NavigationLink("Diagnostics") {
                    DiagnosticsView(
                        diagnostics: appViewModel.diagnostics,
                        preferences: appViewModel.preferences,
                        onRefresh: { await appViewModel.refreshDiagnostics() }
                    )
                }
            }
            .listRowBackground(SalkTheme.Colors.surface)

            Section {
                Picker("Context window", selection: $appViewModel.preferences.contextWindow) {
                    ForEach(ContextWindowPreset.allCases) { preset in
                        Text(preset > recommendedContext ? "\(preset.displayName) (needs more memory)" : preset.displayName)
                            .tag(preset)
                    }
                }
                Picker("KV cache", selection: $appViewModel.preferences.kvCacheMode) {
                    ForEach(KVCacheCompressionMode.allCases) { mode in
                        Text(mode.displayName).tag(mode)
                    }
                }
            } header: {
                Text("Memory").textCase(nil)
            } footer: {
                Text("A larger window remembers more of a chat and uses more memory. Changes apply from your next message. \(appViewModel.preferences.kvCacheMode.summary)")
            }
            .listRowBackground(SalkTheme.Colors.surface)

            Section {
                Stepper(
                    "Reasoning: \(appViewModel.preferences.reasoningBudget) tokens",
                    value: $appViewModel.preferences.reasoningBudget, in: 256...4096, step: 256
                )
                Stepper(
                    "Answer: \(appViewModel.preferences.maxResponseTokens) tokens",
                    value: $appViewModel.preferences.maxResponseTokens, in: 256...4096, step: 256
                )
                VStack(alignment: .leading, spacing: 6) {
                    LabeledContent(
                        "Temperature",
                        value: appViewModel.preferences.temperature.formatted(.number.precision(.fractionLength(2)))
                    )
                    Slider(value: $appViewModel.preferences.temperature, in: 0...1.2, step: 0.05)
                        .accessibilityLabel("Temperature")
                }
            } header: {
                Text("Answers").textCase(nil)
            }
            .listRowBackground(SalkTheme.Colors.surface)

            Section {
                Toggle("Save memory in voice mode", isOn: $appViewModel.preferences.lowMemoryVoiceMode)
                Button {
                    Task { await appViewModel.modelManagerViewModel.clearCaches() }
                } label: {
                    HStack {
                        Text("Clear temporary files")
                        Spacer()
                        if appViewModel.modelManagerViewModel.isClearingCaches {
                            ProgressView()
                        } else {
                            Text(ByteFormatting.formatShort(appViewModel.diagnostics.totalCacheStorageBytes))
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        }
                    }
                }
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                .disabled(appViewModel.modelManagerViewModel.isClearingCaches || appViewModel.chatViewModel.isGenerating)
            } footer: {
                Text("Saving memory unloads the voice after each turn, so replies start a little later.")
            }
            .listRowBackground(SalkTheme.Colors.surface)
        }
        .salkForm()
        .navigationTitle("Advanced")
        .navigationBarTitleDisplayMode(.inline)
    }
}

private extension View {
    func salkForm() -> some View {
        scrollContentBackground(.hidden)
            .background(SalkTheme.Colors.canvas)
            .foregroundStyle(SalkTheme.Colors.inkPrimary)
    }
}
