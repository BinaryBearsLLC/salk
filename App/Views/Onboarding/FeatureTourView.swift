import SalkCore
import SwiftUI

/// Interactive 6-slide Solar Feature Tour introducing Salk's offline capabilities in plain language.
struct FeatureTourView: View {
    @Bindable var appViewModel: AppViewModel

    @State private var page = 0
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private let totalPages = 6

    var body: some View {
        VStack(spacing: 0) {
            topBar

            TabView(selection: $page) {
                tourSlide(
                    icon: "lock.shield.fill",
                    title: "Private by design",
                    subtitle: "Every message, voice turn, and memory stays right on this iPhone. Zero servers, zero tracking, even in Airplane Mode.",
                    highlights: [
                        "Works 100% offline once downloaded",
                        "No account, no subscription, no ads",
                        "Open-source code anyone can inspect",
                    ],
                    useSun: true
                )
                .tag(0)

                tourSlide(
                    icon: "sparkles",
                    title: "Ask, write, think longer",
                    subtitle: "Turn on Think longer when you want Salk to reason step-by-step on hard problems, or keep it off for fast everyday replies.",
                    highlights: [
                        "Tap More ideas anytime on a new chat",
                        "Optional live web lookup — only if you allow it",
                        "Clean Markdown, code blocks, and one-tap copy",
                    ]
                )
                .tag(1)

                tourSlide(
                    icon: "waveform",
                    title: "Talk hands-free",
                    subtitle: "Tap the orange waveform to have a natural back-and-forth voice conversation, or tap the mic to dictate.",
                    highlights: [
                        "10 local voices you can audition in Settings",
                        "Pick your Speaking speed and Listening pause",
                        "Read any reply aloud sentence by sentence",
                    ]
                )
                .tag(2)

                tourSlide(
                    icon: "book.closed.fill",
                    title: "Personal memory & manuals",
                    subtitle: "Salk can remember personal preferences across chats — and search your own PDFs, notes, or .salkpack guides offline.",
                    highlights: [
                        "Inspect or delete any saved fact in Settings",
                        "Import PDF, Markdown, TXT, or .salkpack manuals",
                        "Share portable .salkpack bundles with one tap",
                    ]
                )
                .tag(3)

                tourSlide(
                    icon: "folder.fill",
                    title: "Stay organized",
                    subtitle: "Group conversations into projects with Solar color accents and icons, and filter or search everything locally.",
                    highlights: [
                        "Long-press any chat in the drawer to organize it",
                        "Filter by project right from the top of your drawer",
                        "Everything stays local — delete a chat and it's gone",
                    ]
                )
                .tag(4)

                chatStyleSlide
                    .tag(5)
            }
            .tabViewStyle(.page(indexDisplayMode: .never))

            footer
        }
        .background(SalkTheme.Colors.canvas)
    }

    private var topBar: some View {
        HStack {
            Text("\(page + 1) of \(totalPages)")
                .font(SalkTheme.Typography.caption)
                .monospacedDigit()
                .foregroundStyle(SalkTheme.Colors.inkSecondary)
            Spacer()
            Button("Skip") {
                SalkHaptics.tap()
                appViewModel.completeFeatureTour()
            }
            .font(SalkTheme.Typography.label)
            .foregroundStyle(SalkTheme.Colors.inkSecondary)
            .frame(minHeight: SalkTheme.Layout.touchTarget)
        }
        .padding(.horizontal, 24)
        .padding(.top, 8)
    }

    private func tourSlide(
        icon: String,
        title: String,
        subtitle: String,
        highlights: [String],
        useSun: Bool = false
    ) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                HStack {
                    Spacer()
                    if useSun {
                        SunView(mode: .idle, radius: 64)
                            .frame(width: 140, height: 140)
                    } else {
                        SalkIconBadge(
                            systemName: icon,
                            tint: SalkTheme.Colors.accent,
                            background: SalkTheme.Colors.surface,
                            size: 84
                        )
                    }
                    Spacer()
                }
                .padding(.top, 16)
                .padding(.bottom, 8)

                Text(title)
                    .salkTitle(32)

                Text(subtitle)
                    .font(SalkTheme.Typography.messageBody)
                    .lineSpacing(3)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    .fixedSize(horizontal: false, vertical: true)

                VStack(alignment: .leading, spacing: 12) {
                    ForEach(highlights, id: \.self) { point in
                        HStack(alignment: .top, spacing: 10) {
                            Circle()
                                .fill(SalkTheme.Colors.accent)
                                .frame(width: 7, height: 7)
                                .padding(.top, 7)
                            Text(point)
                                .font(SalkTheme.Typography.label)
                                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                }
                .padding(16)
                .frame(maxWidth: .infinity, alignment: .leading)
                .salkContentCard()
            }
            .padding(.horizontal, 28)
            .padding(.bottom, 16)
        }
        .scrollBounceBehavior(.basedOnSize)
    }

    private var chatStyleSlide: some View {
        let mode = appViewModel.preferences.contextMemoryMode
        return ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                HStack {
                    Spacer()
                    SalkIconBadge(
                        systemName: "bolt.horizontal.circle.fill",
                        tint: SalkTheme.Colors.accent,
                        background: SalkTheme.Colors.surface,
                        size: 76
                    )
                    Spacer()
                }
                .padding(.top, 12)

                Text("Choose your chat style")
                    .salkTitle(32)

                Text("Pick how Salk balances speed and memory length. You can change this anytime in Settings.")
                    .font(SalkTheme.Typography.messageBody)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    .fixedSize(horizontal: false, vertical: true)

                styleCard(
                    title: "Fast & responsive",
                    badge: "Recommended",
                    detail: "Keeps your active chat in fast memory for snappy replies. Ideal for everyday questions and voice.",
                    isSelected: mode == .autoFastRam
                ) {
                    SalkHaptics.select()
                    appViewModel.setContextMemoryMode(.autoFastRam)
                }

                styleCard(
                    title: "Extra-long chats",
                    badge: nil,
                    detail: "Uses your iPhone's storage to hold much longer documents and threads, with slightly slower turn-around.",
                    isSelected: mode == .autoExtendedSsd
                ) {
                    SalkHaptics.select()
                    appViewModel.setContextMemoryMode(.autoExtendedSsd)
                }
            }
            .padding(.horizontal, 28)
            .padding(.bottom, 16)
        }
        .scrollBounceBehavior(.basedOnSize)
    }

    private func styleCard(
        title: String,
        badge: String?,
        detail: String,
        isSelected: Bool,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 8) {
                    Text(title)
                        .font(.system(.body, weight: .semibold))
                        .foregroundStyle(SalkTheme.Colors.inkPrimary)
                    if let badge {
                        Text(badge)
                            .font(SalkTheme.Typography.microBadge)
                            .foregroundStyle(SalkTheme.Colors.onAccent)
                            .lineLimit(1)
                            .fixedSize()
                            .padding(.horizontal, 8)
                            .padding(.vertical, 3)
                            .background(Capsule().fill(SalkTheme.Colors.accent))
                    }
                    Spacer(minLength: 4)
                    Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                        .foregroundStyle(isSelected ? SalkTheme.Colors.accent : SalkTheme.Colors.inkTertiary)
                }
                Text(detail)
                    .font(SalkTheme.Typography.caption)
                    .foregroundStyle(SalkTheme.Colors.inkSecondary)
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                RoundedRectangle(cornerRadius: SalkTheme.Layout.cardRadius, style: .continuous)
                    .fill(SalkTheme.Colors.surface)
            )
            .overlay(
                RoundedRectangle(cornerRadius: SalkTheme.Layout.cardRadius, style: .continuous)
                    .strokeBorder(isSelected ? SalkTheme.Colors.accent : SalkTheme.Colors.hairline, lineWidth: isSelected ? 2 : 1)
            )
        }
        .buttonStyle(.plain)
    }

    private var footer: some View {
        VStack(spacing: 14) {
            HStack(spacing: 8) {
                ForEach(0..<totalPages, id: \.self) { idx in
                    Capsule()
                        .fill(idx == page ? SalkTheme.Colors.accent : SalkTheme.Colors.surfaceSecondary)
                        .frame(width: idx == page ? 22 : 8, height: 8)
                        .animation(reduceMotion ? nil : .snappy(duration: 0.25), value: page)
                }
            }

            HStack(spacing: 12) {
                if page > 0 {
                    Button("Back") {
                        SalkHaptics.tap()
                        withAnimation(reduceMotion ? nil : .snappy(duration: 0.28)) {
                            page -= 1
                        }
                    }
                    .buttonStyle(SalkFilledButtonStyle(.outline, height: 52))
                    .frame(maxWidth: 110)
                }

                Button(page == totalPages - 1 ? "Start using Salk" : "Next") {
                    SalkHaptics.tap()
                    if page == totalPages - 1 {
                        SalkHaptics.confirm()
                        appViewModel.completeFeatureTour()
                    } else {
                        withAnimation(reduceMotion ? nil : .snappy(duration: 0.28)) {
                            page += 1
                        }
                    }
                }
                .buttonStyle(SalkFilledButtonStyle(.primary, height: 52))
            }
        }
        .padding(.horizontal, 28)
        .padding(.top, 8)
        .padding(.bottom, 16)
    }
}
