import SalkCore
import SwiftUI

/// Progress drawn with the same pixels as the sun.
struct DownloadProgressBar: View {
    let fraction: Double
    var isPaused = false

    private static let cell: CGFloat = 3
    private static let rows = 4

    var body: some View {
        Canvas { context, size in
            let columns = Int(size.width / Self.cell)
            let edge = Double(columns) * min(1, max(0, fraction))
            var full = Path()
            var empty = Path()
            for column in 0..<columns {
                // The last few columns dissolve instead of ending in a straight line.
                let density = min(1, max(0, (edge - Double(column)) / 8))
                for row in 0..<Self.rows {
                    let limit = DitheredSun.threshold(column: column, row: row)
                    let rect = CGRect(
                        x: CGFloat(column) * Self.cell, y: CGFloat(row) * Self.cell,
                        width: Self.cell, height: Self.cell
                    )
                    if density > limit || density >= 1 {
                        full.addRect(rect)
                    } else if limit < 0.2 {
                        empty.addRect(rect)
                    }
                }
            }
            context.fill(empty, with: .color(SalkTheme.Colors.inkTertiary))
            context.fill(full, with: .color(isPaused ? SalkTheme.Colors.inkSecondary : SalkTheme.Colors.accent))
        }
        .frame(height: CGFloat(Self.rows) * Self.cell)
        .accessibilityElement()
        .accessibilityLabel("Download")
        .accessibilityValue("\(Int(fraction * 100)) percent")
    }
}

/// Download wording shared by the onboarding, the chat and the model screen.
enum DownloadText {
    static func remaining(_ progress: DownloadPackProgress) -> String {
        if progress.isComplete { return "Ready" }
        if progress.fraction >= 0.999 { return "Checking the files" }
        guard let seconds = progress.secondsRemaining else { return "Starting" }
        return remaining(seconds: seconds)
    }

    static func remaining(seconds: TimeInterval) -> String {
        let minutes = Int((seconds / 60).rounded(.up))
        if minutes <= 1 { return "Less than a minute left" }
        if minutes < 90 { return "About \(minutes) minutes left" }
        return "About \(Int((seconds / 3600).rounded())) hours left"
    }
}
