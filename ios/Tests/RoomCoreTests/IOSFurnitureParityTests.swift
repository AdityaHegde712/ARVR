import Foundation
import XCTest
@testable import RoomCore

final class IOSFurnitureParityTests: XCTestCase {
    private func photoDraft() throws -> Data {
        let root = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        return try Data(contentsOf: root.appendingPathComponent(
            "services/room-recon/tests/golden_proposal_v1.json"
        ))
    }

    func testPhotoProposalKeepsMetricGeometryAndRejectedPhotoIndices() throws {
        let proposal = try JSONDecoder().decode(RoomProposal.self, from: photoDraft())
        XCTAssertEqual(proposal.baseRevision, 3)
        XCTAssertEqual(proposal.rejectedPhotoIndices, [1])
        XCTAssertEqual(proposal.proposedCorners.first { $0.id == "c2" }?.x, 2)
        XCTAssertEqual(proposal.proposedWalls.first?.endCornerId, "c2")
        XCTAssertEqual(proposal.proposedOpenings.first?.wallId, "w1")
        XCTAssertEqual(proposal.proposedOpenings.first?.widthM, 0.8)
        XCTAssertEqual(proposal.proposedObstacles.first?.centerZ, -1)
        XCTAssertEqual(proposal.ceilingHeight?.valueM, 2.5)
    }

    func testCorruptPhotoResponseCannotBecomeAnEmptyRoom() throws {
        let truncated = Data(try photoDraft().dropLast(8))
        for invalid in [Data(), Data("{}".utf8), Data("[]".utf8), truncated] {
            XCTAssertThrowsError(try JSONDecoder().decode(RoomProposal.self, from: invalid))
        }
    }

    func testOpenPhotoDraftCannotGuaranteeSofaFits() throws {
        let proposal = try JSONDecoder().decode(RoomProposal.self, from: photoDraft())
        let room = try Room(proposal: proposal)
        let sofa = Placement(widthM: 2.19, depthM: 0.9, centerX: 1, centerZ: -3, yawDeg: 0)
        let result = room.fit(sofa)
        XCTAssertNotEqual(result.verdict, .clear)
        XCTAssertFalse(result.reasons.isEmpty)
    }

    func testEditingPlacementReevaluatesFitAtActualScale() throws {
        let room = try Room.rectangle(widthM: 4, depthM: 4)
        var sofa = Placement(widthM: 2.19, depthM: 0.9, centerX: 2, centerZ: -2, yawDeg: 0)
        let original = room.fit(sofa).verdict
        XCTAssertNotEqual(original, .blocked)
        sofa.centerX = 0.8
        XCTAssertEqual(room.fit(sofa).verdict, .blocked)
        sofa.yawDeg = 90
        XCTAssertNotEqual(room.fit(sofa).verdict, .blocked)
        sofa.yawDeg = 180
        XCTAssertEqual(room.fit(sofa).verdict, .blocked)
        sofa.centerX = 2
        XCTAssertEqual(room.fit(sofa).verdict, original)
        XCTAssertEqual(sofa.widthM, 2.19)
        XCTAssertEqual(sofa.depthM, 0.9)
    }

    func testInvalidDimensionsNeverGiveClearFit() throws {
        let room = try Room.rectangle(widthM: 4, depthM: 4)
        for width in [0, -1, Double.nan, Double.infinity, 40] {
            let item = Placement(widthM: width, depthM: 1, centerX: 2, centerZ: -2, yawDeg: 0)
            XCTAssertNotEqual(room.fit(item).verdict, .clear)
        }
    }
}

// MARK: - The app's types in the words of these tests

private struct UnusableRoom: Error {}

private struct Room {
    private let layout: RoomLayout

    private init(_ layout: RoomLayout) throws {
        guard RoomValidator.validate(layout).isEmpty else { throw UnusableRoom() }
        self.layout = layout
    }

    init(proposal: RoomProposal) throws {
        let editor = RoomEditor()
        guard editor.mergeProposal(proposal) else { throw UnusableRoom() }
        try self.init(editor.layout)
    }

    static func rectangle(widthM: Float, depthM: Float) throws -> Room {
        try Room(RoomLayout.rectangle(widthM: widthM, lengthM: depthM, doorWidthM: nil))
    }

    func fit(_ item: Placement) -> FitResult {
        SweptFitEvaluator().evaluate(layout, item.inRoom)
    }
}

/// Furniture whose origin is in the middle of its footprint.
private struct Placement {
    var widthM: Double
    var depthM: Double
    var centerX: Double
    var centerZ: Double
    var yawDeg: Double

    var inRoom: RoomCore.Placement {
        RoomCore.Placement(
            id: "item",
            modelId: "item",
            x: Float(centerX),
            z: Float(centerZ),
            elevationM: 0,
            yawDeg: Float(yawDeg),
            bounds: ModelBounds(
                minX: Float(-widthM / 2),
                minY: 0,
                minZ: Float(-depthM / 2),
                maxX: Float(widthM / 2),
                maxY: 0.8,
                maxZ: Float(depthM / 2)
            ),
            assetSha256: ""
        )
    }
}
