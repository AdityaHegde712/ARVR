import PhotosUI
import RoomCore
import SwiftUI

/// One visit to the scan sheet: choose photos, scan them, or import a finished draft.
@MainActor
final class ReconScanModel: ObservableObject {
    @Published private(set) var server = ReconServerStore.load()
    @Published private(set) var status: String?
    @Published private(set) var errorMessage: String?
    @Published private(set) var progress: ReconScanProgress?
    /// A draft that waits for the user to open it.
    @Published private(set) var draft: RoomProposal?
    /// The draft is now the room, so the sheet can close.
    @Published private(set) var isFinished = false
    @Published private var task: Task<Void, Never>?
    @Published var photos: [PhotosPickerItem] = [] {
        didSet {
            guard !photos.isEmpty else { return }
            draft = nil
            errorMessage = photos.count < 2 ? "Choose at least 2 photos." : nil
        }
    }

    private let room: RoomModel
    private let runner = ReconScanRunner(client: RoomReconClient())

    init(room: RoomModel) {
        self.room = room
    }

    var isBusy: Bool { task != nil }
    var canStart: Bool { (2...5).contains(photos.count) }

    func save(_ config: ReconServerConfig) throws {
        try ReconServerStore.save(config)
        server = config
        errorMessage = nil
    }

    // MARK: - Scan

    func startScan() {
        guard let server, canStart, !isBusy else { return }
        errorMessage = nil
        draft = nil
        status = "Preparing photos…"
        // A scan takes minutes, and a locked phone would cut the connection.
        UIApplication.shared.isIdleTimerDisabled = true
        task = Task {
            do {
                let proposal = try await scan(on: server)
                if proposal.canOpenAutomatically {
                    open(proposal)
                } else {
                    draft = proposal
                }
            } catch {
                // After a cancel there is nothing to report. The runner deletes the job on the server.
                if !Task.isCancelled {
                    errorMessage = reconErrorMessage(error, baseUrl: server.baseUrl)
                }
            }
            UIApplication.shared.isIdleTimerDisabled = false
            status = nil
            progress = nil
            task = nil
        }
    }

    func cancelScan() {
        task?.cancel()
    }

    private func scan(on server: ReconServerConfig) async throws -> RoomProposal {
        let encoded = try await encodePhotos()
        status = nil
        return try await runner.run(encoded, on: server) { progress in
            DispatchQueue.main.async { [weak self] in
                self?.progress = progress
            }
        }
    }

    private func encodePhotos() async throws -> [Data] {
        var encoded: [Data] = []
        for (index, item) in photos.enumerated() {
            let photo = try? await item.loadTransferable(type: Data.self)
            try Task.checkCancellation()
            let jpeg = await Task.detached { photo.flatMap { encodePhotoForUpload($0) } }.value
            guard let jpeg else {
                throw RoomReconError("Photo \(index + 1) could not be read. Choose a different one.")
            }
            encoded.append(jpeg)
        }
        return encoded
    }

    // MARK: - Draft

    func open(_ proposal: RoomProposal) {
        if room.edit({ $0.mergeProposal(proposal) }) {
            isFinished = true
        } else {
            draft = nil
            errorMessage = "This draft is not a usable room shape, so your current room was kept. "
                + "Try different photos."
        }
    }

    func importFile(_ selection: Result<URL, Error>) {
        do {
            let url = try selection.get()
            let isScoped = url.startAccessingSecurityScopedResource()
            defer { if isScoped { url.stopAccessingSecurityScopedResource() } }
            let data = try Data(contentsOf: url)
            if data.isEmpty {
                errorMessage = "Selected JSON file was empty."
            } else {
                importJson(data, success: "Loaded proposal JSON from file.")
            }
        } catch {
            errorMessage = "This file could not be opened: \(error.localizedDescription)"
        }
    }

    func importPasted(_ text: String) {
        importJson(Data(text.utf8), success: "Parsed pasted proposal JSON.")
    }

    private func importJson(_ data: Data, success: String) {
        do {
            draft = try StrictJSON.decode(RoomProposal.self, from: data)
            errorMessage = nil
            status = success
        } catch {
            errorMessage = "Invalid RoomProposal JSON: \(error.localizedDescription)"
        }
    }

    func acceptAllProposals() {
        room.edit { $0.acceptAllProposals() }
        status = "Accepted all [Proposed] elements."
    }

    func clearProposed() {
        room.edit { $0.clearAllProposed() }
        status = "Cleared [Proposed] elements."
    }
}
