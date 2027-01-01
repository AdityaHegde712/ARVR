import RoomCore
import SwiftUI

extension Color {
    /// 0xRRGGBB, the same values as in the Android app.
    init(hex: UInt32, opacity: Double = 1) {
        self.init(
            .sRGB,
            red: Double((hex >> 16) & 0xFF) / 255,
            green: Double((hex >> 8) & 0xFF) / 255,
            blue: Double(hex & 0xFF) / 255,
            opacity: opacity
        )
    }

    static let screenBackground = Color(hex: 0x0F131A)
    static let hudBackground = Color(hex: 0x101318, opacity: 0.8)
    static let hudBorder = Color(hex: 0x2B3240)
    static let hudText = Color(hex: 0xF3F5F8)
    static let muted = Color(hex: 0xA7B0BE)
    static let accentBlue = Color(hex: 0x4F8CFF)
    static let errorText = Color(hex: 0xFF8A80)
    static let infoText = Color(hex: 0x93C5FD)
    static let successText = Color(hex: 0x4ADE80)
    static let warningText = Color(hex: 0xFCD34D)
}

/// A number field with its label above it, for the room and obstacle forms.
struct NumberField: View {
    let label: String
    @Binding var text: String
    /// The decimal pad has no minus key.
    var allowsNegative = false

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label)
                .font(.caption)
                .foregroundStyle(Color.muted)
            TextField(label, text: $text)
                .keyboardType(allowsNegative ? .numbersAndPunctuation : .decimalPad)
        }
    }
}

/// Reads a typed number. Some keyboards only offer a decimal comma.
func number(from text: String) -> Float? {
    let plain = text.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: ",", with: ".")
    guard let value = Float(plain), value.isFinite else { return nil }
    return value
}

func twoDecimals(_ value: Float) -> String {
    String(format: "%.2f", value)
}
