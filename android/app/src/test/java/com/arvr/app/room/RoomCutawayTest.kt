package com.arvr.app.room

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RoomCutawayTest {
    @Test
    fun `camera outside wall hides it and camera inside shows it`() {
        val room = RoomFixtures.validRectangularRoom()
        // w0 runs (0,0) -> (4,0), inward normal (0, -1), outward normal (0, +1).
        val hiddenOutside = RoomCutaway.computeHiddenWalls(
            layout = room,
            camX = 2.0,
            camZ = 3.0, // outside south/front wall w0
            previousHidden = emptyMap(),
        )
        assertEquals(true, hiddenOutside["w0"])
        assertEquals(false, hiddenOutside["w2"])

        val hiddenInside = RoomCutaway.computeHiddenWalls(
            layout = room,
            camX = 2.0,
            camZ = -1.5, // center of room
            previousHidden = hiddenOutside,
        )
        assertEquals(false, hiddenInside["w0"])
        assertEquals(false, hiddenInside["w1"])
        assertEquals(false, hiddenInside["w2"])
        assertEquals(false, hiddenInside["w3"])
    }

    @Test
    fun `hysteresis band preserves previous hidden state to avoid flicker`() {
        // w0: (0,0) -> (4,0), midpoint (2,0), outward normal (0, +1).
        // Camera at (2, 0.05) -> cosAngle = +1.0? No, offset sideways: (3, 0.05) -> dist~1.001, cosAngle ~ 0.05.
        val stayingVisible = RoomCutaway.isWallHidden(
            startX = 0.0, startZ = 0.0,
            endX = 4.0, endZ = 0.0,
            camX = 3.0, camZ = 0.05,
            previouslyHidden = false,
        )
        assertFalse(stayingVisible, "Expected wall to stay visible inside hysteresis band")

        val stayingHidden = RoomCutaway.isWallHidden(
            startX = 0.0, startZ = 0.0,
            endX = 4.0, endZ = 0.0,
            camX = 3.0, camZ = 0.05,
            previouslyHidden = true,
        )
        assertTrue(stayingHidden, "Expected wall to stay hidden inside hysteresis band")

        // Crossing below showThreshold (-0.05) brings the wall back.
        val shownAgain = RoomCutaway.isWallHidden(
            startX = 0.0, startZ = 0.0,
            endX = 4.0, endZ = 0.0,
            camX = 2.0, camZ = -0.5,
            previouslyHidden = true,
        )
        assertFalse(shownAgain)
    }

    @Test
    fun `handles 3-wall open-side rooms cleanly`() {
        val base = RoomFixtures.validRectangularRoom()
        val openRoom = base.copy(walls = base.walls.take(3))
        val hidden = RoomCutaway.computeHiddenWalls(
            layout = openRoom,
            camX = 2.0,
            camZ = 2.0,
            previousHidden = emptyMap(),
        )
        assertEquals(3, hidden.size)
        assertEquals(true, hidden["w0"])
        assertEquals(false, hidden.containsKey("w3"))
    }

    @Test
    fun `centroid orientation hides camera-facing wall regardless of CW or CCW winding`() {
        val base = RoomFixtures.validRectangularRoom()
        val cwWalls = base.walls.map { w ->
            w.copy(startCornerId = w.endCornerId, endCornerId = w.startCornerId)
        }
        val cwRoom = base.copy(corners = base.corners.reversed(), walls = cwWalls)

        val hidden = RoomCutaway.computeHiddenWalls(
            layout = cwRoom,
            camX = 2.0,
            camZ = 3.0, // outside front wall w0
            previousHidden = emptyMap(),
        )
        assertEquals(true, hidden["w0"])
        assertEquals(false, hidden["w2"])
    }
}
