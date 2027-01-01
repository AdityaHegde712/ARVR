import Foundation

// The names on the wire follow shared/openapi.json.

public enum ReconJobState: String, Decodable, Sendable {
    case queued = "QUEUED"
    case running = "RUNNING"
    case succeeded = "SUCCEEDED"
    case failed = "FAILED"
    case cancelled = "CANCELLED"
    case expired = "EXPIRED"
}

public enum ReconErrorCode: String, Decodable, Sendable {
    case tooFewUsablePhotos = "TOO_FEW_USABLE_PHOTOS"
    case photosDoNotOverlap = "PHOTOS_DO_NOT_OVERLAP"
    case noFloorFound = "NO_FLOOR_FOUND"
    case gpuOutOfMemory = "GPU_OUT_OF_MEMORY"
    case internalError = "INTERNAL"
}

public struct ReconJobStatus: Decodable, Sendable {
    public struct JobError: Decodable, Sendable {
        public let code: ReconErrorCode
        public let message: String
    }

    public let jobId: String
    public let state: ReconJobState
    public let stage: String?
    public let error: JobError?

    enum CodingKeys: String, CodingKey {
        case jobId = "job_id"
        case state = "status"
        case stage, error
    }
}

public struct ReconHealth: Decodable, Sendable {
    public struct Gpu: Decodable, Sendable {
        public let available: Bool
        public let name: String?
    }

    public struct Queue: Decodable, Sendable {
        public let accepting: Bool
    }

    public let service: String
    public let gpu: Gpu
    public let modelReady: Bool
    public let queue: Queue

    enum CodingKeys: String, CodingKey {
        case service, gpu, queue
        case modelReady = "model_ready"
    }

    public var canScan: Bool { gpu.available && modelReady && queue.accepting }

    /// What the user reads after testing the connection.
    public var summary: String {
        let gpuName = gpu.available ? gpu.name ?? "GPU found" : "no NVIDIA GPU found"
        let note: String
        if !gpu.available {
            note = "Scans will probably fail."
        } else if !modelReady {
            note = "The scan model is not installed on it yet, so scans will fail."
        } else if !queue.accepting {
            note = "It is busy with other scans right now."
        } else {
            note = "Ready to scan."
        }
        return "Connected (\(gpuName)). \(note)"
    }
}

/// The server answered, but not with what was asked for.
public struct RoomReconError: LocalizedError, Equatable {
    public let message: String
    public let code: ReconErrorCode
    public let statusCode: Int?
    public var errorDescription: String? { message }

    public init(_ message: String, code: ReconErrorCode = .internalError, statusCode: Int? = nil) {
        self.message = message
        self.code = code
        self.statusCode = statusCode
    }
}

/// Talks to services/room-recon on the user's own computer.
public struct RoomReconClient: Sendable {
    public typealias UploadProgress = @Sendable (_ sentBytes: Int64, _ totalBytes: Int64) -> Void

    private let transport: ReconTransport

    public init() {
        self.init(transport: URLSessionReconTransport())
    }

    init(transport: ReconTransport) {
        self.transport = transport
    }

    /// Checks that the server is reachable and accepts the token.
    public func checkHealth(_ server: ReconServerConfig) async throws -> ReconHealth {
        let body = try await send("GET", "/health", to: server)
        guard let health = try? JSONDecoder().decode(ReconHealth.self, from: body),
              health.service == "room-recon"
        else {
            throw RoomReconError("Something answered at this address, but it is not the room scan server.")
        }
        return health
    }

    /// Uploads the photos and returns the id of the job. Sending the same idempotency key again gives
    /// the same job.
    func submit(
        _ photos: [Data],
        metadataJson: String,
        idempotencyKey: String,
        to server: ReconServerConfig,
        onUploadProgress: @escaping UploadProgress
    ) async throws -> String {
        guard (2...5).contains(photos.count) else {
            throw RoomReconError(
                "Please provide between 2 and 5 photos (got \(photos.count)).",
                code: .tooFewUsablePhotos
            )
        }
        let boundary = "----ARVRBoundary\(UUID().uuidString.replacingOccurrences(of: "-", with: ""))"
        let body = try await send(
            "POST",
            "/v1/reconstructions",
            to: server,
            headers: [
                "Idempotency-Key": idempotencyKey,
                "Content-Type": "multipart/form-data; boundary=\(boundary)",
            ],
            body: Self.multipartBody(boundary, photos, metadataJson),
            onUploadProgress: onUploadProgress
        )

        struct Submitted: Decodable {
            let job_id: String
        }
        return try Self.decode(Submitted.self, from: body, "reconstruction submit").job_id
    }

    func status(of jobId: String, on server: ReconServerConfig) async throws -> ReconJobStatus {
        let body = try await send("GET", "/v1/reconstructions/\(jobId)", to: server)
        return try Self.decode(ReconJobStatus.self, from: body, "job status")
    }

    /// Fields this version does not know are ignored, so a newer server keeps working.
    func result(of jobId: String, on server: ReconServerConfig) async throws -> RoomProposal {
        let body = try await send("GET", "/v1/reconstructions/\(jobId)/result", to: server)
        return try Self.decode(RoomProposal.self, from: body, "room proposal")
    }

    /// Stops the job and deletes its photos. A job that is already gone is fine.
    func delete(_ jobId: String, on server: ReconServerConfig) async throws {
        do {
            _ = try await send("DELETE", "/v1/reconstructions/\(jobId)", to: server)
        } catch let error as RoomReconError where error.statusCode == 404 {
            return
        }
    }

    // MARK: - Requests

    private func send(
        _ method: String,
        _ path: String,
        to server: ReconServerConfig,
        headers: [String: String] = [:],
        body: Data? = nil,
        onUploadProgress: UploadProgress? = nil
    ) async throws -> Data {
        guard let url = URL(string: server.baseUrl + path) else {
            throw RoomReconError("That does not look like a server address.")
        }
        var request = URLRequest(url: url)
        request.httpMethod = method
        for (name, value) in headers {
            request.setValue(value, forHTTPHeaderField: name)
        }
        if let token = server.token {
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
        let response = try await transport.execute(request, body: body, onUploadProgress: onUploadProgress)
        guard (200..<300).contains(response.statusCode) else {
            throw Self.error(from: response)
        }
        return response.body
    }

    private static func decode<T: Decodable>(_ type: T.Type, from body: Data, _ name: String) throws -> T {
        do {
            return try JSONDecoder().decode(type, from: body)
        } catch {
            throw RoomReconError("Failed to parse \(name) response: \(error.localizedDescription)")
        }
    }

    private static func error(from response: ReconHttpResponse) -> RoomReconError {
        let fields = (try? JSONSerialization.jsonObject(with: response.body)) as? [String: Any] ?? [:]
        func text(_ names: String...) -> String? {
            names.lazy.compactMap { fields[$0] as? String }.first
        }
        let code = text("errorCode", "error_code", "code").flatMap { ReconErrorCode(rawValue: $0.uppercased()) }
        let body = String(decoding: response.body, as: UTF8.self)
        let fallback = body.allSatisfy(\.isWhitespace) ? "HTTP \(response.statusCode)" : body
        return RoomReconError(
            text("errorMessage", "detail", "message") ?? fallback,
            code: code ?? .internalError,
            statusCode: response.statusCode
        )
    }

    private static func multipartBody(_ boundary: String, _ photos: [Data], _ metadataJson: String) -> Data {
        var body = Data()
        func part(_ disposition: String, _ contentType: String, _ content: Data) {
            body.append(Data("--\(boundary)\r\n".utf8))
            body.append(Data("Content-Disposition: form-data; \(disposition)\r\n".utf8))
            body.append(Data("Content-Type: \(contentType)\r\n\r\n".utf8))
            body.append(content)
            body.append(Data("\r\n".utf8))
        }
        part("name=\"metadata\"", "application/json", Data(metadataJson.utf8))
        for (index, photo) in photos.enumerated() {
            part("name=\"photos\"; filename=\"photo_\(index).jpg\"", "image/jpeg", photo)
        }
        body.append(Data("--\(boundary)--\r\n".utf8))
        return body
    }
}

// MARK: - Transport

struct ReconHttpResponse: Sendable {
    let statusCode: Int
    let body: Data
}

/// The network behind `RoomReconClient`, so that tests can run without one.
protocol ReconTransport: Sendable {
    func execute(
        _ request: URLRequest,
        body: Data?,
        onUploadProgress: RoomReconClient.UploadProgress?
    ) async throws -> ReconHttpResponse
}

struct URLSessionReconTransport: ReconTransport {
    private static let session: URLSession = {
        // Ephemeral, so neither photos nor tokens end up in a cache on disk.
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 30
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        return URLSession(configuration: configuration)
    }()

    func execute(
        _ request: URLRequest,
        body: Data?,
        onUploadProgress: RoomReconClient.UploadProgress?
    ) async throws -> ReconHttpResponse {
        let delegate = UploadDelegate(onProgress: onUploadProgress)
        do {
            let (data, response): (Data, URLResponse)
            if let body {
                (data, response) = try await Self.session.upload(for: request, from: body, delegate: delegate)
            } else {
                (data, response) = try await Self.session.data(for: request, delegate: delegate)
            }
            guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
            return ReconHttpResponse(statusCode: http.statusCode, body: data)
        } catch let error as URLError where error.code == .cancelled {
            throw CancellationError()
        }
    }

    private final class UploadDelegate: RedirectRefuser {
        private let onProgress: RoomReconClient.UploadProgress?

        init(onProgress: RoomReconClient.UploadProgress?) {
            self.onProgress = onProgress
        }

        func urlSession(
            _ session: URLSession,
            task: URLSessionTask,
            didSendBodyData bytesSent: Int64,
            totalBytesSent: Int64,
            totalBytesExpectedToSend: Int64
        ) {
            onProgress?(totalBytesSent, totalBytesExpectedToSend)
        }
    }
}
