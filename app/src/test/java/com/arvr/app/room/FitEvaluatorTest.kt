package com.arvr.app.room

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FitEvaluatorTest {
    @Test
    fun `conservative fallback always returns CAUTION with explicit reason`() {
        val evaluator: FitEvaluator = ConservativeFallbackEvaluator()
        val room = RoomFixtures.validRectangularRoom()
        val candidate = RoomFixtures.samplePlacement(id = "candidate-1")

        val result = evaluator.evaluate(room, candidate)

        assertEquals(FitVerdict.CAUTION, result.verdict)
        assertTrue(result.reasons.isNotEmpty())
        assertTrue(result.reasons.first().contains("CAUTION"))
    }
}
