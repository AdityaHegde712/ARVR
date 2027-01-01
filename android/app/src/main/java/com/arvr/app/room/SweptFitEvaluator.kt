package com.arvr.app.room

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure-Kotlin Double-precision continuous 2D OBB/SAT fit evaluator.
 *
 * Conventions (per VIRTUAL_ROOM_PLAN §3.1, §3.3, §3.4):
 * - Floor plane is (x, z), Y-up.
 * - Positive yaw sends +X toward -Z.
 * - Outer room polygon is CCW in top-view (x, -z) (negative signed area in stored (x, z)).
 * - Inward wall normal for edge (a -> b) with unit tangent t = (tx, tz) is n = (tz, -tx).
 */
class SweptFitEvaluator(
    private val baseClearanceM: Double = DEFAULT_CLEARANCE_M,
    private val clearEnabled: Boolean = true,
) : FitEvaluator {

    override fun evaluate(layout: RoomLayout, candidate: Placement): FitResult =
        evaluateSweep(layout, candidate, candidate)

    /**
     * Evaluates a continuous motion from [start] to [end] (linear pivot drag + linear yaw unwrap).
     *
     * With [leavingOverlaps], something [start] already overlaps does not block a motion that takes the piece
     * out of it: never deeper, and never out through the far side. Anything else still blocks. That answers
     * whether the motion is allowed, not whether the piece fits at [end]: ask [evaluate] for that.
     */
    fun evaluateSweep(
        layout: RoomLayout,
        start: Placement,
        end: Placement,
        leavingOverlaps: Boolean = false,
    ): FitResult {
        val blockReasons = mutableListOf<String>()
        val cautionReasons = mutableListOf<String>()

        if (!isFinitePlacement(start) || !isFinitePlacement(end)) {
            return FitResult(FitVerdict.BLOCKED, listOf("Placement contains non-finite coordinates or bounds."))
        }

        val scaleMargin = checkScaleEvidence(layout.scale, cautionReasons)
        val effectiveMargin = baseClearanceM + scaleMargin

        val motion = SweepMotion(start, end)
        val startBottom = start.elevationM.toDouble() + start.bounds.minY.toDouble()
        val startTop = start.elevationM.toDouble() + start.bounds.maxY.toDouble()
        val endBottom = end.elevationM.toDouble() + end.bounds.minY.toDouble()
        val endTop = end.elevationM.toDouble() + end.bounds.maxY.toDouble()
        val sweepBottom = min(startBottom, endBottom)
        val sweepTop = max(startTop, endTop)

        // 1. Floor polygon containment (start & end) and wall edge intersection (swept).
        checkRoomWallsAndContainment(layout, motion, effectiveMargin, leavingOverlaps, blockReasons, cautionReasons)
        checkWallAndCeilingEvidence(layout, cautionReasons)

        // 2. Observed floor coverage (empty = CAUTION, never assumed free).
        checkObservedFloor(layout, motion, cautionReasons)

        // 2b. Unknown patches left by removed obstacles (never return CLEAR over them).
        checkUnknownPatches(layout, motion, cautionReasons)

        // 3. Obstacles (with height-band overlap check).
        for (obstacle in layout.obstacles) {
            if (!bandsOverlap(sweepBottom, sweepTop, obstacle.bottomM.toDouble(), obstacle.topM.toDouble())) {
                continue
            }
            val obsBox = obstacleToObb(obstacle)
            val rawUncertainty = obstacle.evidence.uncertaintyM
            val obsUncertainty = if (rawUncertainty != null && rawUncertainty.isFinite() && rawUncertainty >= 0f) {
                rawUncertainty.toDouble()
            } else {
                cautionReasons.add(
                    "Obstacle '${obstacle.label}' (${obstacle.id}) has unknown metric uncertainty.",
                )
                0.0
            }
            val isConfirmed = obstacle.evidence.review == Review.CONFIRMED

            val hardHit = testHardContact(motion, obsBox, obsUncertainty, leavingOverlaps)
            if (hardHit == SweepOutcome.CONTACT) {
                when {
                    obstacle.disposition == ObstacleDisposition.PLANNED_REMOVAL -> cautionReasons.add(
                        "Requires removing obstacle '${obstacle.label}' (${obstacle.id}).",
                    )
                    isConfirmed -> blockReasons.add(
                        "Collides with confirmed obstacle '${obstacle.label}' (${obstacle.id}).",
                    )
                    else -> cautionReasons.add(
                        "Overlaps proposed obstacle '${obstacle.label}' (${obstacle.id}).",
                    )
                }
                continue
            }
            if (hardHit == SweepOutcome.UNRESOLVED) {
                cautionReasons.add("Motion near obstacle '${obstacle.label}' (${obstacle.id}) could not be resolved.")
                continue
            }

            val marginHit = testSweepAgainstObb(motion, obsBox, effectiveMargin + obsUncertainty)
            when (marginHit) {
                SweepOutcome.CONTACT -> cautionReasons.add(
                    "Clearance to obstacle '${obstacle.label}' (${obstacle.id}) is below margin.",
                )
                SweepOutcome.UNRESOLVED -> cautionReasons.add(
                    "Clearance near obstacle '${obstacle.label}' (${obstacle.id}) could not be resolved.",
                )
                SweepOutcome.SAFE -> Unit
            }
        }

        // 4. Existing placements (skip self by id).
        for (other in layout.placements) {
            if (other.id == start.id || other.id == end.id) continue
            val otherBottom = other.elevationM.toDouble() + other.bounds.minY.toDouble()
            val otherTop = other.elevationM.toDouble() + other.bounds.maxY.toDouble()
            if (!bandsOverlap(sweepBottom, sweepTop, otherBottom, otherTop)) continue

            val otherBox = placementToObb(other)
            when (testHardContact(motion, otherBox, 0.0, leavingOverlaps)) {
                SweepOutcome.CONTACT -> {
                    blockReasons.add("Collides with placed item '${other.id}'.")
                    continue
                }
                SweepOutcome.UNRESOLVED -> {
                    cautionReasons.add("Motion near placed item '${other.id}' could not be resolved.")
                    continue
                }
                SweepOutcome.SAFE -> Unit
            }

            when (testSweepAgainstObb(motion, otherBox, effectiveMargin)) {
                SweepOutcome.CONTACT -> cautionReasons.add("Clearance to placed item '${other.id}' is below margin.")
                SweepOutcome.UNRESOLVED -> cautionReasons.add("Clearance near placed item '${other.id}' could not be resolved.")
                SweepOutcome.SAFE -> Unit
            }
        }

        // 5. Doorway swing sectors.
        checkDoorSwings(layout, motion, sweepBottom, sweepTop, effectiveMargin, cautionReasons)

        return when {
            blockReasons.isNotEmpty() -> FitResult(FitVerdict.BLOCKED, blockReasons + cautionReasons)
            cautionReasons.isNotEmpty() -> FitResult(FitVerdict.CAUTION, cautionReasons)
            !clearEnabled -> FitResult(FitVerdict.CAUTION, listOf(CLEAR_DISABLED_REASON))
            else -> FitResult(FitVerdict.CLEAR, listOf(DELIVERY_PATH_UNCHECKED))
        }
    }

    private fun checkWallAndCeilingEvidence(
        layout: RoomLayout,
        cautionReasons: MutableList<String>,
    ) {
        for (wall in layout.walls) {
            if (wall.evidence.review != Review.CONFIRMED) {
                cautionReasons.add("Wall '${wall.id}' is not confirmed.")
            }
            val u = wall.evidence.uncertaintyM
            if (u == null || !u.isFinite() || u < 0f) {
                cautionReasons.add("Wall '${wall.id}' has unknown metric uncertainty.")
            }
        }
        val ceilingEv = layout.ceilingHeight.evidence
        if (ceilingEv.review != Review.CONFIRMED) {
            cautionReasons.add("Ceiling height is not confirmed.")
        }
        val cu = ceilingEv.uncertaintyM
        if (cu == null || !cu.isFinite() || cu < 0f) {
            cautionReasons.add("Ceiling height has unknown metric uncertainty.")
        }
    }

    private fun checkScaleEvidence(
        scale: ScaleEvidence,
        cautionReasons: MutableList<String>,
    ): Double {
        val calibration = scale.calibration
        val verification = scale.verification
        val error = scale.verificationErrorM?.toDouble()
        if (calibration == null || verification == null || error == null || !error.isFinite() || error < 0.0) {
            cautionReasons.add("Scale verification is missing; fit cannot be certified CLEAR.")
            return 0.0
        }
        val refLen = verification.lengthM.toDouble()
        if (!refLen.isFinite() || refLen <= 0.0) {
            cautionReasons.add("Scale verification length is invalid; fit cannot be certified CLEAR.")
            return 0.0
        }
        val maxAllowed = min(MAX_VERIFICATION_ERROR_M, MAX_VERIFICATION_ERROR_RATIO * refLen)
        if (error > maxAllowed) {
            cautionReasons.add(
                "Scale verification error (${formatM(error)}) exceeds bound (${formatM(maxAllowed)}).",
            )
        }
        return error
    }

    private fun checkRoomWallsAndContainment(
        layout: RoomLayout,
        motion: SweepMotion,
        effectiveMargin: Double,
        leavingOverlaps: Boolean,
        blockReasons: MutableList<String>,
        cautionReasons: MutableList<String>,
    ) {
        val polygon = layout.corners
        if (polygon.size < 3) {
            blockReasons.add("Room floor polygon has fewer than 3 corners.")
            return
        }

        // Ensure all corners of start and end poses are inside the outer polygon.
        val startObb = motion.obbAt(0.0)
        val endObb = motion.obbAt(1.0)
        if (leavingOverlaps && !allCornersInside(startObb, polygon)) {
            checkWallsComingIn(motion, polygon, blockReasons, cautionReasons)
            return
        }
        if (!allCornersInside(startObb, polygon) || !allCornersInside(endObb, polygon)) {
            blockReasons.add("Placement extends outside room floor polygon.")
        }

        // Check every wall edge segment as a zero-thickness OBB so thin walls cannot be tunneled.
        for (i in polygon.indices) {
            val a = polygon[i]
            val b = polygon[(i + 1) % polygon.size]
            val edgeBox = segmentToObb(a.x.toDouble(), a.z.toDouble(), b.x.toDouble(), b.z.toDouble())

            when (testHardContact(motion, edgeBox, 0.0, leavingOverlaps)) {
                SweepOutcome.CONTACT -> {
                    blockReasons.add("Crosses room wall edge (${a.id}-${b.id}).")
                    continue
                }
                SweepOutcome.UNRESOLVED -> {
                    cautionReasons.add("Motion near wall edge (${a.id}-${b.id}) could not be resolved.")
                    continue
                }
                SweepOutcome.SAFE -> Unit
            }

            when (testSweepAgainstObb(motion, edgeBox, effectiveMargin)) {
                SweepOutcome.CONTACT -> cautionReasons.add(
                    "Clearance to wall edge (${a.id}-${b.id}) is below margin.",
                )
                SweepOutcome.UNRESOLVED -> cautionReasons.add(
                    "Clearance near wall edge (${a.id}-${b.id}) could not be resolved.",
                )
                SweepOutcome.SAFE -> Unit
            }
        }
    }

    private fun checkObservedFloor(
        layout: RoomLayout,
        motion: SweepMotion,
        cautionReasons: MutableList<String>,
    ) {
        if (layout.observedFloor.isEmpty()) {
            cautionReasons.add("No observed floor regions recorded; floor is treated as CAUTION.")
            return
        }

        val validPolys = layout.observedFloor.filter { it.vertices.size >= 3 }
        if (validPolys.isEmpty()) {
            cautionReasons.add("No observed floor regions recorded; floor is treated as CAUTION.")
            return
        }

        // Sample along the motion trajectory at <= 0.05m pivot+rotation arc spacing.
        val transDist = hypot(motion.endX - motion.startX, motion.endZ - motion.startZ)
        val rotArc = abs(motion.yawDeltaRad) * motion.maxCornerRadiusFromPivot
        val totalTravel = transDist + rotArc
        val timeSteps = if (totalTravel <= EPS) {
            0
        } else {
            min(MAX_OBSERVED_FLOOR_TIME_STEPS, max(1, ceil(totalTravel / OBSERVED_FLOOR_GRID_STEP_M).toInt()))
        }

        // Collect all observedFloor boundary edges once to catch any interior hole / gap
        // even if smaller than the grid spacing.
        val boundaryEdges = mutableListOf<EdgeCheck>()
        for (poly in validPolys) {
            val verts = poly.vertices
            for (i in verts.indices) {
                val a = verts[i]
                val b = verts[(i + 1) % verts.size]
                val ax = a.x.toDouble()
                val az = a.z.toDouble()
                val bx = b.x.toDouble()
                val bz = b.z.toDouble()
                val dx = bx - ax
                val dz = bz - az
                val len = hypot(dx, dz)
                if (len <= EPS) continue
                val nx = dz / len
                val nz = -dx / len
                boundaryEdges.add(EdgeCheck(segmentToObb(ax, az, bx, bz), ax, az, bx, bz, nx, nz))
            }
        }

        for (step in 0..timeSteps) {
            val t = if (timeSteps == 0) 0.0 else step.toDouble() / timeSteps.toDouble()
            val obb = motion.obbAt(t)

            // 1. Dense interior grid check (<= 0.05m spacing) across the entire rotated footprint.
            if (!isObbGridCoveredByUnion(obb, validPolys)) {
                cautionReasons.add("Unobserved floor hole / gap under swept footprint.")
                return
            }

            // 2. Boundary edge crossing check: if any observedFloor edge cuts through the footprint,
            //    verify both sides along the edge are still covered by the polygon union (so tiled
            //    rectangles with shared internal seams pass, while interior holes fail!).
            for (edge in boundaryEdges) {
                if (!sweptObbIntersects(obb, 0.0, 0.0, edge.obb, 0.0)) continue
                val edgeSamples = max(2, ceil((edge.obb.hx * 2.0) / OBSERVED_FLOOR_GRID_STEP_M).toInt())
                for (k in 0..edgeSamples) {
                    val u = k.toDouble() / edgeSamples.toDouble()
                    val ex = edge.ax + (edge.bx - edge.ax) * u
                    val ez = edge.az + (edge.bz - edge.az) * u
                    if (!pointInsideObb(ex, ez, obb)) continue
                    val probeOffset = 1e-3
                    val plusCovered = isPointInUnion(ex + edge.nx * probeOffset, ez + edge.nz * probeOffset, validPolys)
                    val minusCovered = isPointInUnion(ex - edge.nx * probeOffset, ez - edge.nz * probeOffset, validPolys)
                    if (!plusCovered || !minusCovered) {
                        cautionReasons.add("Unobserved floor hole / gap under swept footprint.")
                        return
                    }
                }
            }
        }
    }

    private fun checkUnknownPatches(
        layout: RoomLayout,
        motion: SweepMotion,
        cautionReasons: MutableList<String>,
    ) {
        val patches = layout.unknownPatches.filter { it.vertices.size >= 3 }
        if (patches.isEmpty()) return

        val transDist = hypot(motion.endX - motion.startX, motion.endZ - motion.startZ)
        val rotArc = abs(motion.yawDeltaRad) * motion.maxCornerRadiusFromPivot
        val totalTravel = transDist + rotArc
        val timeSteps = if (totalTravel <= EPS) {
            0
        } else {
            min(MAX_OBSERVED_FLOOR_TIME_STEPS, max(1, ceil(totalTravel / OBSERVED_FLOOR_GRID_STEP_M).toInt()))
        }

        val patchEdges = mutableListOf<Obb2D>()
        for (poly in patches) {
            val verts = poly.vertices
            for (i in verts.indices) {
                val a = verts[i]
                val b = verts[(i + 1) % verts.size]
                patchEdges.add(segmentToObb(a.x.toDouble(), a.z.toDouble(), b.x.toDouble(), b.z.toDouble()))
            }
        }

        for (step in 0..timeSteps) {
            val t = if (timeSteps == 0) 0.0 else step.toDouble() / timeSteps.toDouble()
            val obb = motion.obbAt(t)

            // Check any patch edge crossing the swept footprint.
            for (edge in patchEdges) {
                if (sweptObbIntersects(obb, 0.0, 0.0, edge, 0.0)) {
                    cautionReasons.add(UNKNOWN_PATCH_REASON)
                    return
                }
            }

            // Check interior grid of footprint against each patch (catches footprint wholly inside a patch).
            val nx = max(1, ceil((obb.hx * 2.0) / OBSERVED_FLOOR_GRID_STEP_M).toInt())
            val nz = max(1, ceil((obb.hz * 2.0) / OBSERVED_FLOOR_GRID_STEP_M).toInt())
            for (ix in 0..nx) {
                val u = -obb.hx + (2.0 * obb.hx) * (ix.toDouble() / nx.toDouble())
                for (iz in 0..nz) {
                    val v = -obb.hz + (2.0 * obb.hz) * (iz.toDouble() / nz.toDouble())
                    val px = obb.cx + obb.ux * u + obb.vx * v
                    val pz = obb.cz + obb.uz * u + obb.vz * v
                    if (patches.any { poly -> pointInPolygon(px, pz, poly.vertices) }) {
                        cautionReasons.add(UNKNOWN_PATCH_REASON)
                        return
                    }
                }
            }
        }
    }

    private fun isObbGridCoveredByUnion(obb: Obb2D, polys: List<Polygon>): Boolean {
        val nx = max(1, ceil((obb.hx * 2.0) / OBSERVED_FLOOR_GRID_STEP_M).toInt())
        val nz = max(1, ceil((obb.hz * 2.0) / OBSERVED_FLOOR_GRID_STEP_M).toInt())
        for (ix in 0..nx) {
            val u = -obb.hx + (2.0 * obb.hx) * (ix.toDouble() / nx.toDouble())
            for (iz in 0..nz) {
                val v = -obb.hz + (2.0 * obb.hz) * (iz.toDouble() / nz.toDouble())
                val px = obb.cx + obb.ux * u + obb.vx * v
                val pz = obb.cz + obb.uz * u + obb.vz * v
                if (!isPointInUnion(px, pz, polys)) return false
            }
        }
        return true
    }

    private fun isPointInUnion(px: Double, pz: Double, polys: List<Polygon>): Boolean =
        polys.any { poly -> pointInPolygon(px, pz, poly.vertices) }

    private fun pointInsideObb(px: Double, pz: Double, obb: Obb2D): Boolean {
        val dx = px - obb.cx
        val dz = pz - obb.cz
        val u = dx * obb.ux + dz * obb.uz
        val v = dx * obb.vx + dz * obb.vz
        return abs(u) <= obb.hx + EPS && abs(v) <= obb.hz + EPS
    }

    private data class EdgeCheck(
        val obb: Obb2D,
        val ax: Double,
        val az: Double,
        val bx: Double,
        val bz: Double,
        val nx: Double,
        val nz: Double,
    )

    private fun checkDoorSwings(
        layout: RoomLayout,
        motion: SweepMotion,
        sweepBottom: Double,
        sweepTop: Double,
        effectiveMargin: Double,
        cautionReasons: MutableList<String>,
    ) {
        val cornerMap = layout.corners.associateBy { it.id }
        val wallMap = layout.walls.associateBy { it.id }

        for (opening in layout.openings) {
            if (opening.kind != OpeningKind.DOOR) continue
            val wall = wallMap[opening.wallId] ?: continue
            val startCorner = cornerMap[wall.startCornerId] ?: continue
            val endCorner = cornerMap[wall.endCornerId] ?: continue

            val doorBottom = opening.sillM.toDouble()
            val doorTop = doorBottom + opening.heightM.toDouble()
            if (!bandsOverlap(sweepBottom, sweepTop, doorBottom, doorTop)) continue

            val dx = endCorner.x.toDouble() - startCorner.x.toDouble()
            val dz = endCorner.z.toDouble() - startCorner.z.toDouble()
            val wallLen = hypot(dx, dz)
            if (wallLen <= EPS) continue
            val tx = dx / wallLen
            val tz = dz / wallLen
            // Inward normal for edge (a -> b) in stored (x, z) per §3.1.
            val nx = tz
            val nz = -tx

            val pStartX = startCorner.x.toDouble() + tx * opening.offsetM.toDouble()
            val pStartZ = startCorner.z.toDouble() + tz * opening.offsetM.toDouble()
            val width = opening.widthM.toDouble()
            val pEndX = pStartX + tx * width
            val pEndZ = pStartZ + tz * width

            val swing = opening.swing
            if (swing == null) {
                cautionReasons.add("Door '${opening.id}' has unknown swing; reserving worst-case hinges.")
                val hitStart = testDoorSector(motion, pStartX, pStartZ, tx, tz, nx, nz, width, 90.0, effectiveMargin)
                val hitEnd = testDoorSector(motion, pEndX, pEndZ, -tx, -tz, nx, nz, width, 90.0, effectiveMargin)
                if (hitStart != SweepOutcome.SAFE || hitEnd != SweepOutcome.SAFE) {
                    cautionReasons.add("Placement enters worst-case swing zone for door '${opening.id}'.")
                }
            } else {
                val (hx, hz, leafTx, leafTz) = when (swing.hingeSide) {
                    HingeSide.START -> Quad(pStartX, pStartZ, tx, tz)
                    HingeSide.END -> Quad(pEndX, pEndZ, -tx, -tz)
                }
                val (snx, snz) = when (swing.opensInto) {
                    OpensInto.ROOM -> Pair(nx, nz)
                    OpensInto.OUTSIDE -> Pair(-nx, -nz)
                }
                val hit = testDoorSector(
                    motion = motion,
                    hingeX = hx,
                    hingeZ = hz,
                    closedDirX = leafTx,
                    closedDirZ = leafTz,
                    openDirX = snx,
                    openDirZ = snz,
                    radius = width,
                    maxAngleDeg = swing.maxAngleDeg.toDouble().coerceIn(0.0, 180.0),
                    extraMargin = effectiveMargin,
                )
                if (hit != SweepOutcome.SAFE) {
                    cautionReasons.add("Placement enters swing arc for door '${opening.id}'.")
                }
            }
        }
    }

    /**
     * Conservatively covers a circular door-leaf swing sector using thin rotated rectangles
     * inflated by the arc chord sagitta R*(1 - cos(step/2)).
     */
    private fun testDoorSector(
        motion: SweepMotion,
        hingeX: Double,
        hingeZ: Double,
        closedDirX: Double,
        closedDirZ: Double,
        openDirX: Double,
        openDirZ: Double,
        radius: Double,
        maxAngleDeg: Double,
        extraMargin: Double,
    ): SweepOutcome {
        val maxRad = maxAngleDeg * PI / 180.0
        val maxStepRad = 5.0 * PI / 180.0
        val steps = max(1, ceil(maxRad / maxStepRad).toInt())
        val stepRad = maxRad / steps
        val sagitta = radius * (1.0 - cos(stepRad * 0.5))
        val inflation = extraMargin + sagitta

        var worst = SweepOutcome.SAFE
        for (i in 0 until steps) {
            val angle = (i + 0.5) * stepRad
            val c = cos(angle)
            val s = sin(angle)
            val dirX = closedDirX * c + openDirX * s
            val dirZ = closedDirZ * c + openDirZ * s
            val dirLen = hypot(dirX, dirZ)
            if (dirLen <= EPS) continue
            val ux = dirX / dirLen
            val uz = dirZ / dirLen
            val leafBox = Obb2D(
                cx = hingeX + ux * (radius * 0.5),
                cz = hingeZ + uz * (radius * 0.5),
                ux = ux,
                uz = uz,
                vx = -uz,
                vz = ux,
                hx = radius * 0.5,
                hz = DOOR_HALF_THICKNESS_M,
            )
            val outcome = testSweepAgainstObb(motion, leafBox, inflation)
            if (outcome == SweepOutcome.CONTACT) return SweepOutcome.CONTACT
            if (outcome == SweepOutcome.UNRESOLVED) worst = SweepOutcome.UNRESOLVED
        }
        return worst
    }

    /**
     * Walls for a piece that starts (partly) outside. It may pass the walls it stands in, and no others. One
     * that is clear of the room may also pass the walls it stands in when its centre comes in. A centre that
     * is in stays in.
     */
    private fun checkWallsComingIn(
        motion: SweepMotion,
        polygon: List<Corner>,
        blockReasons: MutableList<String>,
        cautionReasons: MutableList<String>,
    ) {
        val travel = hypot(motion.endX - motion.startX, motion.endZ - motion.startZ) +
            abs(motion.yawDeltaRad) * motion.maxCornerRadiusFromPivot
        val steps = max(1, ceil(travel / ENTRY_STEP_M).toInt())
        val centreIn = (0..steps).map { step ->
            val obb = motion.obbAt(step.toDouble() / steps)
            pointInPolygon(obb.cx, obb.cz, polygon)
        }
        val entry = centreIn.indexOf(true)
        if (entry >= 0 && centreIn.drop(entry).contains(false)) {
            blockReasons.add("Placement extends outside room floor polygon.")
        }

        val walls = polygon.indices.map { polygon[it] to polygon[(it + 1) % polygon.size] }
        fun box(a: Corner, b: Corner) = segmentToObb(a.x.toDouble(), a.z.toDouble(), b.x.toDouble(), b.z.toDouble())
        val startObb = motion.obbAt(0.0)
        val standsInWall = walls.any { (a, b) -> overlapDepth(startObb, box(a, b)) > TOUCH_TOLERANCE_M }
        val rest = when {
            standsInWall -> motion
            entry >= 0 -> motion.from(entry.toDouble() / steps)
            else -> return
        }
        val restStart = rest.obbAt(0.0)
        for ((a, b) in walls) {
            val wall = box(a, b)
            if (overlapDepth(restStart, wall) > TOUCH_TOLERANCE_M) continue
            when (testHardContact(rest, wall, 0.0, leavingOverlaps = true)) {
                SweepOutcome.CONTACT -> blockReasons.add("Crosses room wall edge (${a.id}-${b.id}).")
                SweepOutcome.UNRESOLVED ->
                    cautionReasons.add("Motion near wall edge (${a.id}-${b.id}) could not be resolved.")
                SweepOutcome.SAFE -> Unit
            }
        }
    }

    /**
     * Hard contact along [motion]. With [leavingOverlaps], a [target] the piece really stands in only allows a
     * motion that [isLeaving] it. Touching it, or only being inside its uncertainty [inflation], is not standing
     * in it: such a piece may slide along or away, but not get any closer.
     */
    private fun testHardContact(
        motion: SweepMotion,
        target: Obb2D,
        inflation: Double,
        leavingOverlaps: Boolean,
    ): SweepOutcome {
        val start = motion.obbAt(0.0)
        if (!leavingOverlaps || !sweptObbIntersects(start, 0.0, 0.0, target, inflation)) {
            return testSweepAgainstObb(motion, target, inflation)
        }
        val depth = overlapDepth(start, target)
        if (depth > TOUCH_TOLERANCE_M) {
            return if (isLeaving(motion, target)) SweepOutcome.SAFE else SweepOutcome.CONTACT
        }
        return testSweepAgainstObb(motion, target, -depth - ROUNDING_M)
    }

    /** Whether [motion] takes a piece that stands in [target] out of it, never deeper and never across it. */
    private fun isLeaving(motion: SweepMotion, target: Obb2D): Boolean =
        movesTowardNearSide(motion, target) && (motion.yawDeltaRad == 0.0 || neverTurnsDeeper(motion, target))

    /**
     * The shift of [motion] must not go against the side where the overlap is smallest, and the way out ahead
     * must not be longer than the way out behind. The first alone would let a piece cross a long obstacle
     * lengthwise. Differences under [TOUCH_TOLERANCE_M] count as equal, so a centred piece may leave either way.
     */
    private fun movesTowardNearSide(motion: SweepMotion, target: Obb2D): Boolean {
        val dx = motion.endX - motion.startX
        val dz = motion.endZ - motion.startZ
        val distance = hypot(dx, dz)
        if (distance <= EPS) return true

        val overlaps = overlapsPerAxis(motion.obbAt(0.0), target)
        val least = overlaps.minOf { it.depth }
        var reducesLeast = false
        var wayAhead = Double.POSITIVE_INFINITY
        var wayBehind = Double.POSITIVE_INFINITY
        for (overlap in overlaps) {
            val speed = (dx * overlap.nx + dz * overlap.nz) / distance
            val still = abs(speed) <= EPS
            val outward = if (speed < 0.0) -overlap.offset else overlap.offset
            if (overlap.depth <= least + TOUCH_TOLERANCE_M && (still || outward >= -TOUCH_TOLERANCE_M)) {
                reducesLeast = true
            }
            if (still) continue
            wayAhead = min(wayAhead, (overlap.reach - outward) / abs(speed))
            wayBehind = min(wayBehind, (overlap.reach + outward) / abs(speed))
        }
        return reducesLeast && wayAhead <= wayBehind + TOUCH_TOLERANCE_M
    }

    /** Checks poses at most [TURN_STEP_M] of travel apart: the overlap may shrink but never grow back. */
    private fun neverTurnsDeeper(motion: SweepMotion, target: Obb2D): Boolean {
        val travel = hypot(motion.endX - motion.startX, motion.endZ - motion.startZ) +
            abs(motion.yawDeltaRad) * motion.maxCornerRadiusFromPivot
        val steps = ceil(travel / TURN_STEP_M)
        // Absurd sizes could take forever to check; not knowing is not leaving.
        if (steps > MAX_TURN_STEPS) return false
        var least = overlapDepth(motion.obbAt(0.0), target)
        for (step in 1..steps.toInt()) {
            val depth = overlapDepth(motion.obbAt(step / steps), target)
            if (depth > max(least, 0.0) + ROUNDING_M) return false
            least = min(least, depth)
        }
        return true
    }

    /** How far [a] and [b] overlap along their best separating axis; negative is the gap between them. */
    private fun overlapDepth(a: Obb2D, b: Obb2D): Double = overlapsPerAxis(a, b).minOf { it.depth }

    private fun overlapsPerAxis(a: Obb2D, b: Obb2D): List<AxisOverlap> =
        listOf(a.ux to a.uz, a.vx to a.vz, b.ux to b.uz, b.vx to b.vz).map { (nx, nz) ->
            AxisOverlap(
                nx = nx,
                nz = nz,
                offset = (a.cx - b.cx) * nx + (a.cz - b.cz) * nz,
                reach = a.hx * abs(a.ux * nx + a.uz * nz) + a.hz * abs(a.vx * nx + a.vz * nz) +
                    b.hx * abs(b.ux * nx + b.uz * nz) + b.hz * abs(b.vx * nx + b.vz * nz),
            )
        }

    /** Two boxes seen along axis ([nx], [nz]): how far apart their centres are, and how far both reach. */
    private class AxisOverlap(val nx: Double, val nz: Double, val offset: Double, val reach: Double) {
        val depth: Double = reach - abs(offset)
    }

    /**
     * Exact continuous translating 2D SAT for pure translation, or recursive angular bisection
     * for combined translation + yaw.
     */
    internal fun testSweepAgainstObb(
        motion: SweepMotion,
        target: Obb2D,
        inflation: Double,
    ): SweepOutcome {
        if (abs(motion.yawDeltaRad) <= 1e-12) {
            val startObb = motion.obbAt(0.0)
            val vx = motion.endX - motion.startX
            val vz = motion.endZ - motion.startZ
            return if (sweptObbIntersects(startObb, vx, vz, target, inflation)) {
                SweepOutcome.CONTACT
            } else {
                SweepOutcome.SAFE
            }
        }
        return bisectSweep(motion, target, inflation, 0.0, 1.0, 0)
    }

    private fun bisectSweep(
        motion: SweepMotion,
        target: Obb2D,
        inflation: Double,
        t0: Double,
        t1: Double,
        depth: Int,
    ): SweepOutcome {
        val yaw0 = motion.yawAt(t0)
        val yaw1 = motion.yawAt(t1)
        val delta = abs(yaw1 - yaw0)

        // Over any subinterval with angular width delta <= PI, midpoint-yaw + 2*r*sin(delta/4) is conservative.
        if (delta <= PI) {
            val yawMid = 0.5 * (yaw0 + yaw1)
            val rotPad = 2.0 * motion.maxCornerRadiusFromPivot * sin(delta * 0.25)
            val p0 = motion.pivotAt(t0)
            val p1 = motion.pivotAt(t1)
            val midObb = motion.obbAt(p0.first, p0.second, yawMid)
            val vx = p1.first - p0.first
            val vz = p1.second - p0.second

            if (!sweptObbIntersects(midObb, vx, vz, target, inflation + rotPad)) {
                return SweepOutcome.SAFE
            }

            // Test exact endpoint poses for a definitive contact.
            if (sweptObbIntersects(motion.obbAt(t0), 0.0, 0.0, target, inflation) ||
                sweptObbIntersects(motion.obbAt(t1), 0.0, 0.0, target, inflation)
            ) {
                return SweepOutcome.CONTACT
            }

            if (depth >= MAX_BISECTION_DEPTH || rotPad <= MIN_ANGULAR_DISPLACEMENT_M) {
                return SweepOutcome.UNRESOLVED
            }
        } else if (depth >= MAX_BISECTION_DEPTH) {
            return SweepOutcome.UNRESOLVED
        }

        val tMid = 0.5 * (t0 + t1)
        val left = bisectSweep(motion, target, inflation, t0, tMid, depth + 1)
        if (left == SweepOutcome.CONTACT) return SweepOutcome.CONTACT
        val right = bisectSweep(motion, target, inflation, tMid, t1, depth + 1)
        if (right == SweepOutcome.CONTACT) return SweepOutcome.CONTACT
        return if (left == SweepOutcome.UNRESOLVED || right == SweepOutcome.UNRESOLVED) {
            SweepOutcome.UNRESOLVED
        } else {
            SweepOutcome.SAFE
        }
    }

    /**
     * Exact continuous translating 2D SAT using slab intersection over t in [0, 1].
     * Touch counts as contact (<= radius sum).
     */
    internal fun sweptObbIntersects(
        moving: Obb2D,
        vx: Double,
        vz: Double,
        staticBox: Obb2D,
        inflation: Double,
    ): Boolean {
        var tMin = 0.0
        var tMax = 1.0
        val dx = moving.cx - staticBox.cx
        val dz = moving.cz - staticBox.cz

        val axesX = doubleArrayOf(moving.ux, moving.vx, staticBox.ux, staticBox.vx)
        val axesZ = doubleArrayOf(moving.uz, moving.vz, staticBox.uz, staticBox.vz)

        for (i in 0..3) {
            val nx = axesX[i]
            val nz = axesZ[i]
            val rMoving = moving.hx * abs(moving.ux * nx + moving.uz * nz) +
                moving.hz * abs(moving.vx * nx + moving.vz * nz)
            val rStatic = staticBox.hx * abs(staticBox.ux * nx + staticBox.uz * nz) +
                staticBox.hz * abs(staticBox.vx * nx + staticBox.vz * nz)
            val h = rMoving + rStatic + inflation

            val d = dx * nx + dz * nz
            val s = vx * nx + vz * nz

            if (abs(s) <= 1e-12) {
                if (abs(d) > h) return false
            } else {
                var t0 = (-h - d) / s
                var t1 = (h - d) / s
                if (t0 > t1) {
                    val tmp = t0
                    t0 = t1
                    t1 = tmp
                }
                if (t0 > tMin) tMin = t0
                if (t1 < tMax) tMax = t1
                if (tMin > tMax) return false
            }
        }
        return true
    }

    private fun bandsOverlap(aMin: Double, aMax: Double, bMin: Double, bMax: Double): Boolean =
        aMax >= bMin - EPS && bMax >= aMin - EPS

    private fun obstacleToObb(obs: Obstacle): Obb2D {
        val rad = obs.yawDeg.toDouble() * PI / 180.0
        val c = cos(rad)
        val s = sin(rad)
        // Positive yaw sends +X toward -Z.
        return Obb2D(
            cx = obs.centerX.toDouble(),
            cz = obs.centerZ.toDouble(),
            ux = c,
            uz = -s,
            vx = s,
            vz = c,
            hx = obs.widthM.toDouble() * 0.5,
            hz = obs.depthM.toDouble() * 0.5,
        )
    }

    private fun placementToObb(p: Placement): Obb2D {
        val lcx = (p.bounds.minX.toDouble() + p.bounds.maxX.toDouble()) * 0.5
        val lcz = (p.bounds.minZ.toDouble() + p.bounds.maxZ.toDouble()) * 0.5
        val hx = (p.bounds.maxX.toDouble() - p.bounds.minX.toDouble()) * 0.5
        val hz = (p.bounds.maxZ.toDouble() - p.bounds.minZ.toDouble()) * 0.5
        val rad = p.yawDeg.toDouble() * PI / 180.0
        val c = cos(rad)
        val s = sin(rad)
        val ux = c
        val uz = -s
        val vx = s
        val vz = c
        return Obb2D(
            cx = p.x.toDouble() + lcx * ux + lcz * vx,
            cz = p.z.toDouble() + lcx * uz + lcz * vz,
            ux = ux,
            uz = uz,
            vx = vx,
            vz = vz,
            hx = hx,
            hz = hz,
        )
    }

    private fun segmentToObb(ax: Double, az: Double, bx: Double, bz: Double): Obb2D {
        val dx = bx - ax
        val dz = bz - az
        val len = hypot(dx, dz)
        val ux = if (len > EPS) dx / len else 1.0
        val uz = if (len > EPS) dz / len else 0.0
        return Obb2D(
            cx = 0.5 * (ax + bx),
            cz = 0.5 * (az + bz),
            ux = ux,
            uz = uz,
            vx = -uz,
            vz = ux,
            hx = len * 0.5,
            hz = 0.0,
        )
    }

    private fun allCornersInside(obb: Obb2D, polygon: List<Corner>): Boolean =
        obb.corners().all { (px, pz) -> pointInPolygon(px, pz, polygon) }

    /**
     * Standard even-odd ray-casting point-in-polygon check (handles concave polygons).
     * Points on the boundary are treated as inside to avoid false exterior hits on exact contacts.
     */
    private fun pointInPolygon(px: Double, pz: Double, polygon: List<Corner>): Boolean {
        var inside = false
        val n = polygon.size
        var j = n - 1
        for (i in 0 until n) {
            val xi = polygon[i].x.toDouble()
            val zi = polygon[i].z.toDouble()
            val xj = polygon[j].x.toDouble()
            val zj = polygon[j].z.toDouble()

            if (pointOnSegment(px, pz, xi, zi, xj, zj)) return true

            val crosses = (zi > pz) != (zj > pz)
            if (crosses) {
                val xIntersect = xi + (pz - zi) * (xj - xi) / (zj - zi)
                if (px < xIntersect) inside = !inside
            }
            j = i
        }
        return inside
    }

    private fun pointOnSegment(px: Double, pz: Double, ax: Double, az: Double, bx: Double, bz: Double): Boolean {
        val cross = abs((bx - ax) * (pz - az) - (bz - az) * (px - ax))
        if (cross > 1e-9) return false
        return px >= min(ax, bx) - 1e-9 && px <= max(ax, bx) + 1e-9 &&
            pz >= min(az, bz) - 1e-9 && pz <= max(az, bz) + 1e-9
    }

    private fun isFinitePlacement(p: Placement): Boolean =
        p.x.isFinite() && p.z.isFinite() && p.elevationM.isFinite() && p.yawDeg.isFinite() &&
            p.bounds.minX.isFinite() && p.bounds.minY.isFinite() && p.bounds.minZ.isFinite() &&
            p.bounds.maxX.isFinite() && p.bounds.maxY.isFinite() && p.bounds.maxZ.isFinite() &&
            p.bounds.maxX >= p.bounds.minX && p.bounds.maxY >= p.bounds.minY && p.bounds.maxZ >= p.bounds.minZ

    private fun formatM(value: Double): String = "%.3fm".format(value)

    internal enum class SweepOutcome {
        SAFE,
        CONTACT,
        UNRESOLVED,
    }

    internal data class Obb2D(
        val cx: Double,
        val cz: Double,
        val ux: Double,
        val uz: Double,
        val vx: Double,
        val vz: Double,
        val hx: Double,
        val hz: Double,
    ) {
        fun corners(): List<Pair<Double, Double>> = listOf(
            Pair(cx - ux * hx - vx * hz, cz - uz * hx - vz * hz),
            Pair(cx + ux * hx - vx * hz, cz + uz * hx - vz * hz),
            Pair(cx + ux * hx + vx * hz, cz + uz * hx + vz * hz),
            Pair(cx - ux * hx + vx * hz, cz - uz * hx + vz * hz),
        )
    }

    internal class SweepMotion(
        private val start: Placement,
        private val end: Placement,
    ) {
        val startX: Double = start.x.toDouble()
        val startZ: Double = start.z.toDouble()
        val endX: Double = end.x.toDouble()
        val endZ: Double = end.z.toDouble()
        private val yawStartRad: Double = start.yawDeg.toDouble() * PI / 180.0
        private val yawEndRad: Double = end.yawDeg.toDouble() * PI / 180.0
        val yawDeltaRad: Double = yawEndRad - yawStartRad

        private val lcx: Double = (start.bounds.minX.toDouble() + start.bounds.maxX.toDouble()) * 0.5
        private val lcz: Double = (start.bounds.minZ.toDouble() + start.bounds.maxZ.toDouble()) * 0.5
        private val hx: Double = (start.bounds.maxX.toDouble() - start.bounds.minX.toDouble()) * 0.5
        private val hz: Double = (start.bounds.maxZ.toDouble() - start.bounds.minZ.toDouble()) * 0.5

        val maxCornerRadiusFromPivot: Double = run {
            val xs = doubleArrayOf(start.bounds.minX.toDouble(), start.bounds.maxX.toDouble())
            val zs = doubleArrayOf(start.bounds.minZ.toDouble(), start.bounds.maxZ.toDouble())
            var maxR = 0.0
            for (x in xs) {
                for (z in zs) {
                    val r = hypot(x, z)
                    if (r > maxR) maxR = r
                }
            }
            maxR
        }

        fun pivotAt(t: Double): Pair<Double, Double> =
            Pair(startX + (endX - startX) * t, startZ + (endZ - startZ) * t)

        /** The part of this motion from [t] on. */
        fun from(t: Double): SweepMotion {
            val (x, z) = pivotAt(t)
            val yaw = start.yawDeg + (end.yawDeg - start.yawDeg) * t
            return SweepMotion(start.copy(x = x.toFloat(), z = z.toFloat(), yawDeg = yaw.toFloat()), end)
        }

        fun yawAt(t: Double): Double = yawStartRad + yawDeltaRad * t

        fun obbAt(t: Double): Obb2D {
            val (px, pz) = pivotAt(t)
            return obbAt(px, pz, yawAt(t))
        }

        fun obbAt(px: Double, pz: Double, yawRad: Double): Obb2D {
            val c = cos(yawRad)
            val s = sin(yawRad)
            // Positive yaw sends +X toward -Z.
            val ux = c
            val uz = -s
            val vx = s
            val vz = c
            return Obb2D(
                cx = px + lcx * ux + lcz * vx,
                cz = pz + lcx * uz + lcz * vz,
                ux = ux,
                uz = uz,
                vx = vx,
                vz = vz,
                hx = hx,
                hz = hz,
            )
        }
    }

    private data class Quad(val x: Double, val z: Double, val tx: Double, val tz: Double)

    companion object {
        const val DEFAULT_CLEARANCE_M: Double = 0.05
        const val MAX_VERIFICATION_ERROR_M: Double = 0.03
        const val MAX_VERIFICATION_ERROR_RATIO: Double = 0.02
        const val MAX_BISECTION_DEPTH: Int = 20
        const val MIN_ANGULAR_DISPLACEMENT_M: Double = 0.001
        const val DOOR_HALF_THICKNESS_M: Double = 0.02
        const val TOUCH_TOLERANCE_M: Double = 0.001
        const val ENTRY_STEP_M: Double = 0.02
        const val TURN_STEP_M: Double = 0.001
        const val MAX_TURN_STEPS: Double = 20_000.0
        const val OBSERVED_FLOOR_GRID_STEP_M: Double = 0.05
        const val MAX_OBSERVED_FLOOR_TIME_STEPS: Int = 200
        const val DELIVERY_PATH_UNCHECKED: String = "Delivery path unchecked."
        const val CLEAR_DISABLED_REASON: String = "CLEAR verdicts are disabled pending validation."
        const val UNKNOWN_PATCH_REASON: String = "Footprint crosses UNKNOWN area where a removed item stood."
        private const val EPS = 1e-9
        private const val ROUNDING_M = 1e-10
    }
}
