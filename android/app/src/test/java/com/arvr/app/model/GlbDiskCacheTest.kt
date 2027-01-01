package com.arvr.app.model

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class GlbDiskCacheTest {

    @TempDir
    lateinit var temp: File

    private val bytes = glb()
    private val source = remoteSource(bytes)
    private val downloads = AtomicInteger()

    private val directory get() = File(temp, "remote-models")

    private fun cacheServing(body: ByteArray) = GlbDiskCache(directory) {
        downloads.incrementAndGet()
        body.inputStream()
    }

    private fun assertLoadFails(cache: GlbDiskCache) {
        assertThrows(ModelLoadException::class.java) { runTest { cache.load(source) } }
        assertFalse(cache.fileFor(source).exists())
        assertTrue(directory.listFiles().isNullOrEmpty())
    }

    @Test
    fun `should download once and then serve from disk`() = runTest {
        val cache = cacheServing(bytes)

        assertArrayEquals(bytes, cache.load(source))
        assertArrayEquals(bytes, cache.load(source))

        assertEquals(1, downloads.get())
        assertEquals(listOf("test-chair.glb"), directory.list()?.toList())
    }

    @Test
    fun `should serve a stored model offline from a new cache instance`() = runTest {
        cacheServing(bytes).load(source)
        val offline = GlbDiskCache(directory) { throw IOException("offline") }

        assertArrayEquals(bytes, offline.load(source))
    }

    @Test
    fun `should replace a damaged file of the right size`() = runTest {
        val cache = cacheServing(bytes)
        cache.load(source)
        cache.fileFor(source).writeBytes(ByteArray(bytes.size))

        assertArrayEquals(bytes, cache.load(source))

        assertEquals(2, downloads.get())
        assertArrayEquals(bytes, cache.fileFor(source).readBytes())
    }

    @Test
    fun `should download once when two callers ask together`() = runTest {
        val cache = cacheServing(bytes)

        List(2) { async { cache.load(source) } }.awaitAll()

        assertEquals(1, downloads.get())
    }

    @Test
    fun `should load a model while another download is stalled`() = runTest {
        val stalledSource = remoteSource(bytes, id = "stalled-chair")
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val cache = GlbDiskCache(directory) { url ->
            if (url == stalledSource.url) {
                started.complete(Unit)
                release.await()
            }
            bytes.inputStream()
        }
        val stalled = launch { cache.load(stalledSource) }
        started.await()

        try {
            assertArrayEquals(bytes, cache.load(source))
        } finally {
            release.countDown()
        }
        stalled.join()
    }

    @Test
    fun `should report a network failure and store nothing`() {
        assertLoadFails(GlbDiskCache(directory) { throw IOException("offline") })
    }

    @Test
    fun `should reject a download larger than the catalog size`() {
        assertLoadFails(cacheServing(bytes + ByteArray(1)))
    }

    @Test
    fun `should reject a download smaller than the catalog size even when its checksum matches`() {
        val misdeclared = source.copy(sizeBytes = bytes.size + 4)
        val cache = cacheServing(bytes)

        assertThrows(ModelLoadException::class.java) { runTest { cache.load(misdeclared) } }
        assertFalse(cache.fileFor(misdeclared).exists())
    }

    @Test
    fun `should reject a truncated download`() {
        assertLoadFails(cacheServing(bytes.copyOf(bytes.size - 1)))
    }

    @Test
    fun `should reject a valid GLB with the wrong checksum`() {
        assertLoadFails(cacheServing(glb(json = "[]  ")))
    }
}
