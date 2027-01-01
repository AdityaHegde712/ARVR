import RoomCore
import SwiftUI

/// Address and access token of the computer that runs the scans.
struct ReconServerForm: View {
    let scan: ReconScanModel
    @Environment(\.dismiss) private var dismiss
    @State private var address: String
    @State private var token: String
    @State private var health: ReconHealth?
    @State private var errorMessage: String?
    @State private var test: Task<Void, Never>?

    init(scan: ReconScanModel) {
        self.scan = scan
        _address = State(initialValue: scan.server?.baseUrl ?? "")
        _token = State(initialValue: scan.server?.token ?? "")
    }

    private var canSubmit: Bool { test == nil && !address.allSatisfy(\.isWhitespace) }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Address", text: $address, prompt: Text(verbatim: "192.168.1.20:8000"))
                        .keyboardType(.URL)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                    SecureField("Access token", text: $token)
                    Button(test == nil ? "Test Connection" : "Testing…", action: testConnection)
                        .disabled(!canSubmit)
                    if let health {
                        Text(health.summary)
                            .foregroundStyle(health.canScan ? Color.successText : Color.warningText)
                    }
                    if let errorMessage {
                        Text(errorMessage).foregroundStyle(Color.errorText)
                    }
                } footer: {
                    Text("Run scripts/start_recon_server.ps1 on the computer with the GPU. "
                        + "It prints the address and token to enter here. Use the same Wi-Fi.")
                }
            }
            .navigationTitle("Scan Server")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save", action: save).disabled(!canSubmit)
                }
            }
        }
        .onChange(of: address) { clearResult() }
        .onChange(of: token) { clearResult() }
        .onDisappear { test?.cancel() }
    }

    /// A result only holds for the address and token it was tested with.
    private func clearResult() {
        test?.cancel()
        health = nil
        errorMessage = nil
    }

    private func readConfig() -> ReconServerConfig? {
        clearResult()
        do {
            return try ReconServerConfig(address: address, token: token)
        } catch {
            errorMessage = error.localizedDescription
            return nil
        }
    }

    private func testConnection() {
        guard let config = readConfig() else { return }
        test = Task {
            do {
                let result = try await RoomReconClient().checkHealth(config)
                if !Task.isCancelled { health = result }
            } catch {
                if !Task.isCancelled {
                    errorMessage = reconErrorMessage(error, baseUrl: config.baseUrl)
                }
            }
            test = nil
        }
    }

    private func save() {
        guard let config = readConfig() else { return }
        do {
            try scan.save(config)
            dismiss()
        } catch {
            errorMessage = "Could not save these settings on the phone."
        }
    }
}
