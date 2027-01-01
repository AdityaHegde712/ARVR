package com.arvr.app.room

import kotlin.math.hypot

/**
 * Pure deterministic wall cutaway visibility calculator with hysteresis.
 *
 * Coordinate convention (per VIRTUAL_ROOM_PLAN §3.1):
 * - For edge (start -> end) with unit tangent t = (tx, tz):
 *   - inward normal  n = (tz, -tx)
 *   - outward normal o = (-tz, tx)
 * - Uses normalized direction from wall midpoint to camera so thresholds are angle-based
 *   (dot product = cos(angle)) and independent of room size:
 *   - Hide wall when dot(o, toCamera) > [hideThreshold] (default 0.15)
 *   - Show wall when dot(o, toCamera) < [showThreshold] (default -0.05)
 *   - Hold previous state inside [showThreshold, hideThreshold] to prevent flicker.
 *
 * Cutaway affects rendering visibility ONLY; collision always uses all walls.
 */
object RoomCutaway {
    const val DEFAULT_HIDE_THRESHOLD: Double = 0.10
    const val DEFAULT_SHOW_THRESHOLD: Double = -0.02
    private const val EPS = 1e-9

    /**
     * Returns a map of `wallId -> isHidden` given the camera horizontal position ([camX], [camZ])
     * and the previous hidden-state map.
     *
     * Orients each wall's normal outward relative to the average corner centroid so
     * front-wall translucency works regardless of CW or CCW corner winding.
     */
    fun computeHiddenWalls(
        layout: RoomLayout,
        camX: Double,
        camZ: Double,
        previousHidden: Map<String, Boolean>,
        hideThreshold: Double = DEFAULT_HIDE_THRESHOLD,
        showThreshold: Double = DEFAULT_SHOW_THRESHOLD,
    ): Map<String, Boolean> {
        val cornerMap = layout.corners.associateBy { it.id }
        val hasCentroid = layout.corners.isNotEmpty()
        val centroidX = if (hasCentroid) layout.corners.map { it.x.toDouble() }.average() else 0.0
        val centroidZ = if (hasCentroid) layout.corners.map { it.z.toDouble() }.average() else 0.0

        val next = LinkedHashMap<String, Boolean>(layout.walls.size)
        for (wall in layout.walls) {
            val a = cornerMap[wall.startCornerId] ?: continue
            val b = cornerMap[wall.endCornerId] ?: continue
            val prev = previousHidden[wall.id] ?: false
            next[wall.id] = isWallHidden(
                startX = a.x.toDouble(),
                startZ = a.z.toDouble(),
                endX = b.x.toDouble(),
                endZ = b.z.toDouble(),
                camX = camX,
                camZ = camZ,
                previouslyHidden = prev,
                hideThreshold = hideThreshold,
                showThreshold = showThreshold,
                centroidX = if (hasCentroid) centroidX else null,
                centroidZ = if (hasCentroid) centroidZ else null,
            )
        }
        return next
    }

    /**
     * Evaluates cutaway state for a single wall segment.
     * When [centroidX]/[centroidZ] are provided, the normal is oriented outward from the centroid.
     */
    fun isWallHidden(
        startX: Double,
        startZ: Double,
        endX: Double,
        endZ: Double,
        camX: Double,
        camZ: Double,
        previouslyHidden: Boolean,
        hideThreshold: Double = DEFAULT_HIDE_THRESHOLD,
        showThreshold: Double = DEFAULT_SHOW_THRESHOLD,
        centroidX: Double? = null,
        centroidZ: Double? = null,
    ): Boolean {
        val dx = endX - startX
        val dz = endZ - startZ
        val wallLen = hypot(dx, dz)
        if (wallLen <= EPS) return false

        val tx = dx / wallLen
        val tz = dz / wallLen
        val midX = 0.5 * (startX + endX)
        val midZ = 0.5 * (startZ + endZ)

        // Default outward normal is (-tz, tx); orient away from room centroid when supplied.
        var ox = -tz
        var oz = tx
        if (centroidX != null && centroidZ != null) {
            val fromCentroidX = midX - centroidX
            val fromCentroidZ = midZ - centroidZ
            if (ox * fromCentroidX + oz * fromCentroidZ < 0.0) {
                ox = -ox
                oz = -oz
            }
        }

        val toCamX = camX - midX
        val toCamZ = camZ - midZ
        val dist = hypot(toCamX, toCamZ)
        if (dist <= EPS) return previouslyHidden

        val cosAngle = (toCamX * ox + toCamZ * oz) / dist
        return when {
            cosAngle > hideThreshold -> true
            cosAngle < showThreshold -> false
            else -> previouslyHidden
        }
    }
}
