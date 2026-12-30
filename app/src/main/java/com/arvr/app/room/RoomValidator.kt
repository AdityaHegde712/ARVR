package com.arvr.app.room

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class ValidationResult(
    val errors: List<String>,
) {
    val isValid: Boolean get() = errors.isEmpty()
}

/**
 * Validates geometric, referential, and numerical invariants for a [RoomLayout].
 *
 * Coordinate convention (per VIRTUAL_ROOM_PLAN §3.1):
 * - Top-view chart is (x, -z) with +X right.
 * - Outer floor ring is CCW in (x, -z), which has NEGATIVE signed shoelace area in stored (x, z).
 */
object RoomValidator {
    private const val EPS = 1e-6
    private const val LENGTH_TOLERANCE = 1e-5

    fun validate(layout: RoomLayout): ValidationResult {
        val errors = mutableListOf<String>()

        if (layout.schemaVersion < 1) {
            errors.add("schemaVersion must be >= 1, got ${layout.schemaVersion}")
        }
        if (layout.id.isBlank()) {
            errors.add("layout id must not be blank")
        }
        if (layout.revision < 0) {
            errors.add("revision must be >= 0, got ${layout.revision}")
        }

        // Collect unique IDs and check finite coordinates.
        val cornerMap = mutableMapOf<String, Corner>()
        for (corner in layout.corners) {
            if (corner.id.isBlank()) {
                errors.add("corner id must not be blank")
            } else if (cornerMap.put(corner.id, corner) != null) {
                errors.add("duplicate corner id: ${corner.id}")
            }
            checkFinite(corner.x, "corner.${corner.id}.x", errors)
            checkFinite(corner.z, "corner.${corner.id}.z", errors)
        }

        val wallMap = mutableMapOf<String, Wall>()
        val wallLengths = mutableMapOf<String, Double>()
        for (wall in layout.walls) {
            if (wall.id.isBlank()) {
                errors.add("wall id must not be blank")
            } else if (wallMap.put(wall.id, wall) != null) {
                errors.add("duplicate wall id: ${wall.id}")
            }
            validateEvidence(wall.evidence, "wall.${wall.id}.evidence", errors)
            val start = cornerMap[wall.startCornerId]
            val end = cornerMap[wall.endCornerId]
            if (start == null) {
                errors.add("wall.${wall.id} references missing startCornerId: ${wall.startCornerId}")
            }
            if (end == null) {
                errors.add("wall.${wall.id} references missing endCornerId: ${wall.endCornerId}")
            }
            if (wall.startCornerId == wall.endCornerId) {
                errors.add("wall.${wall.id} has identical start and end corner: ${wall.startCornerId}")
            }
            if (start != null && end != null && start.x.isFinite() && start.z.isFinite() && end.x.isFinite() && end.z.isFinite()) {
                val len = hypot((end.x - start.x).toDouble(), (end.z - start.z).toDouble())
                wallLengths[wall.id] = len
                if (len <= EPS) {
                    errors.add("wall.${wall.id} has zero length")
                }
            }
        }

        // Validate outer floor polygon: >= 3 vertices, no zero edges, simple, CCW in (x, -z).
        validateOuterPolygon(layout.corners, errors)

        // Validate ceiling height.
        checkFinite(layout.ceilingHeight.valueM, "ceilingHeight.valueM", errors)
        if (layout.ceilingHeight.valueM.isFinite() && layout.ceilingHeight.valueM <= 0f) {
            errors.add("ceilingHeight.valueM must be > 0, got ${layout.ceilingHeight.valueM}")
        }
        validateEvidence(layout.ceilingHeight.evidence, "ceilingHeight.evidence", errors)

        // Validate openings.
        val openingIds = mutableSetOf<String>()
        for (opening in layout.openings) {
            if (opening.id.isBlank()) {
                errors.add("opening id must not be blank")
            } else if (!openingIds.add(opening.id)) {
                errors.add("duplicate opening id: ${opening.id}")
            }
            validateEvidence(opening.evidence, "opening.${opening.id}.evidence", errors)
            val wallLen = wallLengths[opening.wallId]
            if (!wallMap.containsKey(opening.wallId)) {
                errors.add("opening.${opening.id} references missing wallId: ${opening.wallId}")
            }
            checkFinite(opening.offsetM, "opening.${opening.id}.offsetM", errors)
            checkFinite(opening.widthM, "opening.${opening.id}.widthM", errors)
            checkFinite(opening.sillM, "opening.${opening.id}.sillM", errors)
            checkFinite(opening.heightM, "opening.${opening.id}.heightM", errors)

            if (opening.offsetM.isFinite() && opening.offsetM < 0f) {
                errors.add("opening.${opening.id}.offsetM must be >= 0")
            }
            if (opening.widthM.isFinite() && opening.widthM <= 0f) {
                errors.add("opening.${opening.id}.widthM must be > 0")
            }
            if (opening.sillM.isFinite() && opening.sillM < 0f) {
                errors.add("opening.${opening.id}.sillM must be >= 0")
            }
            if (opening.heightM.isFinite() && opening.heightM <= 0f) {
                errors.add("opening.${opening.id}.heightM must be > 0")
            }
            if (wallLen != null && opening.offsetM.isFinite() && opening.widthM.isFinite()) {
                val endOffset = opening.offsetM.toDouble() + opening.widthM.toDouble()
                if (endOffset > wallLen + LENGTH_TOLERANCE) {
                    errors.add(
                        "opening.${opening.id} exceeds wall.${opening.wallId} length ($endOffset > $wallLen)",
                    )
                }
            }
            opening.swing?.let { swing ->
                checkFinite(swing.maxAngleDeg, "opening.${opening.id}.swing.maxAngleDeg", errors)
                if (swing.maxAngleDeg.isFinite() && (swing.maxAngleDeg <= 0f || swing.maxAngleDeg > 180f)) {
                    errors.add("opening.${opening.id}.swing.maxAngleDeg must be in (0, 180]")
                }
            }
        }

        // Validate obstacles.
        val obstacleIds = mutableSetOf<String>()
        for (obstacle in layout.obstacles) {
            if (obstacle.id.isBlank()) {
                errors.add("obstacle id must not be blank")
            } else if (!obstacleIds.add(obstacle.id)) {
                errors.add("duplicate obstacle id: ${obstacle.id}")
            }
            validateEvidence(obstacle.evidence, "obstacle.${obstacle.id}.evidence", errors)
            checkFinite(obstacle.centerX, "obstacle.${obstacle.id}.centerX", errors)
            checkFinite(obstacle.centerZ, "obstacle.${obstacle.id}.centerZ", errors)
            checkFinite(obstacle.yawDeg, "obstacle.${obstacle.id}.yawDeg", errors)
            checkFinite(obstacle.widthM, "obstacle.${obstacle.id}.widthM", errors)
            checkFinite(obstacle.depthM, "obstacle.${obstacle.id}.depthM", errors)
            checkFinite(obstacle.bottomM, "obstacle.${obstacle.id}.bottomM", errors)
            checkFinite(obstacle.topM, "obstacle.${obstacle.id}.topM", errors)
            if (obstacle.widthM.isFinite() && obstacle.widthM <= 0f) {
                errors.add("obstacle.${obstacle.id}.widthM must be > 0")
            }
            if (obstacle.depthM.isFinite() && obstacle.depthM <= 0f) {
                errors.add("obstacle.${obstacle.id}.depthM must be > 0")
            }
            if (obstacle.bottomM.isFinite() && obstacle.bottomM < 0f) {
                errors.add("obstacle.${obstacle.id}.bottomM must be >= 0")
            }
            if (obstacle.bottomM.isFinite() && obstacle.topM.isFinite() && obstacle.topM < obstacle.bottomM) {
                errors.add("obstacle.${obstacle.id}.topM must be >= bottomM")
            }
        }

        // Validate placements.
        val placementIds = mutableSetOf<String>()
        for (placement in layout.placements) {
            if (placement.id.isBlank()) {
                errors.add("placement id must not be blank")
            } else if (!placementIds.add(placement.id)) {
                errors.add("duplicate placement id: ${placement.id}")
            }
            checkFinite(placement.x, "placement.${placement.id}.x", errors)
            checkFinite(placement.z, "placement.${placement.id}.z", errors)
            checkFinite(placement.elevationM, "placement.${placement.id}.elevationM", errors)
            checkFinite(placement.yawDeg, "placement.${placement.id}.yawDeg", errors)
            val b = placement.bounds
            checkFinite(b.minX, "placement.${placement.id}.bounds.minX", errors)
            checkFinite(b.minY, "placement.${placement.id}.bounds.minY", errors)
            checkFinite(b.minZ, "placement.${placement.id}.bounds.minZ", errors)
            checkFinite(b.maxX, "placement.${placement.id}.bounds.maxX", errors)
            checkFinite(b.maxY, "placement.${placement.id}.bounds.maxY", errors)
            checkFinite(b.maxZ, "placement.${placement.id}.bounds.maxZ", errors)
            if (b.minX.isFinite() && b.maxX.isFinite() && b.maxX < b.minX) {
                errors.add("placement.${placement.id}.bounds maxX < minX")
            }
            if (b.minY.isFinite() && b.maxY.isFinite() && b.maxY < b.minY) {
                errors.add("placement.${placement.id}.bounds maxY < minY")
            }
            if (b.minZ.isFinite() && b.maxZ.isFinite() && b.maxZ < b.minZ) {
                errors.add("placement.${placement.id}.bounds maxZ < minZ")
            }
        }

        // Validate observed floor polygons.
        layout.observedFloor.forEachIndexed { index, polygon ->
            if (polygon.vertices.size < 3) {
                errors.add("observedFloor[$index] must have at least 3 vertices")
            }
            polygon.vertices.forEachIndexed { vIdx, v ->
                checkFinite(v.x, "observedFloor[$index].vertices[$vIdx].x", errors)
                checkFinite(v.z, "observedFloor[$index].vertices[$vIdx].z", errors)
            }
        }

        // Validate scale evidence.
        layout.scale.calibration?.let { validateReferenceLength(it, "scale.calibration", errors) }
        layout.scale.verification?.let { validateReferenceLength(it, "scale.verification", errors) }
        layout.scale.verificationErrorM?.let { err ->
            checkFinite(err, "scale.verificationErrorM", errors)
            if (err.isFinite() && err < 0f) {
                errors.add("scale.verificationErrorM must be >= 0")
            }
        }

        return ValidationResult(errors)
    }

    /**
     * Signed shoelace area in stored (x, z) coordinates.
     * Negative means CCW in top-view (x, -z) with +X right.
     */
    fun signedAreaXZ(corners: List<Corner>): Double {
        if (corners.size < 3) return 0.0
        var sum = 0.0
        for (i in corners.indices) {
            val a = corners[i]
            val b = corners[(i + 1) % corners.size]
            sum += a.x.toDouble() * b.z.toDouble() - b.x.toDouble() * a.z.toDouble()
        }
        return 0.5 * sum
    }

    private fun validateOuterPolygon(corners: List<Corner>, errors: MutableList<String>) {
        if (corners.size < 3) {
            errors.add("floor polygon must have at least 3 corners, got ${corners.size}")
            return
        }
        if (corners.any { !it.x.isFinite() || !it.z.isFinite() }) {
            return
        }

        val n = corners.size
        for (i in 0 until n) {
            val a = corners[i]
            val b = corners[(i + 1) % n]
            val len = hypot((b.x - a.x).toDouble(), (b.z - a.z).toDouble())
            if (len <= EPS) {
                errors.add("floor polygon has zero-length edge between ${a.id} and ${b.id}")
            }
        }

        // Check self-intersection between all non-adjacent edge pairs.
        for (i in 0 until n) {
            val a1 = corners[i]
            val a2 = corners[(i + 1) % n]
            for (j in i + 1 until n) {
                // Skip identical or adjacent edges (including wrap-around).
                if (j == i || j == i + 1 || (i == 0 && j == n - 1)) continue
                val b1 = corners[j]
                val b2 = corners[(j + 1) % n]
                if (segmentsIntersect(a1, a2, b1, b2)) {
                    errors.add("floor polygon self-intersects between edge (${a1.id},${a2.id}) and (${b1.id},${b2.id})")
                }
            }
        }

        val area = signedAreaXZ(corners)
        if (abs(area) <= EPS) {
            errors.add("floor polygon is degenerate (area=$area)")
        } else if (area > 0.0) {
            errors.add("floor polygon must be CCW in top-view (x,-z), i.e. negative signed area in (x,z); got area=$area")
        }
    }

    private fun segmentsIntersect(a1: Corner, a2: Corner, b1: Corner, b2: Corner): Boolean {
        val o1 = orientation(a1, a2, b1)
        val o2 = orientation(a1, a2, b2)
        val o3 = orientation(b1, b2, a1)
        val o4 = orientation(b1, b2, a2)

        if (o1 != o2 && o3 != o4) return true
        if (o1 == 0 && onSegment(a1, b1, a2)) return true
        if (o2 == 0 && onSegment(a1, b2, a2)) return true
        if (o3 == 0 && onSegment(b1, a1, b2)) return true
        if (o4 == 0 && onSegment(b1, a2, b2)) return true
        return false
    }

    private fun orientation(p: Corner, q: Corner, r: Corner): Int {
        val value = (q.z.toDouble() - p.z.toDouble()) * (r.x.toDouble() - q.x.toDouble()) -
            (q.x.toDouble() - p.x.toDouble()) * (r.z.toDouble() - q.z.toDouble())
        return when {
            abs(value) <= EPS -> 0
            value > 0.0 -> 1
            else -> -1
        }
    }

    private fun onSegment(p: Corner, q: Corner, r: Corner): Boolean =
        q.x.toDouble() <= max(p.x.toDouble(), r.x.toDouble()) + EPS &&
            q.x.toDouble() >= min(p.x.toDouble(), r.x.toDouble()) - EPS &&
            q.z.toDouble() <= max(p.z.toDouble(), r.z.toDouble()) + EPS &&
            q.z.toDouble() >= min(p.z.toDouble(), r.z.toDouble()) - EPS

    private fun validateEvidence(evidence: Evidence, label: String, errors: MutableList<String>) {
        evidence.uncertaintyM?.let { u ->
            checkFinite(u, "$label.uncertaintyM", errors)
            if (u.isFinite() && u < 0f) {
                errors.add("$label.uncertaintyM must be >= 0")
            }
        }
    }

    private fun validateReferenceLength(ref: ReferenceLength, label: String, errors: MutableList<String>) {
        checkFinite(ref.lengthM, "$label.lengthM", errors)
        if (ref.lengthM.isFinite() && ref.lengthM <= 0f) {
            errors.add("$label.lengthM must be > 0")
        }
        validateEvidence(ref.evidence, "$label.evidence", errors)
    }

    private fun checkFinite(value: Float, label: String, errors: MutableList<String>) {
        if (!value.isFinite()) {
            errors.add("$label must be finite, got $value")
        }
    }
}
