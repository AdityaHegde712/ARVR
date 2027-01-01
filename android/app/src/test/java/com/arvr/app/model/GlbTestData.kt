package com.arvr.app.model

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Builds the smallest GLB the validator accepts, with each header field overridable. */
fun glb(
    json: String = "{}  ",
    magic: Int = 0x46546C67,
    version: Int = 2,
    declaredLength: Int = 20 + json.length,
    chunkLength: Int = json.length,
    chunkType: Int = 0x4E4F534A,
): ByteArray = ByteBuffer.allocate(20 + json.length)
    .order(ByteOrder.LITTLE_ENDIAN)
    .putInt(magic)
    .putInt(version)
    .putInt(declaredLength)
    .putInt(chunkLength)
    .putInt(chunkType)
    .put(json.toByteArray(Charsets.US_ASCII))
    .array()

fun remoteSource(bytes: ByteArray, id: String = "test-chair") = RemoteModelSource(
    id = id,
    name = "Test Chair",
    category = "seating",
    url = "https://example.invalid/$id.glb",
    sizeBytes = bytes.size,
    sha256 = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) },
    license = "CC0-1.0",
    licenseUrl = "https://creativecommons.org/publicdomain/zero/1.0/legalcode",
    attribution = "Test fixture",
)
