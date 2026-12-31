package com.arvr.app.roomui

import com.arvr.app.room.RoomProposal
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.net.HttpRetryException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.UUID

@Serializable
enum class ReconJobState {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELLED,
    EXPIRED,
}

@Serializable
enum class ReconErrorCode {
    TOO_FEW_USABLE_PHOTOS,
    PHOTOS_DO_NOT_OVERLAP,
    NO_FLOOR_FOUND,
    GPU_OUT_OF_MEMORY,
    INTERNAL,
}

// Wire names below follow services/room-recon/openapi.json. RoomReconClientTest checks they still match.

@Serializable
data class ReconSubmitResponse(
    @SerialName("job_id") val jobId: String,
)

@Serializable
data class ReconJobError(
    val code: ReconErrorCode,
    val message: String,
)

@Serializable
data class JobStatusResponse(
    @SerialName("job_id") val jobId: String,
    @SerialName("status") val state: ReconJobState,
    val stage: String? = null,
    val error: ReconJobError? = null,
) {
    val errorCode: ReconErrorCode? get() = error?.code
    val errorMessage: String? get() = error?.message
}

@Serializable
data class ReconHealth(
    val status: String,
    val service: String,
    @SerialName("api_version") val apiVersion: String,
    @SerialName("auth_required") val authRequired: Boolean,
    val gpu: ReconGpu,
    @SerialName("model_ready") val modelReady: Boolean,
    val queue: ReconQueue,
)

@Serializable
data class ReconGpu(
    val available: Boolean,
    val name: String? = null,
    @SerialName("memory_total_mib") val memoryTotalMib: Int? = null,
    @SerialName("memory_used_mib") val memoryUsedMib: Int? = null,
)

@Serializable
data class ReconQueue(
    val running: Int,
    val queued: Int,
    val accepting: Boolean,
)

class RoomReconException(
    message: String,
    val errorCode: ReconErrorCode = ReconErrorCode.INTERNAL,
    val statusCode: Int? = null,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

data class ReconHttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    val contentType: String? = null,
    /** Called as (bytes sent, total bytes) while the body is written. Throwing aborts the request. */
    val onBodyProgress: ((Long, Long) -> Unit)? = null,
)

data class ReconHttpResponse(
    val statusCode: Int,
    val body: String,
)

fun interface ReconTransport {
    fun execute(request: ReconHttpRequest): ReconHttpResponse
}

/**
 * Stdlib HttpURLConnection client for the services/room-recon FastAPI contract.
 * Uses an injectable [ReconTransport] so unit tests run completely offline.
 */
class RoomReconClient(
    private val transport: ReconTransport = HttpUrlConnectionTransport(),
    private val json: Json = defaultJson,
) {
    /** Checks that the server is reachable and accepts [bearerToken]. */
    fun checkHealth(baseUrl: String, bearerToken: String? = null): ReconHealth {
        val response = transport.execute(
            ReconHttpRequest(
                method = "GET",
                url = "${normalizeBaseUrl(baseUrl)}/health",
                headers = authHeaders(bearerToken),
            ),
        )
        if (response.statusCode !in 200..299) {
            throw mapErrorResponse(response)
        }
        val health = runCatching { json.decodeFromString(ReconHealth.serializer(), response.body) }.getOrNull()
        if (health?.service != "room-recon") {
            throw RoomReconException("Something answered at this address, but it is not the room scan server.")
        }
        return health
    }

    fun submitReconstruction(
        baseUrl: String,
        bearerToken: String? = null,
        photos: List<ByteArray>,
        metadataJson: String,
        idempotencyKey: String = UUID.randomUUID().toString(),
        onUploadProgress: ((Long, Long) -> Unit)? = null,
    ): String {
        if (photos.size !in 2..5) {
            throw RoomReconException(
                message = "Please provide between 2 and 5 photos (got ${photos.size}).",
                errorCode = ReconErrorCode.TOO_FEW_USABLE_PHOTOS,
            )
        }

        val boundary = "----ARVRBoundary${UUID.randomUUID().toString().replace("-", "")}"
        val bodyBytes = buildMultipartBody(boundary, photos, metadataJson)
        val headers = authHeaders(bearerToken).toMutableMap().apply {
            put("Idempotency-Key", idempotencyKey)
        }
        val response = transport.execute(
            ReconHttpRequest(
                method = "POST",
                url = "${normalizeBaseUrl(baseUrl)}/v1/reconstructions",
                headers = headers,
                body = bodyBytes,
                contentType = "multipart/form-data; boundary=$boundary",
                onBodyProgress = onUploadProgress,
            ),
        )
        if (response.statusCode !in 200..299) {
            throw mapErrorResponse(response)
        }
        val parsed = runCatching {
            json.decodeFromString(ReconSubmitResponse.serializer(), response.body)
        }.getOrElse { e ->
            throw RoomReconException("Failed to parse reconstruction submit response: ${e.message}", cause = e)
        }
        return parsed.jobId
    }

    fun pollStatus(
        baseUrl: String,
        bearerToken: String? = null,
        jobId: String,
    ): JobStatusResponse {
        val response = transport.execute(
            ReconHttpRequest(
                method = "GET",
                url = "${normalizeBaseUrl(baseUrl)}/v1/reconstructions/$jobId",
                headers = authHeaders(bearerToken),
            ),
        )
        if (response.statusCode !in 200..299) {
            throw mapErrorResponse(response)
        }
        return runCatching {
            json.decodeFromString(JobStatusResponse.serializer(), response.body)
        }.getOrElse { e ->
            throw RoomReconException("Failed to parse job status response: ${e.message}", cause = e)
        }
    }

    fun fetchResult(
        baseUrl: String,
        bearerToken: String? = null,
        jobId: String,
    ): RoomProposal {
        val response = transport.execute(
            ReconHttpRequest(
                method = "GET",
                url = "${normalizeBaseUrl(baseUrl)}/v1/reconstructions/$jobId/result",
                headers = authHeaders(bearerToken),
            ),
        )
        if (response.statusCode !in 200..299) {
            throw mapErrorResponse(response)
        }
        return runCatching {
            json.decodeFromString(RoomProposal.serializer(), response.body)
        }.getOrElse { e ->
            throw RoomReconException("Failed to parse room proposal response: ${e.message}", cause = e)
        }
    }

    fun cancelJob(
        baseUrl: String,
        bearerToken: String? = null,
        jobId: String,
    ) {
        val response = transport.execute(
            ReconHttpRequest(
                method = "DELETE",
                url = "${normalizeBaseUrl(baseUrl)}/v1/reconstructions/$jobId",
                headers = authHeaders(bearerToken),
            ),
        )
        if (response.statusCode !in 200..299 && response.statusCode != 404) {
            throw mapErrorResponse(response)
        }
    }

    private fun buildMultipartBody(
        boundary: String,
        photos: List<ByteArray>,
        metadataJson: String,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val crlf = "\r\n"

        fun writeString(s: String) {
            out.write(s.toByteArray(StandardCharsets.UTF_8))
        }

        // metadata part
        writeString("--$boundary$crlf")
        writeString("Content-Disposition: form-data; name=\"metadata\"$crlf")
        writeString("Content-Type: application/json$crlf$crlf")
        writeString(metadataJson)
        writeString(crlf)

        // photo parts
        photos.forEachIndexed { idx, bytes ->
            writeString("--$boundary$crlf")
            writeString("Content-Disposition: form-data; name=\"photos\"; filename=\"photo_$idx.jpg\"$crlf")
            writeString("Content-Type: image/jpeg$crlf$crlf")
            out.write(bytes)
            writeString(crlf)
        }

        writeString("--$boundary--$crlf")
        return out.toByteArray()
    }

    private fun mapErrorResponse(response: ReconHttpResponse): RoomReconException {
        val obj = runCatching { json.parseToJsonElement(response.body).jsonObject }.getOrNull()
        val rawCode = obj?.get("errorCode")?.jsonPrimitive?.content
            ?: obj?.get("error_code")?.jsonPrimitive?.content
            ?: obj?.get("code")?.jsonPrimitive?.content
        val code = rawCode?.let { name ->
            ReconErrorCode.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
        } ?: ReconErrorCode.INTERNAL
        val detail = obj?.get("errorMessage")?.jsonPrimitive?.content
            ?: obj?.get("detail")?.jsonPrimitive?.content
            ?: obj?.get("message")?.jsonPrimitive?.content
            ?: response.body.ifBlank { "HTTP ${response.statusCode}" }
        return RoomReconException(
            message = detail,
            errorCode = code,
            statusCode = response.statusCode,
        )
    }

    private fun authHeaders(bearerToken: String?): Map<String, String> =
        if (!bearerToken.isNullOrBlank()) {
            mapOf("Authorization" to "Bearer $bearerToken")
        } else {
            emptyMap()
        }

    private fun normalizeBaseUrl(baseUrl: String): String = baseUrl.trim().trimEnd('/')

    companion object {
        val defaultJson: Json = Json {
            ignoreUnknownKeys = true
        }
        val strictJson: Json = Json {
            ignoreUnknownKeys = false
        }
    }
}

class HttpUrlConnectionTransport(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
) : ReconTransport {
    override fun execute(request: ReconHttpRequest): ReconHttpResponse {
        val conn = (URL(request.url).openConnection() as HttpURLConnection).apply {
            requestMethod = request.method
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            doInput = true
            request.headers.forEach { (k, v) -> setRequestProperty(k, v) }
            request.contentType?.let { setRequestProperty("Content-Type", it) }
        }
        return try {
            request.body?.let { body ->
                conn.doOutput = true
                // Without a fixed length the whole body is buffered first and progress means nothing.
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { out ->
                    var sent = 0
                    while (sent < body.size) {
                        val count = minOf(UPLOAD_CHUNK_BYTES, body.size - sent)
                        out.write(body, sent, count)
                        sent += count
                        request.onBodyProgress?.invoke(sent.toLong(), body.size.toLong())
                    }
                }
            }
            // Some JVMs throw here for a 401 to a streamed upload instead of returning the code.
            val code = try {
                conn.responseCode
            } catch (e: HttpRetryException) {
                e.responseCode()
            }
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            ReconHttpResponse(code, text)
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        const val UPLOAD_CHUNK_BYTES = 32 * 1024
    }
}
