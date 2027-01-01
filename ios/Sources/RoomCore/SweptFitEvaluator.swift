import Foundation

/// Checks whether furniture fits, and whether it can be moved from one pose to another without
/// passing through anything.
///
/// Conventions, same as Android's SweptFitEvaluator.kt:
/// - The floor plane is (x, z) with Y up. Positive yaw sends +X toward -Z.
/// - The inward normal of a wall edge with unit tangent (tx, tz) is (tz, -tx).
/// - Anything unknown gives CAUTION. Only confirmed geometry can block or clear.
public struct SweptFitEvaluator {
    static let clearDisabledReason = "CLEAR verdicts are disabled pending validation."
    static let deliveryPathUnchecked = "Delivery path unchecked."

    private static let maxVerificationErrorM = 0.03
    private static let maxVerificationErrorRatio = 0.02
    private static let maxBisectionDepth = 20
    private static let minAngularDisplacementM = 0.001
    private static let doorHalfThicknessM = 0.02
    private static let floorGridStepM = 0.05
    private static let maxFloorTimeSteps = 200
    private static let maxGridSteps = 2000.0

    private let baseClearanceM: Double
    private let clearEnabled: Bool

    public init(baseClearanceM: Double = 0.05, clearEnabled: Bool = true) {
        self.baseClearanceM = baseClearanceM
        self.clearEnabled = clearEnabled
    }

    public func evaluate(_ layout: RoomLayout, _ candidate: Placement) -> FitResult {
        evaluateSweep(layout, from: candidate, to: candidate)
    }

    /// Evaluates a continuous motion in a straight line with a steady turn.
    public func evaluateSweep(_ layout: RoomLayout, from start: Placement, to end: Placement) -> FitResult {
        guard Self.isFinite(start), Self.isFinite(end) else {
            return FitResult(verdict: .blocked, reasons: ["Placement contains non-finite coordinates or bounds."])
        }

        var findings = Findings()
        let margin = baseClearanceM + checkScale(layout.scale, &findings)
        let motion = SweepMotion(start: start, end: end)
        let startBand = HeightBand(start)
        let endBand = HeightBand(end)
        let band = HeightBand(
            bottom: min(startBand.bottom, endBand.bottom),
            top: max(startBand.top, endBand.top)
        )

        checkWalls(layout, motion, margin, &findings)
        checkWallAndCeilingEvidence(layout, &findings)
        checkObservedFloor(layout, motion, &findings)
        checkUnknownPatches(layout, motion, &findings)
        checkObstacles(layout, motion, band, margin, &findings)
        checkPlacements(layout, motion, band, margin, ignoring: [start.id, end.id], &findings)
        checkDoorSwings(layout, motion, band, margin, &findings)

        if !findings.blocks.isEmpty {
            return FitResult(verdict: .blocked, reasons: findings.blocks + findings.cautions)
        }
        if !findings.cautions.isEmpty {
            return FitResult(verdict: .caution, reasons: findings.cautions)
        }
        if !clearEnabled {
            return FitResult(verdict: .caution, reasons: [Self.clearDisabledReason])
        }
        return FitResult(verdict: .clear, reasons: [Self.deliveryPathUnchecked])
    }

    // MARK: - Checks

    private struct Findings {
        var blocks: [String] = []
        var cautions: [String] = []
    }

    /// Returns the extra margin the verified scale error calls for.
    private func checkScale(_ scale: ScaleEvidence, _ findings: inout Findings) -> Double {
        guard scale.calibration != nil,
              let verification = scale.verification,
              let error = scale.verificationErrorM.map({ Double($0) }),
              error.isFinite, error >= 0
        else {
            findings.cautions.append("Scale verification is missing; fit cannot be certified CLEAR.")
            return 0
        }
        let length = Double(verification.lengthM)
        guard length.isFinite, length > 0 else {
            findings.cautions.append("Scale verification length is invalid; fit cannot be certified CLEAR.")
            return 0
        }
        let allowed = min(Self.maxVerificationErrorM, Self.maxVerificationErrorRatio * length)
        if error > allowed {
            findings.cautions.append(
                "Scale verification error (\(Self.metres(error))) exceeds bound (\(Self.metres(allowed)))."
            )
        }
        return error
    }

    private func checkWalls(
        _ layout: RoomLayout,
        _ motion: SweepMotion,
        _ margin: Double,
        _ findings: inout Findings
    ) {
        let polygon = layout.corners
        guard polygon.count >= 3 else {
            findings.blocks.append("Room floor polygon has fewer than 3 corners.")
            return
        }
        let ends = motion.box(at: 0).corners + motion.box(at: 1).corners
        if !ends.allSatisfy({ Self.contains(polygon, $0.x, $0.z) }) {
            findings.blocks.append("Placement extends outside room floor polygon.")
        }

        // Every edge is a box without thickness, so nothing can tunnel through a thin wall.
        for (index, a) in polygon.enumerated() {
            let b = polygon[(index + 1) % polygon.count]
            let edge = Box(from: Point(a), to: Point(b))
            let name = "wall edge (\(a.id)-\(b.id))"

            switch sweep(motion, against: edge, inflation: 0) {
            case .contact: findings.blocks.append("Crosses room \(name).")
            case .unresolved: findings.cautions.append("Motion near \(name) could not be resolved.")
            case .safe: checkClearance(motion, edge, margin, name, &findings)
            }
        }
    }

    private func checkClearance(
        _ motion: SweepMotion,
        _ box: Box,
        _ margin: Double,
        _ name: String,
        _ findings: inout Findings
    ) {
        switch sweep(motion, against: box, inflation: margin) {
        case .contact: findings.cautions.append("Clearance to \(name) is below margin.")
        case .unresolved: findings.cautions.append("Clearance near \(name) could not be resolved.")
        case .safe: break
        }
    }

    private func checkWallAndCeilingEvidence(_ layout: RoomLayout, _ findings: inout Findings) {
        for wall in layout.walls {
            if wall.evidence.review != .confirmed {
                findings.cautions.append("Wall '\(wall.id)' is not confirmed.")
            }
            if Self.knownUncertainty(wall.evidence) == nil {
                findings.cautions.append("Wall '\(wall.id)' has unknown metric uncertainty.")
            }
        }
        if layout.ceilingHeight.evidence.review != .confirmed {
            findings.cautions.append("Ceiling height is not confirmed.")
        }
        if Self.knownUncertainty(layout.ceilingHeight.evidence) == nil {
            findings.cautions.append("Ceiling height has unknown metric uncertainty.")
        }
    }

    private func checkObstacles(
        _ layout: RoomLayout,
        _ motion: SweepMotion,
        _ band: HeightBand,
        _ margin: Double,
        _ findings: inout Findings
    ) {
        for obstacle in layout.obstacles {
            let obstacleBand = HeightBand(bottom: Double(obstacle.bottomM), top: Double(obstacle.topM))
            guard band.overlaps(obstacleBand) else { continue }

            let name = "obstacle '\(obstacle.label)' (\(obstacle.id))"
            let uncertainty = Self.knownUncertainty(obstacle.evidence)
            if uncertainty == nil {
                findings.cautions.append(
                    "Obstacle '\(obstacle.label)' (\(obstacle.id)) has unknown metric uncertainty."
                )
            }
            let box = Box(obstacle)

            switch sweep(motion, against: box, inflation: uncertainty ?? 0) {
            case .contact where obstacle.disposition == .plannedRemoval:
                findings.cautions.append("Requires removing \(name).")
            case .contact where obstacle.evidence.review == .confirmed:
                findings.blocks.append("Collides with confirmed \(name).")
            case .contact:
                findings.cautions.append("Overlaps proposed \(name).")
            case .unresolved:
                findings.cautions.append("Motion near \(name) could not be resolved.")
            case .safe:
                checkClearance(motion, box, margin + (uncertainty ?? 0), name, &findings)
            }
        }
    }

    private func checkPlacements(
        _ layout: RoomLayout,
        _ motion: SweepMotion,
        _ band: HeightBand,
        _ margin: Double,
        ignoring ownIds: Set<String>,
        _ findings: inout Findings
    ) {
        for other in layout.placements where !ownIds.contains(other.id) {
            guard band.overlaps(HeightBand(other)) else { continue }
            let box = SweepMotion(start: other, end: other).box(at: 0)
            let name = "placed item '\(other.id)'"

            switch sweep(motion, against: box, inflation: 0) {
            case .contact: findings.blocks.append("Collides with \(name).")
            case .unresolved: findings.cautions.append("Motion near \(name) could not be resolved.")
            case .safe: checkClearance(motion, box, margin, name, &findings)
            }
        }
    }

    // MARK: - Observed floor

    private struct FloorEdge {
        let box: Box
        let start: Point
        let end: Point
        let normal: Point
    }

    private func checkObservedFloor(_ layout: RoomLayout, _ motion: SweepMotion, _ findings: inout Findings) {
        let floor = layout.observedFloor.map(\.vertices).filter { $0.count >= 3 }
        guard !floor.isEmpty else {
            findings.cautions.append("No observed floor regions recorded; floor is treated as CAUTION.")
            return
        }

        let distance = hypot(motion.end.x - motion.start.x, motion.end.z - motion.start.z)
        let travel = distance + abs(motion.yawDelta) * motion.cornerRadius
        // Clamped before converting, because Int() traps on numbers that do not fit.
        let wantedSteps = min((travel / Self.floorGridStepM).rounded(.up), Double(Self.maxFloorTimeSteps))
        let steps = travel <= eps ? 0 : max(1, Int(wantedSteps))
        let edges = floor.flatMap { Self.edges(of: $0) }

        for step in 0...steps {
            let box = motion.box(at: steps == 0 ? 0 : Double(step) / Double(steps))
            if !isCovered(box, by: floor) || edges.contains(where: { leavesGap($0, under: box, in: floor) }) {
                findings.cautions.append("Unobserved floor hole / gap under swept footprint.")
                return
            }
        }
    }

    /// Floor under something that was removed has never been seen, so it must not be CLEAR.
    private func checkUnknownPatches(_ layout: RoomLayout, _ motion: SweepMotion, _ findings: inout Findings) {
        let firstCorner = motion.box(at: 0).corners[0]
        let isCrossed = layout.unknownPatches.map(\.vertices).contains { patch in
            guard patch.count >= 3 else { return false }
            // Without touching the outline, the furniture stays inside or outside all the way.
            return Self.contains(patch, firstCorner.x, firstCorner.z)
                || Self.edges(of: patch).contains { sweep(motion, against: $0.box, inflation: 0) != .safe }
        }
        if isCrossed {
            findings.cautions.append("Footprint crosses UNKNOWN area where a removed item stood.")
        }
    }

    private static func edges(of vertices: [Corner]) -> [FloorEdge] {
        vertices.indices.compactMap { index in
            let a = Point(vertices[index])
            let b = Point(vertices[(index + 1) % vertices.count])
            let length = hypot(b.x - a.x, b.z - a.z)
            guard length > eps else { return nil }
            let normal = Point(x: (b.z - a.z) / length, z: -(b.x - a.x) / length)
            return FloorEdge(box: Box(from: a, to: b), start: a, end: b, normal: normal)
        }
    }

    private func isCovered(_ box: Box, by floor: [[Corner]]) -> Bool {
        // The corners settle most cases without checking the whole grid.
        guard box.corners.allSatisfy({ Self.isObserved($0.x, $0.z, floor) }) else { return false }
        guard let columns = Self.gridSteps(along: box.halfX * 2),
              let rows = Self.gridSteps(along: box.halfZ * 2)
        else { return false }
        for column in 0...columns {
            let u = box.halfX * (2 * Double(column) / Double(columns) - 1)
            for row in 0...rows {
                let v = box.halfZ * (2 * Double(row) / Double(rows) - 1)
                let point = box.point(u, v)
                if !Self.isObserved(point.x, point.z, floor) { return false }
            }
        }
        return true
    }

    /// Finds holes smaller than the grid: where a floor edge runs under the furniture, both of its
    /// sides must be observed. Seams between adjoining regions pass, real gaps do not.
    private func leavesGap(_ edge: FloorEdge, under box: Box, in floor: [[Corner]]) -> Bool {
        guard box.touches(edge.box, movingBy: .zero, inflation: 0) else { return false }
        guard let steps = Self.gridSteps(along: edge.box.halfX * 2) else { return true }
        let samples = max(2, steps)
        let probe = 1e-3
        for sample in 0...samples {
            let t = Double(sample) / Double(samples)
            let x = edge.start.x + (edge.end.x - edge.start.x) * t
            let z = edge.start.z + (edge.end.z - edge.start.z) * t
            guard box.contains(x, z) else { continue }
            let dx = edge.normal.x * probe
            let dz = edge.normal.z * probe
            if !Self.isObserved(x + dx, z + dz, floor) || !Self.isObserved(x - dx, z - dz, floor) {
                return true
            }
        }
        return false
    }

    /// Nil when the length is too large to check, which callers treat as unobserved floor. Without the
    /// limit, a scan with absurd coordinates could hang or crash the app.
    private static func gridSteps(along lengthM: Double) -> Int? {
        let steps = (lengthM / floorGridStepM).rounded(.up)
        return steps <= maxGridSteps ? max(1, Int(steps)) : nil
    }

    private static func isObserved(_ x: Double, _ z: Double, _ floor: [[Corner]]) -> Bool {
        floor.contains { contains($0, x, z) }
    }

    // MARK: - Doors

    private func checkDoorSwings(
        _ layout: RoomLayout,
        _ motion: SweepMotion,
        _ band: HeightBand,
        _ margin: Double,
        _ findings: inout Findings
    ) {
        for door in layout.openings where door.kind == .door {
            guard let wall = layout.walls.first(where: { $0.id == door.wallId }),
                  let startCorner = layout.corners.first(where: { $0.id == wall.startCornerId }),
                  let endCorner = layout.corners.first(where: { $0.id == wall.endCornerId })
            else { continue }

            let sill = Double(door.sillM)
            guard band.overlaps(HeightBand(bottom: sill, top: sill + Double(door.heightM))) else { continue }

            let a = Point(startCorner)
            let b = Point(endCorner)
            let length = hypot(b.x - a.x, b.z - a.z)
            guard length > eps else { continue }
            let tangent = Point(x: (b.x - a.x) / length, z: (b.z - a.z) / length)
            let inward = Point(x: tangent.z, z: -tangent.x)
            let width = Double(door.widthM)
            let offset = Double(door.offsetM)
            let doorStart = Point(x: a.x + tangent.x * offset, z: a.z + tangent.z * offset)
            let doorEnd = Point(x: doorStart.x + tangent.x * width, z: doorStart.z + tangent.z * width)

            func sector(_ hinge: HingeSide, opensToward open: Point, maxAngleDeg: Double) -> SweepOutcome {
                sweepDoor(
                    motion,
                    hinge: hinge == .start ? doorStart : doorEnd,
                    closed: hinge == .start ? tangent : tangent.negated,
                    open: open,
                    radius: width,
                    maxAngleDeg: maxAngleDeg,
                    margin: margin
                )
            }

            if let swing = door.swing {
                let open = swing.opensInto == .room ? inward : inward.negated
                let angle = min(max(Double(swing.maxAngleDeg), 0), 180)
                if sector(swing.hingeSide, opensToward: open, maxAngleDeg: angle) != .safe {
                    findings.cautions.append("Placement enters swing arc for door '\(door.id)'.")
                }
            } else {
                findings.cautions.append("Door '\(door.id)' has unknown swing; reserving worst-case hinges.")
                if sector(.start, opensToward: inward, maxAngleDeg: 90) != .safe
                    || sector(.end, opensToward: inward, maxAngleDeg: 90) != .safe {
                    findings.cautions.append("Placement enters worst-case swing zone for door '\(door.id)'.")
                }
            }
        }
    }

    /// Covers the sector a door leaf sweeps with thin rotated boxes, each grown by how far the arc
    /// bulges between two steps.
    private func sweepDoor(
        _ motion: SweepMotion,
        hinge: Point,
        closed: Point,
        open: Point,
        radius: Double,
        maxAngleDeg: Double,
        margin: Double
    ) -> SweepOutcome {
        let steps = max(1, Int((maxAngleDeg / 5).rounded(.up)))
        let stepAngle = maxAngleDeg * .pi / 180 / Double(steps)
        let bulge = radius * (1 - cos(stepAngle * 0.5))

        var worst = SweepOutcome.safe
        for step in 0..<steps {
            let angle = (Double(step) + 0.5) * stepAngle
            let x = closed.x * cos(angle) + open.x * sin(angle)
            let z = closed.z * cos(angle) + open.z * sin(angle)
            let length = hypot(x, z)
            guard length > eps else { continue }
            let axis = Point(x: x / length, z: z / length)
            let leaf = Box(
                center: Point(x: hinge.x + axis.x * radius * 0.5, z: hinge.z + axis.z * radius * 0.5),
                axisX: axis,
                axisZ: Point(x: -axis.z, z: axis.x),
                halfX: radius * 0.5,
                halfZ: Self.doorHalfThicknessM
            )
            switch sweep(motion, against: leaf, inflation: margin + bulge) {
            case .contact: return .contact
            case .unresolved: worst = .unresolved
            case .safe: break
            }
        }
        return worst
    }

    // MARK: - Sweeping

    private enum SweepOutcome {
        case safe, contact, unresolved
    }

    private func sweep(_ motion: SweepMotion, against target: Box, inflation: Double) -> SweepOutcome {
        if abs(motion.yawDelta) <= 1e-12 {
            let travel = Point(x: motion.end.x - motion.start.x, z: motion.end.z - motion.start.z)
            return motion.box(at: 0).touches(target, movingBy: travel, inflation: inflation) ? .contact : .safe
        }
        return bisect(motion, target, inflation, from: 0, to: 1, depth: 0)
    }

    private func bisect(
        _ motion: SweepMotion,
        _ target: Box,
        _ inflation: Double,
        from t0: Double,
        to t1: Double,
        depth: Int
    ) -> SweepOutcome {
        let yaw0 = motion.yaw(at: t0)
        let yaw1 = motion.yaw(at: t1)
        let turn = abs(yaw1 - yaw0)

        // Up to half a turn, the middle pose grown by this padding covers every pose in between.
        if turn <= .pi {
            let padding = 2 * motion.cornerRadius * sin(turn * 0.25)
            let p0 = motion.pivot(at: t0)
            let p1 = motion.pivot(at: t1)
            let middlePose = motion.box(pivot: p0, yaw: 0.5 * (yaw0 + yaw1))
            let travel = Point(x: p1.x - p0.x, z: p1.z - p0.z)
            if !middlePose.touches(target, movingBy: travel, inflation: inflation + padding) {
                return .safe
            }
            if motion.box(at: t0).touches(target, movingBy: .zero, inflation: inflation)
                || motion.box(at: t1).touches(target, movingBy: .zero, inflation: inflation) {
                return .contact
            }
            if depth >= Self.maxBisectionDepth || padding <= Self.minAngularDisplacementM {
                return .unresolved
            }
        } else if depth >= Self.maxBisectionDepth {
            return .unresolved
        }

        let middle = 0.5 * (t0 + t1)
        let first = bisect(motion, target, inflation, from: t0, to: middle, depth: depth + 1)
        if first == .contact { return .contact }
        let second = bisect(motion, target, inflation, from: middle, to: t1, depth: depth + 1)
        if second == .contact { return .contact }
        return first == .unresolved || second == .unresolved ? .unresolved : .safe
    }

    // MARK: - Small helpers

    /// Even-odd test that also works for concave rooms. Points on the boundary count as inside.
    private static func contains(_ polygon: [Corner], _ x: Double, _ z: Double) -> Bool {
        var inside = false
        var previous = Point(polygon[polygon.count - 1])
        for corner in polygon {
            let a = Point(corner)
            let b = previous
            if isOnSegment(x, z, a, b) { return true }
            if (a.z > z) != (b.z > z) {
                let crossing = a.x + (z - a.z) * (b.x - a.x) / (b.z - a.z)
                if x < crossing { inside.toggle() }
            }
            previous = a
        }
        return inside
    }

    private static func isOnSegment(_ x: Double, _ z: Double, _ a: Point, _ b: Point) -> Bool {
        let cross = (b.x - a.x) * (z - a.z) - (b.z - a.z) * (x - a.x)
        guard abs(cross) <= eps else { return false }
        return x >= min(a.x, b.x) - eps && x <= max(a.x, b.x) + eps
            && z >= min(a.z, b.z) - eps && z <= max(a.z, b.z) + eps
    }

    private static func isFinite(_ placement: Placement) -> Bool {
        let bounds = placement.bounds
        let values: [Float] = [
            placement.x, placement.z, placement.elevationM, placement.yawDeg,
            bounds.minX, bounds.minY, bounds.minZ, bounds.maxX, bounds.maxY, bounds.maxZ,
        ]
        return values.allSatisfy { $0.isFinite }
            && bounds.maxX >= bounds.minX && bounds.maxY >= bounds.minY && bounds.maxZ >= bounds.minZ
    }

    private static func knownUncertainty(_ evidence: Evidence) -> Double? {
        guard let value = evidence.uncertaintyM, value.isFinite, value >= 0 else { return nil }
        return Double(value)
    }

    private static func metres(_ value: Double) -> String {
        String(format: "%.3fm", value)
    }
}

// MARK: - Geometry

private let eps = 1e-9

private struct Point {
    let x: Double
    let z: Double

    static let zero = Point(x: 0, z: 0)

    init(x: Double, z: Double) {
        self.x = x
        self.z = z
    }

    init(_ corner: Corner) {
        self.init(x: Double(corner.x), z: Double(corner.z))
    }

    var negated: Point { Point(x: -x, z: -z) }

    func dot(_ other: Point) -> Double { x * other.x + z * other.z }
}

private struct HeightBand {
    let bottom: Double
    let top: Double

    init(bottom: Double, top: Double) {
        self.bottom = bottom
        self.top = top
    }

    init(_ placement: Placement) {
        let elevation = Double(placement.elevationM)
        self.init(
            bottom: elevation + Double(placement.bounds.minY),
            top: elevation + Double(placement.bounds.maxY)
        )
    }

    func overlaps(_ other: HeightBand) -> Bool {
        top >= other.bottom - eps && other.top >= bottom - eps
    }
}

/// A rotated rectangle on the floor.
private struct Box {
    let center: Point
    let axisX: Point
    let axisZ: Point
    let halfX: Double
    let halfZ: Double

    init(center: Point, axisX: Point, axisZ: Point, halfX: Double, halfZ: Double) {
        self.center = center
        self.axisX = axisX
        self.axisZ = axisZ
        self.halfX = halfX
        self.halfZ = halfZ
    }

    init(center: Point, yaw: Double, halfX: Double, halfZ: Double) {
        self.init(
            center: center,
            axisX: Point(x: cos(yaw), z: -sin(yaw)),
            axisZ: Point(x: sin(yaw), z: cos(yaw)),
            halfX: halfX,
            halfZ: halfZ
        )
    }

    init(_ obstacle: Obstacle) {
        self.init(
            center: Point(x: Double(obstacle.centerX), z: Double(obstacle.centerZ)),
            yaw: Double(obstacle.yawDeg) * .pi / 180,
            halfX: Double(obstacle.widthM) * 0.5,
            halfZ: Double(obstacle.depthM) * 0.5
        )
    }

    init(from a: Point, to b: Point) {
        let length = hypot(b.x - a.x, b.z - a.z)
        let axis = length > eps
            ? Point(x: (b.x - a.x) / length, z: (b.z - a.z) / length)
            : Point(x: 1, z: 0)
        self.init(
            center: Point(x: 0.5 * (a.x + b.x), z: 0.5 * (a.z + b.z)),
            axisX: axis,
            axisZ: Point(x: -axis.z, z: axis.x),
            halfX: length * 0.5,
            halfZ: 0
        )
    }

    /// The floor position of a point given in the box's own axes.
    func point(_ u: Double, _ v: Double) -> Point {
        Point(
            x: center.x + axisX.x * u + axisZ.x * v,
            z: center.z + axisX.z * u + axisZ.z * v
        )
    }

    var corners: [Point] {
        [point(-halfX, -halfZ), point(halfX, -halfZ), point(halfX, halfZ), point(-halfX, halfZ)]
    }

    func contains(_ x: Double, _ z: Double) -> Bool {
        let offset = Point(x: x - center.x, z: z - center.z)
        return abs(offset.dot(axisX)) <= halfX + eps && abs(offset.dot(axisZ)) <= halfZ + eps
    }

    private func reach(along axis: Point) -> Double {
        halfX * abs(axisX.dot(axis)) + halfZ * abs(axisZ.dot(axis))
    }

    /// Separating axis test for this box while it travels in a straight line. Touching counts.
    func touches(_ other: Box, movingBy travel: Point, inflation: Double) -> Bool {
        let offset = Point(x: center.x - other.center.x, z: center.z - other.center.z)
        var enter = 0.0
        var leave = 1.0
        for axis in [axisX, axisZ, other.axisX, other.axisZ] {
            let limit = reach(along: axis) + other.reach(along: axis) + inflation
            let distance = offset.dot(axis)
            let speed = travel.dot(axis)
            if abs(speed) <= 1e-12 {
                if abs(distance) > limit { return false }
                continue
            }
            let t0 = (-limit - distance) / speed
            let t1 = (limit - distance) / speed
            enter = max(enter, min(t0, t1))
            leave = min(leave, max(t0, t1))
            if enter > leave { return false }
        }
        return true
    }
}

/// Furniture moving from one pose to another, turning around its own origin.
private struct SweepMotion {
    let start: Point
    let end: Point
    let yawDelta: Double
    /// Distance from the origin of the model to the farthest corner of its footprint.
    let cornerRadius: Double
    private let startYaw: Double
    private let localCenter: Point
    private let halfX: Double
    private let halfZ: Double

    init(start: Placement, end: Placement) {
        self.start = Point(x: Double(start.x), z: Double(start.z))
        self.end = Point(x: Double(end.x), z: Double(end.z))
        startYaw = Double(start.yawDeg) * .pi / 180
        yawDelta = Double(end.yawDeg) * .pi / 180 - startYaw
        let minX = Double(start.bounds.minX)
        let maxX = Double(start.bounds.maxX)
        let minZ = Double(start.bounds.minZ)
        let maxZ = Double(start.bounds.maxZ)
        localCenter = Point(x: (minX + maxX) * 0.5, z: (minZ + maxZ) * 0.5)
        halfX = (maxX - minX) * 0.5
        halfZ = (maxZ - minZ) * 0.5
        cornerRadius = hypot(max(abs(minX), abs(maxX)), max(abs(minZ), abs(maxZ)))
    }

    func pivot(at t: Double) -> Point {
        Point(x: start.x + (end.x - start.x) * t, z: start.z + (end.z - start.z) * t)
    }

    func yaw(at t: Double) -> Double { startYaw + yawDelta * t }

    func box(at t: Double) -> Box { box(pivot: pivot(at: t), yaw: yaw(at: t)) }

    func box(pivot: Point, yaw: Double) -> Box {
        let atPivot = Box(center: pivot, yaw: yaw, halfX: halfX, halfZ: halfZ)
        return Box(
            center: atPivot.point(localCenter.x, localCenter.z),
            axisX: atPivot.axisX,
            axisZ: atPivot.axisZ,
            halfX: halfX,
            halfZ: halfZ
        )
    }
}
