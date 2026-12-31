package com.arvr.app.room

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RoomValidatorTest {
    @Test
    fun `valid rectangular room passes with negative signed area in xz`() {
        val room = RoomFixtures.validRectangularRoom()
        assertEquals(-12.0, RoomValidator.signedAreaXZ(room.corners), 1e-6)
        val result = RoomValidator.validate(room)
        assertTrue(result.isValid, "Expected valid room, got: ${result.errors}")
    }

    @Test
    fun `reversed winding polygon is rejected`() {
        val base = RoomFixtures.validRectangularRoom()
        val clockwiseInTopView = base.copy(corners = base.corners.reversed())
        val result = RoomValidator.validate(clockwiseInTopView)

        assertFalse(result.isValid)
        assertTrue(result.errors.any { it.contains("CCW") })
    }

    @Test
    fun `self intersecting bowtie polygon is rejected`() {
        val base = RoomFixtures.validRectangularRoom()
        val bowtie = base.copy(
            corners = listOf(
                Corner("c0", 0f, 0f),
                Corner("c1", 4f, -3f),
                Corner("c2", 4f, 0f),
                Corner("c3", 0f, -3f),
            ),
        )
        val result = RoomValidator.validate(bowtie)

        assertFalse(result.isValid)
        assertTrue(result.errors.any { it.contains("self-intersects") })
    }

    @Test
    fun `opening referencing missing wall is rejected`() {
        val base = RoomFixtures.validRectangularRoom()
        val badOpening = base.openings.first().copy(wallId = "missing-wall")
        val result = RoomValidator.validate(base.copy(openings = listOf(badOpening)))

        assertFalse(result.isValid)
        assertTrue(result.errors.any { it.contains("missing wallId") })
    }

    @Test
    fun `opening exceeding wall length is rejected`() {
        val base = RoomFixtures.validRectangularRoom()
        val oversized = base.openings.first().copy(offsetM = 3.5f, widthM = 1.0f)
        val result = RoomValidator.validate(base.copy(openings = listOf(oversized)))

        assertFalse(result.isValid)
        assertTrue(result.errors.any { it.contains("exceeds wall") })
    }

    @Test
    fun `non finite coordinates are rejected`() {
        val base = RoomFixtures.validRectangularRoom()
        val badCorners = listOf(Corner("c0", Float.NaN, 0f)) + base.corners.drop(1)
        val result = RoomValidator.validate(base.copy(corners = badCorners))

        assertFalse(result.isValid)
        assertTrue(result.errors.any { it.contains("finite") })
    }

    @Test
    fun `duplicate corner ids are rejected`() {
        val base = RoomFixtures.validRectangularRoom()
        val duplicate = base.copy(corners = listOf(Corner("c0", 0f, 0f)) + base.corners.drop(1).map {
            if (it.id == "c1") it.copy(id = "c0") else it
        })
        val result = RoomValidator.validate(duplicate)

        assertFalse(result.isValid)
        assertTrue(result.errors.any { it.contains("duplicate corner id") })
    }
}
