package com.arvr.app.roomui

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ReconScanRunnerTest {
    private val server = ReconServerConfig("http://10.0.0.5:8000", "tok")
    private val photos = listOf(byteArrayOf(1), byteArrayOf(2))
    private val requests = mutableListOf<String>()

    private fun TestScope.runner(respond: (ReconHttpRequest) -> ReconHttpResponse) = ReconScanRunner(
        RoomReconClient(transport = { request ->
            requests += "${request.method} ${request.url.removePrefix(server.baseUrl)}"
            assertEquals("Bearer tok", request.headers["Authorization"])
            respond(request)
        }),
        StandardTestDispatcher(testScheduler),
    )

    private fun status(state: String, error: String = "null") =
        ReconHttpResponse(200, """{"job_id":"j1","status":"$state","stage":"inference","error":$error}""")

    private val accepted = ReconHttpResponse(202, """{"job_id":"j1"}""")
    private val result = ReconHttpResponse(
        200,
        """{"baseRevision":0,"reconstruction":{"jobId":"j1","codeCommit":"c","modelId":"m","weightRevision":"r","weightSha256":"s"}}""",
    )

    @Test
    fun `reports each step and returns the draft without deleting it`() = runTest {
        val states = ArrayDeque(listOf("QUEUED", "RUNNING", "SUCCEEDED"))
        val steps = mutableListOf<ReconScanProgress>()
        val proposal = runner { request ->
            when {
                request.method == "POST" -> accepted.also { request.onBodyProgress!!(50, 100) }
                request.url.endsWith("/result") -> result
                else -> status(states.removeFirst())
            }
        }.run(server, photos, "{}") { steps += it }

        assertEquals("j1", proposal.reconstruction.jobId)
        assertTrue(ReconScanProgress.Uploading(0.5f) in steps)
        assertEquals(
            listOf(ReconScanProgress.Queued, ReconScanProgress.Building("inference"), ReconScanProgress.Downloading),
            steps.filter { it !is ReconScanProgress.Uploading }.distinct(),
        )
        assertFalse(requests.any { it.startsWith("DELETE") })
    }

    @Test
    fun `cancelling while the GPU works deletes the server job`() = runTest {
        val scan = launch {
            runner { request ->
                when (request.method) {
                    "POST" -> accepted
                    "DELETE" -> ReconHttpResponse(204, "")
                    else -> status("RUNNING")
                }
            }.run(server, photos, "{}") {}
        }
        advanceTimeBy(5_000)
        scan.cancel()
        scan.join()
        assertEquals("DELETE /v1/reconstructions/j1", requests.last())
    }

    @Test
    fun `cancelling just as the upload completes still deletes the server job`() = runTest {
        lateinit var cancel: () -> Unit
        val scan = launch {
            runner { request ->
                if (request.method == "POST") {
                    cancel()
                    accepted
                } else {
                    ReconHttpResponse(204, "")
                }
            }.run(server, photos, "{}") {}
        }
        cancel = { scan.cancel() }
        scan.join()
        assertEquals(listOf("POST /v1/reconstructions", "DELETE /v1/reconstructions/j1"), requests)
    }

    @Test
    fun `a short Wi-Fi dropout does not lose the scan`() = runTest {
        var polls = 0
        val steps = mutableListOf<ReconScanProgress>()
        runner { request ->
            when {
                request.method == "POST" -> accepted
                request.url.endsWith("/result") -> result
                ++polls <= 3 -> throw IOException("Wi-Fi dropped")
                else -> status("SUCCEEDED")
            }
        }.run(server, photos, "{}") { steps += it }
        assertTrue(ReconScanProgress.Reconnecting in steps)
    }

    @Test
    fun `losing the reply to a finished upload asks again for the same job`() = runTest {
        val keys = mutableListOf<String?>()
        runner { request ->
            when {
                request.method == "POST" -> {
                    keys += request.headers["Idempotency-Key"]
                    request.onBodyProgress!!(100, 100)
                    if (keys.size == 1) throw IOException("reply lost") else accepted
                }
                request.url.endsWith("/result") -> result
                else -> status("SUCCEEDED")
            }
        }.run(server, photos, "{}") {}
        assertEquals(2, keys.size)
        assertEquals(1, keys.toSet().size)
    }

    @Test
    fun `an unreachable server fails at once instead of retrying the upload`() = runTest {
        try {
            runner { throw IOException("refused") }.run(server, photos, "{}") {}
            fail<Unit>("Expected the scan to fail")
        } catch (e: IOException) {
            assertEquals(1, requests.size)
        }
    }

    @Test
    fun `gives up when the server stays unreachable`() = runTest {
        try {
            runner { request -> if (request.method == "POST") accepted else throw IOException("gone") }
                .run(server, photos, "{}") {}
            fail<Unit>("Expected the scan to fail")
        } catch (e: IOException) {
            assertTrue(reconErrorMessage(e, server.baseUrl).startsWith("Could not reach http://10.0.0.5:8000"))
        }
    }

    @Test
    fun `turns a typed server failure into advice`() = runTest {
        try {
            runner { request ->
                when (request.method) {
                    "POST" -> accepted
                    "DELETE" -> ReconHttpResponse(204, "")
                    else -> status("FAILED", """{"code":"PHOTOS_DO_NOT_OVERLAP","message":"Reconstruction failed"}""")
                }
            }.run(server, photos, "{}") {}
            fail<Unit>("Expected the scan to fail")
        } catch (e: RoomReconException) {
            assertTrue(reconErrorMessage(e, server.baseUrl).contains("half its view"))
        }
    }
}
