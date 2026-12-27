package com.arvr.app.model

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Structural check of the GLB 2.0 container: 12-byte header plus the leading JSON chunk. */
object GlbHeader {

    private const val MAGIC = 0x46546C67 // "glTF", little-endian
    private const val JSON_CHUNK = 0x4E4F534A // "JSON", little-endian
    private const val VERSION = 2
    private const val PREFIX_BYTES = 20 // file header (12) + first chunk header (8)

    /** @throws ModelLoadException when [bytes] is not a complete GLB 2.0 file. */
    fun validate(bytes: ByteArray) {
        if (bytes.size < PREFIX_BYTES) fail("only ${bytes.size} bytes")

        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (header.getInt() != MAGIC) fail("missing glTF magic")

        val version = header.getInt()
        if (version != VERSION) fail("unsupported version $version")

        val declaredLength = header.getInt()
        if (declaredLength != bytes.size) {
            fail("declared length $declaredLength but got ${bytes.size} bytes")
        }

        val chunkLength = header.getInt()
        if (header.getInt() != JSON_CHUNK) fail("first chunk is not JSON")
        if (chunkLength <= 0 || chunkLength % 4 != 0 || chunkLength > bytes.size - PREFIX_BYTES) {
            fail("bad JSON chunk length $chunkLength")
        }
    }

    private fun fail(reason: String): Nothing = throw ModelLoadException("Invalid GLB: $reason")
}
