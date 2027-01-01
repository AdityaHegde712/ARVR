import RoomCore
import SwiftUI

/// Replaces the shell of the room with a rectangle from tape measurements.
struct RoomSetupForm: View {
    let room: RoomModel
    @Environment(\.dismiss) private var dismiss
    @State private var width: String
    @State private var length: String
    @State private var height: String
    @State private var doorWidth: String
    @State private var checkLength: String
    @State private var wholeFloorObserved: Bool
    @State private var errorMessage: String?

    init(room: RoomModel) {
        self.room = room
        let layout = room.editor.layout
        _width = State(initialValue: twoDecimals(Self.extent(layout.corners.map(\.x)) ?? 4))
        _length = State(initialValue: twoDecimals(Self.extent(layout.corners.map(\.z)) ?? 3))
        _height = State(initialValue: twoDecimals(layout.ceilingHeight.valueM))
        _doorWidth = State(initialValue: twoDecimals(layout.openings.first?.widthM ?? 0.9))
        _checkLength = State(initialValue: layout.scale.verification.map { twoDecimals($0.lengthM) } ?? "")
        _wholeFloorObserved = State(initialValue: !layout.observedFloor.isEmpty)
    }

    private static func extent(_ values: [Float]) -> Float? {
        guard let low = values.min(), let high = values.max() else { return nil }
        return max(high - low, 0.5)
    }

    var body: some View {
        NavigationStack {
            Form {
                NumberField(label: "Width (m)", text: $width)
                NumberField(label: "Length (m)", text: $length)
                NumberField(label: "Ceiling Height (m)", text: $height)
                NumberField(label: "Doorway Width (m, optional)", text: $doorWidth)
                NumberField(label: "Independent Check Length (m, optional)", text: $checkLength)
                Toggle("I added everything on the floor (attest observed)", isOn: $wholeFloorObserved)
                if let errorMessage {
                    Text(errorMessage).foregroundStyle(Color.errorText)
                }
            }
            .navigationTitle("Room Setup")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Apply", action: apply)
                }
            }
        }
    }

    private func apply() {
        guard let widthM = number(from: width), widthM >= 0.5,
              let lengthM = number(from: length), lengthM >= 0.5,
              let heightM = number(from: height), heightM >= 1.5
        else {
            errorMessage = "Enter valid dimensions (W/L >= 0.5m, H >= 1.5m)."
            return
        }
        // Left empty is fine, but a typing mistake must not silently drop the door or the check.
        guard isEmptyOrNumber(doorWidth), isEmptyOrNumber(checkLength) else {
            errorMessage = "Leave the optional fields empty or enter a number."
            return
        }
        room.edit {
            $0.updateRoomDimensions(
                widthM: widthM,
                lengthM: lengthM,
                heightM: heightM,
                doorWidthM: number(from: doorWidth),
                checkLengthM: number(from: checkLength),
                wholeFloorObserved: wholeFloorObserved
            )
        }
        dismiss()
    }

    private func isEmptyOrNumber(_ text: String) -> Bool {
        text.allSatisfy(\.isWhitespace) || (number(from: text) ?? -1) >= 0
    }
}
