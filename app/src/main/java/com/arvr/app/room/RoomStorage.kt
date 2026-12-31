package com.arvr.app.room

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class UnsupportedSchemaVersionException(
    val foundVersion: Int,
    val maxSupportedVersion: Int,
) : RuntimeException(
    "Room file schemaVersion $foundVersion is newer than supported version $maxSupportedVersion",
)

class InvalidRoomLayoutException(
    val errors: List<String>,
) : RuntimeException("Invalid room layout: ${errors.joinToString("; ")}")

/**
 * Atomic JSON persistence for [RoomLayout] with stepwise [JsonObject] migration hooks.
 * Refuses files whose schemaVersion exceeds [currentVersion] without modifying the file.
 */
class RoomStorage(
    private val json: Json = defaultJson,
    private val currentVersion: Int = CURRENT_ROOM_SCHEMA_VERSION,
    private val migrations: Map<Int, (JsonObject) -> JsonObject> = emptyMap(),
) {
    fun save(layout: RoomLayout, targetFile: File) {
        val parent = targetFile.parentFile ?: File(".")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IllegalStateException("Could not create directory: ${parent.absolutePath}")
        }

        val encoded = json.encodeToString(RoomLayout.serializer(), layout)
        val tmpFile = File.createTempFile(targetFile.name, ".tmp", parent)
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(encoded.toByteArray(StandardCharsets.UTF_8))
                fos.flush()
                fos.fd.sync()
            }
            moveAtomically(tmpFile, targetFile)
        } catch (t: Throwable) {
            if (tmpFile.exists()) {
                tmpFile.delete()
            }
            throw t
        }
    }

    fun load(sourceFile: File, validate: Boolean = true): RoomLayout {
        val raw = sourceFile.readText(StandardCharsets.UTF_8)
        val element = json.parseToJsonElement(raw).jsonObject
        val foundVersion = element["schemaVersion"]?.jsonPrimitive?.intOrNull
            ?: throw InvalidRoomLayoutException(listOf("missing or non-integer schemaVersion"))

        if (foundVersion > currentVersion) {
            throw UnsupportedSchemaVersionException(foundVersion, currentVersion)
        }
        if (foundVersion < 1) {
            throw InvalidRoomLayoutException(listOf("schemaVersion must be >= 1, got $foundVersion"))
        }

        var current = element
        var version = foundVersion
        while (version < currentVersion) {
            val step = migrations[version]
                ?: throw IllegalStateException("No migration registered from schemaVersion $version to ${version + 1}")
            current = step(current)
            version += 1
        }

        val layout = json.decodeFromJsonElement<RoomLayout>(current)
        if (validate) {
            val result = RoomValidator.validate(layout)
            if (!result.isValid) {
                throw InvalidRoomLayoutException(result.errors)
            }
        }
        return layout
    }

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    companion object {
        val defaultJson: Json = Json {
            prettyPrint = true
            encodeDefaults = true
            ignoreUnknownKeys = false
        }
    }
}
