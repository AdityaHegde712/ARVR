import RoomCore
import SwiftUI

/// Adds something that stands in the room, or edits it.
struct ObstacleForm: View {
    let room: RoomModel
    let existing: Obstacle?
    @Environment(\.dismiss) private var dismiss
    @State private var label: String
    @State private var width: String
    @State private var depth: String
    @State private var bottom: String
    @State private var height: String
    @State private var x: String
    @State private var z: String
    @State private var yaw: String
    @State private var isConfirmed: Bool
    @State private var errorMessage: String?

    init(room: RoomModel, existing: Obstacle?) {
        self.room = room
        self.existing = existing
        let center = room.editor.layout.center
        _label = State(initialValue: existing?.label ?? "Obstacle")
        _width = State(initialValue: twoDecimals(existing?.widthM ?? 1))
        _depth = State(initialValue: twoDecimals(existing?.depthM ?? 0.8))
        _bottom = State(initialValue: twoDecimals(existing?.bottomM ?? 0))
        _height = State(initialValue: twoDecimals(existing.map { $0.topM - $0.bottomM } ?? 0.75))
        _x = State(initialValue: twoDecimals(existing?.centerX ?? center.x))
        _z = State(initialValue: twoDecimals(existing?.centerZ ?? center.z))
        _yaw = State(initialValue: String(format: "%.0f", existing?.yawDeg ?? 0))
        _isConfirmed = State(initialValue: existing?.evidence.review == .confirmed)
    }

    var body: some View {
        NavigationStack {
            Form {
                TextField("Label", text: $label)
                HStack {
                    NumberField(label: "Width (m)", text: $width)
                    NumberField(label: "Depth (m)", text: $depth)
                }
                HStack {
                    NumberField(label: "Bottom (m)", text: $bottom)
                    NumberField(label: "Height (m)", text: $height)
                }
                HStack {
                    NumberField(label: "X (m)", text: $x, allowsNegative: true)
                    NumberField(label: "Z (m)", text: $z, allowsNegative: true)
                    NumberField(label: "Yaw°", text: $yaw, allowsNegative: true)
                }
                Toggle(isOn: $isConfirmed) {
                    Text(isConfirmed ? "Status: CONFIRMED" : "Status: PROPOSED")
                        .foregroundStyle(isConfirmed ? Color.successText : Color(hex: 0xFBBF24))
                }
                if let errorMessage {
                    Text(errorMessage).foregroundStyle(Color.errorText)
                }
                if let existing {
                    Button("Delete", role: .destructive) {
                        room.edit { $0.removeObstacle(existing.id) }
                        dismiss()
                    }
                }
            }
            .navigationTitle(existing == nil ? "Add Obstacle" : "Edit Obstacle")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save", action: save)
                }
            }
        }
    }

    private func save() {
        guard let widthM = number(from: width), widthM > 0,
              let depthM = number(from: depth), depthM > 0,
              let heightM = number(from: height), heightM > 0,
              let bottomM = number(from: bottom), bottomM >= 0,
              let centerX = number(from: x),
              let centerZ = number(from: z),
              let yawDeg = number(from: yaw)
        else {
            errorMessage = "Enter valid positive dimensions and finite coordinates."
            return
        }
        let name = label.trimmingCharacters(in: .whitespacesAndNewlines)
        let obstacle = Obstacle(
            id: existing?.id ?? "obs-\(shortId())",
            label: name.isEmpty ? "Obstacle" : name,
            centerX: centerX,
            centerZ: centerZ,
            yawDeg: yawDeg,
            widthM: widthM,
            depthM: depthM,
            bottomM: bottomM,
            topM: bottomM + heightM,
            evidence: Evidence(
                source: existing?.evidence.source ?? .userMeasured,
                review: isConfirmed ? .confirmed : .proposed,
                uncertaintyM: existing?.evidence.uncertaintyM ?? 0.02
            ),
            category: existing?.category,
            colorHex: existing?.colorHex,
            disposition: existing?.disposition ?? .present
        )
        if existing == nil {
            room.edit { $0.addObstacle(obstacle) }
        } else {
            room.edit { $0.updateObstacle(obstacle) }
        }
        dismiss()
    }
}
