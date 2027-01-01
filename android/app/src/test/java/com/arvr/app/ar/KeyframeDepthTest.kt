package com.arvr.app.ar

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KeyframeDepthTest {

    @Test
    fun `detectFloorSurface identifies smooth receding floor without mutating disparity`() {
        val w = 64
        val h = 64
        val data = FloatArray(w * h) { idx ->
            val y = idx / w
            // Smooth positive vertical slope simulates a receding horizontal floor plane.
            0.2f + (y.toFloat() / h) * 0.8f
        }
        val original = data.copyOf()
        val kf = KeyframeDepth.fromDepthMap(DepthMap(w, h, data), latencyMs = 100L)

        val result = kf.detectFloorSurface(startRowFraction = 0.45f, step = 2)

        assertTrue(result.floorCoverage > 0.85f, "Expected >85% floor coverage, got ${result.floorCoverage}")
        assertArrayEquals(original, kf.disparity, 1e-6f)
    }

    @Test
    fun `detectFloorSurface rejects flat fronto-parallel wall`() {
        val w = 64
        val h = 64
        // Constant disparity = vertical wall facing the camera directly.
        val data = FloatArray(w * h) { 0.5f }
        val kf = KeyframeDepth.fromDepthMap(DepthMap(w, h, data), latencyMs = 100L)

        val result = kf.detectFloorSurface(startRowFraction = 0.45f, step = 2)

        assertEquals(0f, result.floorCoverage, 1e-6f)
    }

    @Test
    fun `detectFloorSurface rejects sharp lateral wall edge`() {
        val w = 64
        val h = 64
        // Strong horizontal disparity gradient simulates a side wall / sharp discontinuity.
        val data = FloatArray(w * h) { idx ->
            val x = idx % w
            (x.toFloat() / w) * 1.0f
        }
        val kf = KeyframeDepth.fromDepthMap(DepthMap(w, h, data), latencyMs = 100L)

        val result = kf.detectFloorSurface(startRowFraction = 0.45f, step = 2)

        assertEquals(0f, result.floorCoverage, 1e-6f)
    }

    @Test
    fun `rotateRgb90Cw swaps width and height and maps top-left pixel to top-right`() {
        val w = 2
        val h = 3
        val rgb = ByteArray(w * h * 3)
        // Pixel (0, 0) = pure red (255, 0, 0)
        rgb[0] = 255.toByte()
        rgb[1] = 0
        rgb[2] = 0

        val (rotated, outW, outH) = KeyframeDepth.rotateRgb90Cw(rgb, w, h)

        assertEquals(3, outW)
        assertEquals(2, outH)
        // After 90 deg CW, (0, 0) lands at (outW - 1, 0) = (2, 0).
        val dst = (0 * outW + 2) * 3
        assertEquals(255, rotated[dst].toInt() and 0xFF)
        assertEquals(0, rotated[dst + 1].toInt() and 0xFF)
        assertEquals(0, rotated[dst + 2].toInt() and 0xFF)
    }

    @Test
    fun `isFootprintClear returns true on clear floor and false on obstacle`() {
        val w = 64
        val h = 64
        val data = FloatArray(w * h) { idx ->
            val y = idx / w
            0.2f + (y.toFloat() / h) * 0.8f
        }
        val kf = KeyframeDepth.fromDepthMap(DepthMap(w, h, data), latencyMs = 100L)
        val floor = kf.detectFloorSurface(startRowFraction = 0.45f, step = 2)

        // Lower half is open receding floor -> clear.
        assertTrue(floor.isFootprintClear(u = 0.5f, v = 0.75f, step = 2))
        // Upper half is outside the analyzed region -> UNKNOWN fails open (no false obstacle).
        assertTrue(floor.isFootprintClear(u = 0.5f, v = 0.2f, step = 2))
    }

    @Test
    fun `isFootprintClear matches runtime 518x518 step 4 lattice phase without false positives`() {
        val w = 518
        val h = 518
        val data = FloatArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            // Place a vertical wall/obstacle box in the lower-right; rest is smooth receding floor.
            if (y in 320..420 && x in 320..420) 5.0f else 0.2f + (y.toFloat() / h) * 1.0f
        }
        val kf = KeyframeDepth.fromDepthMap(DepthMap(w, h, data), latencyMs = 4687L)
        val floor = kf.detectFloorSurface(startRowFraction = 0.45f, step = 4)

        // Open floor center must be CLEAR even though raw floor(0.45 * 518) = 233 is not divisible by 4.
        assertTrue(floor.isFootprintClear(u = 0.35f, v = 0.75f))
        // Flat obstacle interior inside the analyzed region must be BLOCKED.
        org.junit.jupiter.api.Assertions.assertFalse(floor.isFootprintClear(u = 0.71f, v = 0.71f))
    }
}
