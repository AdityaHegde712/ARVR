import Foundation

/// Decides which walls to hide so the camera can see into the room. This only affects drawing;
/// fit checks always use every wall.
public enum RoomCutaway {
    private static let hideThreshold = 0.15
    private static let showThreshold = -0.05

    /// Returns the ids of the walls to hide. Between the two thresholds a wall keeps its previous
    /// state, which prevents flicker.
    public static func hiddenWalls(
        in layout: RoomLayout,
        cameraX: Double,
        cameraZ: Double,
        previouslyHidden: Set<String>
    ) -> Set<String> {
        var hidden = Set<String>()
        for wall in layout.walls {
            guard let (start, end) = layout.corners(of: wall) else { continue }
            let wasHidden = previouslyHidden.contains(wall.id)
            if isHidden(start, end, cameraX, cameraZ, wasHidden: wasHidden) {
                hidden.insert(wall.id)
            }
        }
        return hidden
    }

    private static func isHidden(
        _ start: Corner,
        _ end: Corner,
        _ cameraX: Double,
        _ cameraZ: Double,
        wasHidden: Bool
    ) -> Bool {
        let dx = Double(end.x) - Double(start.x)
        let dz = Double(end.z) - Double(start.z)
        let length = hypot(dx, dz)
        guard length > 1e-9 else { return false }

        let toCameraX = cameraX - 0.5 * (Double(start.x) + Double(end.x))
        let toCameraZ = cameraZ - 0.5 * (Double(start.z) + Double(end.z))
        let distance = hypot(toCameraX, toCameraZ)
        guard distance > 1e-9 else { return wasHidden }

        // The outward normal is (-dz, dx), so this is the cosine of the angle to the camera.
        let cosine = (toCameraZ * dx - toCameraX * dz) / (length * distance)
        if cosine > hideThreshold { return true }
        if cosine < showThreshold { return false }
        return wasHidden
    }
}

extension RoomLayout {
    public func corners(of wall: Wall) -> (start: Corner, end: Corner)? {
        guard let start = corners.first(where: { $0.id == wall.startCornerId }),
              let end = corners.first(where: { $0.id == wall.endCornerId })
        else { return nil }
        return (start, end)
    }
}
