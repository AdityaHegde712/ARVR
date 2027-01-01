import Foundation

/// Holds the room being edited. Every change is one undo step, is checked for fit and is saved.
public final class RoomEditor {
    private enum Drag {
        case none, started, moved
    }

    private var history: UndoHistory
    private let evaluator: SweptFitEvaluator
    private let onCommit: (RoomLayout) -> Void
    private var drag = Drag.none

    public var layout: RoomLayout { history.current }
    public private(set) var selectedPlacementId: String?
    public private(set) var selectedObstacleId: String?
    public private(set) var fitResults: [String: FitResult] = [:]
    /// The verdict to show for the selected furniture. After a refused move it says why.
    public private(set) var activeFitResult: FitResult?

    public init(
        layout: RoomLayout = .placeholder,
        evaluator: SweptFitEvaluator = SweptFitEvaluator(),
        onCommit: @escaping (RoomLayout) -> Void = { _ in }
    ) {
        history = UndoHistory(layout)
        self.evaluator = evaluator
        self.onCommit = onCommit
        recomputeFits()
    }

    public var canUndo: Bool { history.canUndo }
    public var canRedo: Bool { history.canRedo }
    public var proposedCount: Int { count(.proposed) }
    public var confirmedCount: Int { count(.confirmed) }

    public var selectedPlacement: Placement? { layout.placements.first { $0.id == selectedPlacementId } }
    public var selectedObstacle: Obstacle? { layout.obstacles.first { $0.id == selectedObstacleId } }

    private func count(_ review: Review) -> Int {
        let evidence = layout.walls.map(\.evidence) + layout.openings.map(\.evidence)
            + layout.obstacles.map(\.evidence)
        return evidence.filter { $0.review == review }.count
    }

    // MARK: - Room

    /// Replaces the shell with a measured rectangle and keeps obstacles and furniture.
    public func updateRoomDimensions(
        widthM: Float,
        lengthM: Float,
        heightM: Float,
        doorWidthM: Float?,
        checkLengthM: Float?,
        wholeFloorObserved: Bool
    ) {
        let measured = RoomLayout.rectangle(
            widthM: widthM,
            lengthM: lengthM,
            heightM: heightM,
            doorWidthM: doorWidthM,
            checkLengthM: checkLengthM
        )
        edit { room in
            room.corners = measured.corners
            room.walls = measured.walls
            room.ceilingHeight = measured.ceilingHeight
            room.openings = measured.openings
            room.observedFloor = wholeFloorObserved ? [Polygon(vertices: measured.corners)] : []
            room.scale = measured.scale
        }
    }

    /// Confirms everything that is still a suggestion, in one undo step.
    public func acceptAllProposals() {
        guard proposedCount > 0 || layout.ceilingHeight.evidence.review != .confirmed else { return }
        edit { room in
            for index in room.walls.indices { room.walls[index].evidence.review = .confirmed }
            for index in room.openings.indices { room.openings[index].evidence.review = .confirmed }
            for index in room.obstacles.indices { room.obstacles[index].evidence.review = .confirmed }
            room.ceilingHeight.evidence.review = .confirmed
        }
    }

    /// Removes everything that is still a suggestion.
    public func clearAllProposed() {
        guard proposedCount > 0 else { return }
        edit { room in
            room.walls.removeAll { $0.evidence.review == .proposed }
            // An opening whose wall is gone would make the room invalid, and it could not be loaded again.
            let wallIds = Set(room.walls.map(\.id))
            room.openings.removeAll { $0.evidence.review == .proposed || !wallIds.contains($0.wallId) }
            let obstacleCount = room.obstacles.count
            room.obstacles.removeAll { $0.evidence.review == .proposed }
            if room.obstacles.count != obstacleCount {
                room.observedFloor = []
            }
        }
    }

    /// Merges a scan without ever overwriting anything confirmed.
    ///
    /// Corners, walls and openings form one shell in the scan's own coordinates, and every scan reuses
    /// the same ids, so a shell is replaced as a whole or not at all.
    ///
    /// Returns false and keeps the current room if the result would be invalid, because an invalid
    /// room cannot be loaded again.
    public func mergeProposal(_ proposal: RoomProposal) -> Bool {
        var room = layout
        room.advanceRevision()

        let ring = proposal.proposedCorners.isEmpty ? room.corners : proposal.proposedCorners
        let ringIds = Set(ring.map(\.id))
        let hasConfirmedWall = room.walls.contains { $0.evidence.review == .confirmed }
        let proposesShell = !proposal.proposedCorners.isEmpty || !proposal.proposedWalls.isEmpty
        let wallsMatchRing = proposal.proposedWalls.allSatisfy {
            ringIds.contains($0.startCornerId) && ringIds.contains($0.endCornerId)
        }
        let replacesShell = !hasConfirmedWall && proposesShell && ring.count >= 3 && wallsMatchRing

        if replacesShell {
            let wallIds = Set(proposal.proposedWalls.map(\.id))
            let keptOpenings = room.openings.filter {
                $0.evidence.review == .confirmed && wallIds.contains($0.wallId)
            }
            room.corners = ring
            room.walls = proposal.proposedWalls
            room.openings = Self.merge(keptOpenings, with: proposal.proposedOpenings, id: \.id)
            room.scale = ScaleEvidence()
            room.unknownPatches = []
        }
        // Suggestions from an earlier scan do not carry over into the next one.
        if replacesShell || !proposal.proposedObstacles.isEmpty {
            let keptObstacles = room.obstacles.filter { $0.evidence.review == .confirmed }
            room.obstacles = Self.merge(keptObstacles, with: proposal.proposedObstacles, id: \.id)
        }
        if room.ceilingHeight.evidence.review != .confirmed, let ceiling = proposal.ceilingHeight {
            room.ceilingHeight = ceiling
        }
        if replacesShell || !proposal.proposedObservedFloor.isEmpty {
            room.observedFloor = proposal.proposedObservedFloor
        }
        room.reconstruction = proposal.reconstruction

        guard RoomValidator.validate(room).isEmpty else { return false }
        commit(room)
        return true
    }

    /// Adds the proposed items, except where a confirmed one already has that id.
    private static func merge<Item>(
        _ confirmed: [Item],
        with proposed: [Item],
        id: KeyPath<Item, String>
    ) -> [Item] {
        let taken = Set(confirmed.map { $0[keyPath: id] })
        return confirmed + proposed.filter { !taken.contains($0[keyPath: id]) }
    }

    // MARK: - Obstacles

    public func addObstacle(_ obstacle: Obstacle) {
        selectedPlacementId = nil
        edit { $0.obstacles.append(obstacle) }
        selectedObstacleId = obstacle.id
    }

    public func updateObstacle(_ obstacle: Obstacle) {
        guard let index = layout.obstacles.firstIndex(where: { $0.id == obstacle.id }) else { return }
        edit { $0.obstacles[index] = obstacle }
    }

    /// What was under the obstacle has not been seen, so the floor has to be confirmed again.
    public func removeObstacle(_ id: String) {
        guard layout.obstacles.contains(where: { $0.id == id }) else { return }
        edit { room in
            room.obstacles.removeAll { $0.id == id }
            room.observedFloor = []
        }
    }

    public func selectObstacle(_ id: String) {
        guard layout.obstacles.contains(where: { $0.id == id }) else { return }
        selectedObstacleId = id
        selectedPlacementId = nil
        activeFitResult = nil
    }

    // MARK: - Furniture

    /// Puts a model in the middle of the room and selects it.
    public func placeModel(id modelId: String, bounds: ModelBounds, assetSha256: String) {
        let center = layout.center
        let placement = Placement(
            id: "place-\(shortId())",
            modelId: modelId,
            x: center.x,
            z: center.z,
            elevationM: 0,
            yawDeg: 0,
            bounds: bounds,
            assetSha256: assetSha256
        )
        edit { $0.placements.append(placement) }
        selectPlacement(placement.id)
    }

    /// Selects furniture, or clears the selection with nil.
    public func selectPlacement(_ id: String?) {
        selectedPlacementId = layout.placements.contains { $0.id == id } ? id : nil
        selectedObstacleId = nil
        activeFitResult = selectedPlacementId.flatMap { fitResults[$0] }
    }

    /// Everything until `endDrag` becomes one undo step and is saved once.
    public func beginDrag() {
        drag = .started
    }

    public func endDrag() {
        let moved = drag == .moved
        drag = .none
        if moved { onCommit(layout) }
    }

    /// Moves the selected furniture in a straight line. If something is in the way, it stops at the
    /// last free spot before it.
    public func moveSelected(toX x: Float, z: Float) {
        guard let current = selectedPlacement else { return }

        func pose(_ fraction: Double) -> Placement {
            var moved = current
            moved.x = Float(Double(current.x) + (Double(x) - Double(current.x)) * fraction)
            moved.z = Float(Double(current.z) + (Double(z) - Double(current.z)) * fraction)
            return moved
        }

        // Exactly the requested spot, because a rounded one could miss the wall it touches.
        var target = current
        target.x = x
        target.z = z
        let result = evaluator.evaluateSweep(layout, from: current, to: target)
        if result.verdict != .blocked {
            replacePlacement(target)
        } else {
            var free = 0.0
            var blocked = 1.0
            for _ in 0..<12 {
                let middle = 0.5 * (free + blocked)
                if evaluator.evaluateSweep(layout, from: current, to: pose(middle)).verdict == .blocked {
                    blocked = middle
                } else {
                    free = middle
                }
            }
            if free > 0.001 { replacePlacement(pose(free)) }
        }
        activeFitResult = result
    }

    /// Turns the selected furniture, if there is room for the whole turn.
    public func rotateSelected(byDegrees degrees: Float) {
        guard let current = selectedPlacement else { return }
        var turned = current
        turned.yawDeg += degrees
        let result = evaluator.evaluateSweep(layout, from: current, to: turned)
        if result.verdict != .blocked {
            replacePlacement(turned)
        }
        activeFitResult = result
    }

    public func removeSelected() {
        if let id = selectedPlacementId {
            edit { room in room.placements.removeAll { $0.id == id } }
        } else if let id = selectedObstacleId {
            removeObstacle(id)
        }
    }

    private func replacePlacement(_ placement: Placement) {
        guard let index = layout.placements.firstIndex(where: { $0.id == placement.id }) else { return }
        edit { $0.placements[index] = placement }
    }

    // MARK: - History

    public func undo() {
        if history.undo() { layoutChanged() }
    }

    public func redo() {
        if history.redo() { layoutChanged() }
    }

    private func edit(_ change: (inout RoomLayout) -> Void) {
        var next = layout
        change(&next)
        next.advanceRevision()
        commit(next)
    }

    private func commit(_ next: RoomLayout) {
        if drag == .moved {
            history.replaceCurrent(with: next)
        } else {
            history.push(next)
        }
        layoutChanged()
    }

    private func layoutChanged() {
        if selectedPlacement == nil { selectedPlacementId = nil }
        if selectedObstacle == nil { selectedObstacleId = nil }
        recomputeFits()
        if drag == .none {
            onCommit(layout)
        } else {
            drag = .moved
        }
    }

    private func recomputeFits() {
        let room = layout
        fitResults = [:]
        for placement in room.placements {
            fitResults[placement.id] = evaluator.evaluate(room, placement)
        }
        activeFitResult = selectedPlacementId.flatMap { fitResults[$0] }
    }
}

extension RoomLayout {
    /// The average of the corners.
    public var center: (x: Float, z: Float) {
        guard !corners.isEmpty else { return (0, 0) }
        let count = Float(corners.count)
        return (corners.map(\.x).reduce(0, +) / count, corners.map(\.z).reduce(0, +) / count)
    }
}

/// Short enough to read, unique enough for one room.
public func shortId() -> String {
    String(UUID().uuidString.prefix(8)).lowercased()
}
