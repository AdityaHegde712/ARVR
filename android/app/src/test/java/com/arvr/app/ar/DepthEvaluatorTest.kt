package com.arvr.app.ar

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class DepthEvaluatorTest {

    @Test
    fun `evaluate returns zero error for identical predicted and ground truth depth`() {
        val gt = floatArrayOf(1.0f, 2.0f, 3.0f, 4.0f)
        val pred = floatArrayOf(1.0f, 2.0f, 3.0f, 4.0f)

        val metrics = DepthEvaluator.evaluate(pred, gt)

        assertEquals(4, metrics.validCount)
        assertEquals(0.0, metrics.absRel, 1e-9)
        assertEquals(0.0, metrics.sqRel, 1e-9)
        assertEquals(0.0, metrics.rmse, 1e-9)
        assertEquals(0.0, metrics.rmseLog, 1e-9)
        assertEquals(1.0, metrics.delta1, 1e-9)
        assertEquals(1.0, metrics.delta2, 1e-9)
        assertEquals(1.0, metrics.delta3, 1e-9)
        assertEquals(1.0, metrics.scaleFactor, 1e-9)
    }

    @Test
    fun `evaluate recovers exact scale factor with median scale alignment`() {
        // Ground-truth room plane at 1m, 2m, 3m, 4m; monocular prediction scaled by 0.25x.
        val gt = floatArrayOf(1.0f, 2.0f, 3.0f, 4.0f)
        val pred = floatArrayOf(0.25f, 0.50f, 0.75f, 1.00f)

        val metrics = DepthEvaluator.evaluate(pred, gt, medianScaleAlign = true)

        assertEquals(4.0, metrics.scaleFactor, 1e-6)
        assertEquals(0.0, metrics.absRel, 1e-6)
        assertEquals(0.0, metrics.rmse, 1e-6)
        assertEquals(1.0, metrics.delta1, 1e-6)
    }

    @Test
    fun `evaluate masks out invalid ground truth pixels`() {
        val gt = floatArrayOf(0.0f, Float.NaN, 2.0f, 25.0f, 4.0f)
        val pred = floatArrayOf(99.0f, 99.0f, 2.0f, 99.0f, 4.0f)

        val metrics = DepthEvaluator.evaluate(pred, gt, minDepth = 0.1f, maxDepth = 10.0f)

        assertEquals(2, metrics.validCount)
        assertEquals(0.0, metrics.rmse, 1e-9)
    }

    @Test
    fun `evaluate computes accurate error metrics for noisy depth map`() {
        val gt = floatArrayOf(2.0f, 4.0f)
        val pred = floatArrayOf(2.5f, 3.0f)

        val metrics = DepthEvaluator.evaluate(pred, gt)

        // absRel = (|2.5-2|/2 + |3-4|/4) / 2 = (0.25 + 0.25) / 2 = 0.25
        assertEquals(0.25, metrics.absRel, 1e-6)
        // delta1: max(2.5/2, 2/2.5)=1.25 (not < 1.25), max(4/3, 3/4)=1.333 (not < 1.25)
        assertEquals(0.0, metrics.delta1, 1e-6)
        // delta2: 1.25^2 = 1.5625 -> both pass
        assertEquals(1.0, metrics.delta2, 1e-6)
    }

    @Test
    fun `inverseDepthToRelativeDepth converts disparity cleanly`() {
        val disparity = floatArrayOf(1.0f, 0.5f, 0.0f, Float.NaN)
        val depth = DepthEvaluator.inverseDepthToRelativeDepth(disparity, epsilon = 0f)

        assertEquals(1.0f, depth[0], 1e-6f)
        assertEquals(2.0f, depth[1], 1e-6f)
        assertEquals(0.0f, depth[2], 1e-6f)
        assertEquals(0.0f, depth[3], 1e-6f)
    }

    @Test
    fun `evaluate rejects mismatched array lengths`() {
        assertThrows(IllegalArgumentException::class.java) {
            DepthEvaluator.evaluate(floatArrayOf(1f, 2f), floatArrayOf(1f))
        }
    }
}
