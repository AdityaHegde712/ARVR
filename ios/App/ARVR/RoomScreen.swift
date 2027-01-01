import RoomCore
import SwiftUI

struct RoomScreen: View {
    @ObservedObject var room: RoomModel
    @Environment(\.scenePhase) private var scenePhase
    @State private var sheet: Sheet?
    @State private var showsPicker = false
    @State private var showsMap = true

    private enum Sheet: Identifiable {
        case roomSetup
        case newObstacle
        case editObstacle(Obstacle)
        case scan

        var id: String {
            switch self {
            case .roomSetup: return "roomSetup"
            case .newObstacle: return "newObstacle"
            case .editObstacle(let obstacle): return obstacle.id
            case .scan: return "scan"
            }
        }
    }

    private var editor: RoomEditor { room.editor }

    var body: some View {
        ZStack {
            RoomSceneView(room: room, onObstacleTapped: { sheet = .editObstacle($0) })
                .ignoresSafeArea()
            VStack(spacing: 6) {
                toolbar
                reviewBar
                fitNotes
                Spacer()
                if showsPicker {
                    ModelPicker(room: room, onClose: { showsPicker = false })
                } else {
                    if showsMap { map }
                    furnitureBar
                }
            }
            .padding(8)
        }
        .background(Color.screenBackground)
        .sheet(item: $sheet) { form(for: $0) }
        .alert("ARVR", isPresented: hasNotice) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(room.notice ?? "")
        }
        .onChange(of: scenePhase, initial: true) {
            // Coming back to the app is also the moment to retry a model that could not be downloaded.
            if scenePhase == .active { Task { await room.loadMissingModels() } }
        }
    }

    @ViewBuilder
    private func form(for sheet: Sheet) -> some View {
        switch sheet {
        case .roomSetup: RoomSetupForm(room: room)
        case .newObstacle: ObstacleForm(room: room, existing: nil)
        case .editObstacle(let obstacle): ObstacleForm(room: room, existing: obstacle)
        case .scan: ReconScanView(room: room)
        }
    }

    private var hasNotice: Binding<Bool> {
        Binding(get: { room.notice != nil }, set: { if !$0 { room.notice = nil } })
    }

    // MARK: - Top

    private var toolbar: some View {
        HStack(spacing: 0) {
            verdictPill
            Spacer(minLength: 4)
            toolbarButton("Undo") { room.edit { $0.undo() } }
                .disabled(!editor.canUndo)
            toolbarButton("Redo") { room.edit { $0.redo() } }
                .disabled(!editor.canRedo)
            toolbarButton("Room") { sheet = .roomSetup }
            toolbarButton("+Box") { sheet = .newObstacle }
                .accessibilityLabel("Add obstacle")
            toolbarButton("Scan") { sheet = .scan }
            toolbarButton("Map", color: showsMap ? .accentBlue : .muted) { showsMap.toggle() }
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 2)
        .hudPanel()
    }

    private func toolbarButton(
        _ title: String,
        color: Color = .accentBlue,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            Text(title)
                .font(.system(size: 13))
                .frame(minWidth: 42, minHeight: 44)
                .contentShape(Rectangle())
        }
        .tint(color)
    }

    private var verdictPill: some View {
        let label: String
        let color: UInt32
        switch editor.activeFitResult?.verdict {
        case .clear?: (label, color) = ("CLEAR", 0x166534)
        case .caution?: (label, color) = ("CAUTION", 0x92400E)
        case .blocked?: (label, color) = ("BLOCKED", 0x991B1B)
        case nil: (label, color) = ("ROOM", 0x334155)
        }
        return Text(label)
            .font(.system(size: 11, weight: .bold))
            .foregroundStyle(.white)
            .padding(.horizontal, 8)
            .padding(.vertical, 4)
            .background(Color(hex: color), in: RoundedRectangle(cornerRadius: 6))
    }

    private var reviewBar: some View {
        let proposed = editor.proposedCount
        let summary = "\(proposed) [Proposed] / \(editor.confirmedCount) Confirmed"
            + " · \(editor.layout.walls.count) wall(s)"
        return HStack {
            Text(summary)
                .foregroundStyle(proposed > 0 ? Color.warningText : Color.muted)
            Spacer()
            if proposed > 0 {
                Button("Accept All") { room.edit { $0.acceptAllProposals() } }
                    .tint(Color(hex: 0x86EFAC))
            }
        }
        .font(.system(size: 11))
        .padding(.horizontal, 12)
        .frame(minHeight: 32)
        .hudPanel()
    }

    @ViewBuilder
    private var fitNotes: some View {
        if editor.layout.observedFloor.isEmpty {
            note(
                "Unobserved floor — verdict stays CAUTION until attested in Room Setup or scanned.",
                color: .warningText,
                size: 11
            )
        }
        if let fit = editor.activeFitResult, let reason = fit.reasons.first {
            note(reason, color: reasonColor(fit.verdict), size: 12)
        }
    }

    private func note(_ text: String, color: Color, size: CGFloat) -> some View {
        Text(text)
            .font(.system(size: size))
            .foregroundStyle(color)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .hudPanel()
            .allowsHitTesting(false)
    }

    private func reasonColor(_ verdict: FitVerdict) -> Color {
        switch verdict {
        case .clear: return Color(hex: 0x86EFAC)
        case .caution: return .warningText
        case .blocked: return Color(hex: 0xFCA5A5)
        }
    }

    // MARK: - Bottom

    private var map: some View {
        RoomMinimap(
            layout: editor.layout,
            fitResults: editor.fitResults,
            selectedPlacementId: editor.selectedPlacementId
        )
        .frame(maxWidth: .infinity, alignment: .trailing)
        .allowsHitTesting(false)
    }

    private var furnitureBar: some View {
        HStack(spacing: 16) {
            Button("Browse") { showsPicker = true }
                .buttonStyle(.borderedProminent)
                .tint(.accentBlue)
            Spacer()
            Button("-15°") { room.edit { $0.rotateSelected(byDegrees: -15) } }
                .tint(.hudText)
                .disabled(editor.selectedPlacementId == nil)
            Button("+15°") { room.edit { $0.rotateSelected(byDegrees: 15) } }
                .tint(.hudText)
                .disabled(editor.selectedPlacementId == nil)
            Button("Delete") { room.edit { $0.removeSelected() } }
                .tint(.errorText)
                .disabled(editor.selectedPlacementId == nil && editor.selectedObstacleId == nil)
        }
        .font(.system(size: 14))
        .frame(minHeight: 44)
        .padding(.horizontal, 12)
        .padding(.vertical, 4)
        .hudPanel()
    }
}

extension View {
    /// The dark panel behind everything that floats over the room.
    func hudPanel() -> some View {
        background(Color.hudBackground, in: RoundedRectangle(cornerRadius: 10))
            .overlay(RoundedRectangle(cornerRadius: 10).stroke(Color.hudBorder))
    }
}
