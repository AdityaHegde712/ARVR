import RoomCore
import SceneKit
import UIKit

/// Builds a SceneKit node from a GLB in metres, with no scaling and without the lights some of the
/// models contain. Covers what the catalog models use: triangles, PBR materials, embedded images and
/// KHR_texture_transform. Transmission is approximated with transparency.
func modelNode(from file: GlbFile) throws -> SCNNode {
    var builder = ModelNodeBuilder(file: file)
    return try builder.build()
}

private struct ModelNodeBuilder {
    let file: GlbFile
    private var images: [Int: UIImage] = [:]
    private var materials: [Int: SCNMaterial] = [:]

    init(file: GlbFile) {
        self.file = file
    }

    mutating func build() throws -> SCNNode {
        let root = SCNNode()
        for instance in try file.document.meshInstances() {
            for primitive in instance.mesh.primitives {
                let node = SCNNode(geometry: try geometry(primitive))
                node.simdTransform = simd_float4x4(
                    simd_float4(instance.transform.columns.0),
                    simd_float4(instance.transform.columns.1),
                    simd_float4(instance.transform.columns.2),
                    simd_float4(instance.transform.columns.3)
                )
                root.addChildNode(node)
            }
        }
        return root
    }

    private mutating func geometry(_ primitive: GltfDocument.Primitive) throws -> SCNGeometry {
        guard primitive.mode ?? 4 == 4 else {
            throw ModelLoadError("This model uses a primitive type that is not supported")
        }
        guard let position = primitive.attributes["POSITION"] else {
            throw ModelLoadError("A mesh primitive is missing its POSITION attribute")
        }
        let vertices = try file.floats(accessor: position, components: 3)
        let vertexCount = vertices.count / 3
        var sources = [source(vertices, .vertex, components: 3)]
        if let normal = primitive.attributes["NORMAL"] {
            sources.append(source(try file.floats(accessor: normal, components: 3), .normal, components: 3))
        }
        // SceneKit numbers its mapping channels in the order of these sources.
        for name in ["TEXCOORD_0", "TEXCOORD_1"] {
            guard let accessor = primitive.attributes[name] else { break }
            sources.append(source(try file.floats(accessor: accessor, components: 2), .texcoord, components: 2))
        }
        guard sources.allSatisfy({ $0.vectorCount == vertexCount }) else {
            throw ModelLoadError("A mesh primitive has attributes of different lengths")
        }

        let indices = try primitive.indices.map { try file.indices(accessor: $0) } ?? Array(0..<UInt32(vertexCount))
        guard indices.allSatisfy({ Int($0) < vertexCount }) else {
            throw ModelLoadError("A mesh primitive has an index without a vertex")
        }
        let geometry = SCNGeometry(
            sources: sources,
            elements: [SCNGeometryElement(indices: indices, primitiveType: .triangles)]
        )
        geometry.materials = [try primitive.material.map { try material($0) } ?? SCNMaterial()]
        return geometry
    }

    private func source(
        _ values: [Float],
        _ semantic: SCNGeometrySource.Semantic,
        components: Int
    ) -> SCNGeometrySource {
        SCNGeometrySource(
            data: values.withUnsafeBytes { Data($0) },
            semantic: semantic,
            vectorCount: values.count / components,
            usesFloatComponents: true,
            componentsPerVector: components,
            bytesPerComponent: MemoryLayout<Float>.size,
            dataOffset: 0,
            dataStride: components * MemoryLayout<Float>.size
        )
    }

    private mutating func material(_ index: Int) throws -> SCNMaterial {
        if let material = materials[index] { return material }
        let gltf = try file.document.material(index)
        let pbr = gltf.pbrMetallicRoughness
        let material = SCNMaterial()
        material.lightingModel = .physicallyBased
        material.isDoubleSided = gltf.doubleSided ?? false

        let factor = pbr?.baseColorFactor ?? [1, 1, 1, 1]
        guard factor.count == 4 else { throw ModelLoadError("Material \(index) has an invalid colour") }
        var surface = ""
        if let texture = pbr?.baseColorTexture {
            try apply(texture, to: material.diffuse)
            // SceneKit cannot multiply a texture with a colour before lighting, so a shader does it.
            surface += String(format: "_surface.diffuse *= float4(%f, %f, %f, %f);\n", locale: posix,
                              factor[0], factor[1], factor[2], factor[3])
        } else {
            material.diffuse.contents = linearColor(factor[0], factor[1], factor[2], factor[3])
        }

        // glTF keeps roughness in green and metalness in blue of one image.
        let metallic: Double = pbr?.metallicFactor ?? 1
        let roughness: Double = pbr?.roughnessFactor ?? 1
        material.metalness.contents = metallic
        material.roughness.contents = roughness
        if let texture = pbr?.metallicRoughnessTexture {
            try apply(texture, to: material.metalness)
            material.metalness.textureComponents = .blue
            material.metalness.intensity = CGFloat(metallic)
            try apply(texture, to: material.roughness)
            material.roughness.textureComponents = .green
            material.roughness.intensity = CGFloat(roughness)
        }
        if let texture = gltf.normalTexture {
            try apply(texture, to: material.normal)
            material.normal.intensity = CGFloat(texture.scale ?? 1)
        }
        if let texture = gltf.occlusionTexture {
            try apply(texture, to: material.ambientOcclusion)
            material.ambientOcclusion.textureComponents = .red
        }
        if let glow = gltf.emissiveFactor, glow.count == 3, let strongest = glow.max(), strongest > 0 {
            if let texture = gltf.emissiveTexture {
                try apply(texture, to: material.emission)
                material.emission.intensity = CGFloat(strongest)
            } else {
                material.emission.contents = linearColor(glow[0], glow[1], glow[2], 1)
            }
        }

        switch gltf.alphaMode {
        case "BLEND":
            material.blendMode = .alpha
        case "MASK":
            material.blendMode = .replace
            surface += String(format: "if (_surface.diffuse.a < %f) { discard_fragment(); }\n", locale: posix,
                              gltf.alphaCutoff ?? 0.5)
        default:
            material.blendMode = .replace
        }
        if let transmission = gltf.extensions?.transmission?.transmissionFactor, transmission > 0 {
            material.blendMode = .alpha
            material.transparency = CGFloat(1 - 0.7 * min(transmission, 1))
        }
        if !surface.isEmpty {
            material.shaderModifiers = [.surface: surface]
        }
        materials[index] = material
        return material
    }

    private mutating func apply(_ info: GltfDocument.TextureInfo, to property: SCNMaterialProperty) throws {
        property.contents = try image(texture: info.index)
        property.mappingChannel = info.texCoordSet
        property.mipFilter = .linear

        let sampler = try file.document.texture(info.index).sampler.map { try file.document.sampler($0) }
        property.wrapS = wrapMode(sampler?.wrapS)
        property.wrapT = wrapMode(sampler?.wrapT)

        if let transform = info.transform {
            let offset = transform.offset ?? [0, 0]
            let scale = transform.scale ?? [1, 1]
            guard offset.count == 2, scale.count == 2 else {
                throw ModelLoadError("Texture \(info.index) has an invalid transform")
            }
            // Translation * rotation * scale. The GLSL snippet in the KHR_texture_transform text turns
            // the other way than its own example and than three.js. This follows the example.
            let cosine = cos(transform.rotation ?? 0)
            let sine = sin(transform.rotation ?? 0)
            property.contentsTransform = SCNMatrix4(simd_float4x4(
                simd_float4(Float(cosine * scale[0]), Float(-sine * scale[0]), 0, 0),
                simd_float4(Float(sine * scale[1]), Float(cosine * scale[1]), 0, 0),
                simd_float4(0, 0, 1, 0),
                simd_float4(Float(offset[0]), Float(offset[1]), 0, 1)
            ))
        }
    }

    private mutating func image(texture index: Int) throws -> UIImage {
        if let image = images[index] { return image }
        guard let image = UIImage(data: try file.imageData(texture: index)) else {
            throw ModelLoadError("Texture \(index) could not be read")
        }
        images[index] = image
        return image
    }

    private func wrapMode(_ value: Int?) -> SCNWrapMode {
        switch value {
        case 33071: return .clamp
        case 33648: return .mirror
        default: return .repeat
        }
    }
}

/// Shader source needs a decimal point whatever the phone's language is.
private let posix = Locale(identifier: "en_US_POSIX")

/// glTF colour factors are linear, not sRGB.
private func linearColor(_ red: Double, _ green: Double, _ blue: Double, _ alpha: Double) -> UIColor {
    let space = CGColorSpace(name: CGColorSpace.linearSRGB)!
    let components = [red, green, blue, alpha].map { CGFloat($0) }
    return UIColor(cgColor: CGColor(colorSpace: space, components: components)!)
}
