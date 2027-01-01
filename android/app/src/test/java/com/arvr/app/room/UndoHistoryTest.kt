package com.arvr.app.room

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UndoHistoryTest {
    @Test
    fun `supports undo redo and discards redo tail on new push`() {
        val r0 = RoomFixtures.validRectangularRoom(revision = 0)
        val r1 = r0.copy(revision = 1)
        val r2 = r0.copy(revision = 2)
        val r3 = r0.copy(revision = 3)

        val history = UndoHistory(r0)
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)

        history.push(r1)
        history.push(r2)
        assertEquals(r2, history.current)
        assertTrue(history.canUndo)

        assertEquals(r1, history.undo())
        assertTrue(history.canRedo)

        history.push(r3)
        assertFalse(history.canRedo)
        assertEquals(r3, history.current)
        assertEquals(r1, history.undo())
        assertEquals(r0, history.undo())
        assertNull(history.undo())
    }

    @Test
    fun `ignores duplicate snapshot equal to current`() {
        val r0 = RoomFixtures.validRectangularRoom(revision = 0)
        val history = UndoHistory(r0)

        history.push(r0.copy())
        assertEquals(1, history.size)
        assertFalse(history.canUndo)
    }

    @Test
    fun `caps history at 50 entries dropping oldest`() {
        val base = RoomFixtures.validRectangularRoom(revision = 0)
        val history = UndoHistory(base)

        for (rev in 1..60) {
            history.push(base.copy(revision = rev.toLong()))
        }

        assertEquals(50, history.size)
        assertEquals(60L, history.current.revision)

        var steps = 0
        while (history.undo() != null) {
            steps += 1
        }
        assertEquals(49, steps)
        assertEquals(11L, history.current.revision)
    }
}
