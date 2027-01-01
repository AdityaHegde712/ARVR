import Foundation

public enum RoomStorageError: LocalizedError, Equatable {
    case newerSchema(found: Int)
    case invalid([String])

    public var errorDescription: String? {
        switch self {
        case .newerSchema(let found):
            return "Room file schemaVersion \(found) is newer than supported version \(currentRoomSchemaVersion)"
        case .invalid(let errors):
            return "Invalid room layout: \(errors.joined(separator: "; "))"
        }
    }
}

/// Keeps one room in a JSON file that Android's RoomStorage can read too.
public struct RoomStorage {
    public let file: URL

    public init(file: URL) {
        self.file = file
    }

    public func save(_ layout: RoomLayout) throws {
        try FileManager.default.createDirectory(
            at: file.deletingLastPathComponent(),
            withIntermediateDirectories: true
        )
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        try encoder.encode(layout).write(to: file, options: .atomic)
    }

    public func load() throws -> RoomLayout {
        let data = try Data(contentsOf: file)
        let document = try JSONSerialization.jsonObject(with: data) as? [String: Any]
        guard let version = document?["schemaVersion"] as? Int else {
            throw RoomStorageError.invalid(["missing or non-integer schemaVersion"])
        }
        if version > currentRoomSchemaVersion {
            throw RoomStorageError.newerSchema(found: version)
        }
        let layout = try StrictJSON.decode(RoomLayout.self, from: data)
        let errors = RoomValidator.validate(layout)
        guard errors.isEmpty else { throw RoomStorageError.invalid(errors) }
        return layout
    }

    /// Moves a file that could not be loaded out of the way, so the next save cannot overwrite it.
    public func setAside() throws -> URL {
        let name = file.deletingPathExtension().lastPathComponent
        let backup = file.deletingLastPathComponent()
            .appendingPathComponent("\(name)-backup-\(shortId()).json")
        try FileManager.default.moveItem(at: file, to: backup)
        return backup
    }
}
