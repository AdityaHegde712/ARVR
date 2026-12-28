package com.arvr.app.ar

import kotlin.math.roundToInt

/**
 * Read-only floor region summary derived from relative-depth surface gradients.
 * Never mutates [KeyframeDepth.disparity].
 */
data class FloorDetectionResult(
    val width: Int,
    val height: Int,
    val floorMask: BooleanArray,
    val floorCoverage: Float,
    val floorCenterU: Float,
    val floorCenterV: Float,
) {
    /**
     * Checks whether the normalized keyframe UV footprint around ([u], [v]) sits on
     * detected clear floor pixels (majority-filtered across a 3x3 neighborhood so
     * sparse 1-pixel holes on real floor do not cause false obstacle blocks).
     */
    fun isFootprintClear(u: Float, v: Float, radiusUv: Float = 0.035f, step: Int = 4): Boolean {
        if (u !in 0f..1f || v !in 0f..1f) return true
        val offsets = listOf(-1f, 0f, 1f)
        var floorHits = 0
        var total = 0
        for (oy in offsets) {
            for (ox in offsets) {
                val su = (u + ox * radiusUv).coerceIn(0f, 1f)
                val sv = (v + oy * radiusUv).coerceIn(0f, 1f)
                val gx = (((su * (width - 1)).toInt() / step) * step).coerceIn(0, width - 1)
                val gy = (((sv * (height - 1)).toInt() / step) * step).coerceIn(0, height - 1)
                total++
                if (floorMask[gy * width + gx]) floorHits++
            }
        }
        return total > 0 && (floorHits.toFloat() / total) >= 0.45f
    }
}

/**
 * Snapshot of one on-demand monocular depth inference pass from
 * `depth_anything_v2_small_float.tflite` (raw [0, 1] input, inverse-depth output).
 */
data class KeyframeDepth(
    val width: Int,
    val height: Int,
    val disparity: FloatArray,
    val p02: Float,
    val p98: Float,
    val latencyMs: Long,
    val capturedAtMs: Long = System.currentTimeMillis(),
) {
    /** Returns normalized closeness in [0, 1] (1 = closest, 0 = farthest) at normalized screen UV. */
    fun sampleCloseness(u: Float, v: Float): Float {
        val x = (u * (width - 1)).roundToInt().coerceIn(0, width - 1)
        val y = (v * (height - 1)).roundToInt().coerceIn(0, height - 1)
        val d = disparity[y * width + x]
        val span = (p98 - p02).coerceAtLeast(1e-4f)
        return ((d - p02) / span).coerceIn(0f, 1f)
    }

    /**
     * Detects flat receding floor pixels using finite-difference surface gradients
     * on the read-only [disparity] map.
     *
     * On a horizontal floor viewed from eye/chest height, closer rows (larger y) have
     * smoothly increasing disparity (dd/dy > 0) while horizontal change (|dd/dx|) stays small.
     * A vertical wall or furniture side has either near-zero dd/dy or a strong |dd/dx|.
     */
    fun detectFloorSurface(
        startRowFraction: Float = 0.45f,
        step: Int = 4,
    ): FloorDetectionResult {
        val w = width
        val h = height
        val mask = BooleanArray(w * h)
        val span = (p98 - p02).coerceAtLeast(1e-4f)
        val startRow = (h * startRowFraction).toInt().coerceIn(step, (h - step - 1).coerceAtLeast(step))

        var floorCount = 0
        var totalSampled = 0
        var sumX = 0L
        var sumY = 0L

        var y = startRow
        while (y < h - step) {
            var x = step
            while (x < w - step) {
                totalSampled++
                val dx = kotlin.math.abs(disparity[y * w + (x + step)] - disparity[y * w + (x - step)]) / (2f * span)
                val dy = (disparity[(y + step) * w + x] - disparity[(y - step) * w + x]) / (2f * span)

                // Floor normal points roughly upward: positive vertical disparity slope,
                // low lateral slope, and no sharp depth-step edge. Tolerances are relaxed
                // slightly to reduce false holes on low-texture floors.
                val isRecedingFloor = dy in 0.0015f..0.12f && dx < 0.045f
                if (isRecedingFloor) {
                    mask[y * w + x] = true
                    floorCount++
                    sumX += x
                    sumY += y
                }
                x += step
            }
            y += step
        }

        val coverage = if (totalSampled > 0) floorCount.toFloat() / totalSampled else 0f
        val centerU = if (floorCount > 0) (sumX.toFloat() / floorCount) / (w - 1).coerceAtLeast(1) else 0.5f
        val centerV = if (floorCount > 0) (sumY.toFloat() / floorCount) / (h - 1).coerceAtLeast(1) else 0.8f

        return FloorDetectionResult(
            width = w,
            height = h,
            floorMask = mask,
            floorCoverage = coverage,
            floorCenterU = centerU,
            floorCenterV = centerV,
        )
    }

    /** Generates packed ARGB_8888 pixels for a compact plasma-like depth preview heatmap. */
    fun toHeatmapPixels(outWidth: Int, outHeight: Int): IntArray {
        val pixels = IntArray(outWidth * outHeight)
        val span = (p98 - p02).coerceAtLeast(1e-4f)
        for (py in 0 until outHeight) {
            val srcY = (py * height / outHeight).coerceIn(0, height - 1)
            for (px in 0 until outWidth) {
                val srcX = (px * width / outWidth).coerceIn(0, width - 1)
                val norm = ((disparity[srcY * width + srcX] - p02) / span).coerceIn(0f, 1f)
                pixels[py * outWidth + px] = plasmaColor(norm)
            }
        }
        return pixels
    }

    companion object {
        fun fromDepthMap(map: DepthMap, latencyMs: Long): KeyframeDepth {
            val sorted = map.data.filter { it.isFinite() }.sorted()
            val p02 = if (sorted.isNotEmpty()) sorted[(sorted.size * 0.02f).toInt().coerceIn(0, sorted.lastIndex)] else 0f
            val p98 = if (sorted.isNotEmpty()) sorted[(sorted.size * 0.98f).toInt().coerceIn(0, sorted.lastIndex)] else 1f
            return KeyframeDepth(
                width = map.width,
                height = map.height,
                disparity = map.data,
                p02 = p02,
                p98 = p98,
                latencyMs = latencyMs,
            )
        }

        /** Rotates a packed RGB ByteArray 90 degrees clockwise (sensor landscape -> portrait). */
        fun rotateRgb90Cw(rgb: ByteArray, width: Int, height: Int): Triple<ByteArray, Int, Int> {
            val out = ByteArray(rgb.size)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val src = (y * width + x) * 3
                    val dstX = height - 1 - y
                    val dstY = x
                    val dst = (dstY * height + dstX) * 3
                    out[dst] = rgb[src]
                    out[dst + 1] = rgb[src + 1]
                    out[dst + 2] = rgb[src + 2]
                }
            }
            return Triple(out, height, width)
        }

        /** Fast RGB ramp approximating matplotlib plasma (dark purple = far, bright yellow = close). */
        private fun plasmaColor(t: Float): Int {
            val r = (255f * (0.05f + 0.95f * t.coerceIn(0f, 1f))).toInt().coerceIn(0, 255)
            val g = (255f * ((t - 0.15f).coerceIn(0f, 1f) * 1.15f).coerceIn(0f, 1f) * t).toInt().coerceIn(0, 255)
            val b = (255f * (0.55f * (1f - t) + 0.2f * (1f - 2f * kotlin.math.abs(t - 0.5f)))).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}
