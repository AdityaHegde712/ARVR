import Foundation

extension RoomLayout {
    /// A rectangular room from tape measurements. It extends from the origin toward +X and -Z, with
    /// an optional door in the middle of the front wall.
    public static func rectangle(
        widthM: Float = 4,
        lengthM: Float = 3,
        heightM: Float = 2.6,
        doorWidthM: Float? = 0.9,
        checkLengthM: Float? = nil
    ) -> RoomLayout {
        let width = max(widthM, 0.5)
        let length = max(lengthM, 0.5)
        let height = max(heightM, 1.5)
        let measured = Evidence(source: .userMeasured, review: .confirmed, uncertaintyM: 0.01)

        var openings: [Opening] = []
        if let doorWidthM, doorWidthM > 0 {
            let doorWidth = min(doorWidthM, width - 0.1)
            let door = Opening(
                id: "door-1",
                wallId: "w0",
                kind: .door,
                offsetM: max((width - doorWidth) * 0.5, 0),
                widthM: doorWidth,
                sillM: 0,
                heightM: min(2.1, height - 0.1),
                swing: Swing(hingeSide: .start, opensInto: .room, maxAngleDeg: 90),
                evidence: measured
            )
            openings.append(door)
        }

        var scale = ScaleEvidence(calibration: ReferenceLength(label: "Width", lengthM: width, evidence: measured))
        if let checkLengthM, checkLengthM > 0 {
            scale.verification = ReferenceLength(label: "Check length", lengthM: checkLengthM, evidence: measured)
            scale.verificationErrorM = abs(checkLengthM - length)
        }

        return RoomLayout(
            schemaVersion: currentRoomSchemaVersion,
            id: "room-1",
            name: "My Room",
            revision: 0,
            corners: [
                Corner(id: "c0", x: 0, z: 0),
                Corner(id: "c1", x: width, z: 0),
                Corner(id: "c2", x: width, z: -length),
                Corner(id: "c3", x: 0, z: -length),
            ],
            walls: [
                Wall(id: "w0", startCornerId: "c0", endCornerId: "c1", evidence: measured),
                Wall(id: "w1", startCornerId: "c1", endCornerId: "c2", evidence: measured),
                Wall(id: "w2", startCornerId: "c2", endCornerId: "c3", evidence: measured),
                Wall(id: "w3", startCornerId: "c3", endCornerId: "c0", evidence: measured),
            ],
            ceilingHeight: Measured(valueM: height, evidence: measured),
            openings: openings,
            obstacles: [],
            placements: [],
            observedFloor: [],
            scale: scale,
            reconstruction: nil
        )
    }

    /// The room shown before the user measures or scans anything. Nobody measured it, so it is only
    /// proposed. If it were confirmed, the first scan could not replace it.
    public static var placeholder: RoomLayout {
        let guess = Evidence(source: .modelInferred, review: .proposed)
        var room = rectangle()
        for index in room.walls.indices { room.walls[index].evidence = guess }
        for index in room.openings.indices { room.openings[index].evidence = guess }
        room.ceilingHeight.evidence = guess
        room.scale = ScaleEvidence()
        return room
    }
}
