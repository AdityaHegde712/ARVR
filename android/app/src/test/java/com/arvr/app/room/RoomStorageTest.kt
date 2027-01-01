package com.arvr.app.room

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class RoomStorageTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `atomic save and load round trips layout`() {
        val storage = RoomStorage()
        val target = tempDir.resolve("room.json").toFile()
        val room = RoomFixtures.validRectangularRoom()

        storage.save(room, target)
        val loaded = storage.load(target)

        assertEquals(room, loaded)
    }

    @Test
    fun `refuses newer schemaVersion without touching file`() {
        val storage = RoomStorage()
        val target = tempDir.resolve("future_room.json").toFile()
        val futureJson = """
            {
              "schemaVersion": 99,
              "id": "future-room"
            }
        """.trimIndent()
        target.writeText(futureJson, Charsets.UTF_8)

        val ex = assertThrows(UnsupportedSchemaVersionException::class.java) {
            storage.load(target)
        }
        assertEquals(99, ex.foundVersion)
        assertEquals(futureJson, target.readText(Charsets.UTF_8))
    }

    @Test
    fun `runs stepwise JsonObject migrations before decoding`() {
        val room = RoomFixtures.validRectangularRoom()
        val v1Json = RoomStorage.defaultJson.encodeToString(RoomLayout.serializer(), room)
        val target = tempDir.resolve("migrated_room.json").toFile()
        target.writeText(v1Json, Charsets.UTF_8)

        var migratedStep1To2 = false
        val storage = RoomStorage(
            currentVersion = 2,
            migrations = mapOf(
                1 to { obj ->
                    migratedStep1To2 = true
                    JsonObject(
                        obj.toMutableMap().apply {
                            put("schemaVersion", JsonPrimitive(2))
                        },
                    )
                },
            ),
        )

        val loaded = storage.load(target)
        assertEquals(true, migratedStep1To2)
        assertEquals(2, loaded.schemaVersion)
        assertEquals(room.id, loaded.id)
    }
}
