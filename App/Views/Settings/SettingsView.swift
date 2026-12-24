import SalkCore
import SwiftUI

/// Settings sheet covering context window presets, KV-cache compression policy,
/// Qwen3.5 thinking capture, Supertonic voice selection, Low-Memory Voice Mode,
/// and live on-device Diagnostics.
public struct SettingsView: View {
    @Binding public var preferences: AppPreferences
    public let diagnostics: RuntimeDiagnostics
    public let onRefreshDiagnostics: @MainActor () async -> Void
    public let onReloadModel: @MainActor () async -> Void
    public let onClearCaches: @MainActor () async -> Void
    public let onClearAllChats: @MainActor () async -> Void
    public let onOpenModels: @MainActor () -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var showClearChatsConfirmation = false
    @State private var isReloadingModel = false
    @State private var isClearingCaches = false

    public init(
        preferences: Binding<AppPreferences>,
        diagnostics: RuntimeDiagnostics,
        onRefreshDiagnostics: @escaping @MainActor () async -> Void,
        onReloadModel: @escaping @MainActor () async -> Void,
        onClearCaches: @escaping @MainActor () async -> Void,
        onClearAllChats: @escaping @MainActor () async -> Void,
        onOpenModels: @escaping @MainActor () -> Void
    ) {
        self._preferences = preferences
        self.diagnostics = diagnostics
        self.onRefreshDiagnostics = onRefreshDiagnostics
        self.onReloadModel = onReloadModel
        self.onClearCaches = onClearCaches
        self.onClearAllChats = onClearAllChats
        self.onOpenModels = onOpenModels
    }

    private var safeContextPresets: [ContextWindowPreset] {
        ContextWindowPreset.allCases
    }

    public var body: some View {
        NavigationStack {
            Form {
                // Local-first identity banner
                Section {
                    HStack(spacing: 12) {
                        Image(systemName: "lock.shield.fill")
                            .font(.title2)
                            .foregroundStyle(SalkTheme.Colors.offlineGreen)

                        VStack(alignment: .leading, spacing: 3) {
                            Text("Zero Cloud · 100% On-Device")
                                .font(SalkTheme.Typography.label.weight(.semibold))
                                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                            Text("All prompts, voice audio, and history remain strictly on this iPhone. Zero telemetry, zero iCloud sync.")
                                .font(SalkTheme.Typography.caption)
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        }
                    }
                    .padding(.vertical, 4)
                }

                // Memory & Inference section
                Section("Inference & Context") {
                    Picker("Context Window", selection: $preferences.contextWindow) {
                        ForEach(safeContextPresets) { preset in
                            Text(
                                preset > diagnostics.memoryProfile.recommendedMaxContext
                                    ? "\(preset.displayName) (High RAM)"
                                    : preset.displayName
                            )
                            .tag(preset)
                        }
                    }

                    Text(preferences.contextWindow.subtitle)
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)

                    Picker("KV-Cache Compression", selection: $preferences.kvCacheMode) {
                        ForEach(KVCacheCompressionMode.allCases) { mode in
                            Text(mode.displayName).tag(mode)
                        }
                    }

                    Text(preferences.kvCacheMode.summary)
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)

                    Toggle("Auto-Trim Context at 90%", isOn: $preferences.autoTrimContext)

                    Button {
                        Task {
                            isReloadingModel = true
                            await onReloadModel()
                            isReloadingModel = false
                        }
                    } label: {
                        HStack {
                            Label("Apply & Reload Active LLM", systemImage: "arrow.clockwise")
                            Spacer()
                            if isReloadingModel {
                                ProgressView()
                                    .controlSize(.small)
                            }
                        }
                    }
                    .disabled(isReloadingModel)
                }

                // Reasoning & Sampling
                Section("Qwen 3.5 Reasoning & Generation") {
                    Toggle("Enable Deep Thinking (<think>)", isOn: $preferences.enableThinking)

                    if preferences.enableThinking {
                        Stepper(
                            "Thinking Budget: \(preferences.reasoningBudget) tokens",
                            value: $preferences.reasoningBudget,
                            in: 256...4096,
                            step: 256
                        )
                    }

                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text("Temperature")
                            Spacer()
                            Text(String(format: "%.2f", preferences.temperature))
                                .font(SalkTheme.Typography.metricMono)
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        }
                        Slider(value: $preferences.temperature, in: 0.0...1.2, step: 0.05)
                            .tint(SalkTheme.Colors.accent)
                    }

                    Stepper(
                        "Max Reply Tokens: \(preferences.maxResponseTokens)",
                        value: $preferences.maxResponseTokens,
                        in: 256...4096,
                        step: 256
                    )
                }

                // Voice section
                Section("Voice & Local Audio") {
                    Picker("Supertonic Voice", selection: $preferences.selectedVoice) {
                        ForEach(SupertonicVoice.allCases) { voice in
                            Text("\(voice.displayName) — \(voice.toneDescription)")
                                .tag(voice)
                        }
                    }

                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text("Speech Speed")
                            Spacer()
                            Text(String(format: "%.2fx", preferences.ttsSpeed))
                                .font(SalkTheme.Typography.metricMono)
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        }
                        Slider(value: $preferences.ttsSpeed, in: 0.75...1.4, step: 0.05)
                            .tint(SalkTheme.Colors.accent)
                    }

                    Toggle("Low-Memory Voice Mode", isOn: $preferences.lowMemoryVoiceMode)

                    Text("Unloads STT and TTS immediately after each voice turn to maximize Jetsam headroom on 8 GB iPhones.")
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                }

                // Diagnostics & Models navigation
                Section("Runtime & Storage") {
                    NavigationLink {
                        DiagnosticsView(
                            diagnostics: diagnostics,
                            preferences: preferences,
                            onRefresh: onRefreshDiagnostics
                        )
                    } label: {
                        Label {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Live Hardware Diagnostics")
                                Text("\(diagnostics.llmBackendDevice) · \(diagnostics.activeKVCacheFormat)")
                                    .font(SalkTheme.Typography.caption)
                                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
                            }
                        } icon: {
                            Image(systemName: "waveform.path.ecg")
                                .foregroundStyle(SalkTheme.Colors.accent)
                        }
                    }

                    Button {
                        dismiss()
                        onOpenModels()
                    } label: {
                        Label("Manage On-Device Models", systemImage: "externaldrive.badge.checkmark")
                    }

                    Button {
                        Task {
                            isClearingCaches = true
                            await onClearCaches()
                            isClearingCaches = false
                        }
                    } label: {
                        HStack {
                            Label("Clear KV & Checkpoint Caches", systemImage: "sparkles")
                            Spacer()
                            if isClearingCaches {
                                ProgressView().controlSize(.small)
                            } else {
                                Text(ByteFormatting.formatBytes(diagnostics.totalCacheStorageBytes))
                                    .font(SalkTheme.Typography.metricMono)
                                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
                            }
                        }
                    }
                    .disabled(isClearingCaches)
                }

                // Local data hygiene
                Section("Local Data") {
                    Button(role: .destructive) {
                        showClearChatsConfirmation = true
                    } label: {
                        Label("Delete All Local Conversations", systemImage: "trash")
                    }
                }
            }
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") {
                        dismiss()
                    }
                    .fontWeight(.semibold)
                }
            }
            .task {
                await onRefreshDiagnostics()
            }
            .confirmationDialog(
                "Delete all local conversations?",
                isPresented: $showClearChatsConfirmation,
                titleVisibility: .visible
            ) {
                Button("Delete All Chats & KV Caches", role: .destructive) {
                    Task { await onClearAllChats() }
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("This permanently erases all local chat history and KV caches from this device. Downloaded models are kept.")
            }
        }
    }
}
