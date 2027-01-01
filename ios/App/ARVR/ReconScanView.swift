import PhotosUI
import RoomCore
import SwiftUI
import UniformTypeIdentifiers

/// Scans 2–5 photos on the user's own computer, or imports a finished draft.
struct ReconScanView: View {
    @ObservedObject var room: RoomModel
    @StateObject private var scan: ReconScanModel
    @Environment(\.dismiss) private var dismiss
    @State private var showsServer = false
    @State private var showsFileImporter = false
    @State private var pastedJson = ""

    init(room: RoomModel) {
        self.room = room
        _scan = StateObject(wrappedValue: ReconScanModel(room: room))
    }

    var body: some View {
        NavigationStack {
            Form {
                scanSection
                if !scan.isBusy {
                    importSection
                    reviewSection
                }
            }
            .navigationTitle("Scan 2–5 Photos")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { closeButton }
                ToolbarItem(placement: .confirmationAction) { mainButton }
            }
        }
        .interactiveDismissDisabled(scan.isBusy)
        .sheet(isPresented: $showsServer) { ReconServerForm(scan: scan) }
        .fileImporter(
            isPresented: $showsFileImporter,
            allowedContentTypes: [.json, .plainText, .data],
            onCompletion: { scan.importFile($0) }
        )
        .onChange(of: scan.isFinished) { dismiss() }
    }

    @ViewBuilder
    private var closeButton: some View {
        if scan.isBusy {
            Button("Cancel Scan") { scan.cancelScan() }
        } else {
            Button("Close") { dismiss() }
        }
    }

    @ViewBuilder
    private var mainButton: some View {
        if scan.isBusy {
            EmptyView()
        } else if let draft = scan.draft {
            Button("Open Draft") { scan.open(draft) }
        } else if scan.server == nil {
            Button("Set Up Server") { showsServer = true }
        } else {
            Button(scan.errorMessage != nil && scan.canStart ? "Try Again" : "Start Scan") { scan.startScan() }
                .disabled(!scan.canStart)
        }
    }

    // MARK: - Scan

    private var scanSection: some View {
        let photoCount = scan.photos.count
        return Section {
            HStack {
                Text(scan.server?.baseUrl ?? "No server set")
                Spacer()
                Button(scan.server == nil ? "Set up" : "Change") { showsServer = true }
            }
            PhotosPicker(selection: $scan.photos, maxSelectionCount: 5, matching: .images) {
                Text(photoCount == 0 ? "Pick 2–5 Photos" : "\(photoCount) photo(s) selected")
            }
            if let progress = scan.progress { progressView(progress) }
            if let status = scan.status {
                Text(status).foregroundStyle(Color.infoText)
            }
            if let errorMessage = scan.errorMessage {
                Text(errorMessage).foregroundStyle(Color.errorText)
            }
            if let draft = scan.draft { summary(draft) }
        } footer: {
            Text("Photos are sent only to the computer above, without location data.")
        }
        .disabled(scan.isBusy)
    }

    @ViewBuilder
    private func progressView(_ progress: ReconScanProgress) -> some View {
        switch progress {
        case .uploading(let fraction):
            let uploaded = min(max(fraction, 0), 1)
            ProgressView("Uploading photos… \(Int(uploaded * 100))%", value: uploaded)
        case .queued:
            ProgressView("Waiting for the GPU…")
        case .building:
            ProgressView("Building your room…")
        case .reconnecting:
            ProgressView("Connection lost. Reconnecting…")
        case .downloading:
            ProgressView("Loading the draft…")
        }
    }

    @ViewBuilder
    private func summary(_ draft: RoomProposal) -> some View {
        if draft.proposedWalls.isEmpty && draft.proposedObstacles.isEmpty {
            Text("The scan finished but found no walls or furniture. Try photos that show more of the room.")
                .foregroundStyle(Color.errorText)
        } else {
            Text("Draft ready: \(draft.proposedWalls.count) wall(s), \(draft.proposedObstacles.count) obstacle(s).")
                .foregroundStyle(Color.successText)
        }
        if !draft.rejectedPhotoIndices.isEmpty {
            let photos = draft.rejectedPhotoIndices.map { "\($0 + 1)" }.joined(separator: ", ")
            Text("Not used: photo \(photos).")
                .foregroundStyle(Color.muted)
        }
    }

    // MARK: - Import and review

    private var importSection: some View {
        Section("Offline Proposal Import (no server needed)") {
            Button("Import Proposal .json File") { showsFileImporter = true }
            TextField("Or paste RoomProposal JSON", text: $pastedJson, axis: .vertical)
                .lineLimit(1...4)
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)
            Button("Parse Pasted JSON") { scan.importPasted(pastedJson) }
                .disabled(pastedJson.allSatisfy(\.isWhitespace))
        }
    }

    @ViewBuilder
    private var reviewSection: some View {
        let proposed = room.editor.proposedCount
        let confirmed = room.editor.confirmedCount
        if proposed > 0 || confirmed > 0 {
            Section("Review: \(proposed) [Proposed] / \(confirmed) Confirmed") {
                Button("Accept All") { scan.acceptAllProposals() }
                Button("Clear Proposed", role: .destructive) { scan.clearProposed() }
            }
            .disabled(proposed == 0)
        }
    }
}
