import RoomCore
import SwiftUI

/// The room from above, drawn in metres: +X to the right, -Z up.
struct RoomMinimap: View {
    let layout: RoomLayout
    let fitResults: [String: FitResult]
    let selectedPlacementId: String?

    private static let door = Color(hex: 0x93C5FD)
    private static let proposed = Color(hex: 0xF59E0B)

    var body: some View {
        Canvas { context, size in
            guard let map = MapScale(layout.corners, size) else { return }
            drawObservedFloor(context, map)
            for obstacle in layout.obstacles { draw(obstacle, context, map) }
            for wall in layout.walls { draw(wall, context, map) }
            for opening in layout.openings where opening.kind == .door { drawDoor(opening, context, map) }
            for placement in layout.placements { draw(placement, context, map) }
        }
        .padding(6)
        .frame(width: 148, height: 148)
        .background(Color(hex: 0x141820), in: RoundedRectangle(cornerRadius: 10))
        .overlay(RoundedRectangle(cornerRadius: 10).stroke(Color.hudBorder))
        .overlay(alignment: .topLeading) {
            Text("2D")
                .font(.system(size: 9))
                .foregroundStyle(Color.muted)
                .padding(6)
        }
        .allowsHitTesting(false)
        .accessibilityLabel("Floor plan")
    }

    private func drawObservedFloor(_ context: GraphicsContext, _ map: MapScale) {
        for polygon in layout.observedFloor where polygon.vertices.count >= 3 {
            var path = Path()
            path.addLines(polygon.vertices.map { map.point($0.x, $0.z) })
            path.closeSubpath()
            context.fill(path, with: .color(Color(hex: 0x22C55E, opacity: 0.27)))
        }
    }

    private func draw(_ wall: Wall, _ context: GraphicsContext, _ map: MapScale) {
        guard let (start, end) = layout.corners(of: wall) else { return }
        var path = Path()
        path.move(to: map.point(start.x, start.z))
        path.addLine(to: map.point(end.x, end.z))
        if wall.evidence.review == .confirmed {
            context.stroke(path, with: .color(Color(hex: 0x60A5FA)), lineWidth: 2)
        } else {
            context.stroke(path, with: .color(Self.proposed), style: StrokeStyle(lineWidth: 1.5, dash: [4, 3]))
        }
    }

    private func drawDoor(_ opening: Opening, _ context: GraphicsContext, _ map: MapScale) {
        guard let wall = layout.walls.first(where: { $0.id == opening.wallId }),
              let (start, end) = layout.corners(of: wall)
        else { return }
        let length = hypot(end.x - start.x, end.z - start.z)
        guard length > 1e-4 else { return }
        let alongX = (end.x - start.x) / length
        let alongZ = (end.z - start.z) / length
        let from = map.point(start.x + alongX * opening.offsetM, start.z + alongZ * opening.offsetM)
        let far = opening.offsetM + opening.widthM
        let to = map.point(start.x + alongX * far, start.z + alongZ * far)

        var line = Path()
        line.move(to: from)
        line.addLine(to: to)
        context.stroke(line, with: .color(Self.door), lineWidth: 2.5)

        guard let swing = opening.swing else { return }
        let hingeAtStart = swing.hingeSide == .start
        let closed = Angle(radians: Double(hingeAtStart ? atan2(alongZ, alongX) : atan2(-alongZ, -alongX)))
        let sweep = Double(swing.maxAngleDeg) * (swing.opensInto == .room ? -1 : 1)
        var arc = Path()
        arc.addRelativeArc(
            center: hingeAtStart ? from : to,
            radius: CGFloat(opening.widthM) * map.scale,
            startAngle: closed,
            delta: .degrees(sweep)
        )
        context.stroke(arc, with: .color(Self.door.opacity(0.7)), lineWidth: 1)
    }

    private func draw(_ obstacle: Obstacle, _ context: GraphicsContext, _ map: MapScale) {
        let path = map.box(
            x: obstacle.centerX,
            z: obstacle.centerZ,
            yawDeg: obstacle.yawDeg,
            minX: -obstacle.widthM / 2,
            maxX: obstacle.widthM / 2,
            minZ: -obstacle.depthM / 2,
            maxZ: obstacle.depthM / 2
        )
        if obstacle.evidence.review == .confirmed {
            context.fill(path, with: .color(Color(hex: 0xEF4444, opacity: 0.8)))
            context.stroke(path, with: .color(Color(hex: 0xFCA5A5)), lineWidth: 1)
            return
        }
        context.fill(path, with: .color(Self.proposed.opacity(0.4)))
        var hatched = context
        hatched.clip(to: path)
        let bounds = path.boundingRect
        var lines = Path()
        for x in stride(from: bounds.minX - bounds.height, to: bounds.maxX, by: 4) {
            lines.move(to: CGPoint(x: x, y: bounds.minY))
            lines.addLine(to: CGPoint(x: x + bounds.height, y: bounds.maxY))
        }
        hatched.stroke(lines, with: .color(Color(hex: 0xFBBF24)), lineWidth: 0.5)
        context.stroke(path, with: .color(Self.proposed), lineWidth: 1)
    }

    private func draw(_ placement: Placement, _ context: GraphicsContext, _ map: MapScale) {
        let path = map.box(
            x: placement.x,
            z: placement.z,
            yawDeg: placement.yawDeg,
            minX: placement.bounds.minX,
            maxX: placement.bounds.maxX,
            minZ: placement.bounds.minZ,
            maxZ: placement.bounds.maxZ
        )
        let fill: UInt32
        switch fitResults[placement.id]?.verdict {
        case .clear: fill = 0x22C55E
        case .caution: fill = 0xF59E0B
        case .blocked: fill = 0xEF4444
        case nil: fill = 0x94A3B8
        }
        let isSelected = placement.id == selectedPlacementId
        context.fill(path, with: .color(Color(hex: fill, opacity: 0.67)))
        context.stroke(path, with: .color(.white.opacity(isSelected ? 1 : 0.6)), lineWidth: isSelected ? 1.5 : 0.5)
    }
}

/// Fits the room into the map, centred.
private struct MapScale {
    let scale: CGFloat
    private let origin: CGPoint
    private let minX: Float
    private let minZ: Float

    init?(_ corners: [Corner], _ size: CGSize) {
        let xs = corners.map(\.x)
        let zs = corners.map(\.z)
        guard let minX = xs.min(), let maxX = xs.max(), let minZ = zs.min(), let maxZ = zs.max() else { return nil }
        let padding: CGFloat = 4
        let width = CGFloat(max(maxX - minX, 0.5))
        let depth = CGFloat(max(maxZ - minZ, 0.5))
        scale = min(max(size.width - 2 * padding, 1) / width, max(size.height - 2 * padding, 1) / depth)
        origin = CGPoint(x: (size.width - width * scale) / 2, y: (size.height - depth * scale) / 2)
        self.minX = minX
        self.minZ = minZ
    }

    func point(_ x: Float, _ z: Float) -> CGPoint {
        CGPoint(x: origin.x + CGFloat(x - minX) * scale, y: origin.y + CGFloat(z - minZ) * scale)
    }

    /// The footprint of a box that is turned around (x, z), which need not be its middle.
    func box(x: Float, z: Float, yawDeg: Float, minX: Float, maxX: Float, minZ: Float, maxZ: Float) -> Path {
        let yaw = yawDeg * .pi / 180
        let cosine = cos(yaw)
        let sine = sin(yaw)
        let corners = [(minX, minZ), (maxX, minZ), (maxX, maxZ), (minX, maxZ)].map { localX, localZ in
            point(x + localX * cosine + localZ * sine, z - localX * sine + localZ * cosine)
        }
        var path = Path()
        path.addLines(corners)
        path.closeSubpath()
        return path
    }
}
