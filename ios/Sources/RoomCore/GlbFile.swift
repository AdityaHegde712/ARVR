import Foundation
import simd

public struct ModelLoadError: LocalizedError, Equatable {
    public let message: String
    public var errorDescription: String? { message }

    public init(_ message: String) {
        self.message = message
    }
}

/// A GLB 2.0 file: its glTF document and the binary data the document points into.
public struct GlbFile {
    private static let magic: UInt32 = 0x4654_6C67 // "glTF"
    private static let jsonChunk: UInt32 = 0x4E4F_534A // "JSON"
    private static let binaryChunk: UInt32 = 0x004E_4942 // "BIN"
    private static let prefixBytes = 20 // file header (12) + first chunk header (8)

    public let document: GltfDocument
    private let binary: Data

    public init(_ data: Data) throws {
        let jsonEnd = try Self.validateHeader(data)
        // Data slices keep the indices of the file, so everything here starts at startIndex.
        let start = data.startIndex
        var json = data[(start + Self.prefixBytes)..<(start + jsonEnd)]
        while json.last == 0 { json.removeLast() }
        do {
            document = try JSONDecoder().decode(GltfDocument.self, from: json)
        } catch {
            throw ModelLoadError("Malformed glTF JSON chunk: \(error.localizedDescription)")
        }

        let binaryStart = jsonEnd + 8
        if data.count >= binaryStart, data.uint32(at: jsonEnd + 4) == Self.binaryChunk {
            let length = Int(data.uint32(at: jsonEnd))
            guard length <= data.count - binaryStart else {
                throw ModelLoadError("Invalid GLB: bad binary chunk length \(length)")
            }
            binary = data[(start + binaryStart)..<(start + binaryStart + length)]
        } else {
            binary = Data()
        }
    }

    /// Checks the container and returns the offset at which the JSON chunk ends.
    @discardableResult
    static func validateHeader(_ data: Data) throws -> Int {
        guard data.count >= prefixBytes else {
            throw ModelLoadError("Invalid GLB: only \(data.count) bytes")
        }
        guard data.uint32(at: 0) == magic else {
            throw ModelLoadError("Invalid GLB: missing glTF magic")
        }
        let version = data.uint32(at: 4)
        guard version == 2 else {
            throw ModelLoadError("Invalid GLB: unsupported version \(version)")
        }
        let declaredLength = Int(data.uint32(at: 8))
        guard declaredLength == data.count else {
            throw ModelLoadError("Invalid GLB: declared length \(declaredLength) but got \(data.count) bytes")
        }
        guard data.uint32(at: 16) == jsonChunk else {
            throw ModelLoadError("Invalid GLB: first chunk is not JSON")
        }
        let chunkLength = Int(data.uint32(at: 12))
        guard chunkLength > 0, chunkLength % 4 == 0, chunkLength <= data.count - prefixBytes else {
            throw ModelLoadError("Invalid GLB: bad JSON chunk length \(chunkLength)")
        }
        return prefixBytes + chunkLength
    }

    // MARK: - Binary data

    /// Reads a float accessor as one flat array, `components` values per element.
    public func floats(accessor index: Int, components: Int) throws -> [Float] {
        let accessor = try document.accessor(index)
        let expectedType = components == 2 ? "VEC2" : "VEC3"
        guard accessor.componentType == 5126, accessor.type == expectedType else {
            throw ModelLoadError("Accessor \(index) is not a float \(expectedType)")
        }
        return try readElements(accessor, index, bytesPerElement: components * 4) { bytes, offset, output in
            for component in 0..<components {
                let bits = bytes.loadUnaligned(fromByteOffset: offset + component * 4, as: UInt32.self)
                output.append(Float(bitPattern: UInt32(littleEndian: bits)))
            }
        }
    }

    /// Reads a triangle index accessor.
    public func indices(accessor index: Int) throws -> [UInt32] {
        let accessor = try document.accessor(index)
        guard accessor.type == "SCALAR" else {
            throw ModelLoadError("Accessor \(index) does not hold indices")
        }
        switch accessor.componentType {
        case 5121:
            return try readElements(accessor, index, bytesPerElement: 1) { bytes, offset, output in
                output.append(UInt32(bytes[offset]))
            }
        case 5123:
            return try readElements(accessor, index, bytesPerElement: 2) { bytes, offset, output in
                let value = bytes.loadUnaligned(fromByteOffset: offset, as: UInt16.self)
                output.append(UInt32(UInt16(littleEndian: value)))
            }
        case 5125:
            return try readElements(accessor, index, bytesPerElement: 4) { bytes, offset, output in
                let value = bytes.loadUnaligned(fromByteOffset: offset, as: UInt32.self)
                output.append(UInt32(littleEndian: value))
            }
        default:
            throw ModelLoadError("Accessor \(index) has unsupported index type \(accessor.componentType)")
        }
    }

    /// The embedded PNG or JPEG behind a texture.
    public func imageData(texture index: Int) throws -> Data {
        let texture = try document.texture(index)
        guard let source = texture.source, let viewIndex = try document.image(source).bufferView else {
            throw ModelLoadError("Texture \(index) has no embedded image")
        }
        let view = try document.bufferView(viewIndex)
        let offset = view.byteOffset ?? 0
        guard (0...binary.count).contains(offset), (0...(binary.count - offset)).contains(view.byteLength) else {
            throw ModelLoadError("Buffer view \(viewIndex) is out of range")
        }
        return Data(binary.dropFirst(offset).prefix(view.byteLength))
    }

    private func readElements<Value>(
        _ accessor: GltfDocument.Accessor,
        _ index: Int,
        bytesPerElement: Int,
        read: (UnsafeRawBufferPointer, Int, inout [Value]) -> Void
    ) throws -> [Value] {
        guard let viewIndex = accessor.bufferView else {
            throw ModelLoadError("Accessor \(index) has no data")
        }
        let view = try document.bufferView(viewIndex)
        let viewOffset = view.byteOffset ?? 0
        let accessorOffset = accessor.byteOffset ?? 0
        let stride = view.byteStride ?? bytesPerElement
        // Each number is checked by itself first, so the sum below cannot overflow.
        let valid = 0...binary.count
        guard valid.contains(viewOffset), valid.contains(accessorOffset), valid.contains(accessor.count),
              valid.contains(stride), stride >= bytesPerElement,
              viewOffset + accessorOffset + max(accessor.count - 1, 0) * stride + bytesPerElement <= binary.count
        else {
            throw ModelLoadError("Accessor \(index) is out of range")
        }

        var output: [Value] = []
        output.reserveCapacity(accessor.count * bytesPerElement / MemoryLayout<Value>.size)
        binary.withUnsafeBytes { bytes in
            for element in 0..<accessor.count {
                read(bytes, viewOffset + accessorOffset + element * stride, &output)
            }
        }
        return output
    }
}

extension Data {
    fileprivate func uint32(at offset: Int) -> UInt32 {
        withUnsafeBytes { UInt32(littleEndian: $0.loadUnaligned(fromByteOffset: offset, as: UInt32.self)) }
    }
}

// MARK: - Bounds

extension GlbFile {
    /// The size of the model in metres, in its own root space. Uses the min and max that glTF stores
    /// for every POSITION accessor and rounds outwards, so the box is never too small.
    public func bounds() throws -> ModelBounds {
        var low = SIMD3<Double>(repeating: .infinity)
        var high = SIMD3<Double>(repeating: -.infinity)

        for instance in try document.meshInstances() {
            for primitive in instance.mesh.primitives {
                guard let position = primitive.attributes["POSITION"] else {
                    throw ModelLoadError("A mesh primitive is missing its POSITION attribute")
                }
                let accessor = try document.accessor(position)
                guard let min = accessor.min, let max = accessor.max, min.count == 3, max.count == 3,
                      zip(min, max).allSatisfy({ $0 <= $1 })
                else {
                    throw ModelLoadError("Accessor \(position) has no valid min and max")
                }
                for x in [min[0], max[0]] {
                    for y in [min[1], max[1]] {
                        for z in [min[2], max[2]] {
                            let point = instance.transform * SIMD4(x, y, z, 1)
                            let corner = SIMD3(point.x, point.y, point.z) / point.w
                            guard corner.x.isFinite, corner.y.isFinite, corner.z.isFinite else {
                                throw ModelLoadError("Accessor \(position) has a non-finite corner")
                            }
                            low = simd_min(low, corner)
                            high = simd_max(high, corner)
                        }
                    }
                }
            }
        }
        guard low.x <= high.x else {
            throw ModelLoadError("No mesh bounds found in the active scene")
        }
        return ModelBounds(
            minX: Self.roundedDown(low.x),
            minY: Self.roundedDown(low.y),
            minZ: Self.roundedDown(low.z),
            maxX: Self.roundedUp(high.x),
            maxY: Self.roundedUp(high.y),
            maxZ: Self.roundedUp(high.z)
        )
    }

    private static func roundedDown(_ value: Double) -> Float {
        let rounded = Float(value)
        return Double(rounded) > value ? rounded.nextDown : rounded
    }

    private static func roundedUp(_ value: Double) -> Float {
        let rounded = Float(value)
        return Double(rounded) < value ? rounded.nextUp : rounded
    }
}
