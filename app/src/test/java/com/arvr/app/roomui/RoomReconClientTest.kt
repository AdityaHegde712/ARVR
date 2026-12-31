package com.arvr.app.roomui

import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RoomReconClientTest {
    @Test
    fun `submitReconstruction sends multipart POST with idempotency key and returns jobId`() {
        var capturedRequest: ReconHttpRequest? = null
        val client = RoomReconClient(
            transport = { req ->
                capturedRequest = req
                ReconHttpResponse(202, """{"job_id":"job-xyz"}""")
            },
        )

        val jobId = client.submitReconstruction(
            baseUrl = "https://recon.local/",
            bearerToken = "tok-123",
            photos = listOf(byteArrayOf(1, 2, 3), byteArrayOf(4, 5, 6)),
            metadataJson = """{"referenceLengthM":4.0}""",
            idempotencyKey = "idem-1",
        )

        assertEquals("job-xyz", jobId)
        val req = capturedRequest!!
        assertEquals("POST", req.method)
        assertEquals("https://recon.local/v1/reconstructions", req.url)
        assertEquals("Bearer tok-123", req.headers["Authorization"])
        assertEquals("idem-1", req.headers["Idempotency-Key"])
        assertTrue(req.contentType!!.startsWith("multipart/form-data; boundary="))
        assertTrue(req.body!!.toString(Charsets.UTF_8).contains("referenceLengthM"))
    }

    @Test
    fun `rejects photo counts outside 2 to 5 before network call`() {
        var called = false
        val client = RoomReconClient(transport = {
            called = true
            ReconHttpResponse(202, "")
        })

        val ex = assertThrows(RoomReconException::class.java) {
            client.submitReconstruction(
                baseUrl = "https://recon.local",
                photos = listOf(byteArrayOf(1)),
                metadataJson = "{}",
            )
        }
        assertEquals(ReconErrorCode.TOO_FEW_USABLE_PHOTOS, ex.errorCode)
        assertEquals(false, called)
    }

    @Test
    fun `pollStatus fetchResult cancelJob and typed error mapping work offline`() {
        val responses = ArrayDeque<ReconHttpResponse>().apply {
            addLast(ReconHttpResponse(200, """{"job_id":"j1","status":"RUNNING","stage":"registration","error":null}"""))
            addLast(
                ReconHttpResponse(
                    200,
                    """
                    {
                      "baseRevision": 1,
                      "reconstruction": {
                        "jobId": "j1",
                        "codeCommit": "abc",
                        "modelId": "map-anything-apache",
                        "weightRevision": "v1",
                        "weightSha256": "deadbeef"
                      },
                      "rejectedPhotoIndices": [1]
                    }
                    """.trimIndent(),
                ),
            )
            addLast(ReconHttpResponse(204, ""))
            addLast(
                ReconHttpResponse(
                    422,
                    """{"errorCode":"PHOTOS_DO_NOT_OVERLAP","errorMessage":"Photos lacked overlap"}""",
                ),
            )
        }
        val client = RoomReconClient(transport = { responses.removeFirst() })

        val status = client.pollStatus("https://recon.local", "tok", "j1")
        assertEquals(ReconJobState.RUNNING, status.state)
        assertEquals("registration", status.stage)

        val proposal = client.fetchResult("https://recon.local", "tok", "j1")
        assertEquals("j1", proposal.reconstruction.jobId)
        assertEquals(listOf(1), proposal.rejectedPhotoIndices)

        client.cancelJob("https://recon.local", "tok", "j1")

        val ex = assertThrows(RoomReconException::class.java) {
            client.pollStatus("https://recon.local", "tok", "j1")
        }
        assertEquals(ReconErrorCode.PHOTOS_DO_NOT_OVERLAP, ex.errorCode)
        assertEquals(422, ex.statusCode)
    }

    @Test
    fun `reads the server's typed failure`() {
        val client = RoomReconClient(transport = {
            ReconHttpResponse(
                200,
                """{"job_id":"j1","status":"FAILED","stage":"failed",
                   "error":{"code":"NO_FLOOR_FOUND","message":"Reconstruction failed"}}""",
            )
        })
        val status = client.pollStatus("https://recon.local", null, "j1")
        assertEquals(ReconJobState.FAILED, status.state)
        assertEquals(ReconErrorCode.NO_FLOOR_FOUND, status.errorCode)
    }

    @Test
    fun `wire names match the committed server contract`() {
        val spec = Json.parseToJsonElement(
            java.io.File("../services/room-recon/openapi.json").readText(Charsets.UTF_8),
        ).jsonObject
        val schemas = spec.getValue("components").jsonObject.getValue("schemas").jsonObject
        fun serverFields(name: String) =
            schemas.getValue(name).jsonObject.getValue("properties").jsonObject.keys

        assertEquals(serverFields("JobStatus"), JobStatusResponse.serializer().descriptor.elementNames.toSet())
        assertEquals(serverFields("TypedError"), ReconJobError.serializer().descriptor.elementNames.toSet())
        assertEquals(serverFields("Submitted"), ReconSubmitResponse.serializer().descriptor.elementNames.toSet())
        assertEquals(serverFields("Health"), ReconHealth.serializer().descriptor.elementNames.toSet())
        assertEquals(serverFields("GPU"), ReconGpu.serializer().descriptor.elementNames.toSet())
        assertEquals(serverFields("QueueState"), ReconQueue.serializer().descriptor.elementNames.toSet())
        val paths = spec.getValue("paths").jsonObject.keys
        assertTrue(
            paths.containsAll(
                listOf(
                    "/health",
                    "/v1/reconstructions",
                    "/v1/reconstructions/{job_id}",
                    "/v1/reconstructions/{job_id}/result",
                ),
            ),
            "Server paths: $paths",
        )
    }

    @Test
    fun `connection test rejects other services and wrong tokens`() {
        val other = RoomReconClient(transport = { ReconHttpResponse(200, "<html>router login</html>") })
        assertThrows(RoomReconException::class.java) { other.checkHealth("http://192.168.1.1:8000") }

        val locked = RoomReconClient(transport = { ReconHttpResponse(401, """{"detail":"Unauthorized"}""") })
        val ex = assertThrows(RoomReconException::class.java) { locked.checkHealth("http://192.168.1.2:8000", "bad") }
        assertTrue(reconErrorMessage(ex, "http://192.168.1.2:8000").contains("access token"))
    }

    @Test
    fun `strict decoder parses backend golden_proposal_v1 json with zero unknown keys`() {
        val golden = java.io.File("../services/room-recon/tests/golden_proposal_v1.json")
        assertTrue(golden.exists(), "Expected backend golden proposal at ${golden.absolutePath}")

        val client = RoomReconClient(
            transport = { ReconHttpResponse(200, golden.readText(Charsets.UTF_8)) },
            json = RoomReconClient.strictJson,
        )
        val proposal = client.fetchResult("https://recon.local", "tok", "example-job")
        assertEquals(3L, proposal.baseRevision)
        assertEquals("facebook/map-anything-apache", proposal.reconstruction.modelId)
        assertEquals(1, proposal.proposedWalls.size)
        assertEquals(1, proposal.proposedOpenings.size)
        assertEquals(1, proposal.proposedObstacles.size)
        assertEquals(1, proposal.proposedObservedFloor.size)
        assertEquals(listOf(1), proposal.rejectedPhotoIndices)
    }
}
