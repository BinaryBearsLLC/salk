import SalkCore
import SwiftUI

/// Salk's animated sun.
///
/// Changes of mode and position are eased, so the same view can rise over the horizon,
/// shrink or start speaking without ever jumping. With Reduce Motion it stays still.
public struct SunView: View {
    private let mode: SunMode
    private let radius: CGFloat
    private let center: CGPoint?
    private let horizon: CGFloat?
    private let glow: Double
    private let level: Double?
    private let isAnimated: Bool

    @State private var engine = SunEngine()
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.displayScale) private var displayScale

    /// - Parameters:
    ///   - center: Position in the view. `nil` makes the view as big as the disc and centres it.
    ///   - horizon: Height of the horizon, for the sunrise.
    ///   - level: Live sound level (0...1).
    ///   - isAnimated: Pass `false` for suns that only mark a past message.
    public init(
        mode: SunMode,
        radius: CGFloat,
        center: CGPoint? = nil,
        horizon: CGFloat? = nil,
        glow: Double = 0,
        level: Double? = nil,
        isAnimated: Bool = true
    ) {
        self.mode = mode
        self.radius = radius
        self.center = center
        self.horizon = horizon
        self.glow = glow
        self.level = level
        self.isAnimated = isAnimated
    }

    private var cell: Double {
        let ideal = DitheredSun.cellSize(forRadius: Double(radius))
        let scale = Double(max(1, displayScale))
        return max(1, (ideal * scale).rounded()) / scale
    }

    /// Side of a view that holds only the disc, with its centre on the pixel grid.
    private var compactSide: CGFloat {
        CGFloat((Double(radius) * 1.06 / cell).rounded(.up) * cell * 2)
    }

    public var body: some View {
        let moves = isAnimated && !reduceMotion
        TimelineView(.animation(minimumInterval: 1 / 24, paused: !moves)) { timeline in
            GeometryReader { proxy in
                let frame = engine.frame(
                    at: timeline.date,
                    target: pose(in: proxy.size),
                    mode: mode,
                    level: level,
                    moves: moves
                )
                SunCanvas(frame: frame, cell: cell)
            }
        }
        .frame(
            width: center == nil ? compactSide : nil,
            height: center == nil ? compactSide : nil
        )
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    private func pose(in size: CGSize) -> SunPose {
        SunPose(
            x: Double(center?.x ?? size.width / 2),
            y: Double(center?.y ?? size.height / 2),
            radius: Double(radius),
            horizon: Double(horizon ?? size.height + radius * 2),
            horizonOpacity: horizon == nil ? 0 : 1,
            glow: glow
        )
    }
}

private struct SunCanvas: View {
    let frame: SunFrame
    let cell: Double

    var body: some View {
        Canvas { context, size in
            var ink = Path()
            var solar = Path()
            let runs = DitheredSun.runs(
                for: frame,
                width: Double(size.width),
                height: Double(size.height),
                cell: cell
            )
            for run in runs {
                let rect = CGRect(
                    x: Double(run.column) * cell,
                    y: Double(run.row) * cell,
                    width: Double(run.length) * cell,
                    height: cell
                )
                if run.isSolar { solar.addRect(rect) } else { ink.addRect(rect) }
            }
            context.fill(ink, with: .color(SalkTheme.Colors.inkPrimary))
            context.fill(solar, with: .color(SalkTheme.Colors.accent))

            if frame.pose.horizonOpacity > 0.02 {
                let line = CGRect(x: 0, y: frame.pose.horizon.rounded(), width: Double(size.width), height: 1)
                context.fill(
                    Path(line),
                    with: .color(SalkTheme.Colors.inkPrimary.opacity(0.28 * frame.pose.horizonOpacity))
                )
            }
        }
    }
}

/// Remembers where the sun was, so that every change starts from there.
@MainActor
private final class SunEngine {
    private var pose: SunPose?
    private var mode: SunMode = .idle
    private var previousMode: SunMode = .idle
    private var mix = 1.0
    private var time = DitheredSun.restingTime
    private var level: Double?
    private var lastDate: Date?

    func frame(at date: Date, target: SunPose, mode newMode: SunMode, level targetLevel: Double?, moves: Bool) -> SunFrame {
        guard moves, let current = pose, let lastDate else {
            pose = target
            mode = newMode
            previousMode = newMode
            mix = 1
            level = targetLevel
            self.lastDate = date
            return SunFrame(pose: target, mode: newMode, time: time, level: targetLevel)
        }

        let elapsed = min(0.12, max(0, date.timeIntervalSince(lastDate)))
        self.lastDate = date
        time += elapsed
        if newMode != mode {
            previousMode = mode
            mode = newMode
            mix = 0
        }
        mix = min(1, mix + elapsed * 2.6)
        let eased = current.eased(toward: target, by: 1 - exp(-elapsed * 5.2))
        pose = eased
        if let targetLevel {
            let from = level ?? targetLevel
            level = from + (targetLevel - from) * (1 - exp(-elapsed * 14))
        } else {
            level = nil
        }
        return SunFrame(pose: eased, mode: mode, previousMode: previousMode, mix: mix, time: time, level: level)
    }
}

/// Small disc that fills up with orange pixels as the chat gets long.
public struct ContextDiscView: View {
    private let fraction: Double
    private let diameter: CGFloat

    @Environment(\.displayScale) private var displayScale

    public init(fraction: Double, diameter: CGFloat = 20) {
        self.fraction = min(1, max(0, fraction))
        self.diameter = diameter
    }

    public var body: some View {
        Canvas { context, size in
            let scale = Double(max(1, displayScale))
            let cell = (2 * scale).rounded() / scale
            let count = Int((Double(size.width) / cell).rounded(.down))
            let middle = Double(count) / 2
            let level = Double(count) * (1 - fraction)
            var empty = Path()
            var full = Path()
            for row in 0..<count {
                for column in 0..<count {
                    let dx = Double(column) + 0.5 - middle
                    let dy = Double(row) + 0.5 - middle
                    guard (dx * dx + dy * dy).squareRoot() <= middle else { continue }
                    let rect = CGRect(x: Double(column) * cell, y: Double(row) * cell, width: cell, height: cell)
                    if Double(row) + 0.5 >= level {
                        full.addRect(rect)
                    } else if DitheredSun.threshold(column: column, row: row) < 0.45 {
                        empty.addRect(rect)
                    }
                }
            }
            context.fill(empty, with: .color(SalkTheme.Colors.inkSecondary))
            context.fill(full, with: .color(SalkTheme.Colors.accent))
        }
        .frame(width: diameter, height: diameter)
        .accessibilityHidden(true)
    }
}
