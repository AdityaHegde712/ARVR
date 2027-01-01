package com.arvr.app.roomui

import com.arvr.app.model.FurnitureModel
import com.arvr.app.room.Corner
import com.arvr.app.room.Evidence
import com.arvr.app.room.FitVerdict
import com.arvr.app.room.ModelBounds
import com.arvr.app.room.Obstacle
import com.arvr.app.room.Placement
import com.arvr.app.room.ReconstructionRef
import com.arvr.app.room.Review
import com.arvr.app.room.RoomLayout
import com.arvr.app.room.RoomProposal
import com.arvr.app.room.Source
import com.arvr.app.room.SweptFitEvaluator
import com.arvr.app.room.Wall
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** A bad draft never costs the user their room, and a stuck piece can leave without crossing anything. */
class RoomRecoveryTest {
    private val chairModel = FurnitureModel(
        id = "chair",
        name = "Chair",
        assetPath = "models/chair.glb",
        category = "furniture",
        defaultScale = 1.0f,
        defaultYawDegrees = 0f,
    )
    private val chairBounds = ModelBounds(-0.25f, 0f, -0.25f, 0.25f, 0.8f, 0.25f)
    private val scanned = Evidence(Source.PHOTO_OBSERVED, Review.PROPOSED, 0.05f)
    private val confirmed = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0f)

    private fun draft(corners: List<Corner> = emptyList()) = RoomProposal(
        baseRevision = 0,
        reconstruction = ReconstructionRef("job", "abc", "mapanything", "v1", "sha"),
        proposedCorners = corners,
        proposedWalls = corners.indices.map {
            Wall("wall-$it", corners[it].id, corners[(it + 1) % corners.size].id, scanned)
        },
    )

    private fun rect(x0: Float, z0: Float, w: Float, l: Float) = listOf(
        Corner("corner-0", x0, z0),
        Corner("corner-1", x0 + w, z0),
        Corner("corner-2", x0 + w, z0 - l),
        Corner("corner-3", x0, z0 - l),
    )

    private fun chairAt(x: Float, z: Float, id: String = "chair") = Placement(
        id = id, modelId = "chair", x = x, z = z, elevationM = 0f, yawDeg = 0f,
        bounds = chairBounds, assetSha256 = "sha",
    )

    private fun box(id: String, x: Float, z: Float, w: Float = 1f, d: Float = 1f) = Obstacle(
        id = id, label = id, centerX = x, centerZ = z, yawDeg = 0f, widthM = w, depthM = d,
        bottomM = 0f, topM = 0.6f, evidence = confirmed,
    )

    private fun room(
        placements: List<Placement> = emptyList(),
        obstacles: List<Obstacle> = emptyList(),
    ): RoomLayout = RoomEditorState.createDefaultRectRoom(5f, 4f, doorWidthM = null)
        .copy(placements = placements, obstacles = obstacles)

    private fun RoomEditorState.chair(id: String = "chair") = layout.placements.first { it.id == id }

    // --- Replacing the room ---

    @Test
    fun `an empty scan cannot replace a measured room, also after reopening the app`(@TempDir folder: File) {
        val file = File(folder, "room.json")
        val state = RoomEditorState.loadFromFileOrDefault(file)
        state.updateRoomDimensions(widthM = 6f, lengthM = 5f, heightM = 2.7f)
        val piece = state.placeModel(chairModel, chairBounds, "sha")
        val before = state.layout

        assertFalse(state.canReplaceWith(draft()))
        assertFalse(state.replaceWithProposal(draft()))

        assertEquals(before, state.layout)
        assertEquals(piece.id, state.selectedPlacementId)
        assertEquals(before, RoomEditorState.loadFromFileOrDefault(file).layout)
    }

    @Test
    fun `replace refuses a clockwise or crossed shell and accepts a good one`() {
        val good = rect(0f, 0f, 4f, 3f)
        val clockwise = good.map { it.copy(z = -it.z) }
        val crossed = listOf(good[0], good[2], good[1], good[3])
        val state = RoomEditorState(room())
        val before = state.layout

        assertFalse(state.replaceWithProposal(draft(clockwise)))
        assertFalse(state.replaceWithProposal(draft(crossed)))
        assertEquals(before, state.layout)
        assertFalse(state.canUndo)

        assertTrue(state.canReplaceWith(draft(good)))
        assertTrue(state.replaceWithProposal(draft(good)))
        assertEquals(good, state.layout.corners)
    }

    // --- Adding furniture ---

    @Test
    fun `pieces added one after another land apart and can all be moved`() {
        val state = RoomEditorState(room())
        val ids = List(3) { state.placeModel(chairModel, chairBounds, "sha").id }

        assertTrue(ids.all { state.fitResults[it]?.verdict != FitVerdict.BLOCKED })
        assertEquals(2.5f, state.chair(ids[0]).x)
        val x = state.chair(ids[2]).x
        state.moveSelected(x, state.chair(ids[2]).z + 0.05f)
        assertNotEquals(FitVerdict.BLOCKED, state.activeFitResult?.verdict)
    }

    @Test
    fun `a piece added to a room with no free floor still appears in the middle and is marked blocked`() {
        val state = RoomEditorState(room(obstacles = listOf(box("rug", 2.5f, -2f, w = 5f, d = 4f))))
        val piece = state.placeModel(chairModel, chairBounds, "sha")
        assertEquals(2.5f, piece.x)
        assertEquals(-2f, piece.z)
        assertEquals(FitVerdict.BLOCKED, state.fitResults[piece.id]?.verdict)
    }

    // --- Getting furniture unstuck ---

    @Test
    fun `a piece on a confirmed obstacle can be dragged off in small steps and is then solid again`() {
        val state = RoomEditorState(room(listOf(chairAt(2.5f, -2f)), listOf(box("bed", 2.5f, -2f))))
        state.selectPlacement("chair")
        assertEquals(FitVerdict.BLOCKED, state.activeFitResult?.verdict)

        assertEquals(FitVerdict.BLOCKED, state.moveSelected(2.3f, -2f)?.verdict, "still on the bed")
        assertEquals(2.3f, state.chair().x)
        for (step in 1..13) state.moveSelected(2.3f - step * 0.1f, -2f)
        assertEquals(1.0f, state.chair().x, 1e-4f)
        assertNotEquals(FitVerdict.BLOCKED, state.activeFitResult?.verdict)

        assertEquals(FitVerdict.BLOCKED, state.moveSelected(4f, -2f)?.verdict)
        assertTrue(state.chair().x < 1.76f, "went back into the bed: x=${state.chair().x}")
    }

    @Test
    fun `a stuck piece leaves by the side it is nearest to, never through the obstacle`() {
        val bed = box("bed", 2.5f, -2f)
        val rotatedBed = bed.copy(yawDeg = 90f)
        for (target in listOf(bed, rotatedBed)) for (startX in listOf(1.8f, 2.2f, 2.45f)) {
            val state = RoomEditorState(room(listOf(chairAt(startX, -2f)), listOf(target)))
            state.selectPlacement("chair")

            repeat(5) { assertEquals(FitVerdict.BLOCKED, state.moveSelected(4.5f, -2f)?.verdict) }
            repeat(5) { assertEquals(FitVerdict.BLOCKED, state.moveSelected(startX + 0.02f, -2f)?.verdict) }
            assertEquals(startX, state.chair().x, "was pushed deeper")

            // A finger never moves in a perfectly straight line.
            state.moveSelected(startX - 0.1f, -1.97f)
            state.moveSelected(1f, -2.05f)
            assertEquals(1f, state.chair().x, "start $startX is stuck")
            assertNotEquals(FitVerdict.BLOCKED, state.activeFitResult?.verdict)
        }
    }

    @Test
    fun `a stuck piece cannot cross another piece or slide along the whole obstacle`() {
        val pieces = RoomEditorState(room(listOf(chairAt(2.2f, -2f, "a"), chairAt(2.5f, -2f, "b"))))
        pieces.selectPlacement("a")
        assertEquals(FitVerdict.BLOCKED, pieces.moveSelected(4f, -2f)?.verdict)
        assertEquals(2.2f, pieces.chair("a").x)

        // Nearest to the long side, but at the left end: going right would cross nearly the whole bench.
        val bench = box("bench", 2.5f, -2f, w = 3f, d = 1f)
        val state = RoomEditorState(room(listOf(chairAt(1.2f, -1.6f)), listOf(bench)))
        state.selectPlacement("chair")
        assertEquals(FitVerdict.BLOCKED, state.moveSelected(4.5f, -1.6f)?.verdict)
        assertEquals(1.2f, state.chair().x)
        state.moveSelected(1.25f, -1f)
        assertEquals(-1f, state.chair().z)
        assertNotEquals(FitVerdict.BLOCKED, state.activeFitResult?.verdict)
    }

    @Test
    fun `random drags of a stuck piece never take it deeper, and the nearest side always frees it`() {
        val random = kotlin.random.Random(23)
        repeat(300) { round ->
            val w = 0.3f + random.nextFloat() * 1.5f
            val d = 0.3f + random.nextFloat() * 1.2f
            fun depthX(x: Float) = w / 2 + 0.25f - kotlin.math.abs(x - 2.5f)
            fun depthZ(z: Float) = d / 2 + 0.25f - kotlin.math.abs(z + 2f)
            fun depth(x: Float, z: Float) = minOf(depthX(x), depthZ(z))

            val x0 = 2.5f + (random.nextFloat() - 0.5f) * (w + 0.49f)
            val z0 = -2f + (random.nextFloat() - 0.5f) * (d + 0.49f)
            val state = RoomEditorState(room(listOf(chairAt(x0, z0)), listOf(box("bed", 2.5f, -2f, w, d))))
            state.selectPlacement("chair")
            repeat(20) {
                val from = state.chair()
                state.moveSelected(0.3f + random.nextFloat() * 4.4f, -0.3f - random.nextFloat() * 3.4f)
                val to = state.chair()
                var least = depth(from.x, from.z)
                for (step in 1..200) {
                    val t = step / 200f
                    val now = depth(from.x + (to.x - from.x) * t, from.z + (to.z - from.z) * t)
                    assertTrue(now <= maxOf(least, 0f) + 0.0011f, "round $round: went from $least to $now deep")
                    least = minOf(least, now)
                }
            }

            if (depth(state.chair().x, state.chair().z) > 0.001f) {
                val at = state.chair()
                val drift = (random.nextFloat() - 0.5f) * 0.1f
                if (depthX(at.x) < depthZ(at.z)) {
                    state.moveSelected(if (at.x < 2.5f) 0.6f else 4.4f, at.z + drift)
                } else {
                    state.moveSelected(at.x + drift, if (at.z < -2f) -3.5f else -0.5f)
                }
                assertTrue(depth(state.chair().x, state.chair().z) < 0f, "round $round: stuck at ${at.x}, ${at.z}")
            }
        }
    }

    @Test
    fun `a stuck piece can be turned out of an obstacle but not deeper into it`() {
        fun turned(yawDeg: Float, deltaDeg: Float): Float {
            val chair = chairAt(1.7f, -2f).copy(yawDeg = yawDeg)
            val state = RoomEditorState(room(listOf(chair), listOf(box("bed", 2.5f, -2f))))
            state.selectPlacement("chair")
            assertEquals(FitVerdict.BLOCKED, state.activeFitResult?.verdict)
            state.rotateSelected(deltaDeg)
            return state.chair().yawDeg
        }
        assertEquals(60f, turned(45f, 15f))
        assertEquals(30f, turned(30f, 15f))
    }

    @Test
    fun `leaving one overlap does not let a piece go through anything else`() {
        val state = RoomEditorState(
            room(listOf(chairAt(1f, -2f)), listOf(box("bed", 1f, -2f), box("desk", 3f, -2f, d = 4f))),
        )
        state.selectPlacement("chair")
        assertEquals(FitVerdict.BLOCKED, state.moveSelected(4.5f, -2f)?.verdict)
        assertTrue(state.chair().x in 2.0f..2.26f, "expected to stop at the desk, got x=${state.chair().x}")

        state.moveSelected(1f, -2f)
        assertEquals(FitVerdict.BLOCKED, state.moveSelected(-3f, -2f)?.verdict)
        assertTrue(state.chair().x > 0.24f, "went through the wall: x=${state.chair().x}")
    }

    @Test
    fun `two pieces saved on top of each other can be separated`() {
        val state = RoomEditorState(room(listOf(chairAt(2.5f, -2f, "a"), chairAt(2.5f, -2f, "b"))))
        state.selectPlacement("a")
        state.moveSelected(1f, -1f)
        assertEquals(1f, state.chair("a").x)
        assertNotEquals(FitVerdict.BLOCKED, state.fitResults["a"]?.verdict)
        assertNotEquals(FitVerdict.BLOCKED, state.fitResults["b"]?.verdict)
    }

    @Test
    fun `furniture left outside a replaced room can be brought in but not back out`() {
        val state = RoomEditorState(room(listOf(chairAt(1f, -1f))))
        assertTrue(state.replaceWithProposal(draft(rect(3f, 2f, 4f, 3f))))
        state.selectPlacement("chair")
        assertEquals(FitVerdict.BLOCKED, state.activeFitResult?.verdict)

        state.moveSelected(5f, 0.5f)
        assertNotEquals(FitVerdict.BLOCKED, state.activeFitResult?.verdict)
        assertEquals(5f, state.chair().x)

        assertEquals(FitVerdict.BLOCKED, state.moveSelected(1f, 0.5f)?.verdict)
        assertTrue(state.chair().x > 3.24f, "went out through the wall: x=${state.chair().x}")
    }

    @Test
    fun `a piece partly or fully outside comes in but never goes through the opposite wall`() {
        for (startX in listOf(-0.1f, -2f)) {
            val state = RoomEditorState(room(listOf(chairAt(startX, -2f))))
            state.selectPlacement("chair")
            assertEquals(FitVerdict.BLOCKED, state.moveSelected(6f, -2f)?.verdict)
            assertTrue(state.chair().x in 4.7f..4.7501f, "start $startX ended at x=${state.chair().x}")

            state.moveSelected(2f, -2f)
            assertEquals(2f, state.chair().x)
            assertNotEquals(FitVerdict.BLOCKED, state.activeFitResult?.verdict)
        }
    }

    @Test
    fun `furniture outside the room can be dragged in by small finger steps`() {
        val state = RoomEditorState(room(listOf(chairAt(-1f, -2f))))
        state.selectPlacement("chair")
        for (step in 1..40) state.moveSelected(-1f + step * 0.05f, -2f)
        assertEquals(1f, state.chair().x, 1e-4f)
        assertNotEquals(FitVerdict.BLOCKED, state.activeFitResult?.verdict)
    }

    @Test
    fun `a piece standing across one wall can slide along it but not through the next one`() {
        // Centre just inside, centre just outside, across the corner, and coming from beyond the corner.
        for ((x, z) in listOf(1f to -0.1f, 1f to 0.1f, -0.1f to -0.1f, -2f to -0.1f)) {
            val state = RoomEditorState(room(listOf(chairAt(x, z))))
            state.selectPlacement("chair")
            repeat(5) { state.moveSelected(6f, z) }
            assertTrue(state.chair().x in 4.7f..4.7511f, "start $x, $z ended at x=${state.chair().x}")

            state.moveSelected(2f, -2f)
            assertEquals(2f, state.chair().x, "start $x, $z is stuck")
            assertNotEquals(FitVerdict.BLOCKED, state.activeFitResult?.verdict)
        }
    }

    @Test
    fun `random pushing never takes a piece out of the room again, also in an L-shaped room`() {
        val lShape = listOf(
            Corner("c0", 0f, 0f), Corner("c1", 5f, 0f), Corner("c2", 5f, -2f),
            Corner("c3", 2.5f, -2f), Corner("c4", 2.5f, -4f), Corner("c5", 0f, -4f),
        )
        fun inL(x: Float, z: Float) = x in 0f..5f && z in -4f..0f && !(x > 2.5f && z < -2f)
        fun inRect(x: Float, z: Float) = x in 0f..5f && z in -4f..0f
        val walls = lShape.indices.map { Wall("w$it", lShape[it].id, lShape[(it + 1) % lShape.size].id, confirmed) }
        val rooms = listOf(
            room() to ::inRect,
            room().copy(corners = lShape, walls = walls, openings = emptyList(), observedFloor = emptyList()) to ::inL,
        )
        val random = kotlin.random.Random(11)
        for ((layout, inside) in rooms) repeat(60) { round ->
            val start = chairAt(random.nextFloat() * 7f - 1f, 1f - random.nextFloat() * 6f)
            val state = RoomEditorState(layout.copy(placements = listOf(start)))
            state.selectPlacement("chair")
            var wasIn = inside(start.x, start.z)
            repeat(60) {
                if (random.nextInt(4) == 0) {
                    state.rotateSelected(if (random.nextBoolean()) 15f else -15f)
                } else {
                    state.moveSelected(random.nextFloat() * 9f - 2f, 2f - random.nextFloat() * 8f)
                }
                val isIn = inside(state.chair().x, state.chair().z)
                assertTrue(isIn || !wasIn, "round $round: left the room at ${state.chair().x}, ${state.chair().z}")
                wasIn = isIn
            }
        }
    }

    @Test
    fun `standing in an obstacle's uncertainty margin is not standing in the obstacle`() {
        val unsure = box("bed", 3f, -2f).let { it.copy(evidence = it.evidence.copy(uncertaintyM = 0.1f)) }
        val state = RoomEditorState(room(listOf(chairAt(2.2f, -2f)), listOf(unsure)))
        state.selectPlacement("chair")
        assertEquals(FitVerdict.BLOCKED, state.activeFitResult?.verdict)

        repeat(20) { state.moveSelected(4.5f, -2f) }
        assertTrue(state.chair().x < 2.2011f, "got closer to the bed: x=${state.chair().x}")
        state.moveSelected(2.2f, -3.3f)
        assertEquals(-3.3f, state.chair().z, "cannot slide along the bed")
        state.moveSelected(1f, -2f)
        assertEquals(1f, state.chair().x)
        assertNotEquals(FitVerdict.BLOCKED, state.activeFitResult?.verdict)
    }

    @Test
    fun `random pushing and turning never gets a free piece into anything`() {
        val random = kotlin.random.Random(7)
        repeat(40) { round ->
            val bed = box("bed", 3f, -2f, w = 1f, d = 1.4f)
                .let { it.copy(yawDeg = random.nextInt(0, 90).toFloat(), evidence = it.evidence.copy(uncertaintyM = 0.1f)) }
            // Starts 0.02 to 0.5 m from the left wall, always clear of the bed itself.
            val start = chairAt(0.27f + random.nextFloat() * 0.48f, -0.3f - random.nextFloat() * 3.4f)
            val state = RoomEditorState(room(listOf(start), listOf(bed)))
            state.selectPlacement("chair")
            repeat(60) {
                if (random.nextInt(4) == 0) {
                    state.rotateSelected(if (random.nextBoolean()) 15f else -15f)
                } else {
                    state.moveSelected(random.nextFloat() * 9f - 2f, 2f - random.nextFloat() * 8f)
                }
                val exact = state.layout.copy(obstacles = listOf(bed.copy(evidence = confirmed)))
                val slightlySmaller = state.chair().copy(bounds = ModelBounds(-0.248f, 0f, -0.248f, 0.248f, 0.8f, 0.248f))
                assertNotEquals(
                    FitVerdict.BLOCKED,
                    SweptFitEvaluator().evaluate(exact, slightlySmaller).verdict,
                    "round $round: chair at ${state.chair().x}, ${state.chair().z}, yaw ${state.chair().yawDeg}",
                )
            }
        }
    }

    @Test
    fun `pushing again and again never gets a piece through what it only touches`() {
        val bed = box("bed", 3f, -2f)
        for (startX in listOf(1f, 2.2f, 2.25f, 2.2504f)) {
            val state = RoomEditorState(room(listOf(chairAt(startX, -2f)), listOf(bed)))
            state.selectPlacement("chair")
            repeat(50) { state.moveSelected(4.5f, -2f) }
            assertTrue(state.chair().x < 2.2511f, "start $startX pushed into the bed: x=${state.chair().x}")
            state.moveSelected(1f, -2f)
            assertEquals(1f, state.chair().x, "start $startX stuck at the bed")

            repeat(50) { state.moveSelected(-3f, -2f) }
            assertTrue(state.chair().x > 0.2489f, "pushed into the wall: x=${state.chair().x}")
            state.moveSelected(1f, -2f)
            assertEquals(1f, state.chair().x, "stuck at the wall")
        }
    }
}
