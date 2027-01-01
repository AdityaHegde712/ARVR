package com.arvr.app.room

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class SweptFitEvaluatorTest {
    private val evaluator = SweptFitEvaluator()

    @Test
    fun `returns CLEAR with delivery path unchecked notice when all checks pass`() {
        val room = verifiedEmptyRoom()
        val chair = boxPlacement("chair-1", x = 2.0f, z = -1.5f, halfX = 0.25f, halfZ = 0.25f, height = 0.8f)

        val result = evaluator.evaluate(room, chair)

        assertEquals(FitVerdict.CLEAR, result.verdict, "Unexpected reasons: ${result.reasons}")
        assertTrue(result.reasons.any { it.contains("Delivery path unchecked") })
    }

    @Test
    fun `returns BLOCKED on confirmed obstacle collision`() {
        val room = verifiedEmptyRoom().copy(
            obstacles = listOf(
                Obstacle(
                    id = "obs-confirmed",
                    label = "Bed",
                    centerX = 2.0f,
                    centerZ = -1.5f,
                    yawDeg = 0f,
                    widthM = 1.0f,
                    depthM = 1.0f,
                    bottomM = 0f,
                    topM = 0.6f,
                    evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f),
                ),
            ),
        )
        val stool = boxPlacement("stool-1", x = 2.2f, z = -1.5f, halfX = 0.2f, halfZ = 0.2f, height = 0.45f)

        val result = evaluator.evaluate(room, stool)
        assertEquals(FitVerdict.BLOCKED, result.verdict)
    }

    @Test
    fun `returns CAUTION on proposed obstacle overlap`() {
        val room = verifiedEmptyRoom().copy(
            obstacles = listOf(
                Obstacle(
                    id = "obs-proposed",
                    label = "Table",
                    centerX = 2.0f,
                    centerZ = -1.5f,
                    yawDeg = 0f,
                    widthM = 1.0f,
                    depthM = 1.0f,
                    bottomM = 0f,
                    topM = 0.75f,
                    evidence = Evidence(Source.PHOTO_OBSERVED, Review.PROPOSED, 0.05f),
                ),
            ),
        )
        val stool = boxPlacement("stool-1", x = 2.2f, z = -1.5f, halfX = 0.2f, halfZ = 0.2f, height = 0.45f)

        val result = evaluator.evaluate(room, stool)
        assertEquals(FitVerdict.CAUTION, result.verdict)
        assertTrue(result.reasons.any { it.contains("proposed", ignoreCase = true) })
    }

    @Test
    fun `returns CAUTION when scale verification is missing or exceeds bound`() {
        val chair = boxPlacement("chair-1", x = 2.0f, z = -1.5f, halfX = 0.25f, halfZ = 0.25f, height = 0.8f)

        val unverified = verifiedEmptyRoom().copy(scale = ScaleEvidence())
        val r1 = evaluator.evaluate(unverified, chair)
        assertEquals(FitVerdict.CAUTION, r1.verdict)
        assertTrue(r1.reasons.any { it.contains("scale", ignoreCase = true) })

        val badError = verifiedEmptyRoom().copy(
            scale = ScaleEvidence(
                calibration = ReferenceLength("W", 4f, Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f)),
                verification = ReferenceLength("L", 3f, Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f)),
                verificationErrorM = 0.05f, // exceeds min(0.03, 0.02*3) = 0.03
            ),
        )
        val r2 = evaluator.evaluate(badError, chair)
        assertEquals(FitVerdict.CAUTION, r2.verdict)
        assertTrue(r2.reasons.any { it.contains("error", ignoreCase = true) })
    }

    @Test
    fun `returns CAUTION when observedFloor is empty or does not cover footprint`() {
        val chair = boxPlacement("chair-1", x = 2.0f, z = -1.5f, halfX = 0.25f, halfZ = 0.25f, height = 0.8f)

        val emptyFloor = verifiedEmptyRoom().copy(observedFloor = emptyList())
        assertEquals(FitVerdict.CAUTION, evaluator.evaluate(emptyFloor, chair).verdict)

        val partialFloor = verifiedEmptyRoom().copy(
            observedFloor = listOf(
                Polygon(
                    listOf(
                        Corner("f0", 0f, 0f),
                        Corner("f1", 1.5f, 0f),
                        Corner("f2", 1.5f, -3f),
                        Corner("f3", 0f, -3f),
                    ),
                ),
            ),
        )
        val result = evaluator.evaluate(partialFloor, chair)
        assertEquals(FitVerdict.CAUTION, result.verdict)
        assertTrue(result.reasons.any { it.contains("observed floor", ignoreCase = true) })
    }

    @Test
    fun `returns CAUTION when door swing is missing and reserves both hinges`() {
        val room = verifiedEmptyRoom().copy(
            openings = listOf(
                Opening(
                    id = "door-1",
                    wallId = "w0",
                    kind = OpeningKind.DOOR,
                    offsetM = 1.0f,
                    widthM = 0.9f,
                    sillM = 0f,
                    heightM = 2.1f,
                    swing = null,
                    evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f),
                ),
            ),
        )
        val chairFar = boxPlacement("chair-far", x = 2.0f, z = -2.2f, halfX = 0.2f, halfZ = 0.2f, height = 0.8f)
        val rFar = evaluator.evaluate(room, chairFar)
        assertEquals(FitVerdict.CAUTION, rFar.verdict)
        assertTrue(rFar.reasons.any { it.contains("unknown swing", ignoreCase = true) })

        val chairInSwing = boxPlacement("chair-swing", x = 1.45f, z = -0.5f, halfX = 0.2f, halfZ = 0.2f, height = 0.8f)
        val rSwing = evaluator.evaluate(room, chairInSwing)
        assertEquals(FitVerdict.CAUTION, rSwing.verdict)
        assertTrue(rSwing.reasons.any { it.contains("worst-case swing", ignoreCase = true) })
    }

    @Test
    fun `overhanging wall shelf does not block low stool beneath it`() {
        val room = verifiedEmptyRoom().copy(
            obstacles = listOf(
                Obstacle(
                    id = "shelf-1",
                    label = "Wall Shelf",
                    centerX = 2.0f,
                    centerZ = -1.5f,
                    yawDeg = 0f,
                    widthM = 1.2f,
                    depthM = 0.4f,
                    bottomM = 1.2f,
                    topM = 1.5f,
                    evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f),
                ),
            ),
        )
        val stool = boxPlacement("stool-1", x = 2.0f, z = -1.5f, halfX = 0.2f, halfZ = 0.2f, height = 0.45f)
        val tallCabinet = boxPlacement("cab-1", x = 2.0f, z = -1.5f, halfX = 0.25f, halfZ = 0.25f, height = 1.8f)

        assertEquals(FitVerdict.CLEAR, evaluator.evaluate(room, stool).verdict)
        assertEquals(FitVerdict.BLOCKED, evaluator.evaluate(room, tallCabinet).verdict)
    }

    @Test
    fun `prevents tunneling across sub-millimetre thin wall in concave L-room`() {
        // Concave L-room: 4x4 square minus top-right [2..4] x [-4..-2] notch.
        // Outer CCW in (x, -z) => negative shoelace area in (x, z).
        val lCorners = listOf(
            Corner("c0", 0f, 0f),
            Corner("c1", 4f, 0f),
            Corner("c2", 4f, -2f),
            Corner("c3", 2f, -2f),
            Corner("c4", 2f, -4f),
            Corner("c5", 0f, -4f),
        )
        val lRoom = RoomLayout(
            schemaVersion = 1,
            id = "l-room",
            name = "L Room",
            revision = 1,
            corners = lCorners,
            walls = lCorners.indices.map { i ->
                Wall("w$i", lCorners[i].id, lCorners[(i + 1) % lCorners.size].id, Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f))
            },
            ceilingHeight = Measured(2.6f, Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f)),
            openings = emptyList(),
            obstacles = emptyList(),
            placements = emptyList(),
            observedFloor = listOf(Polygon(lCorners)),
            scale = verifiedScale(),
        )
        assertTrue(RoomValidator.validate(lRoom).isValid)

        // Start inside bottom-right arm, end inside top-left arm: straight drag cuts across the reentrant notch!
        val start = boxPlacement("p", x = 3.0f, z = -1.0f, halfX = 0.15f, halfZ = 0.15f, height = 0.5f)
        val end = boxPlacement("p", x = 1.0f, z = -3.0f, halfX = 0.15f, halfZ = 0.15f, height = 0.5f)

        val result = evaluator.evaluateSweep(lRoom, start, end)
        assertEquals(FitVerdict.BLOCKED, result.verdict)
    }

    @Test
    fun `offset pivot rotation sends +X toward -Z at +90 deg yaw`() {
        val room = verifiedEmptyRoom().copy(
            obstacles = listOf(
                Obstacle(
                    id = "target",
                    label = "Pillar",
                    centerX = 2.0f,
                    centerZ = -2.0f, // pivot (2, -1) + local (1, 0) rotated +90 deg -> (2, -2)
                    yawDeg = 0f,
                    widthM = 0.2f,
                    depthM = 0.2f,
                    bottomM = 0f,
                    topM = 1.0f,
                    evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f),
                ),
            ),
        )
        val offsetBox = Placement(
            id = "arm",
            modelId = "arm",
            x = 2.0f,
            z = -1.0f,
            elevationM = 0f,
            yawDeg = 90.0f,
            bounds = ModelBounds(minX = 0.8f, minY = 0f, minZ = -0.1f, maxX = 1.2f, maxY = 0.5f, maxZ = 0.1f),
            assetSha256 = "test",
        )
        val atZero = offsetBox.copy(yawDeg = 0f)

        assertEquals(FitVerdict.CLEAR, evaluator.evaluate(room, atZero).verdict)
        assertEquals(FitVerdict.BLOCKED, evaluator.evaluate(room, offsetBox).verdict)
    }

    @Test
    fun `returns CAUTION when clearance is below margin`() {
        val room = verifiedEmptyRoom()
        // Wall w0 is at z = 0; placement maxZ = -0.02 leaves only 0.02m clearance (< 0.05m + 0.01m scale err).
        val closeChair = boxPlacement("chair", x = 2.0f, z = -0.27f, halfX = 0.25f, halfZ = 0.25f, height = 0.8f)

        val result = evaluator.evaluate(room, closeChair)
        assertEquals(FitVerdict.CAUTION, result.verdict)
        assertTrue(result.reasons.any { it.contains("clearance", ignoreCase = true) })
    }

    @Test
    fun `2000 seeded random swept motions never certify CLEAR against 200-step oracle hit`() {
        val rng = Random(42L)
        val eval = SweptFitEvaluator(baseClearanceM = 0.05)
        var clearCount = 0
        var blockedCount = 0
        var cautionCount = 0

        val bounds = ModelBounds(-0.4f, 0f, -0.25f, 0.7f, 0.8f, 0.35f) // asymmetric pivot!
        for (trial in 0 until 2000) {
            val obs = Obstacle(
                id = "obs-$trial",
                label = "Box",
                centerX = rng.nextDouble(0.8, 3.2).toFloat(),
                centerZ = rng.nextDouble(-2.2, -0.8).toFloat(),
                yawDeg = rng.nextDouble(-180.0, 180.0).toFloat(),
                widthM = rng.nextDouble(0.2, 0.9).toFloat(),
                depthM = rng.nextDouble(0.2, 0.9).toFloat(),
                bottomM = 0f,
                topM = 1.0f,
                evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.0f),
            )
            val room = verifiedEmptyRoom(width = 6f, depth = 5f, verificationErrorM = 0f).copy(
                obstacles = listOf(obs),
            )

            val start = Placement(
                id = "p",
                modelId = "m",
                x = rng.nextDouble(0.9, 5.1).toFloat(),
                z = rng.nextDouble(-4.1, -0.9).toFloat(),
                elevationM = 0f,
                yawDeg = rng.nextDouble(-180.0, 180.0).toFloat(),
                bounds = bounds,
                assetSha256 = "fuzz",
            )
            val end = start.copy(
                x = rng.nextDouble(0.9, 5.1).toFloat(),
                z = rng.nextDouble(-4.1, -0.9).toFloat(),
                yawDeg = (start.yawDeg + rng.nextDouble(-220.0, 220.0)).toFloat(),
            )

            val verdict = eval.evaluateSweep(room, start, end).verdict
            when (verdict) {
                FitVerdict.CLEAR -> clearCount += 1
                FitVerdict.BLOCKED -> blockedCount += 1
                FitVerdict.CAUTION -> cautionCount += 1
            }

            if (verdict == FitVerdict.CLEAR) {
                val motion = SweptFitEvaluator.SweepMotion(start, end)
                val obsRad = obs.yawDeg.toDouble() * Math.PI / 180.0
                val oc = kotlin.math.cos(obsRad)
                val os = kotlin.math.sin(obsRad)
                val obsBox = SweptFitEvaluator.Obb2D(
                    cx = obs.centerX.toDouble(),
                    cz = obs.centerZ.toDouble(),
                    ux = oc,
                    uz = -os,
                    vx = os,
                    vz = oc,
                    hx = obs.widthM.toDouble() * 0.5,
                    hz = obs.depthM.toDouble() * 0.5,
                )
                for (step in 0..200) {
                    val t = step / 200.0
                    val pose = motion.obbAt(t)
                    val hit = eval.sweptObbIntersects(pose, 0.0, 0.0, obsBox, 0.0)
                    assertTrue(!hit, "Trial $trial certified CLEAR but 200-step oracle hit at t=$t")
                }
            }
        }

        assertTrue(clearCount > 0, "Expected some CLEAR trials in fuzz run, got 0")
        println("Swept fuzz: trials=2000 CLEAR=$clearCount CAUTION=$cautionCount BLOCKED=$blockedCount")
    }

    @Test
    fun `wide sofa spanning a 0_25m interior hole in observedFloor returns CAUTION`() {
        // Outer room 4x3, observedFloor is a frame around a 0.25m x 0.25m interior hole at [1.875..2.125] x [-1.625..-1.375].
        val tileLeft = Polygon(listOf(Corner("l0", 0f, 0f), Corner("l1", 1.875f, 0f), Corner("l2", 1.875f, -3f), Corner("l3", 0f, -3f)))
        val tileRight = Polygon(listOf(Corner("r0", 2.125f, 0f), Corner("r1", 4f, 0f), Corner("r2", 4f, -3f), Corner("r3", 2.125f, -3f)))
        val tileTop = Polygon(listOf(Corner("t0", 1.875f, 0f), Corner("t1", 2.125f, 0f), Corner("t2", 2.125f, -1.375f), Corner("t3", 1.875f, -1.375f)))
        val tileBottom = Polygon(listOf(Corner("b0", 1.875f, -1.625f), Corner("b1", 2.125f, -1.625f), Corner("b2", 2.125f, -3f), Corner("b3", 1.875f, -3f)))

        val roomWithHole = verifiedEmptyRoom().copy(
            observedFloor = listOf(tileLeft, tileRight, tileTop, tileBottom),
        )
        val wideSofa = boxPlacement("sofa", x = 2.0f, z = -1.5f, halfX = 1.1f, halfZ = 0.5f, height = 0.85f)

        val result = evaluator.evaluate(roomWithHole, wideSofa)
        assertEquals(FitVerdict.CAUTION, result.verdict)
        assertTrue(result.reasons.any { it.contains("hole", ignoreCase = true) })
    }

    @Test
    fun `multi-tile observedFloor union with zero holes returns CLEAR`() {
        val leftHalf = Polygon(listOf(Corner("l0", 0f, 0f), Corner("l1", 2f, 0f), Corner("l2", 2f, -3f), Corner("l3", 0f, -3f)))
        val rightHalf = Polygon(listOf(Corner("r0", 2f, 0f), Corner("r1", 4f, 0f), Corner("r2", 4f, -3f), Corner("r3", 2f, -3f)))
        val tiledRoom = verifiedEmptyRoom().copy(observedFloor = listOf(leftHalf, rightHalf))
        val wideSofa = boxPlacement("sofa", x = 2.0f, z = -1.5f, halfX = 1.1f, halfZ = 0.5f, height = 0.85f)

        val result = evaluator.evaluate(tiledRoom, wideSofa)
        assertEquals(FitVerdict.CLEAR, result.verdict, "Expected CLEAR for seamless tiled floor, got: ${result.reasons}")
    }

    @Test
    fun `clearEnabled false downgrades otherwise CLEAR placement to CAUTION`() {
        val lockedEvaluator = SweptFitEvaluator(clearEnabled = false)
        val room = verifiedEmptyRoom()
        val chair = boxPlacement("chair-1", x = 2.0f, z = -1.5f, halfX = 0.25f, halfZ = 0.25f, height = 0.8f)

        val result = lockedEvaluator.evaluate(room, chair)
        assertEquals(FitVerdict.CAUTION, result.verdict)
        assertTrue(result.reasons.any { it.contains("CLEAR verdicts are disabled pending validation") })
    }

    @Test
    fun `obstacle with null uncertaintyM returns CAUTION when clear and BLOCKED when colliding`() {
        val room = verifiedEmptyRoom().copy(
            obstacles = listOf(
                Obstacle(
                    id = "obs-null-unc",
                    label = "Shelf",
                    centerX = 3.2f,
                    centerZ = -1.5f,
                    yawDeg = 0f,
                    widthM = 0.4f,
                    depthM = 0.4f,
                    bottomM = 0f,
                    topM = 1.0f,
                    evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, uncertaintyM = null),
                ),
            ),
        )
        val farChair = boxPlacement("chair-far", x = 1.0f, z = -1.5f, halfX = 0.2f, halfZ = 0.2f, height = 0.8f)
        val farResult = evaluator.evaluate(room, farChair)
        assertEquals(FitVerdict.CAUTION, farResult.verdict)
        assertTrue(farResult.reasons.any { it.contains("unknown metric uncertainty", ignoreCase = true) })

        val hittingChair = boxPlacement("chair-hit", x = 3.2f, z = -1.5f, halfX = 0.2f, halfZ = 0.2f, height = 0.8f)
        val hitResult = evaluator.evaluate(room, hittingChair)
        assertEquals(FitVerdict.BLOCKED, hitResult.verdict)
    }

    @Test
    fun `wall with null uncertaintyM or PROPOSED review returns CAUTION`() {
        val chair = boxPlacement("chair-1", x = 2.0f, z = -1.5f, halfX = 0.25f, halfZ = 0.25f, height = 0.8f)

        val base = verifiedEmptyRoom()
        val nullUncWallRoom = base.copy(
            walls = base.walls.mapIndexed { idx, w ->
                if (idx == 0) w.copy(evidence = w.evidence.copy(uncertaintyM = null)) else w
            },
        )
        val nullUncResult = evaluator.evaluate(nullUncWallRoom, chair)
        assertEquals(FitVerdict.CAUTION, nullUncResult.verdict)
        assertTrue(nullUncResult.reasons.any { it.contains("unknown metric uncertainty", ignoreCase = true) })

        val proposedWallRoom = base.copy(
            walls = base.walls.mapIndexed { idx, w ->
                if (idx == 0) w.copy(evidence = w.evidence.copy(review = Review.PROPOSED)) else w
            },
        )
        val proposedResult = evaluator.evaluate(proposedWallRoom, chair)
        assertEquals(FitVerdict.CAUTION, proposedResult.verdict)
        assertTrue(proposedResult.reasons.any { it.contains("not confirmed", ignoreCase = true) })
    }

    @Test
    fun `confirmed PLANNED_REMOVAL obstacle yields CAUTION requires removing`() {
        val room = verifiedEmptyRoom().copy(
            obstacles = listOf(
                Obstacle(
                    id = "obs-planned",
                    label = "Old Bed",
                    centerX = 2.0f,
                    centerZ = -1.5f,
                    yawDeg = 0f,
                    widthM = 1.0f,
                    depthM = 1.0f,
                    bottomM = 0f,
                    topM = 0.6f,
                    evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f),
                    disposition = ObstacleDisposition.PLANNED_REMOVAL,
                ),
            ),
        )
        val stool = boxPlacement("stool-1", x = 2.0f, z = -1.5f, halfX = 0.2f, halfZ = 0.2f, height = 0.45f)

        val result = evaluator.evaluate(room, stool)
        assertEquals(FitVerdict.CAUTION, result.verdict)
        assertTrue(result.reasons.any { it.contains("Requires removing", ignoreCase = true) })
    }

    @Test
    fun `unknownPatch overlap yields CAUTION and never CLEAR`() {
        val patch = Polygon(
            listOf(
                Corner("u0", 1.5f, -1.0f),
                Corner("u1", 2.5f, -1.0f),
                Corner("u2", 2.5f, -2.0f),
                Corner("u3", 1.5f, -2.0f),
            ),
        )
        val room = verifiedEmptyRoom().copy(unknownPatches = listOf(patch))
        val chair = boxPlacement("chair-u", x = 2.0f, z = -1.5f, halfX = 0.2f, halfZ = 0.2f, height = 0.8f)

        val result = evaluator.evaluate(room, chair)
        assertEquals(FitVerdict.CAUTION, result.verdict)
        assertTrue(result.reasons.any { it.contains("UNKNOWN", ignoreCase = true) })
    }

    private fun verifiedEmptyRoom(
        width: Float = 4f,
        depth: Float = 3f,
        verificationErrorM: Float = 0.01f,
    ): RoomLayout {
        val corners = listOf(
            Corner("c0", 0f, 0f),
            Corner("c1", width, 0f),
            Corner("c2", width, -depth),
            Corner("c3", 0f, -depth),
        )
        return RoomLayout(
            schemaVersion = 1,
            id = "test-room",
            name = "Test Room",
            revision = 1,
            corners = corners,
            walls = listOf(
                Wall("w0", "c0", "c1", Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f)),
                Wall("w1", "c1", "c2", Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f)),
                Wall("w2", "c2", "c3", Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f)),
                Wall("w3", "c3", "c0", Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f)),
            ),
            ceilingHeight = Measured(2.6f, Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f)),
            openings = emptyList(),
            obstacles = emptyList(),
            placements = emptyList(),
            observedFloor = listOf(Polygon(corners)),
            scale = verifiedScale(verificationErrorM),
        )
    }

    private fun verifiedScale(verificationErrorM: Float = 0.01f) = ScaleEvidence(
        calibration = ReferenceLength("Width", 4f, Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f)),
        verification = ReferenceLength("Depth", 3f, Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f)),
        verificationErrorM = verificationErrorM,
    )

    private fun boxPlacement(
        id: String,
        x: Float,
        z: Float,
        halfX: Float,
        halfZ: Float,
        height: Float,
        yawDeg: Float = 0f,
    ) = Placement(
        id = id,
        modelId = "box",
        x = x,
        z = z,
        elevationM = 0f,
        yawDeg = yawDeg,
        bounds = ModelBounds(-halfX, 0f, -halfZ, halfX, height, halfZ),
        assetSha256 = "test",
    )
}
