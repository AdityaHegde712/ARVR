package com.arvr.app.ar

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Standard monocular / metric depth accuracy metrics (Eigen et al., NYU Depth v2 / DIODE).
 */
data class DepthMetrics(
    val validCount: Int,
    val absRel: Double,
    val sqRel: Double,
    val rmse: Double,
    val rmseLog: Double,
    val delta1: Double,
    val delta2: Double,
    val delta3: Double,
    val scaleFactor: Double,
)

/**
 * Pure ground-truth depth evaluator for comparing predicted depth maps against
 * measured targets (e.g. NYU Depth v2, DIODE, or tape-measured phone captures).
 */
object DepthEvaluator {

    /**
     * Evaluates [predicted] against [groundTruth] depth values in meters.
     * Invalid ground-truth pixels (<= [minDepth] or > [maxDepth] or non-finite) are masked out.
     *
     * When [medianScaleAlign] is true, aligns [predicted] to [groundTruth] using the median
     * ratio `median(gt / pred)` — standard protocol for relative monocular models like
     * Depth Anything V2.
     */
    fun evaluate(
        predicted: FloatArray,
        groundTruth: FloatArray,
        minDepth: Float = 0.1f,
        maxDepth: Float = 10.0f,
        medianScaleAlign: Boolean = false,
    ): DepthMetrics {
        require(predicted.size == groundTruth.size) {
            "Predicted size (${predicted.size}) must match groundTruth size (${groundTruth.size})"
        }

        val validIndices = ArrayList<Int>(predicted.size)
        for (i in groundTruth.indices) {
            val gt = groundTruth[i]
            val pr = predicted[i]
            if (gt.isFinite() && pr.isFinite() && gt in minDepth..maxDepth && pr > 0f) {
                validIndices.add(i)
            }
        }
        require(validIndices.isNotEmpty()) {
            "No valid depth pixels found in [$minDepth, $maxDepth] meters"
        }

        val scale = if (medianScaleAlign) {
            val ratios = DoubleArray(validIndices.size) { idx ->
                val i = validIndices[idx]
                groundTruth[i].toDouble() / predicted[i].toDouble()
            }
            ratios.sort()
            val mid = ratios.size / 2
            if (ratios.size % 2 == 0) (ratios[mid - 1] + ratios[mid]) * 0.5 else ratios[mid]
        } else {
            1.0
        }

        var sumAbsRel = 0.0
        var sumSqRel = 0.0
        var sumSqErr = 0.0
        var sumSqLogErr = 0.0
        var countD1 = 0
        var countD2 = 0
        var countD3 = 0

        for (i in validIndices) {
            val gt = groundTruth[i].toDouble()
            val pr = (predicted[i].toDouble() * scale).coerceIn(minDepth.toDouble(), maxDepth.toDouble())

            val diff = pr - gt
            sumAbsRel += abs(diff) / gt
            sumSqRel += (diff * diff) / gt
            sumSqErr += diff * diff

            val logDiff = ln(pr) - ln(gt)
            sumSqLogErr += logDiff * logDiff

            val thresh = max(gt / pr, pr / gt)
            if (thresh < 1.25) countD1++
            if (thresh < 1.25 * 1.25) countD2++
            if (thresh < 1.25 * 1.25 * 1.25) countD3++
        }

        val n = validIndices.size.toDouble()
        return DepthMetrics(
            validCount = validIndices.size,
            absRel = sumAbsRel / n,
            sqRel = sumSqRel / n,
            rmse = sqrt(sumSqErr / n),
            rmseLog = sqrt(sumSqLogErr / n),
            delta1 = countD1 / n,
            delta2 = countD2 / n,
            delta3 = countD3 / n,
            scaleFactor = scale,
        )
    }

    /**
     * Converts relative inverse depth (disparity, e.g., Depth Anything V2 output)
     * into positive depth estimates (`1 / (disparity + eps)`).
     */
    fun inverseDepthToRelativeDepth(disparity: FloatArray, epsilon: Float = 1e-4f): FloatArray {
        return FloatArray(disparity.size) { i ->
            val d = disparity[i]
            if (d.isFinite() && d > 0f) 1f / (d + epsilon) else 0f
        }
    }
}
