import Foundation
import RoomCore
import SceneKit
import SwiftUI

/// The state behind the room screen: the editor, the saved file and the loaded 3D models.
@MainActor
final class RoomModel: ObservableObject {
    let editor: RoomEditor
    let catalog: FurnitureCatalog
    /// One 3D model per catalog id. Placements show clones of it.
    @Published private(set) var modelNodes: [String: SCNNode] = [:]
    /// Something the user has to know that no open dialog is showing.
    @Published var notice: String?
    private var loadingIds = Set<String>()

    init() {
        let folder = Self.makeDataFolder()
        catalog = FurnitureCatalog(
            bundledDirectory: Bundle.main.bundleURL.appendingPathComponent("models"),
            cache: GlbDiskCache(directory: folder.appendingPathComponent("remote-models"))
        )

        let storage = RoomStorage(file: folder.appendingPathComponent("room.json"))
        let saved = Self.loadRoom(from: storage)
        var reportSaveError: (Error) -> Void = { _ in }
        editor = RoomEditor(
            layout: saved.layout,
            // As on Android: the app never promises that furniture fits, it only warns.
            evaluator: SweptFitEvaluator(clearEnabled: false),
            onCommit: { layout in
                do {
                    try storage.save(layout)
                } catch {
                    reportSaveError(error)
                }
            }
        )
        notice = saved.notice
        reportSaveError = { [weak self] error in
            self?.notice = "This room could not be saved: \(error.localizedDescription)"
        }
    }

    /// Runs a change on the editor and redraws the screen.
    @discardableResult
    func edit<Result>(_ change: (RoomEditor) -> Result) -> Result {
        objectWillChange.send()
        return change(editor)
    }

    // MARK: - Furniture

    /// Adds a catalog model to the room, at its real size.
    func place(_ model: FurnitureModel) async throws {
        let data = try await catalog.data(for: model.id)
        let loaded = try await Self.load(data)
        modelNodes[model.id] = loaded.node
        edit { $0.placeModel(id: model.id, bounds: loaded.bounds, assetSha256: loaded.sha256) }
    }

    /// Loads the furniture of a saved room. Until a model is there, a box of its size stands in for it.
    func loadMissingModels() async {
        for id in Set(editor.layout.placements.map(\.modelId))
        where modelNodes[id] == nil && loadingIds.insert(id).inserted {
            defer { loadingIds.remove(id) }
            do {
                modelNodes[id] = try await Self.load(try await catalog.data(for: id)).node
            } catch {
                notice = "Some furniture is shown as a box. \(error.localizedDescription)"
            }
        }
    }

    /// The node is handed over once it is finished, so only one thread ever uses it.
    private struct LoadedModel: @unchecked Sendable {
        let node: SCNNode
        let bounds: ModelBounds
        let sha256: String
    }

    private static func load(_ data: Data) async throws -> LoadedModel {
        try await Task.detached(priority: .userInitiated) {
            let file = try GlbFile(data)
            return LoadedModel(node: try modelNode(from: file), bounds: try file.bounds(), sha256: sha256Hex(data))
        }.value
    }

    // MARK: - Files

    /// Room and downloads stay on this phone, like Android's no-backup folder.
    private static func makeDataFolder() -> URL {
        var folder = URL.applicationSupportDirectory.appendingPathComponent("ARVR", isDirectory: true)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? folder.setResourceValues(values)
        return folder
    }

    private static func loadRoom(from storage: RoomStorage) -> (layout: RoomLayout, notice: String?) {
        guard FileManager.default.fileExists(atPath: storage.file.path) else { return (.placeholder, nil) }
        do {
            return (try storage.load(), nil)
        } catch {
            // The next save would overwrite a room that a newer version may still be able to open.
            let kept = (try? storage.setAside()).map { " It was kept as \($0.lastPathComponent)." } ?? ""
            return (.placeholder, "Your saved room could not be opened.\(kept) \(error.localizedDescription)")
        }
    }
}
