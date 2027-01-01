import RoomCore
import SwiftUI

/// The list of furniture at the bottom of the room.
struct ModelPicker: View {
    let room: RoomModel
    let onClose: () -> Void
    @State private var loadingId: String?
    @State private var errorMessage: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let errorMessage {
                Text(errorMessage)
                    .font(.footnote)
                    .foregroundStyle(Color.errorText)
            }
            if room.catalog.models.isEmpty {
                Text("No furniture models available.")
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: 0) {
                        ForEach(room.catalog.models, id: \.id) { row($0) }
                    }
                }
                .frame(maxHeight: 320)
            }
            Button("Dismiss", action: onClose)
                .tint(Color.white.opacity(0.7))
                .frame(minHeight: 44)
        }
        .padding(16)
        .hudPanel()
    }

    private func row(_ model: FurnitureModel) -> some View {
        HStack(spacing: 12) {
            thumbnail(model)
            VStack(alignment: .leading, spacing: 2) {
                Text(model.name)
                if model.id == loadingId {
                    Text("Loading…")
                        .font(.caption)
                        .foregroundStyle(.white.opacity(0.7))
                }
                if let credit = model.credit {
                    Text(creditLine(credit))
                        .font(.caption2)
                        .foregroundStyle(.white.opacity(0.7))
                }
            }
            Spacer(minLength: 0)
        }
        .padding(8)
        .contentShape(Rectangle())
        .onTapGesture { place(model) }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
    }

    private func creditLine(_ credit: ModelCredit) -> AttributedString {
        var licence = AttributedString("Licence")
        licence.link = credit.licenseURL
        licence.underlineStyle = .single
        return AttributedString("\(credit.attribution) · ") + licence
    }

    private func thumbnail(_ model: FurnitureModel) -> some View {
        let file = Bundle.main.url(
            forResource: model.thumbnailName,
            withExtension: "webp",
            subdirectory: "drawable-nodpi"
        )
        let image = file.flatMap { UIImage(contentsOfFile: $0.path) }
        return ZStack {
            Color.white.opacity(0.15)
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFit()
            }
        }
        .frame(width: 56, height: 56)
        .clipShape(RoundedRectangle(cornerRadius: 8))
        .accessibilityHidden(true)
    }

    private func place(_ model: FurnitureModel) {
        guard loadingId == nil else { return }
        loadingId = model.id
        errorMessage = nil
        Task {
            do {
                try await room.place(model)
                onClose()
            } catch {
                errorMessage = error.localizedDescription
            }
            loadingId = nil
        }
    }
}
