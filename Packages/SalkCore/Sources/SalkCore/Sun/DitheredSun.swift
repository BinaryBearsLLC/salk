import Foundation

/// What Salk is doing, as shown by its sun.
public enum SunMode: String, Sendable, Hashable, CaseIterable {
    case idle
    case listening
    case thinking
    case speaking
    /// Dimmed and motionless: stopped, muted or not available.
    case still
}

/// Where the sun sits inside its canvas. All values are in points.
public struct SunPose: Sendable, Hashable {
    public var x: Double
    public var y: Double
    public var radius: Double
    /// Height of the horizon. Below it the sun is drawn as a reflection.
    public var horizon: Double
    /// 0 hides the horizon line and the reflection, 1 shows them.
    public var horizonOpacity: Double
    /// 0...1 light around the disc.
    public var glow: Double

    public init(
        x: Double,
        y: Double,
        radius: Double,
        horizon: Double = 0,
        horizonOpacity: Double = 0,
        glow: Double = 0
    ) {
        self.x = x
        self.y = y
        self.radius = radius
        self.horizon = horizon
        self.horizonOpacity = horizonOpacity
        self.glow = glow
    }

    /// Moves toward `target` with an exponential ease. `amount` is 0...1.
    public func eased(toward target: SunPose, by amount: Double) -> SunPose {
        func move(_ from: Double, _ to: Double, snap: Double) -> Double {
            let next = from + (to - from) * amount
            return abs(to - next) < snap ? to : next
        }
        return SunPose(
            x: move(x, target.x, snap: 0.3),
            y: move(y, target.y, snap: 0.3),
            radius: move(radius, target.radius, snap: 0.3),
            horizon: move(horizon, target.horizon, snap: 0.3),
            horizonOpacity: move(horizonOpacity, target.horizonOpacity, snap: 0.005),
            glow: move(glow, target.glow, snap: 0.005)
        )
    }
}

/// One moment of the animation, ready to be drawn.
public struct SunFrame: Sendable, Hashable {
    public var pose: SunPose
    public var mode: SunMode
    public var previousMode: SunMode
    /// 0 shows `previousMode`, 1 shows `mode`.
    public var mix: Double
    public var time: Double
    /// Live sound level (0...1) while listening or speaking. `nil` uses a gentle built-in rhythm.
    public var level: Double?

    public init(
        pose: SunPose,
        mode: SunMode,
        previousMode: SunMode? = nil,
        mix: Double = 1,
        time: Double = DitheredSun.restingTime,
        level: Double? = nil
    ) {
        self.pose = pose
        self.mode = mode
        self.previousMode = previousMode ?? mode
        self.mix = mix
        self.time = time
        self.level = level
    }
}

/// A horizontal strip of equally coloured pixels.
public struct SunRun: Sendable, Hashable {
    public let column: Int
    public let row: Int
    public let length: Int
    /// `true` for the orange pixels, `false` for the ink ones.
    public let isSolar: Bool
}

/// Salk's sun, drawn with a 4×4 Bayer dither.
///
/// Every mode fills the same unit disc: the motion lives inside it and the edge stays put,
/// so the sun never changes size when Salk goes from listening to thinking to speaking.
public enum DitheredSun {
    /// The moment used for motionless suns.
    public static let restingTime = 2.4

    /// Below this radius, in points, the sun is an avatar and is drawn with simpler shapes.
    private static let smallRadius = 26.0

    private static let bayer: [[Double]] = [
        [0, 8, 2, 10],
        [12, 4, 14, 6],
        [3, 11, 1, 9],
        [15, 7, 13, 5]
    ]

    /// Threshold (0...1) of the dither matrix at a cell.
    public static func threshold(column: Int, row: Int) -> Double {
        (bayer[row & 3][column & 3] + 0.5) / 16
    }

    /// Pixel size, in points, that suits a radius.
    public static func cellSize(forRadius radius: Double) -> Double {
        if radius < smallRadius { return 1.5 }
        if radius < 60 { return 2 }
        return 3
    }

    /// Pixels to draw for `frame` in a canvas of `width` × `height` points.
    public static func runs(for frame: SunFrame, width: Double, height: Double, cell: Double) -> [SunRun] {
        guard cell > 0, frame.pose.radius > 0, width > 0, height > 0 else { return [] }

        let pose = frame.pose
        let radius = pose.radius
        let time = frame.time
        let amplitude = frame.level.map { 0.2 + 0.8 * min(1, max(0, $0)) }
            ?? (0.55 + 0.35 * sin(time * 5) * cos(time * 2.1))
        let hasHorizon = pose.horizonOpacity > 0.02
        let horizon = hasHorizon ? pose.horizon : height + radius * 2
        let reach = radius * (1.1 + pose.glow * 0.9)
        let depth = min(39, radius * 0.4)
        // At avatar size the matrix is coarse enough to bend the disc into odd shapes (a heart, for one),
        // so small suns mirror it around their centre and stay round.
        let isSmall = radius < smallRadius
        func mirrored(_ index: Int, _ center: Double) -> Int {
            Int(abs((Double(index) + 0.5) * cell - center) / cell) + 2
        }

        let firstColumn = max(0, Int((pose.x - reach) / cell))
        let lastColumn = min(Int((width / cell).rounded(.up)), Int(((pose.x + reach) / cell).rounded(.up)))
        let firstRow = max(0, Int((pose.y - reach) / cell))
        let lowest = max(pose.y + reach, hasHorizon ? horizon + depth : 0)
        let lastRow = min(Int((height / cell).rounded(.up)), Int((lowest / cell).rounded(.up)))
        guard firstColumn < lastColumn, firstRow < lastRow else { return [] }

        var runs: [SunRun] = []
        runs.reserveCapacity(1024)

        for row in firstRow..<lastRow {
            var py = (Double(row) + 0.5) * cell
            var fade = 1.0
            var shift = 0.0
            if py > horizon {
                let below = py - horizon
                if below > depth || row & 1 == 1 { continue }
                fade = 0.75 * (1 - below / depth) * pose.horizonOpacity
                shift = sin(Double(row) * 1.7 + time * 1.6) * below * 0.22
                py = horizon - below * 0.8
            }
            let v = (py - pose.y) / radius

            var runStart = 0
            var runLength = 0
            var runSolar = false
            func closeRun() {
                if runLength > 0 {
                    runs.append(SunRun(column: runStart, row: row, length: runLength, isSolar: runSolar))
                    runLength = 0
                }
            }

            for column in firstColumn..<lastColumn {
                let u = ((Double(column) + 0.5) * cell - pose.x + shift) / radius
                let distance = (u * u + v * v).squareRoot()
                let limit = isSmall
                    ? threshold(column: mirrored(column, pose.x), row: mirrored(row, pose.y))
                    : threshold(column: column, row: row)
                var value = 0.0
                var solar = 0.0

                if distance < 1.1 {
                    let angle = atan2(v, u)
                    (value, solar) = shade(
                        frame.mode, distance: distance, angle: angle, u: u, v: v,
                        time: time, amplitude: amplitude, radius: radius
                    )
                    if frame.mix < 1 {
                        let past = shade(
                            frame.previousMode, distance: distance, angle: angle, u: u, v: v,
                            time: time, amplitude: amplitude, radius: radius
                        )
                        value = past.value + (value - past.value) * frame.mix
                        solar = past.solar + (solar - past.solar) * frame.mix
                    }
                }
                if pose.glow > 0.02, distance > 0.9 {
                    let halo = 0.42 * pose.glow * exp(-(distance - 0.9) * 2.6)
                        * (0.94 + 0.06 * sin(time * 1.7)) - 0.03
                    if halo > value {
                        value = halo
                        solar = 1
                    }
                }

                guard value * fade > limit else {
                    closeRun()
                    continue
                }
                let isSolar = solar > limit * 0.85 + 0.1
                if runLength > 0, isSolar == runSolar {
                    runLength += 1
                } else {
                    closeRun()
                    runStart = column
                    runLength = 1
                    runSolar = isSolar
                }
            }
            closeRun()
        }
        return runs
    }

    /// Brightness and orange weight of one point of the unit disc.
    private static func shade(
        _ mode: SunMode,
        distance: Double,
        angle: Double,
        u: Double,
        v: Double,
        time: Double,
        amplitude: Double,
        radius: Double
    ) -> (value: Double, solar: Double) {
        switch mode {
        case .listening:
            let core = 1 - pow(distance / (0.38 + 0.12 * amplitude), 2.3)
            let wave = sin(distance * 15 + time * 6) * 0.5 + 0.5
            let ring = distance < 1
                ? (1 - pow(distance, 7)) * wave * min(1, max(0, (distance - 0.34) * 5))
                : 0
            return (max(core, ring), ring)

        case .thinking where radius < smallRadius:
            // Two broad arms: the fine lattice below turns to noise at avatar size.
            let arm = sin(distance * 6.5 - time * 4.5 + angle * 2)
            let envelope = distance < 1 ? 1 - pow(distance, 8) : 0
            return (envelope * (arm > -0.15 ? 0.95 : 0.3), arm > 0.35 ? envelope * 1.1 : 0)

        case .thinking:
            let lattice = sin(u * 11.3 + time * 3.2) * cos(v * 11.3 - time * 2.7)
            let spiral = sin(distance * 20 - time * 4.5 + angle * 3)
            let envelope = distance < 1 ? 1 - pow(distance, 5) : 0
            return (
                envelope * (0.28 + 0.8 * ((lattice + spiral) * 0.25 + 0.5)),
                envelope * max(0, spiral) * 0.9
            )

        case .speaking:
            let wobble = (0.045 * sin(angle * 3 + time * 4.2) + 0.03 * cos(angle * 5 - time * 5.8)) * amplitude
            let r = distance / (0.99 + wobble)
            let band = exp(-pow((r - 0.7) * 4, 2)) * 1.2 * (0.6 + 0.5 * amplitude)
            let heart = max(0, 1 - r * (2.3 - amplitude)) * 0.7
            return (1 - pow(r, 2.4), min(1, band + heart))

        case .still:
            return ((1 - pow(distance, 2)) * 0.6, 0)

        case .idle:
            let breath = sin(time * 1.7)
            let r = distance / (1 + 0.02 * breath)
            // Past the edge of the inner disc the base goes negative only after the subtraction, never inside `pow`.
            return (1 - pow(r, 2.2), (1 - pow(r * (1.42 - 0.05 * breath), 2.2)) * 0.9)
        }
    }
}
