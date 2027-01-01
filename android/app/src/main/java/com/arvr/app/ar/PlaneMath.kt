package com.arvr.app.ar

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pure 3D math primitives for anchor-stable placement and plane-locked dragging.
 * Intentionally free of Android/ARCore types so all geometry is deterministically
 * unit-testable on the JVM.
 */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(other: Vec3): Vec3 = Vec3(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Vec3): Vec3 = Vec3(x - other.x, y - other.y, z - other.z)
    operator fun times(scalar: Float): Vec3 = Vec3(x * scalar, y * scalar, z * scalar)

    fun dot(other: Vec3): Float = x * other.x + y * other.y + z * other.z

    fun length(): Float = sqrt(dot(this))

    fun normalized(): Vec3 {
        val len = length()
        return if (len > EPSILON) this * (1f / len) else Vec3(0f, 0f, 0f)
    }

    fun horizontalDistanceTo(other: Vec3): Float {
        val dx = x - other.x
        val dz = z - other.z
        return sqrt(dx * dx + dz * dz)
    }

    companion object {
        const val EPSILON = 1e-6f
    }
}

/**
 * World-space ray derived from camera intrinsics/pose and a screen touch coordinate.
 */
data class Ray(val origin: Vec3, val direction: Vec3)

/**
 * Minimal selectable bounds for tap-to-select hit testing against placed furniture.
 */
data class SelectableBounds(
    val id: String,
    val worldCenter: Vec3,
    val radiusMeters: Float,
)

object PlaneMath {

    private const val MIN_UPWARD_COSINE = 0.85f
    private const val MAX_RAY_DISTANCE_METERS = 25f

    /**
     * Returns true if a surface normal points substantially upward (gravity-aligned floor/table).
     * Rejects walls and noisy depth-point normals (~32 degree tolerance).
     */
    fun isUpwardFacingNormal(normal: Vec3): Boolean {
        val n = normal.normalized()
        return n.y >= MIN_UPWARD_COSINE
    }

    /**
     * Intersects [ray] with the infinite horizontal plane `y = planeY`.
     * Returns null when the ray is nearly parallel to the plane, points away,
     * or hits farther than [maxDistanceMeters].
     */
    fun intersectHorizontalPlane(
        ray: Ray,
        planeY: Float,
        maxDistanceMeters: Float = MAX_RAY_DISTANCE_METERS,
    ): Vec3? {
        val dir = ray.direction.normalized()
        if (abs(dir.y) < Vec3.EPSILON) return null
        val t = (planeY - ray.origin.y) / dir.y
        if (t <= 0f || t > maxDistanceMeters) return null
        return Vec3(
            x = ray.origin.x + dir.x * t,
            y = planeY,
            z = ray.origin.z + dir.z * t,
        )
    }

    /**
     * Finds the closest placed item whose bounding sphere is intersected by [ray].
     * Used so tapping an existing piece of furniture selects it instead of spawning a duplicate.
     */
    fun selectClosestItem(ray: Ray, items: List<SelectableBounds>): String? {
        val dir = ray.direction.normalized()
        var bestId: String? = null
        var bestT = Float.POSITIVE_INFINITY

        for (item in items) {
            val oc = ray.origin - item.worldCenter
            val b = oc.dot(dir)
            val c = oc.dot(oc) - item.radiusMeters * item.radiusMeters
            val discriminant = b * b - c
            if (discriminant < 0f) continue

            val sqrtD = sqrt(discriminant)
            val tNear = -b - sqrtD
            val tFar = -b + sqrtD
            val tHit = when {
                tNear >= 0f -> tNear
                tFar >= 0f -> tFar
                else -> continue
            }
            if (tHit < bestT) {
                bestT = tHit
                bestId = item.id
            }
        }
        return bestId
    }

    /**
     * Checks whether a candidate horizontal footprint at [candidate] overlaps any
     * other placed item's XZ bounding circle (used for soft overlap warnings without
     * hard-blocking user dragging).
     */
    fun hasHorizontalOverlap(
        candidateId: String,
        candidateCenter: Vec3,
        candidateRadiusMeters: Float,
        others: List<SelectableBounds>,
    ): Boolean {
        for (other in others) {
            if (other.id == candidateId) continue
            val minDist = candidateRadiusMeters + other.radiusMeters
            if (candidateCenter.horizontalDistanceTo(other.worldCenter) < minDist) {
                return true
            }
        }
        return false
    }

    /** Returns the IDs of all items whose XZ footprint overlaps at least one other item. */
    fun overlappingIds(items: List<SelectableBounds>): Set<String> =
        items.filter { hasHorizontalOverlap(it.id, it.worldCenter, it.radiusMeters, items) }
            .mapTo(mutableSetOf()) { it.id }

    /**
     * Selects the nearest projected item center within [maxDistancePx] screen pixels.
     * Used as a fallback when a touch starts near an object without hitting its exact ray sphere.
     */
    fun selectNearestScreenPoint(
        touchX: Float,
        touchY: Float,
        candidates: List<Triple<String, Float, Float>>,
        maxDistancePx: Float = 180f,
    ): String? {
        var bestId: String? = null
        var bestDist = maxDistancePx
        for ((id, sx, sy) in candidates) {
            val dx = sx - touchX
            val dy = sy - touchY
            val dist = sqrt(dx * dx + dy * dy)
            if (dist <= bestDist) {
                bestDist = dist
                bestId = id
            }
        }
        return bestId
    }

    /**
     * Computes a screen-space touch ray in world space from ARCore camera matrices.
     *
     * @param screenX touch X in view pixels
     * @param screenY touch Y in view pixels
     * @param viewWidth view width in pixels
     * @param viewHeight view height in pixels
     * @param invViewProjMatrix column-major 4x4 inverse of (projection * view)
     */
    fun screenPointToRay(
        screenX: Float,
        screenY: Float,
        viewWidth: Int,
        viewHeight: Int,
        invViewProjMatrix: FloatArray,
    ): Ray? {
        if (viewWidth <= 0 || viewHeight <= 0 || invViewProjMatrix.size != 16) return null
        val ndcX = (2f * screenX / viewWidth) - 1f
        val ndcY = 1f - (2f * screenY / viewHeight)

        val near = unproject(invViewProjMatrix, ndcX, ndcY, -1f) ?: return null
        val far = unproject(invViewProjMatrix, ndcX, ndcY, 1f) ?: return null
        val dir = (far - near).normalized()
        if (dir.length() < Vec3.EPSILON) return null
        return Ray(origin = near, direction = dir)
    }

    private fun unproject(m: FloatArray, x: Float, y: Float, z: Float): Vec3? {
        val rx = m[0] * x + m[4] * y + m[8] * z + m[12]
        val ry = m[1] * x + m[5] * y + m[9] * z + m[13]
        val rz = m[2] * x + m[6] * y + m[10] * z + m[14]
        val rw = m[3] * x + m[7] * y + m[11] * z + m[15]
        if (abs(rw) < Vec3.EPSILON) return null
        val invW = 1f / rw
        return Vec3(rx * invW, ry * invW, rz * invW)
    }
}
