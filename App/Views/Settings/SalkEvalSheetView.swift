import SalkCore
import SwiftUI

/// On-device Quality Benchmark (`Salk Eval Suite v1.0.0 · 28 tests`) matching Android 1:1.
struct SalkEvalSheetView: View {
    @Bindable var appViewModel: AppViewModel

    @State private var selectedEngine: EngineChoice = .current
    @State private var isCasesExpanded = false
    @State private var copiedMarkdown = false
    @State private var shareItems: [Any]?

    private enum EngineChoice: String, CaseIterable, Identifiable {
        case current = "Current"
        case auto = "Auto"
        case gpu = "GPU"
        case cpu = "CPU"

        var id: String { rawValue }

        var overrideMode: HardwareBackendMode? {
            switch self {
            case .current: return nil
            case .auto: return .auto
            case .gpu: return .gpu
            case .cpu: return .cpu
            }
        }
    }

    private var controller: SalkEvalController { appViewModel.evalController }

    private var isRunning: Bool {
        if case .running = controller.uiState { return true }
        return false
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                headerCard
                engineSelector
                actionButton

                switch controller.uiState {
                case .idle:
                    idleCard
                case .running(let currentIndex, let totalCases, let currentTitle, let currentCategory, let partialPassed, let completedCases):
                    runningCard(
                        currentIndex: currentIndex,
                        totalCases: totalCases,
                        currentTitle: currentTitle,
                        currentCategory: currentCategory,
                        partialPassed: partialPassed,
                        completedCases: completedCases
                    )
                case .completed(let report, let jsonURL, _):
                    completedContent(report: report, jsonURL: jsonURL)
                case .failed(let message):
                    SalkNoticeCard(title: "Benchmark stopped", message: message) {
                        Button("Try again") {
                            SalkHaptics.tap()
                            controller.startEval(engineOverride: selectedEngine.overrideMode)
                        }
                        .buttonStyle(SalkInlineButtonStyle(weight: .semibold))
                    }
                }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 16)
            .frame(maxWidth: SalkTheme.Layout.messageMaxWidth)
            .frame(maxWidth: .infinity)
        }
        .background(SalkTheme.Colors.canvas)
        .navigationTitle("Quality benchmark")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(
            isPresented: Binding(get: { shareItems != nil }, set: { if !$0 { shareItems = nil } })
        ) {
            if let shareItems {
                SalkShareSheet(items: shareItems)
            }
        }
    }

    private var headerCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 10) {
                SalkIconBadge(systemName: "checkmark.seal.fill", tint: SalkTheme.Colors.accent)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Salk Eval Suite v\(salkEvalSuiteVersion)")
                        .font(SalkTheme.Typography.sectionHeader)
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    Text("28 isolated tests · Zero impact on your chats or memory")
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                }
            }

            HStack(spacing: 8) {
                metaPill(appViewModel.resolvedChatModel.friendlyName)
                metaPill(appViewModel.preferences.hardwareBackendMode.displayName)
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .salkContentCard()
    }

    private var engineSelector: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Target engine")
                .font(SalkTheme.Typography.caption.weight(.semibold))
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
            Picker("Target engine", selection: $selectedEngine) {
                ForEach(EngineChoice.allCases) { choice in
                    Text(choice.rawValue).tag(choice)
                }
            }
            .pickerStyle(.segmented)
            .disabled(isRunning)
        }
    }

    private var actionButton: some View {
        Group {
            if isRunning {
                Button("Stop benchmark") {
                    SalkHaptics.warning()
                    controller.cancelEval()
                }
                .buttonStyle(SalkFilledButtonStyle(.neutral))
            } else {
                Button("Run Eval Suite") {
                    SalkHaptics.tap()
                    controller.startEval(engineOverride: selectedEngine.overrideMode)
                }
                .buttonStyle(SalkFilledButtonStyle())
            }
        }
    }

    private var idleCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("What gets measured")
                .font(.system(.callout, weight: .semibold))
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
            Text("Runs 28 deterministic checks across Tool Precision, RAG Grounding, Personal Memory, Reasoning & Honesty, and Voice Readiness — plus decode, prefill, and time-to-first-token speed.")
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                .fixedSize(horizontal: false, vertical: true)
            Text("Results stay strictly privacy-safe (no serial numbers, personal paths, or user chats) and can be exported as JSON or Markdown.")
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkTertiary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .salkContentCard()
    }

    private func runningCard(
        currentIndex: Int,
        totalCases: Int,
        currentTitle: String,
        currentCategory: EvalCategory,
        partialPassed: Int,
        completedCases: Int
    ) -> some View {
        let fraction = totalCases > 0 ? Double(completedCases) / Double(totalCases) : 0
        return VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("Test \(currentIndex) of \(totalCases)")
                    .font(.system(.callout, weight: .semibold))
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                Spacer()
                Text("\(partialPassed)/\(completedCases) passed")
                    .font(SalkTheme.Typography.metricMono)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
            }
            DownloadProgressBar(fraction: fraction)
            Text(currentCategory.displayName)
                .font(SalkTheme.Typography.microBadge)
                .foregroundStyle(SalkTheme.Colors.accent)
            Text(currentTitle)
                .font(SalkTheme.Typography.label)
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .salkContentCard()
    }

    @ViewBuilder
    private func completedContent(report: EvalRunReport, jsonURL: URL?) -> some View {
        // Hero score card
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .firstTextBaseline) {
                Text(String(format: "%.1f%%", locale: Locale(identifier: "en_US_POSIX"), report.overallScorePercent))
                    .salkTitle(44)
                    .monospacedDigit()
                Spacer()
                VStack(alignment: .trailing, spacing: 2) {
                    Text("\(report.passedCases) / \(report.totalCases) passed")
                        .font(.system(.callout, weight: .semibold))
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    Text(report.environment.backendDevice)
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                }
            }

            HStack(spacing: 8) {
                metaPill(report.environment.modelDisplayName)
                metaPill(report.environment.quantization)
                metaPill("\(report.environment.ramTierGb) GB RAM")
            }

            SalkHairline()

            // 5 Category bars
            VStack(spacing: 10) {
                ForEach(report.categories) { cat in
                    VStack(alignment: .leading, spacing: 4) {
                        HStack {
                            Text(cat.category.displayName)
                                .font(SalkTheme.Typography.caption)
                                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                            Spacer()
                            Text("\(cat.passed)/\(cat.total) · \(String(format: "%.0f%%", locale: Locale(identifier: "en_US_POSIX"), cat.scorePercent))")
                                .font(SalkTheme.Typography.metricMono)
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        }
                        GeometryReader { geo in
                            ZStack(alignment: .leading) {
                                Capsule().fill(SalkTheme.Colors.surfaceSecondary)
                                Capsule()
                                    .fill(categoryColor(for: cat.scorePercent))
                                    .frame(width: max(4, geo.size.width * CGFloat(cat.scorePercent / 100.0)))
                            }
                        }
                        .frame(height: 7)
                    }
                }
            }
        }
        .padding(16)
        .salkContentCard()

        // 4-Metric Speed Strip
        LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 10) {
            speedMetric(
                label: "Decode",
                value: String(format: "%.1f tok/s", locale: Locale(identifier: "en_US_POSIX"), report.speed.avgDecodeTokPerSec)
            )
            speedMetric(
                label: "Prefill",
                value: String(format: "%.1f tok/s", locale: Locale(identifier: "en_US_POSIX"), report.speed.avgPrefillTokPerSec)
            )
            speedMetric(
                label: "Avg TTFT",
                value: String(format: "%.0f ms", locale: Locale(identifier: "en_US_POSIX"), report.speed.avgTtftMs)
            )
            speedMetric(
                label: "Model load",
                value: String(format: "%.2f s", locale: Locale(identifier: "en_US_POSIX"), Double(report.speed.modelLoadMs) / 1000.0)
            )
        }

        // Share JSON + Copy Markdown
        HStack(spacing: 10) {
            Button {
                SalkHaptics.tap()
                if let jsonURL {
                    shareItems = [jsonURL]
                } else if let text = controller.latestReportJson() {
                    shareItems = [text]
                }
            } label: {
                Label("Share JSON", systemImage: "square.and.arrow.up")
            }
            .buttonStyle(SalkFilledButtonStyle(.neutral, height: 48))

            Button {
                SalkHaptics.confirm()
                if let md = controller.latestReportMarkdown() {
                    UIPasteboard.general.string = md
                    copiedMarkdown = true
                    Task {
                        try? await Task.sleep(for: .seconds(2))
                        copiedMarkdown = false
                    }
                }
            } label: {
                Label(copiedMarkdown ? "Copied!" : "Copy Markdown", systemImage: copiedMarkdown ? "checkmark" : "doc.on.doc")
            }
            .buttonStyle(SalkFilledButtonStyle(.outline, height: 48))
        }

        // Expandable per-case breakdown
        DisclosureGroup(isExpanded: $isCasesExpanded) {
            VStack(spacing: 8) {
                ForEach(report.cases) { item in
                    VStack(alignment: .leading, spacing: 4) {
                        HStack(alignment: .top, spacing: 8) {
                            Image(systemName: item.passed ? "checkmark.circle.fill" : "xmark.circle.fill")
                                .foregroundStyle(item.passed ? SalkTheme.Colors.success : SalkTheme.Colors.danger)
                                .padding(.top, 2)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(item.title)
                                    .font(.system(.callout, weight: .medium))
                                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                                Text("\(item.category.displayName) · \(String(format: "%.1f tok/s", locale: Locale(identifier: "en_US_POSIX"), item.decodeTokPerSec))")
                                    .font(SalkTheme.Typography.metricMono)
                                    .foregroundStyle(SalkTheme.Colors.inkTertiary)
                            }
                        }
                        if !item.failureReasons.isEmpty {
                            ForEach(item.failureReasons, id: \.self) { reason in
                                Text("• \(reason)")
                                    .font(SalkTheme.Typography.caption)
                                    .foregroundStyle(SalkTheme.Colors.danger)
                                    .padding(.leading, 26)
                            }
                        }
                    }
                    .padding(12)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .salkContentCard(cornerRadius: 12)
                }
            }
            .padding(.top, 8)
        } label: {
            Text("Per-case results (\(report.cases.count))")
                .font(.system(.callout, weight: .semibold))
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
        }
        .padding(16)
        .salkContentCard()
    }

    private func categoryColor(for percent: Double) -> Color {
        if percent >= 80 { return SalkTheme.Colors.success }
        if percent >= 50 { return SalkTheme.Colors.loadingYellow }
        return SalkTheme.Colors.danger
    }

    private func speedMetric(label: String, value: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label)
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
            Text(value)
                .font(.system(.callout, design: .monospaced).weight(.semibold))
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .salkContentCard(cornerRadius: 14)
    }

    private func metaPill(_ text: String) -> some View {
        Text(text)
            .font(SalkTheme.Typography.microBadge)
            .foregroundStyle(SalkTheme.Colors.inkSecondary)
            .lineLimit(1)
            .padding(.horizontal, 9)
            .padding(.vertical, 4)
            .background(Capsule().fill(SalkTheme.Colors.surfaceSecondary))
    }
}
