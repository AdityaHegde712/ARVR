import Foundation
import XCTest
@testable import RoomCore

/// macOS has a Polygon of its own.
private typealias Polygon = RoomCore.Polygon

/// The fields the scan computer and Android added for furnished rooms.
final class FurnishedScanTests: XCTestCase {
    func testScanWithFurnitureDetailsIsAcceptedAndKeepsThem() throws {
        var json = try goldenProposal()
        json["shellBounds"] = ["widthM": 4.0, "lengthM": 5.0, "heightM": 2.5, "yawDeg": 0.0]
        var obstacles = try XCTUnwrap(json["proposedObstacles"] as? [[String: Any]])
        obstacles[0]["category"] = "BED"
        obstacles[0]["colorHex"] = "#A0B1C2"
        json["proposedObstacles"] = obstacles

        let proposal = try StrictJSON.decode(RoomProposal.self, from: data(json))

        XCTAssertEqual(proposal.shellBounds, ShellBounds(widthM: 4, lengthM: 5, heightM: 2.5))
        let editor = RoomEditor(layout: .placeholder)
        XCTAssertTrue(editor.mergeProposal(proposal))
        let bed = try XCTUnwrap(editor.layout.obstacles.first)
        XCTAssertEqual(bed.category, .bed)
        XCTAssertEqual(bed.colorHex, "#A0B1C2")
        XCTAssertEqual(bed.disposition, .present)
        XCTAssertEqual(try StrictJSON.decode(RoomLayout.self, from: JSONEncoder().encode(editor.layout)), editor.layout)
    }

    func testDocumentsFromBeforeTheNewFieldsStillOpen() throws {
        let proposal = try StrictJSON.decode(RoomProposal.self, from: data(goldenProposal()))
        XCTAssertNil(proposal.shellBounds)
        XCTAssertEqual(proposal.proposedObstacles.first?.disposition, .present)

        let encoded = try JSONEncoder().encode(RoomLayout.placeholder)
        var room = try XCTUnwrap(JSONSerialization.jsonObject(with: encoded) as? [String: Any])
        XCTAssertNotNil(room.removeValue(forKey: "unknownPatches"))
        XCTAssertEqual(try StrictJSON.decode(RoomLayout.self, from: data(room)), .placeholder)
    }

    func testReallyUnknownFieldsAreStillRefused() throws {
        var json = try goldenProposal()
        json["surprise"] = true
        XCTAssertThrowsError(try StrictJSON.decode(RoomProposal.self, from: data(json)))
    }

    func testFloorUnderARemovedItemIsNeverClear() {
        var room = clearRoom()
        XCTAssertEqual(verdict(in: room), .clear)

        // Around the whole footprint, across one side of it, and away from it.
        room.unknownPatches = [square(centerX: 2, halfWidth: 1)]
        XCTAssertEqual(verdict(in: room), .caution)
        room.unknownPatches = [square(centerX: 2.5, halfWidth: 0.2)]
        XCTAssertEqual(verdict(in: room), .caution)
        room.unknownPatches = [square(centerX: 0.5, halfWidth: 0.2)]
        XCTAssertEqual(verdict(in: room), .clear)
    }

    func testMovingAcrossAPatchIsNoticedEvenWhenBothEndsAreFree() {
        var room = clearRoom()
        room.unknownPatches = [square(centerX: 2, halfWidth: 0.05)]
        var start = item
        start.x = 1
        var end = item
        end.x = 3

        let result = SweptFitEvaluator().evaluateSweep(room, from: start, to: end)

        XCTAssertEqual(result.verdict, .caution)
        XCTAssertEqual(result.reasons, ["Footprint crosses UNKNOWN area where a removed item stood."])
    }

    func testTinyFootprintCrossingGapBetweenObservedRegions() {
        var room = clearRoom()
        var start = item
        start.x = 1
        start.bounds = ModelBounds(minX: -0.005, minY: 0, minZ: -0.005,
                                   maxX: 0.005, maxY: 0.1, maxZ: 0.005)
        var end = start
        end.x = 2
        let evaluator = SweptFitEvaluator()

        // The old 5 cm steps sampled x = 1 and 1.05, missing this 2 mm gap.
        room.observedFloor = [strip(0, 1.024), strip(1.026, 4)]
        XCTAssertEqual(evaluator.evaluate(room, start).verdict, .clear)
        XCTAssertEqual(evaluator.evaluate(room, end).verdict, .clear)
        for (a, b) in [(start, end), (end, start)] {
            let result = evaluator.evaluateSweep(room, from: a, to: b)
            XCTAssertEqual(result.verdict, .caution)
            XCTAssertEqual(result.reasons, ["Unobserved floor hole / gap under swept footprint."])
        }

        room.observedFloor = [strip(0, 1.025), strip(1.025, 4)]
        XCTAssertEqual(evaluator.evaluateSweep(room, from: start, to: end).verdict, .clear)
    }

    func testTurnSweepsOutsideObservedFloorDespiteCoveredEndpoints() {
        var room = clearRoom()
        room.observedFloor = [strip(1.5, 2.5)]
        var end = item
        end.yawDeg = 90
        let evaluator = SweptFitEvaluator()
        XCTAssertEqual(evaluator.evaluate(room, item).verdict, .clear)
        XCTAssertEqual(evaluator.evaluate(room, end).verdict, .clear)
        // At 45 degrees the square extends 0.566 m from its centre.
        XCTAssertEqual(evaluator.evaluateSweep(room, from: item, to: end).verdict, .caution)
    }

    private func strip(_ left: Float, _ right: Float) -> Polygon {
        Polygon(vertices: [
            Corner(id: "a", x: left, z: 0), Corner(id: "b", x: right, z: 0),
            Corner(id: "c", x: right, z: -4), Corner(id: "d", x: left, z: -4),
        ])
    }

    func testObstaclePlannedForRemovalWarnsInsteadOfBlocking() {
        var room = clearRoom()
        room.obstacles = [Obstacle(
            id: "bed", label: "Bed", centerX: 2, centerZ: -2, yawDeg: 0, widthM: 1, depthM: 1,
            bottomM: 0, topM: 0.5, evidence: measured
        )]
        XCTAssertEqual(verdict(in: room), .blocked)

        room.obstacles[0].disposition = .plannedRemoval
        let result = SweptFitEvaluator().evaluate(room, item)

        XCTAssertEqual(result.verdict, .caution)
        XCTAssertEqual(result.reasons, ["Requires removing obstacle 'Bed' (bed)."])
    }

    private let measured = Evidence(source: .userMeasured, review: .confirmed, uncertaintyM: 0)

    private let item = Placement(
        id: "item", modelId: "item", x: 2, z: -2, elevationM: 0, yawDeg: 0,
        bounds: ModelBounds(minX: -0.4, minY: 0, minZ: -0.4, maxX: 0.4, maxY: 0.8, maxZ: 0.4),
        assetSha256: ""
    )

    private func verdict(in room: RoomLayout) -> FitVerdict {
        SweptFitEvaluator().evaluate(room, item).verdict
    }

    /// Measured, checked and seen completely, so that only the change under test can lower the verdict.
    private func clearRoom() -> RoomLayout {
        var room = RoomLayout.rectangle(widthM: 4, lengthM: 4, doorWidthM: nil, checkLengthM: 4)
        for index in room.walls.indices { room.walls[index].evidence = measured }
        room.ceilingHeight.evidence = measured
        room.observedFloor = [Polygon(vertices: room.corners)]
        return room
    }

    private func square(centerX: Float, halfWidth: Float) -> Polygon {
        Polygon(vertices: [
            Corner(id: "p0", x: centerX - halfWidth, z: -2 + halfWidth),
            Corner(id: "p1", x: centerX + halfWidth, z: -2 + halfWidth),
            Corner(id: "p2", x: centerX + halfWidth, z: -2 - halfWidth),
            Corner(id: "p3", x: centerX - halfWidth, z: -2 - halfWidth),
        ])
    }

    private func goldenProposal() throws -> [String: Any] {
        var root = URL(fileURLWithPath: #filePath)
        for _ in 0..<4 { root.deleteLastPathComponent() }
        let file = root.appendingPathComponent("services/room-recon/tests/golden_proposal_v1.json")
        return try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any])
    }

    private func data(_ json: [String: Any]) throws -> Data {
        try JSONSerialization.data(withJSONObject: json)
    }
}
