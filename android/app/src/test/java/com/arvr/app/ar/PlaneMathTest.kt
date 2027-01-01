package com.arvr.app.ar

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlaneMathTest {

    @Test
    fun `isUpwardFacingNormal accepts floor and rejects walls or inverted normals`() {
        assertTrue(PlaneMath.isUpwardFacingNormal(Vec3(0f, 1f, 0f)))
        assertTrue(PlaneMath.isUpwardFacingNormal(Vec3(0.1f, 0.99f, 0.1f)))
        assertFalse(PlaneMath.isUpwardFacingNormal(Vec3(1f, 0f, 0f)))
        assertFalse(PlaneMath.isUpwardFacingNormal(Vec3(0f, -1f, 0f)))
        assertFalse(PlaneMath.isUpwardFacingNormal(Vec3(0.7f, 0.7f, 0f)))
    }

    @Test
    fun `intersectHorizontalPlane returns exact point on locked floor elevation`() {
        val ray = Ray(origin = Vec3(0f, 1.5f, 0f), direction = Vec3(0.5f, -0.5f, -1f))
        val hit = PlaneMath.intersectHorizontalPlane(ray, planeY = 0f)

        assertNotNull(hit)
        assertEquals(1.5f, hit!!.x, 1e-4f)
        assertEquals(0f, hit.y, 1e-4f)
        assertEquals(-3.0f, hit.z, 1e-4f)
    }

    @Test
    fun `intersectHorizontalPlane returns null for parallel or upward rays`() {
        val parallel = Ray(origin = Vec3(0f, 1.5f, 0f), direction = Vec3(1f, 0f, 0f))
        val upward = Ray(origin = Vec3(0f, 1.5f, 0f), direction = Vec3(0f, 1f, -1f))

        assertNull(PlaneMath.intersectHorizontalPlane(parallel, planeY = 0f))
        assertNull(PlaneMath.intersectHorizontalPlane(upward, planeY = 0f))
    }

    @Test
    fun `selectClosestItem picks nearer placed object along tap ray`() {
        val ray = Ray(origin = Vec3(0f, 1f, 0f), direction = Vec3(0f, 0f, -1f))
        val items = listOf(
            SelectableBounds(id = "far_sofa", worldCenter = Vec3(0f, 1f, -4f), radiusMeters = 0.6f),
            SelectableBounds(id = "near_chair", worldCenter = Vec3(0.1f, 1f, -2f), radiusMeters = 0.4f),
            SelectableBounds(id = "off_axis", worldCenter = Vec3(3f, 1f, -1f), radiusMeters = 0.4f),
        )

        assertEquals("near_chair", PlaneMath.selectClosestItem(ray, items))
    }

    @Test
    fun `selectClosestItem returns null when ray misses all objects`() {
        val ray = Ray(origin = Vec3(0f, 1f, 0f), direction = Vec3(1f, 0f, 0f))
        val items = listOf(
            SelectableBounds(id = "chair", worldCenter = Vec3(0f, 1f, -2f), radiusMeters = 0.4f),
        )

        assertNull(PlaneMath.selectClosestItem(ray, items))
    }

    @Test
    fun `screenPointToRay handles center pixel with identity inverse matrix`() {
        val identity = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f,
        )
        val ray = PlaneMath.screenPointToRay(
            screenX = 500f,
            screenY = 1000f,
            viewWidth = 1000,
            viewHeight = 2000,
            invViewProjMatrix = identity,
        )

        assertNotNull(ray)
        assertEquals(0f, ray!!.origin.x, 1e-4f)
        assertEquals(0f, ray.origin.y, 1e-4f)
        assertEquals(0f, ray.direction.x, 1e-4f)
        assertEquals(0f, ray.direction.y, 1e-4f)
        assertEquals(1f, ray.direction.z, 1e-4f)
    }

    @Test
    fun `hasHorizontalOverlap detects colliding items and ignores self or distant items`() {
        val others = listOf(
            SelectableBounds(id = "a", worldCenter = Vec3(0f, 0f, -2f), radiusMeters = 0.4f),
            SelectableBounds(id = "b", worldCenter = Vec3(3f, 0f, -2f), radiusMeters = 0.4f),
        )

        // Overlapping item 'a'
        assertTrue(PlaneMath.hasHorizontalOverlap("a_new", Vec3(0.5f, 0f, -2f), 0.4f, others))
        // Ignoring self
        assertFalse(PlaneMath.hasHorizontalOverlap("a", Vec3(0f, 0f, -2f), 0.4f, others))
        // Clear space between 'a' and 'b'
        assertFalse(PlaneMath.hasHorizontalOverlap("a_new", Vec3(1.5f, 0f, -2f), 0.4f, others))
    }

    @Test
    fun `overlappingIds returns every colliding item and excludes clear ones`() {
        val items = listOf(
            SelectableBounds(id = "a", worldCenter = Vec3(0f, 0f, -2f), radiusMeters = 0.4f),
            SelectableBounds(id = "b", worldCenter = Vec3(0.5f, 0f, -2f), radiusMeters = 0.4f),
            SelectableBounds(id = "c", worldCenter = Vec3(3f, 0f, -2f), radiusMeters = 0.4f),
        )

        assertEquals(setOf("a", "b"), PlaneMath.overlappingIds(items))
        assertEquals(emptySet<String>(), PlaneMath.overlappingIds(listOf(items[0], items[2])))
    }

    @Test
    fun `selectNearestScreenPoint picks closest projected object within threshold`() {
        val candidates = listOf(
            Triple("chair_1", 200f, 500f),
            Triple("chair_2", 600f, 500f),
        )

        assertEquals("chair_1", PlaneMath.selectNearestScreenPoint(260f, 520f, candidates, maxDistancePx = 180f))
        assertEquals("chair_2", PlaneMath.selectNearestScreenPoint(570f, 490f, candidates, maxDistancePx = 180f))
        assertNull(PlaneMath.selectNearestScreenPoint(400f, 900f, candidates, maxDistancePx = 180f))
    }
}
