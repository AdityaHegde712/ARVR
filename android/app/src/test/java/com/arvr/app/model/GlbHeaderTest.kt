package com.arvr.app.model

import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class GlbHeaderTest {

    private fun assertRejected(bytes: ByteArray) {
        assertThrows(ModelLoadException::class.java) { GlbHeader.validate(bytes) }
    }

    @Test
    fun `should accept a complete GLB 2 file`() {
        GlbHeader.validate(glb()) // throws when rejected
    }

    @Test
    fun `should reject a file shorter than the header`() {
        assertRejected(ByteArray(0))
        assertRejected(glb().copyOf(19))
    }

    @Test
    fun `should reject the wrong magic`() {
        assertRejected(glb(magic = 0))
        assertRejected("<!DOCTYPE html><html></html>".toByteArray())
    }

    @Test
    fun `should reject an unsupported version`() {
        assertRejected(glb(version = 1))
    }

    @Test
    fun `should reject a truncated or padded file`() {
        assertRejected(glb().copyOf(23))
        assertRejected(glb() + ByteArray(4))
    }

    @Test
    fun `should reject a first chunk that is not JSON`() {
        assertRejected(glb(chunkType = 0x004E4942))
    }

    @Test
    fun `should reject an impossible JSON chunk length`() {
        assertRejected(glb(chunkLength = 0))
        assertRejected(glb(chunkLength = 3))
        assertRejected(glb(chunkLength = 8))
        assertRejected(glb(chunkLength = -4))
    }
}
