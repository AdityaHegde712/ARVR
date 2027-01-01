import Foundation

public struct UnknownFieldError: LocalizedError, Equatable {
    public let path: String
    public var errorDescription: String? { "Unknown field '\(path)'." }
}

/// Decodes a document and refuses fields this version does not know, like Android does for saved
/// rooms and imported proposals. Dropping them silently would lose data on the next save.
public enum StrictJSON {
    public static func decode<T: Codable>(_ type: T.Type, from data: Data) throws -> T {
        let value = try JSONDecoder().decode(type, from: data)
        // Every known field is written back, nulls included, so whatever is missing is unknown.
        let known = try JSONSerialization.jsonObject(with: JSONEncoder().encode(value))
        try rejectUnknownFields(in: JSONSerialization.jsonObject(with: data), known: known, path: "")
        return value
    }

    private static func rejectUnknownFields(in raw: Any, known: Any, path: String) throws {
        if let raw = raw as? [String: Any], let known = known as? [String: Any] {
            for (key, value) in raw {
                let childPath = path.isEmpty ? key : "\(path).\(key)"
                guard let knownValue = known[key] else { throw UnknownFieldError(path: childPath) }
                try rejectUnknownFields(in: value, known: knownValue, path: childPath)
            }
        } else if let raw = raw as? [Any], let known = known as? [Any] {
            for (index, pair) in zip(raw, known).enumerated() {
                try rejectUnknownFields(in: pair.0, known: pair.1, path: "\(path)[\(index)]")
            }
        }
    }
}
