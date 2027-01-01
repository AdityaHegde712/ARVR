import Foundation

/// Who made a model, and where its licence can be read.
public struct ModelCredit: Equatable, Sendable {
    public let attribution: String
    public let licenseURL: URL
}

public struct FurnitureModel: Identifiable, Equatable, Sendable {
    public let id: String
    public let name: String
    public let credit: ModelCredit?

    /// The preview image, shared with Android, where resource names cannot contain hyphens.
    public var thumbnailName: String { "thumb_" + id.replacingOccurrences(of: "-", with: "_") }
}

/// All furniture the user can place: the models shipped with the app, then the ones it downloads.
public final class FurnitureCatalog: Sendable {
    private enum Location {
        case bundled(URL)
        case remote(RemoteModelSource)
    }

    public let models: [FurnitureModel]
    private let locations: [String: Location]
    private let cache: GlbDiskCache

    public init(
        bundledDirectory: URL,
        cache: GlbDiskCache,
        remoteSources: [RemoteModelSource] = RemoteModelSource.all
    ) {
        let files = (try? FileManager.default.contentsOfDirectory(at: bundledDirectory, includingPropertiesForKeys: nil))
            ?? []
        var models: [FurnitureModel] = []
        var locations: [String: Location] = [:]
        for file in files.sorted(by: { $0.lastPathComponent < $1.lastPathComponent })
        where file.pathExtension == "glb" && !file.lastPathComponent.hasPrefix("_") {
            let id = file.deletingPathExtension().lastPathComponent
            models.append(FurnitureModel(id: id, name: Self.displayName(id), credit: ModelCredit.bundled[id]))
            locations[id] = .bundled(file)
        }
        for source in remoteSources {
            models.append(FurnitureModel(id: source.id, name: source.name, credit: source.credit))
            locations[source.id] = .remote(source)
        }
        self.models = models
        self.locations = locations
        self.cache = cache
    }

    /// The GLB file, downloaded first if needed.
    public func data(for id: String) async throws -> Data {
        switch locations[id] {
        case .bundled(let file):
            do {
                return try Data(contentsOf: file)
            } catch {
                throw ModelLoadError("Could not read bundled model \(id): \(error.localizedDescription)")
            }
        case .remote(let source):
            return try await cache.data(for: source)
        case nil:
            throw ModelLoadError("Model not found: \(id)")
        }
    }

    /// "glam_velvet_sofa" becomes "Glam Velvet Sofa".
    private static func displayName(_ id: String) -> String {
        id.split(separator: "_").map { $0.prefix(1).uppercased() + String($0.dropFirst()) }.joined(separator: " ")
    }
}

private let ccBy4 = URL(string: "https://creativecommons.org/licenses/by/4.0/legalcode")!
private let cc0 = URL(string: "https://creativecommons.org/publicdomain/zero/1.0/legalcode")!

extension ModelCredit {
    /// The bundled GLBs are unmodified Khronos glTF Sample Assets.
    fileprivate static let bundled = [
        "glam_velvet_sofa": ModelCredit(
            attribution: "Glam Velvet Sofa by Eric Chadwick, © 2021 Wayfair, LLC, CC BY 4.0",
            licenseURL: ccBy4
        ),
        "damask_purple_gold_chair": ModelCredit(
            attribution: "Chair Damask Purplegold by Eric Chadwick, © 2021 Wayfair, CC BY 4.0",
            licenseURL: ccBy4
        ),
        "sheen_chair": ModelCredit(attribution: "Sheen Chair by Eric Chadwick, CC0", licenseURL: cc0),
    ]
}

/// One downloadable GLB, pinned by size and checksum, with the credit its licence requires.
public struct RemoteModelSource: Sendable {
    let id: String
    let name: String
    let url: URL
    let sizeBytes: Int
    let sha256: String
    let credit: ModelCredit

    /// Same files as Android's RemoteModelCatalog.kt: Khronos glTF Sample Assets, pinned to one commit
    /// so they cannot change underneath the checksums. Models are in metres and used unmodified. See
    /// THIRD_PARTY_MODELS.md for the licences.
    public static let all = [
        khronos(
            id: "specular-silk-pouf",
            name: "Silk Pouf",
            file: "SpecularSilkPouf",
            sizeBytes: 4_632_512,
            sha256: "a028bc6a7ac8981044fba414c1de633ac775b53602ad386f8ece74aec81d1006",
            attribution: "Specular Silk Pouf by Eric Chadwick, © 2023 Wayfair, LLC, CC BY 4.0",
            licenseURL: ccBy4
        ),
        khronos(
            id: "punctual-floor-lamp",
            name: "Floor Lamp",
            file: "LightsPunctualLamp",
            sizeBytes: 4_341_320,
            sha256: "b9a95cd0e17dea5284117e54807b49b746960038457a31a0011b9344acc11104",
            attribution: "Lamp with Punctual Lights by DGG, © 2021 DGG, CC BY 4.0",
            licenseURL: ccBy4
        ),
        khronos(
            id: "iridescence-table-lamp",
            name: "Iridescent Table Lamp",
            file: "IridescenceLamp",
            sizeBytes: 4_083_912,
            sha256: "17cfdc79ec9e38fadb28db159734c5f9592ca423977b546e5057e350ba29ff13",
            attribution: "Iridescence Lamp by Eric Chadwick, © 2022 Wayfair, LLC, CC BY 4.0",
            licenseURL: ccBy4
        ),
        khronos(
            id: "diffuse-transmission-plant",
            name: "Potted Plant",
            file: "DiffuseTransmissionPlant",
            sizeBytes: 5_759_100,
            sha256: "1748be8847e24bdd5cb6c5ac2bfd0afe8f11efc4f85091148550555e47c7ee83",
            attribution: "Diffuse Transmission Plant by Eric Chadwick, © 2024 Darmstadt Graphics Group GmbH, "
                + "CC BY 4.0; original model by Rico Cilliers (Poly Haven), CC0",
            licenseURL: ccBy4
        ),
        khronos(
            id: "glass-vase-flowers",
            name: "Glass Vase with Flowers",
            file: "GlassVaseFlowers",
            sizeBytes: 1_819_824,
            sha256: "faa2e19329961652b585cc62132ef50b1d95dca8a6a2fd63409158e680563761",
            attribution: "Glass Vase with Flowers by Eric Chadwick and Rico Cilliers, CC0",
            licenseURL: cc0
        ),
    ]

    private static func khronos(
        id: String,
        name: String,
        file: String,
        sizeBytes: Int,
        sha256: String,
        attribution: String,
        licenseURL: URL
    ) -> RemoteModelSource {
        let base = "https://raw.githubusercontent.com/KhronosGroup/glTF-Sample-Assets/"
            + "6927e3f720516e33929f0361d564a2c075f4b3d2/Models"
        return RemoteModelSource(
            id: id,
            name: name,
            url: URL(string: "\(base)/\(file)/glTF-Binary/\(file).glb")!,
            sizeBytes: sizeBytes,
            sha256: sha256,
            credit: ModelCredit(attribution: attribution, licenseURL: licenseURL)
        )
    }
}
