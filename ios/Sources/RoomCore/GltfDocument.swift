import Foundation
import simd

/// The parts of a glTF 2.0 document this app uses. Everything else is ignored.
public struct GltfDocument: Decodable {
    public struct Scene: Decodable {
        public let nodes: [Int]?
    }

    public struct Node: Decodable {
        public let mesh: Int?
        public let children: [Int]?
        public let matrix: [Double]?
        public let translation: [Double]?
        public let rotation: [Double]?
        public let scale: [Double]?
    }

    public struct Mesh: Decodable {
        public let primitives: [Primitive]
    }

    public struct Primitive: Decodable {
        public let attributes: [String: Int]
        public let indices: Int?
        public let material: Int?
        public let mode: Int?
    }

    public struct Accessor: Decodable {
        public let bufferView: Int?
        public let byteOffset: Int?
        public let componentType: Int
        public let count: Int
        public let type: String
        public let min: [Double]?
        public let max: [Double]?
    }

    public struct BufferView: Decodable {
        public let byteOffset: Int?
        public let byteLength: Int
        public let byteStride: Int?
    }

    public struct Texture: Decodable {
        public let sampler: Int?
        public let source: Int?
    }

    public struct Image: Decodable {
        public let bufferView: Int?
    }

    public struct Sampler: Decodable {
        public let wrapS: Int?
        public let wrapT: Int?
    }

    public struct Material: Decodable {
        public struct MetallicRoughness: Decodable {
            public let baseColorFactor: [Double]?
            public let baseColorTexture: TextureInfo?
            public let metallicFactor: Double?
            public let roughnessFactor: Double?
            public let metallicRoughnessTexture: TextureInfo?
        }

        public struct Extensions: Decodable {
            public struct Transmission: Decodable {
                public let transmissionFactor: Double?
            }

            public let transmission: Transmission?

            enum CodingKeys: String, CodingKey {
                case transmission = "KHR_materials_transmission"
            }
        }

        public let pbrMetallicRoughness: MetallicRoughness?
        public let normalTexture: TextureInfo?
        public let occlusionTexture: TextureInfo?
        public let emissiveTexture: TextureInfo?
        public let emissiveFactor: [Double]?
        public let alphaMode: String?
        public let alphaCutoff: Double?
        public let doubleSided: Bool?
        public let extensions: Extensions?
    }

    public struct TextureInfo: Decodable {
        public struct Transform: Decodable {
            public let offset: [Double]?
            public let rotation: Double?
            public let scale: [Double]?
            public let texCoord: Int?
        }

        public struct Extensions: Decodable {
            public let transform: Transform?

            enum CodingKeys: String, CodingKey {
                case transform = "KHR_texture_transform"
            }
        }

        public let index: Int
        private let texCoord: Int?
        /// How strong a normal map is.
        public let scale: Double?
        private let extensions: Extensions?

        public var transform: Transform? { extensions?.transform }
        public var texCoordSet: Int { transform?.texCoord ?? texCoord ?? 0 }
    }

    private let scene: Int?
    private let scenes: [Scene]?
    private let nodes: [Node]?
    private let meshes: [Mesh]?
    private let accessors: [Accessor]?
    private let bufferViews: [BufferView]?
    private let textures: [Texture]?
    private let images: [Image]?
    private let samplers: [Sampler]?
    private let materials: [Material]?

    public func accessor(_ index: Int) throws -> Accessor { try item(index, of: accessors, "accessor") }
    public func bufferView(_ index: Int) throws -> BufferView { try item(index, of: bufferViews, "bufferView") }
    public func texture(_ index: Int) throws -> Texture { try item(index, of: textures, "texture") }
    public func image(_ index: Int) throws -> Image { try item(index, of: images, "image") }
    public func sampler(_ index: Int) throws -> Sampler { try item(index, of: samplers, "sampler") }
    public func material(_ index: Int) throws -> Material { try item(index, of: materials, "material") }

    private func item<Item>(_ index: Int, of list: [Item]?, _ kind: String) throws -> Item {
        guard let list, list.indices.contains(index) else {
            throw ModelLoadError("glTF \(kind) \(index) is out of range")
        }
        return list[index]
    }

    /// A mesh together with its position in the root space of the model.
    public struct MeshInstance {
        public let mesh: Mesh
        public let transform: simd_double4x4
    }

    /// Every mesh in the active scene.
    public func meshInstances() throws -> [MeshInstance] {
        var instances: [MeshInstance] = []
        var ancestors = Set<Int>()

        func visit(_ index: Int, _ parent: simd_double4x4) throws {
            guard ancestors.insert(index).inserted else {
                throw ModelLoadError("Cycle detected in glTF node hierarchy at node \(index)")
            }
            let node = try item(index, of: nodes, "node")
            let transform = parent * (try node.localTransform())
            if let meshIndex = node.mesh {
                let mesh = try item(meshIndex, of: meshes, "mesh")
                instances.append(MeshInstance(mesh: mesh, transform: transform))
            }
            for child in node.children ?? [] {
                try visit(child, transform)
            }
            ancestors.remove(index)
        }

        for root in try item(scene ?? 0, of: scenes, "scene").nodes ?? [] {
            try visit(root, matrix_identity_double4x4)
        }
        return instances
    }
}

extension GltfDocument.Node {
    fileprivate func localTransform() throws -> simd_double4x4 {
        if let matrix {
            guard matrix.count == 16 else {
                throw ModelLoadError("A glTF node matrix must have 16 numbers, got \(matrix.count)")
            }
            let columns = stride(from: 0, to: 16, by: 4).map {
                SIMD4(matrix[$0], matrix[$0 + 1], matrix[$0 + 2], matrix[$0 + 3])
            }
            return simd_double4x4(columns)
        }

        let translation = self.translation ?? [0, 0, 0]
        let rotation = self.rotation ?? [0, 0, 0, 1]
        let scale = self.scale ?? [1, 1, 1]
        guard translation.count == 3, rotation.count == 4, scale.count == 3 else {
            throw ModelLoadError("A glTF node has a transform of the wrong length")
        }
        let quaternion = simd_quatd(vector: SIMD4(rotation[0], rotation[1], rotation[2], rotation[3]))
        guard quaternion.length > 0, quaternion.length.isFinite else {
            throw ModelLoadError("A glTF node has an invalid rotation")
        }
        var transform = simd_double4x4(quaternion.normalized)
        transform.columns.0 *= scale[0]
        transform.columns.1 *= scale[1]
        transform.columns.2 *= scale[2]
        transform.columns.3 = SIMD4(translation[0], translation[1], translation[2], 1)
        return transform
    }
}
