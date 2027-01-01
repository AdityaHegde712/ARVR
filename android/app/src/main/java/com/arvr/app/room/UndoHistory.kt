package com.arvr.app.room

/**
 * In-memory immutable [RoomLayout] snapshot history with undo/redo, capped at [maxEntries].
 */
class UndoHistory(
    initial: RoomLayout,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    init {
        require(maxEntries >= 1) { "maxEntries must be >= 1, got $maxEntries" }
    }

    private val entries = ArrayDeque<RoomLayout>().apply { addLast(initial) }
    private var cursor = 0

    val current: RoomLayout
        get() = entries[cursor]

    val size: Int
        get() = entries.size

    val canUndo: Boolean
        get() = cursor > 0

    val canRedo: Boolean
        get() = cursor < entries.lastIndex

    fun push(snapshot: RoomLayout) {
        if (snapshot == current) return

        // Discard any redo tail before appending the new snapshot.
        while (entries.lastIndex > cursor) {
            entries.removeLast()
        }

        entries.addLast(snapshot)
        if (entries.size > maxEntries) {
            entries.removeFirst()
        }
        cursor = entries.lastIndex
    }

    fun undo(): RoomLayout? {
        if (!canUndo) return null
        cursor -= 1
        return current
    }

    fun redo(): RoomLayout? {
        if (!canRedo) return null
        cursor += 1
        return current
    }

    fun clear(resetTo: RoomLayout = current) {
        entries.clear()
        entries.addLast(resetTo)
        cursor = 0
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 50
    }
}
