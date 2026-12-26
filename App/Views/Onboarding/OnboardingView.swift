import SalkCore
import SwiftUI

/// First run: what Salk is, the download as a sunrise, and the proof that it works offline.
struct OnboardingView: View {
    @Bindable var modelManager: ModelManagerViewModel
    /// The best chat model for this iPhone.
    let recommendedChatModel: ModelDescriptor
    let deviceBenchmark: DeviceBenchmarkResult?
    let isRunningDeviceCheck: Bool
    let contextMemoryMode: ContextMemoryMode
    let onRunDeviceCheck: @MainActor () async -> Void
    let onSelectContextMode: @MainActor (ContextMemoryMode) -> Void
    /// Receives the question picked during the download, if any.
    let onComplete: @MainActor (String?) -> Void

    private enum Step { case welcome, phoneCheck, move, sunrise, ready }

    private enum InfoSheet: Identifiable {
        case whyFree, contents
        var id: Self { self }
    }

    @State private var step: Step
    @State private var pack: [ModelDescriptor]
    @State private var pickedQuestion: String?
    @State private var customQuestion = ""
    @State private var sheet: InfoSheet?
    @State private var isAskingAboutMobileData = false
    @FocusState private var isWriting: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize

    init(
        modelManager: ModelManagerViewModel,
        recommendedChatModel: ModelDescriptor,
        deviceBenchmark: DeviceBenchmarkResult? = nil,
        isRunningDeviceCheck: Bool = false,
        contextMemoryMode: ContextMemoryMode = .autoFastRam,
        onRunDeviceCheck: @escaping @MainActor () async -> Void = {},
        onSelectContextMode: @escaping @MainActor (ContextMemoryMode) -> Void = { _ in },
        onComplete: @escaping @MainActor (String?) -> Void
    ) {
        self.modelManager = modelManager
        self.recommendedChatModel = recommendedChatModel
        self.deviceBenchmark = deviceBenchmark
        self.isRunningDeviceCheck = isRunningDeviceCheck
        self.contextMemoryMode = contextMemoryMode
        self.onRunDeviceCheck = onRunDeviceCheck
        self.onSelectContextMode = onSelectContextMode
        self.onComplete = onComplete

        // The app may have been closed halfway through the download.
        let pending = modelManager.pendingDownloadIDs.compactMap(ModelCatalog.model(id:))
        let chatModel = pending.first { $0.category == .chat } ?? recommendedChatModel
        _pack = State(initialValue: [chatModel] + ModelCatalog.voicePack)
        _step = State(initialValue: pending.isEmpty ? .welcome : .sunrise)
    }

    private var progress: DownloadPackProgress { modelManager.progress(of: pack) }

    /// What to ask first: the person's own words win over a suggestion.
    private var question: String? {
        let custom = customQuestion.trimmingCharacters(in: .whitespacesAndNewlines)
        return custom.isEmpty ? pickedQuestion : custom
    }

    var body: some View {
        GeometryReader { proxy in
            // The design is drawn on an 844-point-tall screen.
            let height = proxy.size.height + proxy.safeAreaInsets.top + proxy.safeAreaInsets.bottom
            let scale = min(1.1, height / 844)
            ZStack {
                sun(width: proxy.size.width, scale: scale)
                    .ignoresSafeArea()

                Group {
                    switch step {
                    case .welcome: welcome
                    case .phoneCheck: phoneCheck(top: 292 * scale - proxy.safeAreaInsets.top)
                    case .move: move(top: 318 * scale - proxy.safeAreaInsets.top)
                    case .sunrise: sunrise(top: 340 * scale - proxy.safeAreaInsets.top)
                    case .ready: ready
                    }
                }
                .frame(maxWidth: 520)
                .frame(maxWidth: .infinity)
                .transition(.opacity)
            }
        }
        .dynamicTypeSize(...DynamicTypeSize.accessibility3)
        .background(SalkTheme.Colors.canvas)
        .ignoresSafeArea(.keyboard, edges: step == .sunrise ? [] : .bottom)
        .sheet(item: $sheet) { sheet in
            switch sheet {
            case .whyFree: WhyFreeSheet()
            case .contents: DownloadContentsSheet(models: pack)
            }
        }
        .onChange(of: modelManager.isOffline) { _, isOffline in
            if !isOffline, step == .move { isAskingAboutMobileData = false }
        }
    }

    private func go(to next: Step) {
        withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.35)) { step = next }
    }

    // MARK: - Sun

    /// One sun for the whole onboarding: it moves from step to step instead of being replaced.
    private func sun(width: CGFloat, scale: CGFloat) -> some View {
        let middle = width / 2
        let fraction = progress.fraction
        let isStill = step == .sunrise && (progress.isStopped || modelManager.isWaitingForWiFi)
        let mode: SunMode
        var y: CGFloat
        var radius: CGFloat = 132
        var horizon: CGFloat?
        var glow = 0.0

        switch step {
        case .welcome:
            mode = .idle
            y = 291
        case .phoneCheck:
            mode = isRunningDeviceCheck ? .thinking : .idle
            y = 185
            radius = 86
            glow = isRunningDeviceCheck ? 0.65 : 0.35
        case .move:
            mode = .idle
            y = 351
            horizon = 270
            glow = 0.55
        case .sunrise:
            mode = isStill ? .still : .idle
            y = 408 - fraction * 228
            radius = 120
            horizon = 300
            glow = isStill ? 0 : 0.35 + 0.65 * fraction
        case .ready:
            mode = modelManager.isOffline ? .speaking : .idle
            y = 258
            glow = modelManager.isOffline ? 1 : 0
        }
        if typeSize.isAccessibilitySize, horizon == nil {
            // Very large words need the room: the sun makes way for them.
            radius = 56
            y = 124
        }
        return SunView(
            mode: mode,
            radius: radius * scale,
            center: CGPoint(x: middle, y: y * scale),
            horizon: horizon.map { $0 * scale },
            glow: glow
        )
    }

    // MARK: - 1. Welcome

    private var welcome: some View {
        VStack(alignment: .leading, spacing: 0) {
            Spacer(minLength: 0)
            Text("The AI that never leaves your phone")
                .salkTitle(38)
                .padding(.bottom, 14)
            lead("Ask, write, talk. It's free, there's no account, and what you say stays on this iPhone.")
                .padding(.bottom, 30)
            Button("Get started") {
                SalkHaptics.tap()
                go(to: .phoneCheck)
            }
                .buttonStyle(SalkFilledButtonStyle())
            Button("Why is it free?") { sheet = .whyFree }
                .buttonStyle(SalkQuietButtonStyle())
                .padding(.top, 4)
        }
        .padding(.horizontal, 28)
    }

    // MARK: - 1b. Phone Check

    private func phoneCheck(top: CGFloat) -> some View {
        StepLayout(top: top) {
            if isRunningDeviceCheck || deviceBenchmark == nil {
                Text("Checking your iPhone")
                    .salkTitle(32)
                lead("Taking a quick look at your chip, memory, and storage so Salk picks the smoothest offline setup.")
                HStack(spacing: 10) {
                    ProgressView().tint(SalkTheme.Colors.accent)
                    Text("Running quick local check…")
                        .font(SalkTheme.Typography.caption)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                }
                .padding(.top, 8)
            } else if let bench = deviceBenchmark {
                HStack(spacing: 8) {
                    Text(bench.tier.displayName)
                        .font(SalkTheme.Typography.microBadge)
                        .foregroundStyle(SalkTheme.Colors.onAccent)
                        .padding(.horizontal, 9)
                        .padding(.vertical, 3)
                        .background(Capsule().fill(SalkTheme.Colors.accent))
                    Text(bench.acceleratorClass.displayName)
                        .font(SalkTheme.Typography.microBadge)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        .padding(.horizontal, 9)
                        .padding(.vertical, 3)
                        .background(Capsule().fill(SalkTheme.Colors.surface))
                }
                Text(bench.summaryHeadline)
                    .salkTitle(28)
                lead(bench.summaryBody)

                VStack(alignment: .leading, spacing: 8) {
                    Text("Chat style")
                        .font(SalkTheme.Typography.caption.weight(.semibold))
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        .padding(.top, 4)

                    HStack(spacing: 10) {
                        contextOptionPill(
                            title: "Fast & responsive",
                            subtitle: "Recommended",
                            isSelected: contextMemoryMode != .autoExtendedSsd
                        ) {
                            SalkHaptics.select()
                            onSelectContextMode(.autoFastRam)
                        }
                        contextOptionPill(
                            title: "Extra-long chats",
                            subtitle: "Disk-assisted",
                            isSelected: contextMemoryMode == .autoExtendedSsd
                        ) {
                            SalkHaptics.select()
                            onSelectContextMode(.autoExtendedSsd)
                        }
                    }
                }
            }
        } footer: {
            Button("Continue") {
                SalkHaptics.tap()
                if let bench = deviceBenchmark {
                    pack = [bench.recommendedModel] + ModelCatalog.voicePack
                }
                go(to: .move)
            }
            .buttonStyle(SalkFilledButtonStyle())
            .disabled(isRunningDeviceCheck)

            Button("Skip for now") {
                SalkHaptics.tap()
                go(to: .move)
            }
            .buttonStyle(SalkQuietButtonStyle())
        }
        .overlay(alignment: .topLeading) {
            Button { go(to: .welcome) } label: {
                Image(systemName: "chevron.left").fontWeight(.semibold)
            }
            .buttonStyle(SalkIconButtonStyle())
            .accessibilityLabel("Back")
            .padding(.leading, 12)
        }
        .task {
            if deviceBenchmark == nil {
                await onRunDeviceCheck()
            }
        }
    }

    private func contextOptionPill(
        title: String,
        subtitle: String,
        isSelected: Bool,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 3) {
                Text(title)
                    .font(.system(.footnote, weight: .semibold))
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    .lineLimit(1)
                Text(subtitle)
                    .font(SalkTheme.Typography.microBadge)
                    .foregroundStyle(isSelected ? SalkTheme.Colors.accent : SalkTheme.Colors.inkSecondary)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(SalkTheme.Colors.surface)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .strokeBorder(isSelected ? SalkTheme.Colors.accent : SalkTheme.Colors.hairline, lineWidth: isSelected ? 2 : 1)
            )
        }
        .buttonStyle(.plain)
    }

    // MARK: - 2. The download, explained

    /// What is still missing: some of it may already be on this iPhone.
    private var packSize: String {
        ByteFormatting.formatShort(pack.filter { !modelManager.isInstalled($0) }.reduce(0) { $0 + $1.downloadSize })
    }

    /// The best chat model that fits, when the recommended one doesn't.
    private var smallerPack: [ModelDescriptor]? {
        ModelCatalog.chatModels
            .filter { $0.downloadSize < recommendedChatModel.downloadSize }
            .sorted { $0.downloadSize > $1.downloadSize }
            .map { [$0] + ModelCatalog.voicePack }
            .first(where: modelManager.hasRoom)
    }

    private func move(top: CGFloat) -> some View {
        let recommendedPack = [recommendedChatModel] + ModelCatalog.voicePack
        return StepLayout(top: top) {
            if !modelManager.hasRoom(for: recommendedPack) {
                noRoom(needed: recommendedPack)
            } else if isAskingAboutMobileData || (modelManager.isOnMobileData && !modelManager.allowsMobileData) {
                Text("You're on mobile data").salkTitle(32)
                lead("Salk is a \(packSize) download, enough to use up some monthly plans. Connect to Wi-Fi and it starts by itself.")
            } else {
                Text("Salk moves into your iPhone").salkTitle(32)
                lead("Other assistants send your words to a company's computers. Salk downloads once, then does everything here, without internet.")
                VStack(spacing: 0) {
                    factRow(packSize, "like a film in HD")
                    factRow("A few minutes", "on a good Wi-Fi")
                }
                .padding(.top, 6)
                if modelManager.isOffline {
                    Text("You're offline now. Connect to Wi-Fi to start.")
                        .foregroundStyle(SalkTheme.Colors.danger)
                }
            }
        } footer: {
            if !modelManager.hasRoom(for: recommendedPack) {
                if let smallerPack {
                    Button("Download the smaller Salk") {
                        pack = smallerPack
                        startDownload()
                    }
                    .buttonStyle(SalkFilledButtonStyle())
                }
                Button("I'll free up space first") { go(to: .welcome) }
                    .buttonStyle(SalkQuietButtonStyle())
            } else if modelManager.isOnMobileData && !modelManager.allowsMobileData {
                Button("Wait for Wi-Fi") { startDownload() }
                    .buttonStyle(SalkFilledButtonStyle())
                Button("Use mobile data anyway") { startDownload(allowMobileData: true) }
                    .buttonStyle(SalkQuietButtonStyle())
            } else {
                Button("Download Salk") { startDownload() }
                    .buttonStyle(SalkFilledButtonStyle())
                    .disabled(modelManager.isOffline)
                Button("What am I downloading?") { sheet = .contents }
                    .buttonStyle(SalkQuietButtonStyle())
            }
        }
        .overlay(alignment: .topLeading) {
            Button { go(to: .welcome) } label: {
                Image(systemName: "chevron.left").fontWeight(.semibold)
            }
            .buttonStyle(SalkIconButtonStyle())
            .accessibilityLabel("Back")
            .padding(.leading, 12)
        }
        .task {
            await modelManager.refresh()
            if progress.isComplete { go(to: .ready) }
        }
    }

    @ViewBuilder
    private func noRoom(needed recommendedPack: [ModelDescriptor]) -> some View {
        Text(smallerPack == nil ? "Not enough room for Salk" : "Not enough room for the full Salk")
            .salkTitle(32)
        lead(
            smallerPack == nil
                ? "Free up some space, for example by deleting old videos, then come back."
                : "There's a smaller one that fits. It does the same things, with simpler answers."
        )
        VStack(spacing: 0) {
            factRow("Free on this iPhone", ByteFormatting.formatShort(modelManager.storageSummary.freeDiskBytes))
            factRow("Full Salk needs", ByteFormatting.formatShort(modelManager.requiredBytes(for: recommendedPack)))
            if let smallerPack {
                factRow("Smaller Salk needs", ByteFormatting.formatShort(modelManager.requiredBytes(for: smallerPack)))
            }
        }
        .padding(.top, 6)
    }

    private func startDownload(allowMobileData: Bool = false) {
        go(to: .sunrise)
        Task { await modelManager.requestDownloads(pack, allowMobileData: allowMobileData) }
    }

    // MARK: - 3. Sunrise

    private static let questions = [
        "How do I ask my boss for a raise?",
        "What can I cook with eggs and rice?",
        "Help me turn down a wedding invite"
    ]

    private func sunrise(top: CGFloat) -> some View {
        let progress = progress
        return StepLayout(top: isWriting ? 24 : top) {
            HStack(alignment: .firstTextBaseline, spacing: 12) {
                // Never shows 100% before the files have been checked.
                Text("\(progress.isComplete ? 100 : min(99, Int(progress.fraction * 100)))%")
                    .salkTitle(52)
                    .monospacedDigit()
                    .contentTransition(.numericText())
                Spacer(minLength: 0)
                Text(sunriseStatus(progress))
                    .font(SalkTheme.Typography.messageBody)
                    .monospacedDigit()
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    .multilineTextAlignment(.trailing)
            }
            .accessibilityElement(children: .combine)

            if modelManager.isWaitingForWiFi {
                Text("Waiting for Wi-Fi").salkTitle(28).padding(.top, 12)
                lead("The download starts by itself as soon as you're connected. You can close Salk and come back.")
            } else if progress.isStopped {
                stoppedText(progress)
            } else {
                questionPicker
            }
        } footer: {
            if modelManager.isWaitingForWiFi {
                Button("Use mobile data anyway") { startDownload(allowMobileData: true) }
                    .buttonStyle(SalkFilledButtonStyle(.outline))
            } else if progress.isStopped {
                Button("Try again") { startDownload() }
                    .buttonStyle(SalkFilledButtonStyle())
                    .disabled(modelManager.isOffline)
                if modelManager.hasInstalledChatModel {
                    Button("Start without voice") { go(to: .ready) }
                        .buttonStyle(SalkQuietButtonStyle())
                }
            } else if progress.isComplete {
                Button("Continue") {
                    isWriting = false
                    go(to: .ready)
                }
                .buttonStyle(SalkFilledButtonStyle())
            } else if !isWriting {
                Text("Keep Salk open. The screen stays on by itself until it's done.")
                    .font(SalkTheme.Typography.caption)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.bottom, 8)
            }
        }
    }

    private func sunriseStatus(_ progress: DownloadPackProgress) -> String {
        if progress.isComplete { return "Salk is ready" }
        if modelManager.isWaitingForWiFi { return "Not started" }
        if progress.isStopped { return "Stopped" }
        return DownloadText.remaining(progress)
    }

    @ViewBuilder
    private func stoppedText(_ progress: DownloadPackProgress) -> some View {
        Text(modelManager.isOffline ? "The connection dropped" : "The download stopped")
            .salkTitle(28)
            .padding(.top, 12)
        let problem = modelManager.diskWarningMessage ?? (modelManager.isOffline ? nil : modelManager.errorMessage)
        if let problem { lead(problem) }
        // Right after reopening the app the amount isn't known yet.
        let kept = progress.downloadedBytes > 1_000_000
            ? "Salk kept the first \(ByteFormatting.formatShort(progress.downloadedBytes)) and carries on from there"
            : "Salk carries on from where it stopped"
        lead("Nothing is lost. \(kept)\(modelManager.isOffline ? " as soon as you're back online." : ".")")
    }

    private var questionPicker: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Meanwhile, what will you ask first?")
                .salkTitle(20)
                .padding(.top, 10)
                .padding(.bottom, 6)
            ForEach(Self.questions, id: \.self) { suggestion in
                let isPicked = question == suggestion
                Button {
                    isWriting = false
                    customQuestion = ""
                    pickedQuestion = isPicked ? nil : suggestion
                } label: {
                    HStack(spacing: 12) {
                        Text(suggestion)
                            .font(SalkTheme.Typography.label)
                            .multilineTextAlignment(.leading)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        Circle()
                            .fill(isPicked ? SalkTheme.Colors.accent : .clear)
                            .frame(width: 12, height: 12)
                    }
                    .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                    .frame(minHeight: 52)
                    .background(field.fill(SalkTheme.Colors.surface))
                    .overlay(field.strokeBorder(isPicked ? SalkTheme.Colors.accent : .clear, lineWidth: 2))
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(isPicked ? .isSelected : [])
            }
            TextField(
                "Write your own question",
                text: $customQuestion,
                prompt: Text("Or write your own").foregroundStyle(SalkTheme.Colors.inkTertiary)
            )
            .font(SalkTheme.Typography.label)
            .foregroundStyle(SalkTheme.Colors.inkPrimary)
            .tint(SalkTheme.Colors.accent)
            .focused($isWriting)
            .submitLabel(.done)
            .padding(.horizontal, 16)
            .frame(minHeight: 52)
            .overlay(
                field.strokeBorder(
                    customQuestion.isEmpty ? SalkTheme.Colors.hairline : SalkTheme.Colors.accent,
                    lineWidth: customQuestion.isEmpty ? 1 : 2
                )
            )
        }
    }

    private var field: RoundedRectangle {
        RoundedRectangle(cornerRadius: SalkTheme.Layout.cardRadius, style: .continuous)
    }

    // MARK: - 4. The proof

    private var ready: some View {
        let isOffline = modelManager.isOffline
        return VStack(alignment: .leading, spacing: 0) {
            Spacer(minLength: 0)
            Text(isOffline ? "You're offline.\nSalk still works." : "Salk is in.\nNow cut the internet.")
                .salkTitle(34)
                .padding(.bottom, 14)
            lead(
                isOffline
                    ? "It works exactly like this when you're online, too. There's nobody on the other end."
                    : "Don't take our word for it. Open Control Center, turn on Airplane Mode, and Salk will still answer you."
            )
            .padding(.bottom, 24)

            HStack(spacing: 14) {
                Image(systemName: isOffline ? "wifi.slash" : "wifi")
                    .frame(width: 24)
                Text("Internet")
                Spacer()
                Text(isOffline ? "Off" : "On")
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
            }
            .font(SalkTheme.Typography.messageBody)
            .foregroundStyle(SalkTheme.Colors.inkPrimary)
            .padding(.horizontal, 16)
            .frame(minHeight: 60)
            .background(field.fill(SalkTheme.Colors.surface))
            .overlay(field.strokeBorder(isOffline ? SalkTheme.Colors.accent : .clear, lineWidth: 2))
            .accessibilityElement(children: .combine)
            .padding(.bottom, 12)

            Button(question == nil ? "Start chatting" : "See my answer") { onComplete(question) }
                .buttonStyle(SalkFilledButtonStyle(isOffline ? .primary : .outline))
        }
        .padding(.horizontal, 28)
        .padding(.bottom, 8)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.3), value: isOffline)
    }

    // MARK: - Pieces

    private func lead(_ text: String) -> some View {
        Text(text)
            .font(SalkTheme.Typography.messageBody)
            .lineSpacing(3)
            .foregroundStyle(SalkTheme.Colors.inkSecondary)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func factRow(_ name: String, _ value: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 16) {
            Text(name).foregroundStyle(SalkTheme.Colors.inkPrimary)
            Spacer(minLength: 0)
            Text(value).foregroundStyle(SalkTheme.Colors.inkSecondary)
        }
        .font(SalkTheme.Typography.messageBody)
        .padding(.vertical, 11)
        .overlay(alignment: .top) { SalkHairline() }
        .accessibilityElement(children: .combine)
    }
}

/// Content that starts under the sun and scrolls when it has to, with the buttons always in reach.
private struct StepLayout<Content: View, Footer: View>: View {
    let top: CGFloat
    @ViewBuilder let content: Content
    @ViewBuilder let footer: Footer

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) { content }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 28)
                    .padding(.bottom, 12)
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollDismissesKeyboard(.interactively)
            .padding(.top, max(0, top))

            VStack(spacing: 4) { footer }
                .padding(.horizontal, 28)
                .padding(.top, 8)
        }
    }
}

private struct DownloadContentsSheet: View {
    let models: [ModelDescriptor]
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        SalkSheet("What's in the download") {
            Text("Three open models. Your iPhone checks each file before using it.")
            VStack(spacing: 0) {
                ForEach(models) { model in
                    HStack(alignment: .firstTextBaseline, spacing: 12) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(model.category.displayName)
                            Text(model.displayName)
                                .font(SalkTheme.Typography.metricMono)
                                .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        }
                        Spacer(minLength: 0)
                        Text(model.shortSize)
                    }
                    .padding(.vertical, 12)
                    .overlay(alignment: .top) { SalkHairline() }
                    .accessibilityElement(children: .combine)
                }
            }
            Text("Voice works in English for now. You can swap or delete models later in Settings.")
                .font(SalkTheme.Typography.caption)
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
            Button("Got it") { dismiss() }
                .buttonStyle(SalkFilledButtonStyle(.neutral))
                .padding(.top, 14)
        }
    }
}
