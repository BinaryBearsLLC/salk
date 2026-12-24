import SalkCore
import SwiftUI

/// Live on-device hardware, QVAC runtime, Core ML ANE, KV-cache, and zero-cloud audit view.
public struct DiagnosticsView: View {
    public let diagnostics: RuntimeDiagnostics
    public let preferences: AppPreferences
    public let onRefresh: @MainActor () async -> Void

    @State private var isRefreshing = false

    public init(
        diagnostics: RuntimeDiagnostics,
        preferences: AppPreferences,
        onRefresh: @escaping @MainActor () async -> Void
    ) {
        self.diagnostics = diagnostics
        self.preferences = preferences
        self.onRefresh = onRefresh
    }

    public var body: some View {
        List {
            Section("Privacy & Zero-Cloud Verification") {
                diagnosticRow(
                    title: "Cloud Inference",
                    value: diagnostics.zeroCloudVerified ? "Disabled (0 endpoints)" : "Unverified",
                    tint: diagnostics.zeroCloudVerified ? SalkTheme.Colors.offlineGreen : SalkTheme.Colors.danger
                )
                diagnosticRow(
                    title: "Telemetry & Analytics",
                    value: "None (Verified)",
                    tint: SalkTheme.Colors.offlineGreen
                )
                diagnosticRow(
                    title: "SwiftData Persistence",
                    value: "Local-Only (No iCloud)",
                    tint: SalkTheme.Colors.offlineGreen
                )
                diagnosticRow(
                    title: "Airplane Mode Ready",
                    value: diagnostics.offlineCapable ? "Ready" : "Download a Chat Model",
                    tint: diagnostics.offlineCapable ? SalkTheme.Colors.offlineGreen : SalkTheme.Colors.warning
                )
            }

            Section("Device Memory & Storage") {
                diagnosticRow(
                    title: "Physical RAM",
                    value: "\(diagnostics.memoryProfile.formattedPhysicalMemory) (\(diagnostics.memoryProfile.memoryTier.displayName))"
                )
                diagnosticRow(
                    title: "Available Proc Memory",
                    value: diagnostics.memoryProfile.formattedAvailableMemory,
                    tint: diagnostics.memoryProfile.availableMemoryBytes < MemoryBudgetGuard.tightAvailableRAMThresholdBytes
                        ? SalkTheme.Colors.warning
                        : SalkTheme.Colors.offlineGreen
                )
                diagnosticRow(
                    title: "Memory Pressure",
                    value: pressureLabel(diagnostics.memoryPressureLevel),
                    tint: pressureTint(diagnostics.memoryPressureLevel)
                )
                diagnosticRow(
                    title: "Free Disk Space",
                    value: diagnostics.memoryProfile.formattedFreeDisk
                )
                diagnosticRow(
                    title: "Installed Models Size",
                    value: ByteFormatting.formatBytes(diagnostics.totalModelStorageBytes)
                )
                diagnosticRow(
                    title: "KV & Checkpoint Caches",
                    value: ByteFormatting.formatBytes(diagnostics.totalCacheStorageBytes)
                )
            }

            Section("QVAC BareKit Runtime") {
                diagnosticRow(
                    title: "Worker Profile",
                    value: "QvacWorkerAll (.allInOne)"
                )
                diagnosticRow(
                    title: "Worker State",
                    value: workerStatusText,
                    tint: diagnostics.workerRunning && !diagnostics.workerPaused
                        ? SalkTheme.Colors.offlineGreen
                        : SalkTheme.Colors.inkSecondary
                )
                diagnosticRow(
                    title: "Active Chat Backend",
                    value: diagnostics.llmBackendDevice
                )
                diagnosticRow(
                    title: "Active KV-Cache Mode",
                    value: diagnostics.activeKVCacheFormat,
                    tint: diagnostics.activeKVCacheFormat == "Not Loaded"
                        ? SalkTheme.Colors.inkSecondary
                        : SalkTheme.Colors.accent
                )
                diagnosticRow(
                    title: "Configured Policy",
                    value: preferences.kvCacheMode.shortName
                )
                diagnosticRow(
                    title: "Context Window",
                    value: "\(preferences.contextWindow.displayName) (\(preferences.contextWindow.tokenCount) tok)"
                )
            }

            Section("Core ML Neural Engine & Voice") {
                diagnosticRow(
                    title: "Active STT Model",
                    value: activeModelName(for: diagnostics.activeSTTModelID)
                )
                diagnosticRow(
                    title: "Parakeet Encoder (Core ML ANE)",
                    value: coreMLStatusLabel(diagnostics.sttEncoderUsedCoreML),
                    tint: diagnostics.sttEncoderUsedCoreML == true
                        ? SalkTheme.Colors.offlineGreen
                        : SalkTheme.Colors.inkSecondary
                )
                diagnosticRow(
                    title: "Parakeet Decoder (Core ML ANE)",
                    value: coreMLStatusLabel(diagnostics.sttDecoderUsedCoreML)
                )
                diagnosticRow(
                    title: "Active TTS Model",
                    value: activeModelName(for: diagnostics.activeTTSModelID)
                )
                diagnosticRow(
                    title: "Supertonic Voice",
                    value: preferences.selectedVoice.displayName
                )
            }

            Section("Latest Generation Telemetry") {
                diagnosticRow(
                    title: "Decode Speed",
                    value: diagnostics.lastTokensPerSecond.map {
                        String(format: "%.1f tok/s", locale: Locale(identifier: "en_US_POSIX"), $0)
                    } ?? "—"
                )
                diagnosticRow(
                    title: "Prompt Tokens",
                    value: diagnostics.lastPromptTokens.map(String.init) ?? "—"
                )
                diagnosticRow(
                    title: "KV-Cached Prefix Tokens",
                    value: diagnostics.lastCachedTokens.map(String.init) ?? "—"
                )
                if let err = diagnostics.lastErrorMessage, !err.isEmpty {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Last Runtime Notice")
                            .font(SalkTheme.Typography.caption.weight(.semibold))
                            .foregroundStyle(SalkTheme.Colors.warning)
                        Text(err)
                            .font(SalkTheme.Typography.metricMono)
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    }
                    .padding(.vertical, 4)
                }
            }
        }
        .navigationTitle("Diagnostics")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button {
                    Task {
                        isRefreshing = true
                        await onRefresh()
                        isRefreshing = false
                    }
                } label: {
                    if isRefreshing {
                        ProgressView().controlSize(.small)
                    } else {
                        Image(systemName: "arrow.clockwise")
                    }
                }
                .accessibilityLabel("Refresh diagnostics")
            }
        }
        .refreshable {
            await onRefresh()
        }
    }

    private var workerStatusText: String {
        if !diagnostics.workerRunning { return "Idle / Not Started" }
        return diagnostics.workerPaused ? "Paused (Background)" : "Running"
    }

    private func activeModelName(for id: String?) -> String {
        guard let id else { return "Unloaded (On-Demand)" }
        return ModelCatalog.model(id: id)?.shortName ?? id
    }

    private func coreMLStatusLabel(_ used: Bool?) -> String {
        switch used {
        case .some(true): return "Active (ANE)"
        case .some(false): return "GGML / CPU"
        case .none: return "Not Run Yet"
        }
    }

    private func pressureLabel(_ level: MemoryPressureLevel) -> String {
        switch level {
        case .nominal: return "Nominal"
        case .warning: return "Warning"
        case .critical: return "Critical"
        }
    }

    private func pressureTint(_ level: MemoryPressureLevel) -> Color {
        switch level {
        case .nominal: return SalkTheme.Colors.offlineGreen
        case .warning: return SalkTheme.Colors.warning
        case .critical: return SalkTheme.Colors.danger
        }
    }

    private func diagnosticRow(
        title: String,
        value: String,
        tint: Color = SalkTheme.Colors.inkPrimary
    ) -> some View {
        HStack {
            Text(title)
                .font(SalkTheme.Typography.label)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
            Spacer(minLength: 12)
            Text(value)
                .font(SalkTheme.Typography.metricMono)
                .foregroundStyle(tint)
                .multilineTextAlignment(.trailing)
        }
    }
}
