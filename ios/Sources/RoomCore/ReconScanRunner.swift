import Foundation
import os

public enum ReconScanProgress: Equatable, Sendable {
    case uploading(Double)
    case queued
    case building
    case reconnecting
    case downloading
}

/// Runs one scan from upload to finished draft. Cancelling the task also cancels the job on the server.
public struct ReconScanRunner: Sendable {
    public typealias OnProgress = @Sendable (ReconScanProgress) -> Void

    private static let firstPoll = Duration.seconds(2)
    private static let maxPoll = Duration.seconds(8)
    private static let retryDelay = Duration.seconds(2)
    private static let maxNetworkRetries = 5

    private let client: RoomReconClient
    private let sleep: @Sendable (Duration) async throws -> Void

    public init(client: RoomReconClient) {
        self.init(client: client, sleep: { try await Task.sleep(for: $0) })
    }

    init(client: RoomReconClient, sleep: @escaping @Sendable (Duration) async throws -> Void) {
        self.client = client
        self.sleep = sleep
    }

    public func run(
        _ photos: [Data],
        metadataJson: String = "{}",
        on server: ReconServerConfig,
        onProgress: @escaping OnProgress
    ) async throws -> RoomProposal {
        let jobId = try await submit(photos, metadataJson, server, onProgress)
        do {
            try Task.checkCancellation()
            onProgress(.queued)
            try await waitUntilFinished(jobId, server, onProgress)
            onProgress(.downloading)
            let proposal = try await retryingNetwork(onProgress) { try await client.result(of: jobId, on: server) }
            // The result may have arrived just as the user cancelled.
            try Task.checkCancellation()
            return proposal
        } catch {
            // Detached, because this task may be cancelled and would not send anything any more. Waiting
            // for it keeps a new scan from starting while the server is still busy with this one.
            _ = await Task.detached { [client] in try? await client.delete(jobId, on: server) }.value
            throw error
        }
    }

    /// Once every byte is sent, the server may have accepted the job even if its reply is lost. Until
    /// then a failure is final. After that, asking again with the same key returns the same job, and a
    /// cancelled scan still waits for the id, because the job has to be deleted.
    private func submit(
        _ photos: [Data],
        _ metadataJson: String,
        _ server: ReconServerConfig,
        _ onProgress: @escaping OnProgress
    ) async throws -> String {
        let idempotencyKey = UUID().uuidString
        let isUploaded = OSAllocatedUnfairLock(initialState: false)
        let isCancelled = OSAllocatedUnfairLock(initialState: false)
        onProgress(.uploading(0))

        // A task of its own, so that cancelling the scan does not drop a reply that is on its way.
        let submission = Task {
            let canRetry = { @Sendable in isUploaded.withLock { $0 } && !isCancelled.withLock { $0 } }
            return try await retryingNetwork(onProgress, canRetry: canRetry) {
                try await client.submit(
                    photos,
                    metadataJson: metadataJson,
                    idempotencyKey: idempotencyKey,
                    to: server,
                    onUploadProgress: { sent, total in
                        if sent >= total { isUploaded.withLock { $0 = true } }
                        onProgress(.uploading(total > 0 ? Double(sent) / Double(total) : 0))
                    }
                )
            }
        }
        return try await withTaskCancellationHandler {
            try await submission.value
        } onCancel: {
            isCancelled.withLock { $0 = true }
            if !isUploaded.withLock({ $0 }) { submission.cancel() }
        }
    }

    private func waitUntilFinished(
        _ jobId: String,
        _ server: ReconServerConfig,
        _ onProgress: @escaping OnProgress
    ) async throws {
        var wait = Self.firstPoll
        while true {
            let status = try await retryingNetwork(onProgress) { try await client.status(of: jobId, on: server) }
            switch status.state {
            case .succeeded:
                return
            case .queued:
                onProgress(.queued)
            case .running:
                onProgress(.building)
            case .failed:
                throw RoomReconError(
                    status.error?.message ?? "Reconstruction failed.",
                    code: status.error?.code ?? .internalError
                )
            case .cancelled:
                throw RoomReconError("The scan was cancelled on the server.")
            case .expired:
                throw RoomReconError("The scan expired on the server. Start it again.")
            }
            try await sleep(wait)
            wait = min(wait * 5 / 4, Self.maxPoll)
        }
    }

    /// A short Wi-Fi dropout should not throw away a scan that is still running on the server.
    private func retryingNetwork<T: Sendable>(
        _ onProgress: @escaping OnProgress,
        canRetry: @Sendable () -> Bool = { true },
        _ call: @Sendable () async throws -> T
    ) async throws -> T {
        var failures = 0
        while true {
            do {
                return try await call()
            } catch let error as URLError {
                failures += 1
                guard canRetry(), failures <= Self.maxNetworkRetries else { throw error }
                onProgress(.reconnecting)
                try await sleep(Self.retryDelay)
            }
        }
    }
}

extension RoomProposal {
    /// True when opening this draft shows something new and needs no explanation first.
    public var canOpenAutomatically: Bool {
        rejectedPhotoIndices.isEmpty && !(proposedWalls.isEmpty && proposedObstacles.isEmpty)
    }
}

/// Explains a failed scan or connection test in terms of what the user can do next.
public func reconErrorMessage(_ error: Error, baseUrl: String) -> String {
    if let error = error as? RoomReconError {
        return message(for: error)
    }
    if let error = error as? URLError {
        if error.code == .appTransportSecurityRequiresSecureConnection {
            return "iOS blocked the unencrypted connection to \(baseUrl). Use the computer's Wi-Fi address, "
                + "for example 192.168.1.20, or an https:// address."
        }
        return "Could not reach \(baseUrl). Check that the server is running, both devices are on the same Wi-Fi, "
            + "the computer's firewall allows it, and ARVR may use the local network in the iPhone's settings."
    }
    return error.localizedDescription
}

private func message(for error: RoomReconError) -> String {
    switch error.statusCode {
    case 401: return "The server rejected the access token. Check it in Server settings."
    case 404: return "The server did not recognise this request. Check the address, then start the scan again."
    case 413: return "These photos are too large for the server. Choose smaller ones."
    case 429: return "The server is busy with another scan. Try again in a minute."
    default: break
    }
    switch error.code {
    case .tooFewUsablePhotos:
        return "Not enough usable photos. Choose 2–5 clear photos of the same room."
    case .photosDoNotOverlap:
        return "The photos could not be matched. Retake them so each one shares about half its view with the next."
    case .noFloorFound:
        return "No floor was found. Include the floor in at least two photos."
    case .gpuOutOfMemory:
        return "The computer's GPU ran out of memory. Close other apps there or use fewer photos."
    case .internalError:
        return error.message
    }
}
