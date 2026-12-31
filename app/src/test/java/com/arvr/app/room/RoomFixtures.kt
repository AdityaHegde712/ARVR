package com.arvr.app.room

internal object RoomFixtures {
    fun validRectangularRoom(
        id: String = "room-living-01",
        revision: Long = 3L,
    ): RoomLayout = RoomLayout(
        schemaVersion = CURRENT_ROOM_SCHEMA_VERSION,
        id = id,
        name = "Living Room",
        revision = revision,
        corners = listOf(
            Corner("c0", 0f, 0f),
            Corner("c1", 4f, 0f),
            Corner("c2", 4f, -3f),
            Corner("c3", 0f, -3f),
        ),
        walls = listOf(
            Wall("w0", "c0", "c1", Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f)),
            Wall("w1", "c1", "c2", Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f)),
            Wall("w2", "c2", "c3", Evidence(Source.PHOTO_OBSERVED, Review.PROPOSED, 0.05f)),
            Wall("w3", "c3", "c0", Evidence(Source.MODEL_INFERRED, Review.PROPOSED, null)),
        ),
        ceilingHeight = Measured(
            valueM = 2.6f,
            evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.02f),
        ),
        openings = listOf(
            Opening(
                id = "door-1",
                wallId = "w0",
                kind = OpeningKind.DOOR,
                offsetM = 1.0f,
                widthM = 0.9f,
                sillM = 0.0f,
                heightM = 2.1f,
                swing = Swing(HingeSide.START, OpensInto.ROOM, 90f),
                evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f),
            ),
        ),
        obstacles = listOf(
            Obstacle(
                id = "obs-bed-1",
                label = "Bed",
                centerX = 3.0f,
                centerZ = -2.0f,
                yawDeg = 0.0f,
                widthM = 1.6f,
                depthM = 2.0f,
                bottomM = 0.0f,
                topM = 0.6f,
                evidence = Evidence(Source.PHOTO_OBSERVED, Review.PROPOSED, 0.1f),
            ),
        ),
        placements = listOf(samplePlacement()),
        observedFloor = listOf(
            Polygon(
                listOf(
                    Corner("of0", 0f, 0f),
                    Corner("of1", 2f, 0f),
                    Corner("of2", 2f, -2f),
                    Corner("of3", 0f, -2f),
                ),
            ),
        ),
        scale = ScaleEvidence(
            calibration = ReferenceLength(
                label = "North wall",
                lengthM = 4.0f,
                evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f),
            ),
            verification = ReferenceLength(
                label = "East wall",
                lengthM = 3.0f,
                evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f),
            ),
            verificationErrorM = 0.015f,
        ),
        reconstruction = ReconstructionRef(
            jobId = "job-123",
            codeCommit = "abc1234",
            modelId = "map-anything-apache",
            weightRevision = "v1.0",
            weightSha256 = "0123456789abcdef",
            containerDigest = null,
        ),
    )

    fun samplePlacement(id: String = "place-sofa-1"): Placement = Placement(
        id = id,
        modelId = "glam_velvet_sofa",
        x = 1.5f,
        z = -1.5f,
        elevationM = 0.0f,
        yawDeg = 90.0f,
        bounds = ModelBounds(
            minX = -1.114f,
            minY = 0.0f,
            minZ = -0.628f,
            maxX = 1.074f,
            maxY = 0.85f,
            maxZ = 0.395f,
        ),
        assetSha256 = "deadbeef",
    )
}
