/// Room snapshots with undo and redo, in memory only.
struct UndoHistory {
    private static let maxEntries = 50

    private var entries: [RoomLayout]
    private var cursor = 0

    init(_ initial: RoomLayout) {
        entries = [initial]
    }

    var current: RoomLayout { entries[cursor] }
    var canUndo: Bool { cursor > 0 }
    var canRedo: Bool { cursor < entries.count - 1 }

    mutating func push(_ snapshot: RoomLayout) {
        guard snapshot != current else { return }
        entries.removeSubrange((cursor + 1)...)
        entries.append(snapshot)
        if entries.count > Self.maxEntries {
            entries.removeFirst()
        }
        cursor = entries.count - 1
    }

    /// Changes the current step instead of adding one.
    mutating func replaceCurrent(with snapshot: RoomLayout) {
        entries[cursor] = snapshot
    }

    mutating func undo() -> Bool {
        guard canUndo else { return false }
        cursor -= 1
        return true
    }

    mutating func redo() -> Bool {
        guard canRedo else { return false }
        cursor += 1
        return true
    }
}
