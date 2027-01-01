import Foundation

/// Validates geometric, referential, and numerical invariants for a `RoomLayout`.
///
/// The top view is (x, -z) with +X right. The outer floor ring is counter-clockwise there, which is a
/// NEGATIVE signed shoelace area in stored (x, z).
public enum RoomValidator {
    private static let eps = 1e-6
    private static let lengthTolerance = 1e-5

    /// Returns what is wrong with the room. An empty list means it is valid.
    public static func validate(_ layout: RoomLayout) -> [String] {
        var errors: [String] = []

        if layout.schemaVersion < 1 {
            errors.append("schemaVersion must be >= 1, got \(layout.schemaVersion)")
        }
        if isBlank(layout.id) {
            errors.append("layout id must not be blank")
        }
        if layout.revision < 0 {
            errors.append("revision must be >= 0, got \(layout.revision)")
        }

        var corners: [String: Corner] = [:]
        for corner in layout.corners {
            if isBlank(corner.id) {
                errors.append("corner id must not be blank")
            } else if corners.updateValue(corner, forKey: corner.id) != nil {
                errors.append("duplicate corner id: \(corner.id)")
            }
            checkFinite(corner.x, "corner.\(corner.id).x", &errors)
            checkFinite(corner.z, "corner.\(corner.id).z", &errors)
        }

        let wallLengths = validateWalls(layout.walls, corners: corners, &errors)
        validateOuterPolygon(layout.corners, &errors)

        let ceiling = layout.ceilingHeight
        checkFinite(ceiling.valueM, "ceilingHeight.valueM", &errors)
        if ceiling.valueM.isFinite && ceiling.valueM <= 0 {
            errors.append("ceilingHeight.valueM must be > 0, got \(ceiling.valueM)")
        }
        validateEvidence(ceiling.evidence, "ceilingHeight.evidence", &errors)

        let wallIds = Set(layout.walls.map(\.id))
        validateOpenings(layout.openings, wallIds: wallIds, wallLengths: wallLengths, &errors)
        validateObstacles(layout.obstacles, &errors)
        validatePlacements(layout.placements, &errors)

        for (index, polygon) in layout.observedFloor.enumerated() {
            if polygon.vertices.count < 3 {
                errors.append("observedFloor[\(index)] must have at least 3 vertices")
            }
            for (vertexIndex, vertex) in polygon.vertices.enumerated() {
                checkFinite(vertex.x, "observedFloor[\(index)].vertices[\(vertexIndex)].x", &errors)
                checkFinite(vertex.z, "observedFloor[\(index)].vertices[\(vertexIndex)].z", &errors)
            }
        }

        if let calibration = layout.scale.calibration {
            validateReferenceLength(calibration, "scale.calibration", &errors)
        }
        if let verification = layout.scale.verification {
            validateReferenceLength(verification, "scale.verification", &errors)
        }
        if let error = layout.scale.verificationErrorM {
            checkFinite(error, "scale.verificationErrorM", &errors)
            if error.isFinite && error < 0 {
                errors.append("scale.verificationErrorM must be >= 0")
            }
        }

        return errors
    }

    /// Signed shoelace area in stored (x, z) coordinates.
    /// Negative means counter-clockwise in the top view (x, -z) with +X right.
    static func signedAreaXZ(_ corners: [Corner]) -> Double {
        guard corners.count >= 3 else { return 0 }
        var sum = 0.0
        for i in corners.indices {
            let a = corners[i]
            let b = corners[(i + 1) % corners.count]
            sum += Double(a.x) * Double(b.z) - Double(b.x) * Double(a.z)
        }
        return 0.5 * sum
    }

    /// Returns the length of every wall whose corners exist.
    private static func validateWalls(
        _ walls: [Wall],
        corners: [String: Corner],
        _ errors: inout [String]
    ) -> [String: Double] {
        var ids = Set<String>()
        var lengths: [String: Double] = [:]
        for wall in walls {
            if isBlank(wall.id) {
                errors.append("wall id must not be blank")
            } else if !ids.insert(wall.id).inserted {
                errors.append("duplicate wall id: \(wall.id)")
            }
            validateEvidence(wall.evidence, "wall.\(wall.id).evidence", &errors)
            let start = corners[wall.startCornerId]
            let end = corners[wall.endCornerId]
            if start == nil {
                errors.append("wall.\(wall.id) references missing startCornerId: \(wall.startCornerId)")
            }
            if end == nil {
                errors.append("wall.\(wall.id) references missing endCornerId: \(wall.endCornerId)")
            }
            if wall.startCornerId == wall.endCornerId {
                errors.append("wall.\(wall.id) has identical start and end corner: \(wall.startCornerId)")
            }
            if let start, let end, start.x.isFinite, start.z.isFinite, end.x.isFinite, end.z.isFinite {
                let length = distance(start, end)
                lengths[wall.id] = length
                if length <= eps {
                    errors.append("wall.\(wall.id) has zero length")
                }
            }
        }
        return lengths
    }

    private static func validateOpenings(
        _ openings: [Opening],
        wallIds: Set<String>,
        wallLengths: [String: Double],
        _ errors: inout [String]
    ) {
        var ids = Set<String>()
        for opening in openings {
            let name = "opening.\(opening.id)"
            if isBlank(opening.id) {
                errors.append("opening id must not be blank")
            } else if !ids.insert(opening.id).inserted {
                errors.append("duplicate opening id: \(opening.id)")
            }
            validateEvidence(opening.evidence, "\(name).evidence", &errors)
            if !wallIds.contains(opening.wallId) {
                errors.append("\(name) references missing wallId: \(opening.wallId)")
            }
            checkFinite(opening.offsetM, "\(name).offsetM", &errors)
            checkFinite(opening.widthM, "\(name).widthM", &errors)
            checkFinite(opening.sillM, "\(name).sillM", &errors)
            checkFinite(opening.heightM, "\(name).heightM", &errors)

            if opening.offsetM.isFinite && opening.offsetM < 0 {
                errors.append("\(name).offsetM must be >= 0")
            }
            if opening.widthM.isFinite && opening.widthM <= 0 {
                errors.append("\(name).widthM must be > 0")
            }
            if opening.sillM.isFinite && opening.sillM < 0 {
                errors.append("\(name).sillM must be >= 0")
            }
            if opening.heightM.isFinite && opening.heightM <= 0 {
                errors.append("\(name).heightM must be > 0")
            }
            if let wallLength = wallLengths[opening.wallId], opening.offsetM.isFinite, opening.widthM.isFinite {
                let endOffset = Double(opening.offsetM) + Double(opening.widthM)
                if endOffset > wallLength + lengthTolerance {
                    errors.append("\(name) exceeds wall.\(opening.wallId) length (\(endOffset) > \(wallLength))")
                }
            }
            if let angle = opening.swing?.maxAngleDeg {
                checkFinite(angle, "\(name).swing.maxAngleDeg", &errors)
                if angle.isFinite && (angle <= 0 || angle > 180) {
                    errors.append("\(name).swing.maxAngleDeg must be in (0, 180]")
                }
            }
        }
    }

    private static func validateObstacles(_ obstacles: [Obstacle], _ errors: inout [String]) {
        var ids = Set<String>()
        for obstacle in obstacles {
            let name = "obstacle.\(obstacle.id)"
            if isBlank(obstacle.id) {
                errors.append("obstacle id must not be blank")
            } else if !ids.insert(obstacle.id).inserted {
                errors.append("duplicate obstacle id: \(obstacle.id)")
            }
            validateEvidence(obstacle.evidence, "\(name).evidence", &errors)
            checkFinite(obstacle.centerX, "\(name).centerX", &errors)
            checkFinite(obstacle.centerZ, "\(name).centerZ", &errors)
            checkFinite(obstacle.yawDeg, "\(name).yawDeg", &errors)
            checkFinite(obstacle.widthM, "\(name).widthM", &errors)
            checkFinite(obstacle.depthM, "\(name).depthM", &errors)
            checkFinite(obstacle.bottomM, "\(name).bottomM", &errors)
            checkFinite(obstacle.topM, "\(name).topM", &errors)
            if obstacle.widthM.isFinite && obstacle.widthM <= 0 {
                errors.append("\(name).widthM must be > 0")
            }
            if obstacle.depthM.isFinite && obstacle.depthM <= 0 {
                errors.append("\(name).depthM must be > 0")
            }
            if obstacle.bottomM.isFinite && obstacle.bottomM < 0 {
                errors.append("\(name).bottomM must be >= 0")
            }
            if obstacle.bottomM.isFinite && obstacle.topM.isFinite && obstacle.topM < obstacle.bottomM {
                errors.append("\(name).topM must be >= bottomM")
            }
        }
    }

    private static func validatePlacements(_ placements: [Placement], _ errors: inout [String]) {
        var ids = Set<String>()
        for placement in placements {
            let name = "placement.\(placement.id)"
            if isBlank(placement.id) {
                errors.append("placement id must not be blank")
            } else if !ids.insert(placement.id).inserted {
                errors.append("duplicate placement id: \(placement.id)")
            }
            checkFinite(placement.x, "\(name).x", &errors)
            checkFinite(placement.z, "\(name).z", &errors)
            checkFinite(placement.elevationM, "\(name).elevationM", &errors)
            checkFinite(placement.yawDeg, "\(name).yawDeg", &errors)
            let bounds = placement.bounds
            checkRange(bounds.minX, bounds.maxX, "\(name).bounds", "X", &errors)
            checkRange(bounds.minY, bounds.maxY, "\(name).bounds", "Y", &errors)
            checkRange(bounds.minZ, bounds.maxZ, "\(name).bounds", "Z", &errors)
        }
    }

    private static func validateOuterPolygon(_ corners: [Corner], _ errors: inout [String]) {
        let n = corners.count
        guard n >= 3 else {
            errors.append("floor polygon must have at least 3 corners, got \(n)")
            return
        }
        guard corners.allSatisfy({ $0.x.isFinite && $0.z.isFinite }) else { return }

        for i in 0..<n {
            let a = corners[i]
            let b = corners[(i + 1) % n]
            if distance(a, b) <= eps {
                errors.append("floor polygon has zero-length edge between \(a.id) and \(b.id)")
            }
        }

        // Neighbouring edges share a corner, so only the other pairs can cross.
        for i in 0..<n {
            for j in (i + 1)..<n where j != i + 1 && !(i == 0 && j == n - 1) {
                let (a1, a2) = (corners[i], corners[(i + 1) % n])
                let (b1, b2) = (corners[j], corners[(j + 1) % n])
                if segmentsIntersect(a1, a2, b1, b2) {
                    errors.append(
                        "floor polygon self-intersects between edge (\(a1.id),\(a2.id)) and (\(b1.id),\(b2.id))"
                    )
                }
            }
        }

        let area = signedAreaXZ(corners)
        if abs(area) <= eps {
            errors.append("floor polygon is degenerate (area=\(area))")
        } else if area > 0 {
            errors.append(
                "floor polygon must be CCW in top-view (x,-z), i.e. negative signed area in (x,z); got area=\(area)"
            )
        }
    }

    private static func segmentsIntersect(_ a1: Corner, _ a2: Corner, _ b1: Corner, _ b2: Corner) -> Bool {
        let o1 = orientation(a1, a2, b1)
        let o2 = orientation(a1, a2, b2)
        let o3 = orientation(b1, b2, a1)
        let o4 = orientation(b1, b2, a2)

        if o1 != o2 && o3 != o4 { return true }
        if o1 == 0 && onSegment(a1, b1, a2) { return true }
        if o2 == 0 && onSegment(a1, b2, a2) { return true }
        if o3 == 0 && onSegment(b1, a1, b2) { return true }
        if o4 == 0 && onSegment(b1, a2, b2) { return true }
        return false
    }

    private static func orientation(_ p: Corner, _ q: Corner, _ r: Corner) -> Int {
        let (px, pz) = (Double(p.x), Double(p.z))
        let (qx, qz) = (Double(q.x), Double(q.z))
        let (rx, rz) = (Double(r.x), Double(r.z))
        let value = (qz - pz) * (rx - qx) - (qx - px) * (rz - qz)
        if abs(value) <= eps { return 0 }
        return value > 0 ? 1 : -1
    }

    private static func onSegment(_ p: Corner, _ q: Corner, _ r: Corner) -> Bool {
        let (qx, qz) = (Double(q.x), Double(q.z))
        return qx <= Double(max(p.x, r.x)) + eps && qx >= Double(min(p.x, r.x)) - eps
            && qz <= Double(max(p.z, r.z)) + eps && qz >= Double(min(p.z, r.z)) - eps
    }

    private static func validateEvidence(_ evidence: Evidence, _ label: String, _ errors: inout [String]) {
        guard let uncertainty = evidence.uncertaintyM else { return }
        checkFinite(uncertainty, "\(label).uncertaintyM", &errors)
        if uncertainty.isFinite && uncertainty < 0 {
            errors.append("\(label).uncertaintyM must be >= 0")
        }
    }

    private static func validateReferenceLength(
        _ reference: ReferenceLength,
        _ label: String,
        _ errors: inout [String]
    ) {
        checkFinite(reference.lengthM, "\(label).lengthM", &errors)
        if reference.lengthM.isFinite && reference.lengthM <= 0 {
            errors.append("\(label).lengthM must be > 0")
        }
        validateEvidence(reference.evidence, "\(label).evidence", &errors)
    }

    private static func checkRange(
        _ low: Float,
        _ high: Float,
        _ label: String,
        _ axis: String,
        _ errors: inout [String]
    ) {
        checkFinite(low, "\(label).min\(axis)", &errors)
        checkFinite(high, "\(label).max\(axis)", &errors)
        if low.isFinite && high.isFinite && high < low {
            errors.append("\(label) max\(axis) < min\(axis)")
        }
    }

    private static func checkFinite(_ value: Float, _ label: String, _ errors: inout [String]) {
        if !value.isFinite {
            errors.append("\(label) must be finite, got \(value)")
        }
    }

    private static func distance(_ a: Corner, _ b: Corner) -> Double {
        hypot(Double(b.x - a.x), Double(b.z - a.z))
    }

    private static func isBlank(_ text: String) -> Bool {
        text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }
}
