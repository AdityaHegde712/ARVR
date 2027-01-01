import RoomCore
import SceneKit
import simd
import SwiftUI

/// The 3D room. Drag the selected furniture to move it, drag anywhere else to orbit, use two fingers
/// to pan and zoom, and tap to select.
struct RoomSceneView: UIViewRepresentable {
    @ObservedObject var room: RoomModel
    let onObstacleTapped: (Obstacle) -> Void

    func makeCoordinator() -> RoomSceneController {
        RoomSceneController(room: room, onObstacleTapped: onObstacleTapped)
    }

    func makeUIView(context: Context) -> SCNView {
        context.coordinator.view
    }

    func updateUIView(_ view: SCNView, context: Context) {
        context.coordinator.update()
    }
}

@MainActor
final class RoomSceneController: NSObject, UIGestureRecognizerDelegate {
    private static let wallThickness: Float = 0.08

    private static let lensAngle: Float = 50

    let view = RoomView()
    private let room: RoomModel
    private let onObstacleTapped: (Obstacle) -> Void
    private let oneFingerPan = UIPanGestureRecognizer()

    private let cameraNode = SCNNode()
    private var camera = OrbitCamera()
    private var needsFraming = false
    private let shellNode = SCNNode()
    private var wallNodes: [String: SCNNode] = [:]
    private var hiddenWalls = Set<String>()
    private var furniture: [String: Furniture] = [:]
    private var shownShell: RoomLayout?
    private var shownObstacleId: String?
    /// From the finger to the middle of the furniture, while it is being dragged.
    private var dragOffset: SIMD2<Float>?

    private struct Furniture {
        let node = SCNNode()
        var look: Look?
    }

    private enum Look: Equatable {
        case model
        case box(UInt32)
    }

    init(room: RoomModel, onObstacleTapped: @escaping (Obstacle) -> Void) {
        self.room = room
        self.onObstacleTapped = onObstacleTapped
        super.init()

        let scene = SCNScene()
        scene.background.contents = UIColor(Color.screenBackground)
        scene.lightingEnvironment.contents = Self.softLight()
        scene.rootNode.addChildNode(shellNode)
        scene.rootNode.addChildNode(cameraNode)
        scene.rootNode.addChildNode(Self.ceilingLight())

        let lens = SCNCamera()
        lens.fieldOfView = CGFloat(Self.lensAngle)
        lens.zNear = 0.05
        lens.zFar = 200
        cameraNode.camera = lens

        view.scene = scene
        view.pointOfView = cameraNode
        view.antialiasingMode = .multisampling4X
        view.isAccessibilityElement = true
        view.accessibilityLabel = "3D room"
        view.onLayout = { [weak self] in self?.frameRoomIfNeeded() }
        addGestures()
    }

    // MARK: - Drawing

    func update() {
        let layout = room.editor.layout
        let height = layout.ceilingHeight.valueM
        if layout.corners != shownShell?.corners || height != shownShell?.ceilingHeight.valueM {
            camera.target = SIMD3(layout.center.x, height / 2, layout.center.z)
            needsFraming = true
        }
        // Everything except the furniture, which changes with every step of a drag.
        var shell = layout
        shell.placements = []
        shell.revision = 0
        let obstacleId = room.editor.selectedObstacleId
        if shell != shownShell || obstacleId != shownObstacleId {
            shownShell = shell
            shownObstacleId = obstacleId
            buildShell(shell, selectedObstacleId: obstacleId)
        }
        updateFurniture(layout.placements)
        updateCamera()
        frameRoomIfNeeded()
    }

    /// Steps back until a new room fits the screen from every side. This waits until the view has its
    /// size, because a narrow screen needs more distance.
    private func frameRoomIfNeeded() {
        let size = view.bounds.size
        guard needsFraming, size.width > 0, size.height > 0 else { return }
        needsFraming = false
        // The target is halfway up, so the bottom corners are as far away as the top ones.
        let radius = room.editor.layout.corners
            .map { simd_distance(SIMD3($0.x, 0, $0.z), camera.target) }
            .max() ?? 0
        let halfHeight = tan(Self.lensAngle / 2 * .pi / 180)
        let halfWidth = halfHeight * Float(size.width / size.height)
        camera.frame(radius: radius, halfAngle: atan(min(halfHeight, halfWidth)))
        updateCamera()
    }

    private func buildShell(_ layout: RoomLayout, selectedObstacleId: String?) {
        shellNode.childNodes.forEach { $0.removeFromParentNode() }
        wallNodes = [:]
        addFloor(layout)
        addWalls(layout)
        addOpenings(layout)
        addObstacles(layout, selectedId: selectedObstacleId)
    }

    private func addFloor(_ layout: RoomLayout) {
        let xs = layout.corners.map(\.x)
        let zs = layout.corners.map(\.z)
        guard layout.corners.count >= 3,
              let minX = xs.min(), let maxX = xs.max(),
              let minZ = zs.min(), let maxZ = zs.max()
        else { return }
        let floor = boxNode(
            SIMD3(maxX - minX, 0.04, maxZ - minZ),
            color: layout.observedFloor.isEmpty ? 0x2A303C : 0x334155
        )
        floor.simdPosition = SIMD3((minX + maxX) / 2, -0.02, (minZ + maxZ) / 2)
        shellNode.addChildNode(floor)
    }

    private func addWalls(_ layout: RoomLayout) {
        let height = layout.ceilingHeight.valueM
        for wall in layout.walls {
            guard let line = WallLine(wall, in: layout) else { continue }
            let isConfirmed = wall.evidence.review == .confirmed
            let node = boxNode(
                SIMD3(line.length, height, Self.wallThickness),
                color: isConfirmed ? 0xCBD5E1 : 0xF59E0B,
                opacity: isConfirmed ? 1 : 0.65
            )
            node.simdPosition = line.point(at: line.length / 2, y: height / 2)
            node.eulerAngles.y = line.yaw
            shellNode.addChildNode(node)
            wallNodes[wall.id] = node
        }
    }

    /// Doors and windows belong to their wall, so they disappear with it when it blocks the view.
    private func addOpenings(_ layout: RoomLayout) {
        for opening in layout.openings {
            guard let wallNode = wallNodes[opening.wallId],
                  let wall = layout.walls.first(where: { $0.id == opening.wallId }),
                  let line = WallLine(wall, in: layout)
            else { continue }
            // A little thicker than the wall, so it shows on both sides.
            let node = boxNode(
                SIMD3(opening.widthM, opening.heightM, Self.wallThickness + 0.02),
                color: 0x60A5FA
            )
            // Measured from the middle of the wall.
            node.simdPosition = SIMD3(
                opening.offsetM + opening.widthM / 2 - line.length / 2,
                opening.sillM + opening.heightM / 2 - layout.ceilingHeight.valueM / 2,
                0
            )
            wallNode.addChildNode(node)
        }
    }

    private func addObstacles(_ layout: RoomLayout, selectedId: String?) {
        for obstacle in layout.obstacles {
            let height = max(obstacle.topM - obstacle.bottomM, 0.05)
            let color: UInt32
            if obstacle.id == selectedId {
                color = 0x38BDF8
            } else {
                color = obstacle.evidence.review == .confirmed ? 0x64748B : 0xF59E0B
            }
            let node = boxNode(SIMD3(obstacle.widthM, height, obstacle.depthM), color: color)
            node.simdPosition = SIMD3(obstacle.centerX, obstacle.bottomM + height / 2, obstacle.centerZ)
            node.eulerAngles.y = obstacle.yawDeg * .pi / 180
            shellNode.addChildNode(node)
        }
    }

    private func updateFurniture(_ placements: [Placement]) {
        let ids = Set(placements.map(\.id))
        for id in furniture.keys.filter({ !ids.contains($0) }) {
            furniture.removeValue(forKey: id)?.node.removeFromParentNode()
        }
        for placement in placements {
            var item = furniture[placement.id] ?? Furniture()
            let newLook = look(of: placement)
            if item.look != newLook {
                item.node.childNodes.forEach { $0.removeFromParentNode() }
                item.node.addChildNode(content(newLook, for: placement))
                item.look = newLook
            }
            // The lowest point of the model stands on the floor, or on its elevation.
            item.node.simdPosition = SIMD3(placement.x, placement.elevationM - placement.bounds.minY, placement.z)
            item.node.eulerAngles.y = placement.yawDeg * .pi / 180
            if item.node.parent == nil { view.scene?.rootNode.addChildNode(item.node) }
            furniture[placement.id] = item
        }
    }

    private func look(of placement: Placement) -> Look {
        if room.modelNodes[placement.modelId] != nil { return .model }
        if room.editor.fitResults[placement.id]?.verdict == .blocked { return .box(0xEF4444) }
        return .box(placement.id == room.editor.selectedPlacementId ? 0x38BDF8 : 0x94A3B8)
    }

    private func content(_ look: Look, for placement: Placement) -> SCNNode {
        switch look {
        case .model:
            return room.modelNodes[placement.modelId]?.clone() ?? SCNNode()
        case .box(let color):
            let bounds = placement.bounds
            let low = SIMD3<Float>(bounds.minX, bounds.minY, bounds.minZ)
            let high = SIMD3<Float>(bounds.maxX, bounds.maxY, bounds.maxZ)
            let node = boxNode(simd_max(high - low, SIMD3<Float>(repeating: 0.1)), color: color)
            node.simdPosition = (low + high) / 2
            return node
        }
    }

    private func boxNode(_ size: SIMD3<Float>, color: UInt32, opacity: Double = 1) -> SCNNode {
        let box = SCNBox(width: CGFloat(size.x), height: CGFloat(size.y), length: CGFloat(size.z), chamferRadius: 0)
        let material = SCNMaterial()
        material.lightingModel = .physicallyBased
        material.diffuse.contents = UIColor(Color(hex: color, opacity: opacity))
        material.roughness.contents = 0.85
        material.metalness.contents = 0.0
        box.materials = [material]
        return SCNNode(geometry: box)
    }

    private static func ceilingLight() -> SCNNode {
        let light = SCNLight()
        light.type = .directional
        light.intensity = 700
        let node = SCNNode()
        node.light = light
        node.eulerAngles = SCNVector3(-Float.pi / 3, Float.pi / 5, 0)
        return node
    }

    /// Light from all sides, brighter from above. Without it, metal parts would be black.
    private static func softLight() -> UIImage {
        let size = CGSize(width: 64, height: 32)
        return UIGraphicsImageRenderer(size: size).image { context in
            let colors = [UIColor(white: 0.95, alpha: 1).cgColor, UIColor(white: 0.35, alpha: 1).cgColor]
            guard let gradient = CGGradient(colorsSpace: nil, colors: colors as CFArray, locations: [0, 1])
            else { return }
            context.cgContext.drawLinearGradient(
                gradient,
                start: .zero,
                end: CGPoint(x: 0, y: size.height),
                options: []
            )
        }
    }

    /// Moves the camera and hides the walls that would block its view.
    private func updateCamera() {
        let position = camera.position
        cameraNode.simdPosition = position
        cameraNode.simdLook(at: camera.target)
        hiddenWalls = RoomCutaway.hiddenWalls(
            in: room.editor.layout,
            cameraX: Double(position.x),
            cameraZ: Double(position.z),
            previouslyHidden: hiddenWalls
        )
        for (id, node) in wallNodes {
            node.isHidden = hiddenWalls.contains(id)
        }
    }

    // MARK: - Gestures

    private func addGestures() {
        oneFingerPan.maximumNumberOfTouches = 1
        oneFingerPan.addTarget(self, action: #selector(dragOrOrbit(_:)))
        let twoFingerPan = UIPanGestureRecognizer(target: self, action: #selector(slide(_:)))
        twoFingerPan.minimumNumberOfTouches = 2
        let pinch = UIPinchGestureRecognizer(target: self, action: #selector(zoom(_:)))
        let tap = UITapGestureRecognizer(target: self, action: #selector(selectTapped(_:)))
        for gesture in [oneFingerPan, twoFingerPan, pinch, tap] {
            gesture.delegate = self
            view.addGestureRecognizer(gesture)
        }
    }

    /// Two fingers can slide and zoom at once.
    func gestureRecognizer(
        _ first: UIGestureRecognizer,
        shouldRecognizeSimultaneouslyWith second: UIGestureRecognizer
    ) -> Bool {
        first !== oneFingerPan && second !== oneFingerPan
    }

    @objc private func dragOrOrbit(_ gesture: UIPanGestureRecognizer) {
        let moved = gesture.translation(in: view)
        let finger = gesture.location(in: view)
        switch gesture.state {
        case .began:
            let touchDown = CGPoint(x: finger.x - moved.x, y: finger.y - moved.y)
            guard let selected = room.editor.selectedPlacement, let hit = floorPoint(at: touchDown) else { return }
            let offset = SIMD2<Float>(selected.x, selected.z) - hit
            if simd_length(offset) <= max(0.6, footprintRadius(selected)) {
                dragOffset = offset
                room.edit { $0.beginDrag() }
            }
        case .changed:
            if let dragOffset {
                guard let hit = floorPoint(at: finger) else { return }
                let target = hit + dragOffset
                room.edit { $0.moveSelected(toX: target.x, z: target.y) }
            } else {
                camera.orbit(byPoints: moved)
                gesture.setTranslation(.zero, in: view)
                updateCamera()
            }
        case .ended, .cancelled, .failed:
            if dragOffset != nil {
                dragOffset = nil
                room.edit { $0.endDrag() }
            }
        default:
            break
        }
    }

    @objc private func slide(_ gesture: UIPanGestureRecognizer) {
        camera.slide(byPoints: gesture.translation(in: view), viewHeight: view.bounds.height)
        gesture.setTranslation(.zero, in: view)
        updateCamera()
    }

    @objc private func zoom(_ gesture: UIPinchGestureRecognizer) {
        camera.zoom(by: Float(gesture.scale))
        gesture.scale = 1
        updateCamera()
    }

    @objc private func selectTapped(_ gesture: UITapGestureRecognizer) {
        guard let hit = floorPoint(at: gesture.location(in: view)) else { return }
        let layout = room.editor.layout

        func distance(_ x: Float, _ z: Float) -> Float { simd_distance(SIMD2<Float>(x, z), hit) }

        let placement = layout.placements
            .min { distance($0.x, $0.z) < distance($1.x, $1.z) }
        let obstacle = layout.obstacles
            .min { distance($0.centerX, $0.centerZ) < distance($1.centerX, $1.centerZ) }

        if let placement, distance(placement.x, placement.z) < 1.2 {
            room.edit { $0.selectPlacement(placement.id) }
        } else if let obstacle, distance(obstacle.centerX, obstacle.centerZ) < 1 {
            room.edit { $0.selectObstacle(obstacle.id) }
            onObstacleTapped(obstacle)
        } else {
            room.edit { $0.selectPlacement(nil) }
        }
    }

    private func footprintRadius(_ placement: Placement) -> Float {
        let bounds = placement.bounds
        return hypot(bounds.maxX - bounds.minX, bounds.maxZ - bounds.minZ) / 2
    }

    /// Where a point on the screen meets the floor, as (x, z).
    private func floorPoint(at point: CGPoint) -> SIMD2<Float>? {
        let near = SIMD3<Float>(view.unprojectPoint(SCNVector3(Float(point.x), Float(point.y), Float(0))))
        let far = SIMD3<Float>(view.unprojectPoint(SCNVector3(Float(point.x), Float(point.y), Float(1))))
        let direction = far - near
        guard abs(direction.y) > 1e-5 else { return nil }
        let distance = -near.y / direction.y
        guard distance > 0, distance.isFinite else { return nil }
        let hit = near + direction * distance
        return SIMD2<Float>(hit.x, hit.z)
    }
}

/// Tells when it has got its size.
final class RoomView: SCNView {
    var onLayout: (() -> Void)?

    override func layoutSubviews() {
        super.layoutSubviews()
        onLayout?()
    }
}

/// The line a wall stands on.
private struct WallLine {
    let length: Float
    /// Turns the X axis into the direction of the wall.
    let yaw: Float
    private let start: SIMD2<Float>
    private let direction: SIMD2<Float>

    init?(_ wall: Wall, in layout: RoomLayout) {
        guard let corners = layout.corners(of: wall) else { return nil }
        let from = SIMD2<Float>(corners.start.x, corners.start.z)
        let delta = SIMD2<Float>(corners.end.x, corners.end.z) - from
        let distance = simd_length(delta)
        guard distance > 1e-4 else { return nil }
        start = from
        length = distance
        direction = delta / distance
        yaw = -atan2(delta.y, delta.x)
    }

    func point(at offset: Float, y: Float) -> SIMD3<Float> {
        let point = start + direction * offset
        return SIMD3<Float>(point.x, y, point.y)
    }
}

/// A camera that circles around a point in the room.
private struct OrbitCamera {
    var target = SIMD3<Float>(2, 0, -1.5)
    private var distance: Float = 6.7
    private var turn: Float = 0
    private var tilt: Float = 0.68

    init() {}

    var position: SIMD3<Float> {
        let flat = distance * cos(tilt)
        return target + SIMD3<Float>(flat * sin(turn), distance * sin(tilt), flat * cos(turn))
    }

    mutating func orbit(byPoints moved: CGPoint) {
        turn -= Float(moved.x) * 0.008
        // Never below the floor and never straight down, where "up" has no direction.
        tilt = min(max(tilt + Float(moved.y) * 0.008, 0.05), 1.5)
    }

    /// Slides over the floor at about the speed of the fingers.
    mutating func slide(byPoints moved: CGPoint, viewHeight: CGFloat) {
        let metresPerPoint = distance / Float(max(viewHeight, 1))
        let right = SIMD3<Float>(cos(turn), 0, -sin(turn)) * Float(moved.x)
        let back = SIMD3<Float>(sin(turn), 0, cos(turn)) * Float(moved.y)
        target -= (right + back) * metresPerPoint
    }

    mutating func zoom(by scale: Float) {
        guard scale > 0 else { return }
        setDistance(distance / scale)
    }

    /// Goes far enough away to see everything within `radius` of the target.
    mutating func frame(radius: Float, halfAngle: Float) {
        guard radius > 0, radius.isFinite else { return }
        setDistance(radius / sin(halfAngle))
    }

    private mutating func setDistance(_ metres: Float) {
        distance = min(max(metres, 1), 30)
    }
}
