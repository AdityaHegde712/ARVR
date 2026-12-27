package com.arvr.app.model

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.net.URI

class RemoteMarketplaceModelProviderTest {

    @TempDir
    lateinit var temp: File

    private fun offlineCache() = GlbDiskCache(temp) { throw IOException("offline") }

    @Test
    fun `should catalog at least five models with unique ids`() {
        val sources = RemoteModelCatalog.sources

        assertTrue(sources.size >= 5)
        assertEquals(sources.size, sources.map { it.id }.toSet().size)
        assertEquals(sources.size, sources.map { it.url }.toSet().size)
    }

    @Test
    fun `should pin every model to a fixed commit`() {
        for (source in RemoteModelCatalog.sources) {
            assertTrue(Regex("/[0-9a-f]{40}/").containsMatchIn(source.url), source.url)
        }
    }

    @Test
    fun `should only use approved licences`() {
        val approved = setOf("CC0-1.0", "CC-BY-4.0")
        for (source in RemoteModelCatalog.sources) {
            assertTrue(approved.containsAll(source.license.split(" AND ")), source.id)
            assertTrue(source.licenseUrl.startsWith("https://creativecommons.org/"), source.id)
        }
    }

    @Test
    fun `should credit every model with its licence link`() {
        for (source in RemoteModelCatalog.sources) {
            val credit = RemoteModelCatalog.credits.getValue(source.id)
            assertTrue(source.attribution in credit, source.id)
            assertTrue(source.licenseUrl in credit, source.id)
        }
    }

    @Test
    fun `should reject unsafe catalog entries`() {
        val valid = remoteSource(glb())
        assertThrows(IllegalArgumentException::class.java) { valid.copy(id = "../escape") }
        assertThrows(IllegalArgumentException::class.java) { valid.copy(url = "http://example.invalid/a.glb") }
        assertThrows(IllegalArgumentException::class.java) { valid.copy(sha256 = "abc") }
        assertThrows(IllegalArgumentException::class.java) { valid.copy(attribution = " ") }
    }

    @Test
    fun `should reject a catalog with duplicate ids`() {
        val source = remoteSource(glb())
        assertThrows(IllegalArgumentException::class.java) {
            RemoteMarketplaceModelProvider(offlineCache(), listOf(source, source))
        }
    }

    @Test
    fun `should list models without using the network`() = runTest {
        val models = RemoteMarketplaceModelProvider(offlineCache()).listAvailable()

        assertEquals(RemoteModelCatalog.sources.map { it.id }, models.map { it.id })
    }

    @Test
    fun `should return a model whose path points at the downloaded file`() = runTest {
        val bytes = glb()
        val provider = RemoteMarketplaceModelProvider(
            GlbDiskCache(temp) { bytes.inputStream() },
            listOf(remoteSource(bytes)),
        )

        val instance = CompositeModelProvider(listOf(provider)).fetch("test-chair")

        assertArrayEquals(bytes, instance.glbBytes)
        assertArrayEquals(bytes, File(URI(instance.model.assetPath)).readBytes())
        assertEquals(provider.listAvailable().single(), instance.model)
    }

    @Test
    fun `should fail when the id is unknown`() {
        assertThrows(ModelLoadException::class.java) {
            runTest { RemoteMarketplaceModelProvider(offlineCache()).fetch("missing") }
        }
    }
}
