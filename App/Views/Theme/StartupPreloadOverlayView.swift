import SalkCore
import SwiftUI

/// Non-blocking Solar warm-up overlay shown briefly while local engines preload on launch.
struct StartupPreloadOverlayView: View {
    let state: StartupPreloadState
    let onDismiss: @MainActor () -> Void

    var body: some View {
        ZStack {
            SalkTheme.Colors.canvas.opacity(0.94)
                .ignoresSafeArea()

            VStack(spacing: 20) {
                Spacer()

                SunView(mode: .thinking, radius: 64)
                    .frame(width: 140, height: 140)

                VStack(spacing: 6) {
                    Text("Getting Salk ready")
                        .salkTitle(26)
                    Text(state.currentStepLabel.isEmpty ? "Warming up on this iPhone…" : state.currentStepLabel)
                        .font(SalkTheme.Typography.label)
                        .foregroundStyle(SalkTheme.Colors.inkSecondary)
                        .multilineTextAlignment(.center)
                }

                DownloadProgressBar(fraction: state.progress)
                    .frame(maxWidth: 260)
                    .padding(.top, 4)

                Spacer()

                Button("Open chat now") {
                    SalkHaptics.tap()
                    onDismiss()
                }
                .buttonStyle(SalkQuietButtonStyle())
                .padding(.bottom, 12)
            }
            .padding(.horizontal, 28)
            .frame(maxWidth: 420)
        }
    }
}
