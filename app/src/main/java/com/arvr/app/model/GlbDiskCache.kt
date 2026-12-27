package com.arvr.app.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/** Opens a download stream. The caller closes it. */
fun interface GlbDownloader {
    @Throws(IOException::class)
    fun open(url: String): InputStream
}

/** Plain HTTPS GET. Redirects are refused because the catalog pins direct file URLs. */
class HttpsGlbDownloader : GlbDownloader {

    override fun open(url: String): InputStream {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        try {
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) throw IOException("HTTP $status for $url")
            return object : FilterInputStream(connection.inputStream) {
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        connection.disconnect()
                    }
                }
            }
        } catch (e: IOException) {
            connection.disconnect()
            throw e
        }
    }

    private companion object {
        const val TIMEOUT_MS = 15_000
    }
}

/**
 * Stores verified GLBs in [directory]. A file only gets its final name after its size, GLB
 * header and SHA-256 have been checked, and the checksum is checked again on every read.
 */
class GlbDiskCache(
    private val directory: File,
    private val downloader: GlbDownloader = HttpsGlbDownloader(),
) {

    // One lock per model, so a stalled download cannot hold up a different one.
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** Where [source] is stored once loaded. The file may not exist yet. */
    fun fileFor(source: RemoteModelSource): File = File(directory, "${source.id}.glb")

    /**
     * Returns the verified bytes, downloading them if they are missing or damaged.
     * @throws ModelLoadException when the model cannot be downloaded, verified or stored.
     */
    suspend fun load(source: RemoteModelSource): ByteArray = withContext(Dispatchers.IO) {
        locks.getOrPut(source.id) { Mutex() }.withLock {
            try {
                readCached(source) ?: download(source).also { store(source, it) }
            } catch (e: IOException) {
                throw ModelLoadException("Could not download ${source.name}. Check your connection and try again.", e)
            }
        }
    }

    private fun readCached(source: RemoteModelSource): ByteArray? {
        val file = fileFor(source)
        if (!file.isFile || file.length() != source.sizeBytes.toLong()) return null
        return file.readBytes().takeIf { sha256(it) == source.sha256 }
    }

    private suspend fun download(source: RemoteModelSource): ByteArray {
        val bytes = downloader.open(source.url).use { input ->
            val output = ByteArrayOutputStream(source.sizeBytes)
            val chunk = ByteArray(CHUNK_BYTES)
            while (true) {
                coroutineContext.ensureActive()
                val count = input.read(chunk)
                if (count < 0) break
                if (output.size() + count > source.sizeBytes) {
                    throw ModelLoadException("${source.name} is larger than ${source.sizeBytes} bytes")
                }
                output.write(chunk, 0, count)
            }
            output.toByteArray()
        }
        if (bytes.size != source.sizeBytes) {
            throw ModelLoadException("${source.name} is ${bytes.size} bytes, expected ${source.sizeBytes}")
        }
        GlbHeader.validate(bytes)
        if (sha256(bytes) != source.sha256) {
            throw ModelLoadException("${source.name} does not match its expected checksum")
        }
        return bytes
    }

    private fun store(source: RemoteModelSource, bytes: ByteArray) {
        Files.createDirectories(directory.toPath())
        // A unique name, because a recreated activity has its own cache over the same directory.
        val partial = File.createTempFile("glb-${source.id}-", ".part", directory)
        try {
            partial.writeBytes(bytes)
            Files.move(
                partial.toPath(),
                fileFor(source).toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            partial.delete()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val CHUNK_BYTES = 64 * 1024
    }
}
