import CryptoKit
import Foundation

/// Keeps downloaded models on disk. A file is stored only after its size, GLB header and SHA-256 have
/// been checked, and the checksum is checked again on every read.
public actor GlbDiskCache {
    public typealias Download = @Sendable (URL) async throws -> Data

    private let directory: URL
    private let download: Download
    private var running: [String: Task<Data, Error>] = [:]

    public init(directory: URL) {
        self.init(directory: directory, download: Self.downloadOverHTTPS)
    }

    init(directory: URL, download: @escaping Download) {
        self.directory = directory
        self.download = download
    }

    /// Returns the verified file, downloading it if it is missing or damaged.
    func data(for source: RemoteModelSource) async throws -> Data {
        if let task = running[source.id] {
            return try await task.value
        }
        let task = Task.detached { [directory, download] in
            try await Self.load(source, in: directory, download: download)
        }
        running[source.id] = task
        defer { running[source.id] = nil }
        return try await task.value
    }

    private static func load(_ source: RemoteModelSource, in directory: URL, download: Download) async throws -> Data {
        let file = directory.appendingPathComponent("\(source.id).glb")
        if let cached = try? Data(contentsOf: file), sha256Hex(cached) == source.sha256 {
            return cached
        }
        do {
            let data = try await download(source.url)
            guard data.count == source.sizeBytes else {
                throw ModelLoadError("\(source.name) is \(data.count) bytes, expected \(source.sizeBytes)")
            }
            try GlbFile.validateHeader(data)
            guard sha256Hex(data) == source.sha256 else {
                throw ModelLoadError("\(source.name) does not match its expected checksum")
            }
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try data.write(to: file, options: .atomic)
            return data
        } catch let error as ModelLoadError {
            throw error
        } catch {
            throw ModelLoadError("Could not download \(source.name). Check your connection and try again.")
        }
    }

    private static let session: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 15
        return URLSession(configuration: configuration, delegate: RedirectRefuser(), delegateQueue: nil)
    }()

    private static let downloadOverHTTPS: Download = { url in
        let (data, response) = try await session.data(from: url)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else {
            throw URLError(.badServerResponse)
        }
        return data
    }
}

/// Neither the pinned model files nor the scan server should send the app somewhere else.
class RedirectRefuser: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}

public func sha256Hex(_ data: Data) -> String {
    SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
}
