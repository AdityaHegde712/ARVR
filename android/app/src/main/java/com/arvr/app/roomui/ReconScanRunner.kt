package com.arvr.app.roomui

import com.arvr.app.room.RoomProposal
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.UnknownServiceException
import java.util.UUID

sealed interface ReconScanProgress {
    data class Uploading(val fraction: Float) : ReconScanProgress
    data object Queued : ReconScanProgress
    data class Building(val stage: String?) : ReconScanProgress
    data object Reconnecting : ReconScanProgress
    data object Downloading : ReconScanProgress
}

/** Runs one scan from upload to finished draft. Cancelling the coroutine also cancels the server job. */
class ReconScanRunner(
    private val client: RoomReconClient,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun run(
        server: ReconServerConfig,
        photos: List<ByteArray>,
        metadataJson: String,
        onProgress: (ReconScanProgress) -> Unit,
    ): RoomProposal {
        var jobId: String? = null
        var finished = false
        val idempotencyKey = UUID.randomUUID().toString()
        try {
            onProgress(ReconScanProgress.Uploading(0f))
            // The job ID is stored inside the IO block: if we are cancelled while the upload is
            // completing, the return value is dropped, but the server job still has to be cancelled.
            // Once every byte is sent the server may have accepted the job even if its reply is lost, so
            // ask again with the same key and it returns that job. Before that, fail straight away.
            var uploaded = false
            retryingNetwork(onProgress, canRetry = { uploaded }) {
                jobId = client.submitReconstruction(
                    baseUrl = server.baseUrl,
                    bearerToken = server.token,
                    photos = photos,
                    metadataJson = metadataJson,
                    idempotencyKey = idempotencyKey,
                    onUploadProgress = { sent, total ->
                        ensureActive()
                        if (sent >= total) uploaded = true
                        onProgress(ReconScanProgress.Uploading(if (total <= 0) 0f else sent.toFloat() / total))
                    },
                )
            }
            val id = checkNotNull(jobId)
            onProgress(ReconScanProgress.Queued)
            awaitSuccess(server, id, onProgress)
            onProgress(ReconScanProgress.Downloading)
            val proposal = retryingNetwork(onProgress) { client.fetchResult(server.baseUrl, server.token, id) }
            finished = true
            return proposal
        } finally {
            val id = jobId
            if (!finished && id != null) {
                withContext(NonCancellable + io) {
                    runCatching { client.cancelJob(server.baseUrl, server.token, id) }
                }
            }
        }
    }

    private suspend fun awaitSuccess(server: ReconServerConfig, id: String, onProgress: (ReconScanProgress) -> Unit) {
        var waitMs = FIRST_POLL_MS
        while (true) {
            val status = retryingNetwork(onProgress) { client.pollStatus(server.baseUrl, server.token, id) }
            when (status.state) {
                ReconJobState.SUCCEEDED -> return
                ReconJobState.QUEUED -> onProgress(ReconScanProgress.Queued)
                ReconJobState.RUNNING -> onProgress(ReconScanProgress.Building(status.stage))
                ReconJobState.FAILED -> throw RoomReconException(
                    message = status.errorMessage ?: "Reconstruction failed.",
                    errorCode = status.errorCode ?: ReconErrorCode.INTERNAL,
                )
                ReconJobState.CANCELLED -> throw RoomReconException("The scan was cancelled on the server.")
                ReconJobState.EXPIRED -> throw RoomReconException("The scan expired on the server. Start it again.")
            }
            delay(waitMs)
            waitMs = (waitMs * 5 / 4).coerceAtMost(MAX_POLL_MS)
        }
    }

    /** A short Wi-Fi dropout should not throw away a scan that is still running on the server. */
    private suspend fun <T> retryingNetwork(
        onProgress: (ReconScanProgress) -> Unit,
        canRetry: () -> Boolean = { true },
        call: CoroutineScope.() -> T,
    ): T {
        var failures = 0
        while (true) {
            try {
                return withContext(io) { call() }
            } catch (e: IOException) {
                if (!canRetry() || ++failures > MAX_NETWORK_RETRIES) throw e
                onProgress(ReconScanProgress.Reconnecting)
                delay(RETRY_MS)
            }
        }
    }

    private companion object {
        const val FIRST_POLL_MS = 2_000L
        const val MAX_POLL_MS = 8_000L
        const val RETRY_MS = 2_000L
        const val MAX_NETWORK_RETRIES = 5
    }
}

/** Explains a failed scan or connection test in terms of what the user can do next. */
fun reconErrorMessage(error: Throwable, baseUrl: String): String = when (error) {
    is RoomReconException -> when {
        error.statusCode == 401 -> "The server rejected the access token. Check it in Server settings."
        error.statusCode == 404 -> "The server did not recognise this request. Check the address, then start the scan again."
        error.statusCode == 413 -> "These photos are too large for the server. Choose smaller ones."
        error.statusCode == 429 -> "The server is busy with another scan. Try again in a minute."
        else -> when (error.errorCode) {
            ReconErrorCode.TOO_FEW_USABLE_PHOTOS -> "Not enough usable photos. Choose 2–5 clear photos of the same room."
            ReconErrorCode.PHOTOS_DO_NOT_OVERLAP -> "The photos could not be matched. Retake them so each one shares about half its view with the next."
            ReconErrorCode.NO_FLOOR_FOUND -> "No floor was found. Include the floor in at least two photos."
            ReconErrorCode.GPU_OUT_OF_MEMORY -> "The computer's GPU ran out of memory. Close other apps there or use fewer photos."
            ReconErrorCode.INTERNAL -> error.message ?: "The server could not finish this scan."
        }
    }
    is UnknownServiceException -> "This build only allows https:// servers. Use the debug build for a server on your Wi-Fi."
    is IOException -> "Could not reach $baseUrl. Check that the server is running, both devices are on the same Wi-Fi, " +
        "and the computer's firewall allows it."
    else -> error.message ?: "Something went wrong."
}
