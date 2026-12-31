package com.arvr.app.roomui

import com.arvr.app.room.RoomProposal
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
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

@Serializable
data class ReconSubmitResponse(
    val jobId: String,
    val state: ReconJobState = ReconJobState.QUEUED,
)

@Serializable
data class JobStatusResponse(
    val jobId: String,
    val state: ReconJobState,
    val stage: String? = null,
    val errorCode: ReconErrorCode? = null,
    val errorMessage: String? = null,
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
    fun submitReconstruction(
        baseUrl: String,
        bearerToken: String? = null,
        photos: List<ByteArray>,
        metadataJson: String,
        idempotencyKey: String = UUID.randomUUID().toString(),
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
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            ReconHttpResponse(code, text)
        } finally {
            conn.disconnect()
        }
    }
}
