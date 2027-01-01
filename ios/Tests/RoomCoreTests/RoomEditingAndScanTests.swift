import Foundation
import os
import XCTest
@testable import RoomCore

final class RoomEditingAndScanTests: XCTestCase {
    /// Touching a wall is blocked, as on Android. 3.5 + (0.4 - 3.5) is slightly more than 0.4 in Float,
    /// so a recomputed target would miss the wall.
    func testDraggingFurnitureAgainstAWallIsBlocked() {
        var layout = RoomLayout.rectangle(widthM: 4, lengthM: 4, doorWidthM: nil)
        layout.placements = [box(x: 3.5, z: -2)]
        let editor = RoomEditor(layout: layout)
        editor.selectPlacement("box")

        editor.moveSelected(toX: 0.4, z: -2)

        XCTAssertEqual(editor.activeFitResult?.verdict, .blocked)
        XCTAssertEqual(try XCTUnwrap(editor.selectedPlacement).x, 0.4, accuracy: 0.002)
        XCTAssertGreaterThan(try XCTUnwrap(editor.selectedPlacement).x, 0.4)
    }

    func testRoomWithTheHighestRevisionCanStillBeEdited() {
        var layout = RoomLayout.rectangle(widthM: 4, lengthM: 4, doorWidthM: nil)
        layout.revision = .max
        layout.placements = [box(x: 2, z: -2)]
        let editor = RoomEditor(layout: layout)
        editor.selectPlacement("box")

        editor.removeSelected()

        XCTAssertTrue(editor.layout.placements.isEmpty)
        XCTAssertEqual(editor.layout.revision, .max)
        XCTAssertEqual(RoomValidator.validate(editor.layout), [])
    }

    func testCancellingDuringTheDownloadDeletesTheJobBeforeReturning() async throws {
        let server = CancellingServer(result: try Data(contentsOf: goldenProposal))
        let runner = ReconScanRunner(client: RoomReconClient(transport: server), sleep: { _ in })
        let config = try ReconServerConfig(address: "192.168.1.20:8000", token: "test")

        let scan = Task { try await runner.run([Data([1]), Data([2])], on: config) { _ in } }
        do {
            _ = try await scan.value
            XCTFail("A cancelled scan must not return a draft.")
        } catch {
            XCTAssertTrue(error is CancellationError, "\(error)")
        }
        XCTAssertTrue(server.isJobDeleted)
    }

    private var goldenProposal: URL {
        var root = URL(fileURLWithPath: #filePath)
        for _ in 0..<4 { root.deleteLastPathComponent() }
        return root.appendingPathComponent("services/room-recon/tests/golden_proposal_v1.json")
    }

    private func box(x: Float, z: Float) -> Placement {
        Placement(
            id: "box",
            modelId: "box",
            x: x,
            z: z,
            elevationM: 0,
            yawDeg: 0,
            bounds: ModelBounds(minX: -0.4, minY: 0, minZ: -0.4, maxX: 0.4, maxY: 0.8, maxZ: 0.4),
            assetSha256: ""
        )
    }
}

/// Finishes the job at once, and the scan is cancelled just as the result arrives.
private final class CancellingServer: ReconTransport {
    private let result: Data
    private let deleted = OSAllocatedUnfairLock(initialState: false)

    init(result: Data) {
        self.result = result
    }

    var isJobDeleted: Bool { deleted.withLock { $0 } }

    func execute(
        _ request: URLRequest,
        body: Data?,
        onUploadProgress: RoomReconClient.UploadProgress?
    ) async throws -> ReconHttpResponse {
        if request.httpMethod == "DELETE" {
            try await Task.sleep(for: .milliseconds(50))
            deleted.withLock { $0 = true }
            return ReconHttpResponse(statusCode: 204, body: Data())
        }
        if request.url?.lastPathComponent == "result" {
            withUnsafeCurrentTask { $0?.cancel() }
            return ReconHttpResponse(statusCode: 200, body: result)
        }
        return ReconHttpResponse(statusCode: 200, body: Data(#"{"job_id":"job","status":"SUCCEEDED"}"#.utf8))
    }
}
