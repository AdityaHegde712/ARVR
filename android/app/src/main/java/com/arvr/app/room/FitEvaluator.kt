package com.arvr.app.room

/**
 * Evaluates whether a furniture [Placement] fits inside a [RoomLayout].
 */
fun interface FitEvaluator {
    fun evaluate(layout: RoomLayout, candidate: Placement): FitResult
}

/**
 * Conservative placeholder evaluator used until exact swept SAT geometry lands in Milestone 2.
 * Always returns [FitVerdict.CAUTION] with an explicit reason so no false CLEAR is ever reported.
 */
class ConservativeFallbackEvaluator : FitEvaluator {
    override fun evaluate(layout: RoomLayout, candidate: Placement): FitResult =
        FitResult(
            verdict = FitVerdict.CAUTION,
            reasons = listOf(FALLBACK_REASON),
        )

    companion object {
        const val FALLBACK_REASON: String =
            "Exact swept collision evaluation is not yet enabled; treating fit as CAUTION."
    }
}
