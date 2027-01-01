package com.arvr.app.room

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class RoomSchemaTest {
    @Test
    fun `round trips RoomLayout losslessly with kotlinx serialization`() {
        val original = RoomFixtures.validRectangularRoom()
        val encoded = RoomStorage.defaultJson.encodeToString(RoomLayout.serializer(), original)
        val decoded = RoomStorage.defaultJson.decodeFromString(RoomLayout.serializer(), encoded)

        assertEquals(original, decoded)
    }

    @Test
    fun `decodes golden v1 json fixture accurately and passes validation`() {
        val goldenFile = File("src/test/java/com/arvr/app/room/golden_room_v1.json")
        assertTrue(goldenFile.exists(), "Golden fixture missing at ${goldenFile.absolutePath}")

        val decoded = RoomStorage.defaultJson.decodeFromString(
            RoomLayout.serializer(),
            goldenFile.readText(Charsets.UTF_8),
        )

        assertEquals(RoomFixtures.validRectangularRoom(), decoded)
        assertTrue(RoomValidator.validate(decoded).isValid)
    }

    @Test
    fun `round trips RoomProposal with optional fields`() {
        val proposal = RoomProposal(
            baseRevision = 3L,
            reconstruction = ReconstructionRef(
                jobId = "job-456",
                codeCommit = "def5678",
                modelId = "map-anything-apache",
                weightRevision = "v1.0",
                weightSha256 = "fedcba9876543210",
            ),
            rejectedPhotoIndices = listOf(2),
        )
        val encoded = RoomStorage.defaultJson.encodeToString(RoomProposal.serializer(), proposal)
        val decoded = RoomStorage.defaultJson.decodeFromString(RoomProposal.serializer(), encoded)

        assertEquals(proposal, decoded)
    }

    @Test
    fun `round trips Obstacle appearance disposition and RoomLayout unknownPatches`() {
        val base = RoomFixtures.validRectangularRoom()
        val updated = base.copy(
            obstacles = listOf(
                base.obstacles.first().copy(
                    category = ObstacleCategory.BED,
                    colorHex = "#A47E56",
                    disposition = ObstacleDisposition.PLANNED_REMOVAL,
                ),
            ),
            unknownPatches = listOf(
                Polygon(
                    listOf(
                        Corner("u0", 1f, -1f),
                        Corner("u1", 2f, -1f),
                        Corner("u2", 2f, -2f),
                        Corner("u3", 1f, -2f),
                    ),
                ),
            ),
        )
        val encoded = RoomStorage.defaultJson.encodeToString(RoomLayout.serializer(), updated)
        val decoded = RoomStorage.defaultJson.decodeFromString(RoomLayout.serializer(), encoded)
        assertEquals(updated, decoded)
    }

    @Test
    fun `round trips RoomProposal with shellBounds and keeps legacy JSON without it valid`() {
        val proposal = RoomProposal(
            baseRevision = 1L,
            reconstruction = ReconstructionRef(
                jobId = "job-cuboid",
                codeCommit = "abc123",
                modelId = "map-anything-apache",
                weightRevision = "v1.0",
                weightSha256 = "0123456789abcdef",
            ),
            shellBounds = ShellBounds(widthM = 3.4f, lengthM = 2.8f, heightM = 2.5f, yawDeg = 12.5f),
        )
        val encoded = RoomStorage.defaultJson.encodeToString(RoomProposal.serializer(), proposal)
        val decoded = RoomStorage.defaultJson.decodeFromString(RoomProposal.serializer(), encoded)
        assertEquals(proposal, decoded)

        val legacyProposalJson = """
            {
              "baseRevision": 1,
              "reconstruction": {
                "jobId": "job-legacy",
                "codeCommit": "abc123",
                "modelId": "map-anything-apache",
                "weightRevision": "v1.0",
                "weightSha256": "0123456789abcdef"
              }
            }
        """.trimIndent()
        val legacyDecoded = RoomStorage.defaultJson.decodeFromString(RoomProposal.serializer(), legacyProposalJson)
        assertEquals(null, legacyDecoded.shellBounds)
    }
}
