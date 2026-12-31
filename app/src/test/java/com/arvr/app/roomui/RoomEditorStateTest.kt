package com.arvr.app.roomui

import com.arvr.app.model.FurnitureModel
import com.arvr.app.room.Evidence
import com.arvr.app.room.FitVerdict
import com.arvr.app.room.ModelBounds
import com.arvr.app.room.Obstacle
import com.arvr.app.room.ReconstructionRef
import com.arvr.app.room.Review
import com.arvr.app.room.RoomProposal
import com.arvr.app.room.Source
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RoomEditorStateTest {
    private val chairModel = FurnitureModel(
        id = "chair",
        name = "Chair",
        assetPath = "models/chair.glb",
        category = "furniture",
        defaultScale = 1.0f,
        defaultYawDegrees = 0f,
    )
    private val chairBounds = ModelBounds(-0.25f, 0f, -0.25f, 0.25f, 0.8f, 0.25f)

    @Test
    fun `default room starts with CAUTION until floor observed and check length entered`() {
        val state = RoomEditorState()
        val p = state.placeModel(chairModel, chairBounds, "sha-1")
        assertEquals(FitVerdict.CAUTION, state.fitResults[p.id]?.verdict)

        state.updateRoomDimensions(widthM = 4f, lengthM = 3f, heightM = 2.6f, doorWidthM = 0.9f, checkLengthM = 3f)
        state.attestFullFloorObserved(true)

        assertEquals(FitVerdict.CLEAR, state.fitResults[p.id]?.verdict)
        assertTrue(state.fitResults[p.id]!!.reasons.any { it.contains("Delivery path unchecked") })
    }

    @Test
    fun `moveSelected stops before confirmed obstacle on BLOCKED sweep`() {
        val state = RoomEditorState(
            initialLayout = RoomEditorState.createDefaultRectRoom(4f, 3f, 2.6f, doorWidthM = null, checkLengthM = 3f),
        )
        state.attestFullFloorObserved(true)
        state.addObstacle(
            Obstacle(
                id = "bed",
                label = "Bed",
                centerX = 3.0f,
                centerZ = -1.5f,
                yawDeg = 0f,
                widthM = 1.0f,
                depthM = 1.5f,
                bottomM = 0f,
                topM = 0.6f,
                evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f),
            ),
        )
        val p = state.placeModel(chairModel, chairBounds, "sha-1", x = 1.0f, z = -1.5f)
        val res = state.moveSelected(targetX = 3.2f, targetZ = -1.5f)

        assertNotNull(res)
        assertEquals(FitVerdict.BLOCKED, res!!.verdict)
        val after = state.layout.placements.first { it.id == p.id }
        // Must have stopped strictly before the bed's left face at x = 2.5 (chair halfX = 0.25 -> max x < 2.25).
        assertTrue(after.x < 2.26f, "Expected chair to stop before bed, got x=${after.x}")
    }

    @Test
    fun `undo and redo restore room edits and recompute fit`() {
        val state = RoomEditorState()
        val p = state.placeModel(chairModel, chairBounds, "sha-1", x = 2.0f, z = -1.5f)
        assertTrue(state.canUndo)
        assertFalse(state.canRedo)

        state.rotateSelected(15f)
        assertEquals(15f, state.layout.placements.first { it.id == p.id }.yawDeg, 1e-4f)

        assertTrue(state.undo())
        assertEquals(0f, state.layout.placements.first { it.id == p.id }.yawDeg, 1e-4f)
        assertTrue(state.canRedo)

        assertTrue(state.redo())
        assertEquals(15f, state.layout.placements.first { it.id == p.id }.yawDeg, 1e-4f)
    }

    @Test
    fun `mergeProposal never overwrites CONFIRMED obstacles`() {
        val state = RoomEditorState()
        val confirmedBed = Obstacle(
            id = "obs-1",
            label = "Confirmed Bed",
            centerX = 1.0f,
            centerZ = -1.0f,
            yawDeg = 0f,
            widthM = 1.5f,
            depthM = 2.0f,
            bottomM = 0f,
            topM = 0.6f,
            evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f),
        )
        state.addObstacle(confirmedBed)

        val proposal = RoomProposal(
            baseRevision = state.layout.revision,
            reconstruction = ReconstructionRef("j1", "abc", "mapanything", "v1", "sha"),
            proposedObstacles = listOf(
                confirmedBed.copy(
                    label = "Overwriting Proposal",
                    evidence = Evidence(Source.MODEL_INFERRED, Review.PROPOSED, 0.2f),
                ),
                Obstacle(
                    id = "obs-2",
                    label = "New Desk",
                    centerX = 3.0f,
                    centerZ = -2.0f,
                    yawDeg = 0f,
                    widthM = 1.0f,
                    depthM = 0.6f,
                    bottomM = 0f,
                    topM = 0.75f,
                    evidence = Evidence(Source.MODEL_INFERRED, Review.PROPOSED, 0.15f),
                ),
            ),
        )
        state.mergeProposal(proposal)

        val mergedBed = state.layout.obstacles.first { it.id == "obs-1" }
        assertEquals("Confirmed Bed", mergedBed.label)
        assertEquals(Review.CONFIRMED, mergedBed.evidence.review)
        assertEquals(2, state.layout.obstacles.size)
        assertEquals("New Desk", state.layout.obstacles.first { it.id == "obs-2" }.label)
    }

    @Test
    fun `merging 3-wall open-side proposal preserves open side and keeps CONFIRMED obstacles`() {
        val base = RoomEditorState.createDefaultRectRoom()
        val unconfirmedWalls = base.walls.map { it.copy(evidence = Evidence(Source.PHOTO_OBSERVED, Review.PROPOSED, 0.1f)) }
        val confirmedObstacle = Obstacle(
            id = "obs-confirmed",
            label = "Confirmed Sofa",
            centerX = 1.5f,
            centerZ = -1.5f,
            yawDeg = 0f,
            widthM = 2.0f,
            depthM = 0.9f,
            bottomM = 0f,
            topM = 0.8f,
            evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f),
        )
        val state = RoomEditorState(initialLayout = base.copy(walls = unconfirmedWalls, obstacles = listOf(confirmedObstacle)))

        val threeWalls = listOf(
            unconfirmedWalls[0],
            unconfirmedWalls[1],
            unconfirmedWalls[2],
        )
        val proposedBox = Obstacle(
            id = "obs-proposed",
            label = "Detected Chair",
            centerX = 3.0f,
            centerZ = -1.0f,
            yawDeg = 0f,
            widthM = 0.6f,
            depthM = 0.6f,
            bottomM = 0f,
            topM = 0.8f,
            evidence = Evidence(Source.MODEL_INFERRED, Review.PROPOSED, 0.15f),
        )
        state.mergeProposal(
            RoomProposal(
                baseRevision = state.layout.revision,
                reconstruction = ReconstructionRef("j-open", "abc", "mapanything", "v1", "sha"),
                proposedWalls = threeWalls,
                proposedObstacles = listOf(proposedBox),
            ),
        )

        assertEquals(3, state.layout.walls.size)
        assertEquals(2, state.layout.obstacles.size)
        assertEquals(Review.CONFIRMED, state.layout.obstacles.first { it.id == "obs-confirmed" }.evidence.review)
        assertEquals(Review.PROPOSED, state.layout.obstacles.first { it.id == "obs-proposed" }.evidence.review)
    }

    @Test
    fun `acceptAllProposals flips PROPOSED to CONFIRMED and undo restores PROPOSED`() {
        val state = RoomEditorState()
        state.addObstacle(
            Obstacle(
                id = "obs-p",
                label = "Proposed Box",
                centerX = 2.0f,
                centerZ = -1.5f,
                yawDeg = 0f,
                widthM = 0.8f,
                depthM = 0.8f,
                bottomM = 0f,
                topM = 0.6f,
                evidence = Evidence(Source.PHOTO_OBSERVED, Review.PROPOSED, 0.1f),
            ),
        )
        assertEquals(1, state.proposedCount)

        state.acceptAllProposals()
        assertEquals(0, state.proposedCount)
        assertEquals(Review.CONFIRMED, state.layout.obstacles.first { it.id == "obs-p" }.evidence.review)

        assertTrue(state.undo())
        assertEquals(1, state.proposedCount)
        assertEquals(Review.PROPOSED, state.layout.obstacles.first { it.id == "obs-p" }.evidence.review)
    }

    @Test
    fun `updateRoomDimensions clears previously attested observedFloor`() {
        val state = RoomEditorState()
        state.attestFullFloorObserved(true)
        assertTrue(state.layout.observedFloor.isNotEmpty())

        state.updateRoomDimensions(widthM = 5f, lengthM = 4f, heightM = 2.6f, doorWidthM = 0.9f, checkLengthM = 4f)
        assertTrue(state.layout.observedFloor.isEmpty())
    }

    @Test
    fun `removeObstacle clears observedFloor`() {
        val state = RoomEditorState()
        state.addObstacle(
            Obstacle(
                id = "bed-rm",
                label = "Bed",
                centerX = 2.0f,
                centerZ = -1.5f,
                yawDeg = 0f,
                widthM = 1.2f,
                depthM = 1.8f,
                bottomM = 0f,
                topM = 0.6f,
                evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f),
            ),
        )
        state.attestFullFloorObserved(true)
        assertTrue(state.layout.observedFloor.isNotEmpty())

        state.removeObstacle("bed-rm")
        assertTrue(state.layout.observedFloor.isEmpty())
    }

    @Test
    fun `clearAllProposed clears observedFloor when removing a proposed obstacle`() {
        val state = RoomEditorState()
        state.addObstacle(
            Obstacle(
                id = "obs-prop-rm",
                label = "Proposed Table",
                centerX = 2.0f,
                centerZ = -1.5f,
                yawDeg = 0f,
                widthM = 0.8f,
                depthM = 0.8f,
                bottomM = 0f,
                topM = 0.7f,
                evidence = Evidence(Source.PHOTO_OBSERVED, Review.PROPOSED, 0.1f),
            ),
        )
        state.attestFullFloorObserved(true)
        assertTrue(state.layout.observedFloor.isNotEmpty())

        state.clearAllProposed()
        assertTrue(state.layout.obstacles.isEmpty())
        assertTrue(state.layout.observedFloor.isEmpty())
    }

    @Test
    fun `mergeProposal replacing corners clears stale scale and stale observedFloor`() {
        val base = RoomEditorState.createDefaultRectRoom(4f, 3f, 2.6f, doorWidthM = null, checkLengthM = 3f)
        val unconfirmedWalls = base.walls.map { it.copy(evidence = Evidence(Source.PHOTO_OBSERVED, Review.PROPOSED, 0.1f)) }
        val state = RoomEditorState(initialLayout = base.copy(walls = unconfirmedWalls))
        state.attestFullFloorObserved(true)
        assertNotNull(state.layout.scale.verification)
        assertTrue(state.layout.observedFloor.isNotEmpty())

        val newCorners = listOf(
            com.arvr.app.room.Corner("n0", 0f, 0f),
            com.arvr.app.room.Corner("n1", 5f, 0f),
            com.arvr.app.room.Corner("n2", 5f, -4f),
            com.arvr.app.room.Corner("n3", 0f, -4f),
        )
        state.mergeProposal(
            RoomProposal(
                baseRevision = state.layout.revision,
                reconstruction = ReconstructionRef("j-new", "abc", "mapanything", "v1", "sha"),
                proposedCorners = newCorners,
            ),
        )

        assertEquals(newCorners, state.layout.corners)
        assertTrue(com.arvr.app.room.RoomValidator.validate(state.layout).isValid)
        assertTrue(state.layout.observedFloor.isEmpty())
        assertEquals(null, state.layout.scale.calibration)
        assertEquals(null, state.layout.scale.verification)
        assertEquals(null, state.layout.scale.verificationErrorM)
    }

    @Test
    fun `acceptAllProposals on obstacle with null uncertaintyM still yields CAUTION`() {
        val state = RoomEditorState(
            initialLayout = RoomEditorState.createDefaultRectRoom(4f, 3f, 2.6f, doorWidthM = null, checkLengthM = 3f),
        )
        state.attestFullFloorObserved(true)
        state.addObstacle(
            Obstacle(
                id = "obs-null",
                label = "Unknown Depth Box",
                centerX = 3.2f,
                centerZ = -2.2f,
                yawDeg = 0f,
                widthM = 0.4f,
                depthM = 0.4f,
                bottomM = 0f,
                topM = 0.6f,
                evidence = Evidence(Source.PHOTO_OBSERVED, Review.PROPOSED, uncertaintyM = null),
            ),
        )
        val p = state.placeModel(chairModel, chairBounds, "sha-1", x = 1.0f, z = -1.0f)

        state.acceptAllProposals()
        val obs = state.layout.obstacles.first { it.id == "obs-null" }
        assertEquals(Review.CONFIRMED, obs.evidence.review)
        assertEquals(null, obs.evidence.uncertaintyM)
        assertEquals(FitVerdict.CAUTION, state.fitResults[p.id]?.verdict)
    }

    private fun scannedRoom(): RoomProposal {
        val seen = Evidence(Source.PHOTO_OBSERVED, Review.PROPOSED)
        return RoomProposal(
            baseRevision = 0,
            reconstruction = ReconstructionRef("j-first", "abc", "mapanything", "v1", "sha"),
            proposedCorners = listOf(
                com.arvr.app.room.Corner("corner-0", 0f, 0f),
                com.arvr.app.room.Corner("corner-1", 6f, 0f),
                com.arvr.app.room.Corner("corner-2", 6f, -5f),
                com.arvr.app.room.Corner("corner-3", 0f, -5f),
            ),
            proposedWalls = (0..2).map { com.arvr.app.room.Wall("wall-$it", "corner-$it", "corner-${it + 1}", seen) },
        )
    }

    @Test
    fun `first scan replaces the placeholder room and survives reopening the app`(
        @org.junit.jupiter.api.io.TempDir folder: java.io.File,
    ) {
        val file = java.io.File(folder, "room.json")
        RoomEditorState.loadFromFileOrDefault(file).mergeProposal(scannedRoom())

        val reopened = RoomEditorState.loadFromFileOrDefault(file).layout
        assertEquals(listOf("wall-0", "wall-1", "wall-2"), reopened.walls.map { it.id })
        assertEquals(6f, reopened.corners.maxOf { it.x })
        assertTrue(reopened.openings.isEmpty())
    }

    @Test
    fun `a scan leaves a measured room's walls and door unchanged`(
        @org.junit.jupiter.api.io.TempDir folder: java.io.File,
    ) {
        val file = java.io.File(folder, "room.json")
        val state = RoomEditorState.loadFromFileOrDefault(file)
        state.updateRoomDimensions(widthM = 5f, lengthM = 4f, heightM = 2.6f, doorWidthM = 0.9f)
        val measured = state.layout
        state.mergeProposal(scannedRoom())

        val reopened = RoomEditorState.loadFromFileOrDefault(file).layout
        assertEquals(measured.walls, reopened.walls)
        assertEquals(measured.corners, reopened.corners)
        assertEquals(measured.openings, reopened.openings)
    }

    @Test
    fun `a second scan that sees one wall keeps the first scan's shell but refreshes its furniture`(
        @org.junit.jupiter.api.io.TempDir folder: java.io.File,
    ) {
        fun box(id: String) = Obstacle(
            id = id, label = id, centerX = 2f, centerZ = -2f, yawDeg = 0f, widthM = 0.5f, depthM = 0.5f,
            bottomM = 0f, topM = 0.5f, evidence = Evidence(Source.PHOTO_OBSERVED, Review.PROPOSED),
        )
        val file = java.io.File(folder, "room.json")
        val state = RoomEditorState.loadFromFileOrDefault(file)
        val first = scannedRoom()
        assertTrue(state.mergeProposal(first.copy(proposedObstacles = listOf(box("obstacle-0"), box("obstacle-1")))))
        // The server numbers corners and walls from zero in every scan.
        assertTrue(
            state.mergeProposal(
                first.copy(
                    proposedCorners = first.proposedCorners.take(2).map { it.copy(x = it.x + 1f) },
                    proposedWalls = first.proposedWalls.take(1),
                    proposedObstacles = listOf(box("obstacle-0")),
                ),
            ),
        )

        val reopened = RoomEditorState.loadFromFileOrDefault(file).layout
        assertEquals(first.proposedCorners, reopened.corners)
        assertEquals(first.proposedWalls, reopened.walls)
        assertEquals(listOf("obstacle-0"), reopened.obstacles.map { it.id })
    }

    @Test
    fun `an unusable draft is refused and the current room is kept`() {
        val state = RoomEditorState(initialLayout = RoomEditorState.createPlaceholderRoom())
        val before = state.layout
        val c = scannedRoom().proposedCorners
        val crossed = scannedRoom().copy(proposedCorners = listOf(c[0], c[2], c[1], c[3]))
        assertEquals(false, state.mergeProposal(crossed))
        assertEquals(before, state.layout)
    }

    @Test
    fun `toggleHideObstacle leaves revision and FitVerdict unchanged`() {
        val state = RoomEditorState(
            initialLayout = RoomEditorState.createDefaultRectRoom(4f, 3f, 2.6f, doorWidthM = null, checkLengthM = 3f),
        )
        state.attestFullFloorObserved(true)
        state.addObstacle(
            Obstacle(
                id = "obs-hide",
                label = "Cabinet",
                centerX = 2.0f,
                centerZ = -1.5f,
                yawDeg = 0f,
                widthM = 0.8f,
                depthM = 0.8f,
                bottomM = 0f,
                topM = 1.0f,
                evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f),
            ),
        )
        val p = state.placeModel(chairModel, chairBounds, "sha-1", x = 2.0f, z = -1.5f)
        val revBefore = state.layout.revision
        val verdictBefore = state.fitResults[p.id]?.verdict
        assertEquals(FitVerdict.BLOCKED, verdictBefore)

        state.toggleHideObstacle("obs-hide")
        assertTrue(state.isObstacleHidden("obs-hide"))
        assertEquals(revBefore, state.layout.revision)
        assertEquals(verdictBefore, state.fitResults[p.id]?.verdict)

        state.unhideAllObstacles()
        assertFalse(state.isObstacleHidden("obs-hide"))
    }

    @Test
    fun `setObstacleDisposition PLANNED_REMOVAL is undoable and turns BLOCKED into CAUTION`() {
        val state = RoomEditorState(
            initialLayout = RoomEditorState.createDefaultRectRoom(4f, 3f, 2.6f, doorWidthM = null, checkLengthM = 3f),
        )
        state.attestFullFloorObserved(true)
        state.addObstacle(
            Obstacle(
                id = "obs-plan",
                label = "Old Desk",
                centerX = 2.0f,
                centerZ = -1.5f,
                yawDeg = 0f,
                widthM = 1.0f,
                depthM = 0.8f,
                bottomM = 0f,
                topM = 0.75f,
                evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f),
            ),
        )
        val p = state.placeModel(chairModel, chairBounds, "sha-1", x = 2.0f, z = -1.5f)
        assertEquals(FitVerdict.BLOCKED, state.fitResults[p.id]?.verdict)

        state.setObstacleDisposition("obs-plan", com.arvr.app.room.ObstacleDisposition.PLANNED_REMOVAL)
        assertEquals(FitVerdict.CAUTION, state.fitResults[p.id]?.verdict)
        assertTrue(state.fitResults[p.id]!!.reasons.any { it.contains("Requires removing", ignoreCase = true) })

        assertTrue(state.undo())
        assertEquals(FitVerdict.BLOCKED, state.fitResults[p.id]?.verdict)
    }

    @Test
    fun `markObstacleGone adds inflated footprint to unknownPatches and is undoable`() {
        val state = RoomEditorState(
            initialLayout = RoomEditorState.createDefaultRectRoom(4f, 3f, 2.6f, doorWidthM = null, checkLengthM = 3f),
        )
        state.attestFullFloorObserved(true)
        state.addObstacle(
            Obstacle(
                id = "obs-gone",
                label = "Removed Shelf",
                centerX = 2.0f,
                centerZ = -1.5f,
                yawDeg = 0f,
                widthM = 1.0f,
                depthM = 0.6f,
                bottomM = 0f,
                topM = 1.2f,
                evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.05f),
            ),
        )
        val p = state.placeModel(chairModel, chairBounds, "sha-1", x = 2.0f, z = -1.5f)

        state.markObstacleGone("obs-gone")
        assertTrue(state.layout.obstacles.none { it.id == "obs-gone" })
        assertEquals(1, state.layout.unknownPatches.size)
        val patch = state.layout.unknownPatches.first()
        val width = patch.vertices.maxOf { it.x } - patch.vertices.minOf { it.x }
        assertTrue(width > 1.09f, "Expected inflated width >= 1.10m, got $width")
        assertEquals(FitVerdict.CAUTION, state.fitResults[p.id]?.verdict)

        assertTrue(state.undo())
        assertTrue(state.layout.obstacles.any { it.id == "obs-gone" })
        assertTrue(state.layout.unknownPatches.isEmpty())
    }

    @Test
    fun `updateObstacleAppearance updates category and colorHex`() {
        val state = RoomEditorState()
        state.addObstacle(
            Obstacle(
                id = "obs-style",
                label = "Bed",
                centerX = 2.0f,
                centerZ = -1.5f,
                yawDeg = 0f,
                widthM = 1.6f,
                depthM = 2.0f,
                bottomM = 0f,
                topM = 0.6f,
                evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f),
            ),
        )

        state.updateObstacleAppearance("obs-style", com.arvr.app.room.ObstacleCategory.BED, "#A47E56")
        val updated = state.layout.obstacles.first { it.id == "obs-style" }
        assertEquals(com.arvr.app.room.ObstacleCategory.BED, updated.category)
        assertEquals("#A47E56", updated.colorHex)
    }

    @Test
    fun `replaceWithProposal replaces default CONFIRMED room cleanly and is undoable`() {
        val state = RoomEditorState(
            initialLayout = RoomEditorState.createDefaultRectRoom(4f, 3f, 2.6f, doorWidthM = 0.9f, checkLengthM = 3f),
        )
        state.attestFullFloorObserved(true)
        assertEquals(4, state.layout.walls.size)
        assertTrue(state.layout.observedFloor.isNotEmpty())
        assertNotNull(state.layout.scale.verification)

        val newCorners = listOf(
            com.arvr.app.room.Corner("r0", 0f, 0f),
            com.arvr.app.room.Corner("r1", 5f, 0f),
            com.arvr.app.room.Corner("r2", 5f, -4f),
            com.arvr.app.room.Corner("r3", 0f, -4f),
        )
        val ev = Evidence(Source.PHOTO_OBSERVED, Review.PROPOSED, 0.1f)
        val threeWalls = listOf(
            com.arvr.app.room.Wall("rw0", "r0", "r1", ev),
            com.arvr.app.room.Wall("rw1", "r1", "r2", ev),
            com.arvr.app.room.Wall("rw2", "r2", "r3", ev),
        )
        val proposedObs = Obstacle(
            id = "robs-0",
            label = "Reconstructed Bed",
            centerX = 2.5f,
            centerZ = -2.0f,
            yawDeg = 0f,
            widthM = 1.6f,
            depthM = 2.0f,
            bottomM = 0f,
            topM = 0.6f,
            evidence = ev,
        )
        val proposal = RoomProposal(
            baseRevision = state.layout.revision,
            reconstruction = ReconstructionRef("j-rep", "abc", "mapanything", "v1", "sha"),
            proposedCorners = newCorners,
            proposedWalls = threeWalls,
            proposedObstacles = listOf(proposedObs),
        )

        state.replaceWithProposal(proposal)

        assertEquals(3, state.layout.walls.size)
        assertEquals(newCorners, state.layout.corners)
        assertEquals(1, state.layout.obstacles.size)
        assertEquals("robs-0", state.layout.obstacles.first().id)
        assertTrue(state.layout.observedFloor.isEmpty())
        assertTrue(state.layout.unknownPatches.isEmpty())
        assertEquals(null, state.layout.scale.calibration)
        assertEquals(null, state.layout.scale.verification)
        assertEquals(null, state.layout.scale.verificationErrorM)

        assertTrue(state.undo())
        assertEquals(4, state.layout.walls.size)
        assertTrue(state.layout.observedFloor.isNotEmpty())
        assertNotNull(state.layout.scale.verification)
    }
}
