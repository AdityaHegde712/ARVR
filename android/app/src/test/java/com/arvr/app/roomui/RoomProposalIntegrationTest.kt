package com.arvr.app.roomui

import com.arvr.app.model.FurnitureModel
import com.arvr.app.room.Evidence
import com.arvr.app.room.FitVerdict
import com.arvr.app.room.ModelBounds
import com.arvr.app.room.Review
import com.arvr.app.room.RoomProposal
import com.arvr.app.room.RoomValidator
import com.arvr.app.room.Source
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

class RoomProposalIntegrationTest {
    private val glamSofaModel = FurnitureModel(
        id = "glam_velvet_sofa",
        name = "Glam Velvet Sofa",
        assetPath = "models/glam_velvet_sofa.glb",
        category = "furniture",
        defaultScale = 1.0f,
        defaultYawDegrees = 0f,
    )
    private val glamSofaBounds = ModelBounds(
        minX = -1.1139731f,
        minY = 4.544779E-5f,
        minZ = -0.62770027f,
        maxX = 1.0744699f,
        maxY = 0.7875869f,
        maxZ = 0.3951283f,
    )

    @Test
    fun `decodes and merges real m4_room_1_5 proposal strictly and never returns CLEAR for 2_19m sofa`() {
        verifyRealProposal(File("../../benchmark_out/room_eval/m4_room_1_5/proposal.json"), "m4_room_1_5")
    }

    @Test
    fun `decodes and merges real m4_room_2_5 proposal strictly if present`() {
        verifyRealProposal(File("../../benchmark_out/room_eval/m4_room_2_5/proposal.json"), "m4_room_2_5")
    }

    @Test
    fun `self-contained 3-wall open-side proposal JSON decodes strictly and caps 2_19m sofa below CLEAR`() {
        val raw = """
            {
              "baseRevision": 0,
              "reconstruction": {
                "jobId": "inline-open-side",
                "codeCommit": "deadbeef",
                "modelId": "facebook/map-anything-apache",
                "weightRevision": "v1",
                "weightSha256": "0123456789abcdef",
                "containerDigest": null
              },
              "proposedCorners": [
                { "id": "c0", "x": 0.0, "z": 0.0 },
                { "id": "c1", "x": 4.0, "z": 0.0 },
                { "id": "c2", "x": 4.0, "z": -3.0 },
                { "id": "c3", "x": 0.0, "z": -3.0 }
              ],
              "proposedWalls": [
                {
                  "id": "w0",
                  "startCornerId": "c0",
                  "endCornerId": "c1",
                  "evidence": { "source": "PHOTO_OBSERVED", "review": "PROPOSED", "uncertaintyM": 0.1 }
                },
                {
                  "id": "w1",
                  "startCornerId": "c1",
                  "endCornerId": "c2",
                  "evidence": { "source": "PHOTO_OBSERVED", "review": "PROPOSED", "uncertaintyM": 0.1 }
                },
                {
                  "id": "w2",
                  "startCornerId": "c2",
                  "endCornerId": "c3",
                  "evidence": { "source": "PHOTO_OBSERVED", "review": "PROPOSED", "uncertaintyM": 0.1 }
                }
              ],
              "ceilingHeight": {
                "valueM": 2.6,
                "evidence": { "source": "MODEL_INFERRED", "review": "PROPOSED", "uncertaintyM": 0.15 }
              },
              "proposedOpenings": [],
              "proposedObstacles": [
                {
                  "id": "obs-bed",
                  "label": "Bed",
                  "centerX": 2.8,
                  "centerZ": -1.8,
                  "yawDeg": 0.0,
                  "widthM": 1.6,
                  "depthM": 2.0,
                  "bottomM": 0.0,
                  "topM": 0.6,
                  "evidence": { "source": "PHOTO_OBSERVED", "review": "PROPOSED", "uncertaintyM": 0.12 }
                },
                {
                  "id": "obs-desk",
                  "label": "Desk",
                  "centerX": 0.8,
                  "centerZ": -0.6,
                  "yawDeg": 0.0,
                  "widthM": 1.2,
                  "depthM": 0.6,
                  "bottomM": 0.0,
                  "topM": 0.75,
                  "evidence": { "source": "PHOTO_OBSERVED", "review": "PROPOSED", "uncertaintyM": 0.12 }
                }
              ],
              "proposedObservedFloor": [],
              "rejectedPhotoIndices": []
            }
        """.trimIndent()

        val proposal = RoomReconClient.strictJson.decodeFromString(RoomProposal.serializer(), raw)
        val base = RoomEditorState.createDefaultRectRoom()
        val unconfirmedBase = base.copy(
            walls = base.walls.map { it.copy(evidence = Evidence(Source.PHOTO_OBSERVED, Review.PROPOSED, 0.1f)) },
        )
        val state = RoomEditorState(initialLayout = unconfirmedBase)
        state.mergeProposal(proposal)

        assertEquals(3, state.layout.walls.size)
        assertEquals(2, state.layout.obstacles.size)
        assertTrue(state.layout.walls.all { it.evidence.review == Review.PROPOSED && it.evidence.source == Source.PHOTO_OBSERVED })
        assertTrue(state.layout.obstacles.all { it.evidence.review == Review.PROPOSED && it.evidence.source == Source.PHOTO_OBSERVED })

        val placement = state.placeModel(glamSofaModel, glamSofaBounds, "sha-sofa")
        val fit = state.fitResults[placement.id]!!
        assertNotEquals(FitVerdict.CLEAR, fit.verdict)
    }

    private fun verifyRealProposal(file: File, label: String) {
        assumeTrue(file.exists(), "Skipping $label: ${file.absolutePath} not present in this checkout")

        val proposal = RoomReconClient.strictJson.decodeFromString(
            RoomProposal.serializer(),
            file.readText(Charsets.UTF_8),
        )
        val base = RoomEditorState.createDefaultRectRoom()
        val unconfirmedBase = base.copy(
            walls = base.walls.map { it.copy(evidence = Evidence(Source.PHOTO_OBSERVED, Review.PROPOSED, 0.1f)) },
            openings = emptyList(),
            scale = base.scale.copy(verification = null, verificationErrorM = null),
        )
        val state = RoomEditorState(initialLayout = unconfirmedBase)
        state.mergeProposal(proposal)

        val validation = RoomValidator.validate(state.layout)
        val placement = state.placeModel(glamSofaModel, glamSofaBounds, "sha-sofa")
        val fit = state.fitResults[placement.id]!!

        println(
            "INTEGRATION $label: walls=${state.layout.walls.size} obstacles=${state.layout.obstacles.size} " +
                "observedFloor=${state.layout.observedFloor.size} valid=${validation.isValid} " +
                "validationErrors=${validation.errors} verdict=${fit.verdict} reasons=${fit.reasons}",
        )

        assertTrue(
            state.layout.walls.all { it.evidence.review == Review.PROPOSED && it.evidence.source == Source.PHOTO_OBSERVED },
            "Expected all imported walls in $label to be PROPOSED + PHOTO_OBSERVED",
        )
        assertTrue(
            state.layout.obstacles.all { it.evidence.review == Review.PROPOSED && it.evidence.source == Source.PHOTO_OBSERVED },
            "Expected all imported obstacles in $label to be PROPOSED + PHOTO_OBSERVED",
        )
        assertNotEquals(
            FitVerdict.CLEAR,
            fit.verdict,
            "Real reconstructed room $label must NEVER certify CLEAR for 2.19m sofa without verification!",
        )
    }
}
