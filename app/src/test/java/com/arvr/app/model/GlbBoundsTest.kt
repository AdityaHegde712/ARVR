package com.arvr.app.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import kotlin.math.sqrt

class GlbBoundsTest {
    @Test
    fun `extracts real metric bounds from bundled glam_velvet_sofa glb`() {
        val sofaFile = File("src/main/assets/models/glam_velvet_sofa.glb")
        assertTrue(sofaFile.exists(), "Missing bundled asset: ${sofaFile.absolutePath}")

        val bounds = GlbBounds.extract(sofaFile.readBytes())
        val width = bounds.maxX - bounds.minX
        val depth = bounds.maxZ - bounds.minZ
        val height = bounds.maxY - bounds.minY

        println("glam_velvet_sofa.glb bounds: min=(${bounds.minX}, ${bounds.minY}, ${bounds.minZ}) max=(${bounds.maxX}, ${bounds.maxY}, ${bounds.maxZ}) size=($width x $height x $depth)")

        assertEquals(-1.114f, bounds.minX, 0.02f)
        assertEquals(1.074f, bounds.maxX, 0.02f)
        assertEquals(-0.628f, bounds.minZ, 0.02f)
        assertEquals(0.395f, bounds.maxZ, 0.02f)
        assertTrue(width > 2.0f && width < 2.4f, "Expected ~2.19m sofa width, got $width")
        assertTrue(height > 0.5f, "Expected non-trivial sofa height, got $height")
    }

    @Test
    fun `composes nested TRS with +90 deg yaw sending +X toward -Z`() {
        val sin45 = sqrt(0.5)
        val json = """
            {
              "scene": 0,
              "scenes": [{ "nodes": [0] }],
              "nodes": [
                {
                  "translation": [2.0, 0.0, 3.0],
                  "rotation": [0.0, $sin45, 0.0, $sin45],
                  "children": [1]
                },
                {
                  "translation": [1.0, 0.0, 0.0],
                  "mesh": 0
                }
              ],
              "meshes": [
                { "primitives": [{ "attributes": { "POSITION": 0 } }] }
              ],
              "accessors": [
                { "min": [-0.5, 0.0, -0.25], "max": [0.5, 1.0, 0.25] }
              ]
            }
        """.trimIndent()

        val bounds = GlbBounds.extract(wrapJsonAsGlb(json))
        // Child center at local (1,0,0) rotated +90 deg about +Y lands at (0,0,-1), then + (2,0,3) = (2,0,2).
        // Local X extent [-0.5,0.5] maps to Z extent [-0.5,0.5]; local Z extent [-0.25,0.25] maps to X extent [-0.25,0.25].
        assertEquals(1.75f, bounds.minX, 1e-4f)
        assertEquals(2.25f, bounds.maxX, 1e-4f)
        assertEquals(0.0f, bounds.minY, 1e-4f)
        assertEquals(1.0f, bounds.maxY, 1e-4f)
        assertEquals(1.5f, bounds.minZ, 1e-4f)
        assertEquals(2.5f, bounds.maxZ, 1e-4f)
    }

    @Test
    fun `handles negative node scale and asymmetric pivot`() {
        val json = """
            {
              "scene": 0,
              "scenes": [{ "nodes": [0] }],
              "nodes": [
                {
                  "scale": [-2.0, 1.0, 1.0],
                  "mesh": 0
                }
              ],
              "meshes": [
                { "primitives": [{ "attributes": { "POSITION": 0 } }] }
              ],
              "accessors": [
                { "min": [0.2, 0.0, -0.5], "max": [1.0, 0.8, 0.1] }
              ]
            }
        """.trimIndent()

        val bounds = GlbBounds.extract(wrapJsonAsGlb(json))
        assertEquals(-2.0f, bounds.minX, 1e-4f)
        assertEquals(-0.4f, bounds.maxX, 1e-4f)
        assertEquals(0.0f, bounds.minY, 1e-4f)
        assertEquals(0.8f, bounds.maxY, 1e-4f)
        assertEquals(-0.5f, bounds.minZ, 1e-4f)
        assertEquals(0.1f, bounds.maxZ, 1e-4f)
    }

    @Test
    fun `rejects invalid GLB and missing POSITION bounds`() {
        assertThrows(GlbBoundsException::class.java) {
            GlbBounds.extract(byteArrayOf(1, 2, 3))
        }

        val missingBoundsJson = """
            {
              "scene": 0,
              "scenes": [{ "nodes": [0] }],
              "nodes": [{ "mesh": 0 }],
              "meshes": [{ "primitives": [{ "attributes": { "POSITION": 0 } }] }],
              "accessors": [{ "type": "VEC3" }]
            }
        """.trimIndent()
        assertThrows(GlbBoundsException::class.java) {
            GlbBounds.extract(wrapJsonAsGlb(missingBoundsJson))
        }
    }

    private fun wrapJsonAsGlb(json: String): ByteArray {
        val raw = json.toByteArray(StandardCharsets.UTF_8)
        val paddedSize = (raw.size + 3) and 3.inv()
        val padded = ByteArray(paddedSize) { ' '.code.toByte() }
        raw.copyInto(padded)

        val totalLength = 20 + paddedSize
        return ByteBuffer.allocate(totalLength).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x46546C67) // glTF
            putInt(2)
            putInt(totalLength)
            putInt(paddedSize)
            putInt(0x4E4F534A) // JSON
            put(padded)
        }.array()
    }
}
