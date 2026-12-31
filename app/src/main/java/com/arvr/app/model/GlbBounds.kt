package com.arvr.app.model

import com.arvr.app.room.ModelBounds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import kotlin.math.sqrt

class GlbBoundsException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * Extracts conservative root-space [ModelBounds] from a GLB 2.0 container
 * by composing node transforms across the active scene graph in Double precision.
 */
object GlbBounds {
    private const val CHUNK_LENGTH_OFFSET = 12
    private const val JSON_PAYLOAD_OFFSET = 20

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Parses [bytes] as a GLB 2.0 binary and returns the union of all transformed
     * POSITION accessor bounding boxes in the active scene (or scene 0).
     */
    fun extract(bytes: ByteArray): ModelBounds {
        try {
            GlbHeader.validate(bytes)
        } catch (e: ModelLoadException) {
            throw GlbBoundsException(e.message ?: "Invalid GLB container", e)
        }

        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val chunkLength = header.getInt(CHUNK_LENGTH_OFFSET)
        val jsonText = String(bytes, JSON_PAYLOAD_OFFSET, chunkLength, StandardCharsets.UTF_8)
            .trimEnd('\u0000', ' ', '\t', '\r', '\n')
        return extractFromJson(jsonText)
    }

    /**
     * Computes root-space [ModelBounds] directly from a glTF 2.0 JSON document.
     */
    fun extractFromJson(jsonText: String): ModelBounds {
        val root = try {
            json.parseToJsonElement(jsonText).jsonObject
        } catch (e: Exception) {
            throw GlbBoundsException("Malformed glTF JSON chunk: ${e.message}", e)
        }

        val scenes = root["scenes"]?.asArrayOrFail("scenes")
            ?: throw GlbBoundsException("glTF document is missing 'scenes'")
        val sceneIndex = root["scene"]?.jsonPrimitive?.intOrNull ?: 0
        if (sceneIndex !in scenes.indices) {
            throw GlbBoundsException("Active scene index $sceneIndex is out of range (0 until ${scenes.size})")
        }
        val rootNodeIndices = scenes[sceneIndex].jsonObject["nodes"]?.asArrayOrFail("scenes[$sceneIndex].nodes")
            ?: throw GlbBoundsException("Scene $sceneIndex is missing 'nodes'")

        val nodes = root["nodes"]?.asArrayOrFail("nodes") ?: JsonArray(emptyList())
        val meshes = root["meshes"]?.asArrayOrFail("meshes") ?: JsonArray(emptyList())
        val accessors = root["accessors"]?.asArrayOrFail("accessors") ?: JsonArray(emptyList())

        val acc = BoundsAccumulator()
        val visiting = mutableSetOf<Int>()
        val identity = identityMatrix()

        for (elem in rootNodeIndices) {
            val nodeIdx = elem.jsonPrimitive.intOrNull
                ?: throw GlbBoundsException("Non-integer node index in scene $sceneIndex: $elem")
            traverseNode(nodeIdx, identity, nodes, meshes, accessors, visiting, acc)
        }

        if (!acc.hasBounds) {
            throw GlbBoundsException("No mesh primitive POSITION bounds found in active scene $sceneIndex")
        }
        return acc.toModelBounds()
    }

    private fun traverseNode(
        nodeIdx: Int,
        parentMatrix: DoubleArray,
        nodes: JsonArray,
        meshes: JsonArray,
        accessors: JsonArray,
        visiting: MutableSet<Int>,
        acc: BoundsAccumulator,
    ) {
        if (nodeIdx !in nodes.indices) {
            throw GlbBoundsException("Node index $nodeIdx out of range (0 until ${nodes.size})")
        }
        if (!visiting.add(nodeIdx)) {
            throw GlbBoundsException("Cycle detected in glTF node hierarchy at node $nodeIdx")
        }

        try {
            val node = nodes[nodeIdx].jsonObject
            val localMatrix = readNodeLocalMatrix(node, nodeIdx)
            val worldMatrix = multiply4x4(parentMatrix, localMatrix)

            node["mesh"]?.jsonPrimitive?.intOrNull?.let { meshIdx ->
                if (meshIdx !in meshes.indices) {
                    throw GlbBoundsException("Mesh index $meshIdx on node $nodeIdx out of range")
                }
                accumulateMeshBounds(meshes[meshIdx].jsonObject, meshIdx, accessors, worldMatrix, acc)
            }

            node["children"]?.asArrayOrFail("nodes[$nodeIdx].children")?.forEach { childElem ->
                val childIdx = childElem.jsonPrimitive.intOrNull
                    ?: throw GlbBoundsException("Non-integer child index on node $nodeIdx: $childElem")
                traverseNode(childIdx, worldMatrix, nodes, meshes, accessors, visiting, acc)
            }
        } finally {
            visiting.remove(nodeIdx)
        }
    }

    private fun accumulateMeshBounds(
        mesh: JsonObject,
        meshIdx: Int,
        accessors: JsonArray,
        worldMatrix: DoubleArray,
        acc: BoundsAccumulator,
    ) {
        val primitives = mesh["primitives"]?.asArrayOrFail("meshes[$meshIdx].primitives")
            ?: throw GlbBoundsException("Mesh $meshIdx is missing 'primitives'")

        primitives.forEachIndexed { primIdx, primElem ->
            val prim = primElem.jsonObject
            val posIdx = prim["attributes"]?.jsonObject?.get("POSITION")?.jsonPrimitive?.intOrNull
                ?: throw GlbBoundsException("Mesh $meshIdx primitive $primIdx is missing POSITION attribute")
            if (posIdx !in accessors.indices) {
                throw GlbBoundsException("POSITION accessor index $posIdx out of range")
            }

            val accessor = accessors[posIdx].jsonObject
            val min = readVec3(accessor["min"], "accessors[$posIdx].min")
            val max = readVec3(accessor["max"], "accessors[$posIdx].max")
            for (axis in 0..2) {
                if (min[axis] > max[axis]) {
                    throw GlbBoundsException("Accessor $posIdx has min[$axis] (${min[axis]}) > max[$axis] (${max[axis]})")
                }
            }

            // Transform all 8 local AABB corners into model-root space.
            val xs = doubleArrayOf(min[0], max[0])
            val ys = doubleArrayOf(min[1], max[1])
            val zs = doubleArrayOf(min[2], max[2])
            for (x in xs) {
                for (y in ys) {
                    for (z in zs) {
                        val tx = worldMatrix[0] * x + worldMatrix[4] * y + worldMatrix[8] * z + worldMatrix[12]
                        val ty = worldMatrix[1] * x + worldMatrix[5] * y + worldMatrix[9] * z + worldMatrix[13]
                        val tz = worldMatrix[2] * x + worldMatrix[6] * y + worldMatrix[10] * z + worldMatrix[14]
                        val tw = worldMatrix[3] * x + worldMatrix[7] * y + worldMatrix[11] * z + worldMatrix[15]
                        if (!tx.isFinite() || !ty.isFinite() || !tz.isFinite() || !tw.isFinite() || tw == 0.0) {
                            throw GlbBoundsException("Non-finite transformed corner on mesh $meshIdx primitive $primIdx")
                        }
                        acc.include(tx / tw, ty / tw, tz / tw)
                    }
                }
            }
        }
    }

    private fun readNodeLocalMatrix(node: JsonObject, nodeIdx: Int): DoubleArray {
        node["matrix"]?.let { matrixElem ->
            val arr = matrixElem.asArrayOrFail("nodes[$nodeIdx].matrix")
            if (arr.size != 16) {
                throw GlbBoundsException("nodes[$nodeIdx].matrix must have 16 elements, got ${arr.size}")
            }
            val m = DoubleArray(16) { i ->
                val v = arr[i].jsonPrimitive.doubleOrNull
                    ?: throw GlbBoundsException("Non-numeric value in nodes[$nodeIdx].matrix[$i]")
                if (!v.isFinite()) {
                    throw GlbBoundsException("Non-finite value in nodes[$nodeIdx].matrix[$i]: $v")
                }
                v
            }
            return m
        }

        val t = node["translation"]?.let { readVec3(it, "nodes[$nodeIdx].translation") } ?: doubleArrayOf(0.0, 0.0, 0.0)
        val s = node["scale"]?.let { readVec3(it, "nodes[$nodeIdx].scale") } ?: doubleArrayOf(1.0, 1.0, 1.0)
        val r = node["rotation"]?.let { readVec4(it, "nodes[$nodeIdx].rotation") } ?: doubleArrayOf(0.0, 0.0, 0.0, 1.0)

        val qNorm = sqrt(r[0] * r[0] + r[1] * r[1] + r[2] * r[2] + r[3] * r[3])
        if (!qNorm.isFinite() || qNorm <= 0.0) {
            throw GlbBoundsException("Invalid zero/non-finite quaternion on node $nodeIdx")
        }
        val qx = r[0] / qNorm
        val qy = r[1] / qNorm
        val qz = r[2] / qNorm
        val qw = r[3] / qNorm

        val xx = qx * qx
        val yy = qy * qy
        val zz = qz * qz
        val xy = qx * qy
        val xz = qx * qz
        val yz = qy * qz
        val wx = qw * qx
        val wy = qw * qy
        val wz = qw * qz

        // Column-major T * R * S.
        return doubleArrayOf(
            (1.0 - 2.0 * (yy + zz)) * s[0],
            (2.0 * (xy + wz)) * s[0],
            (2.0 * (xz - wy)) * s[0],
            0.0,
            (2.0 * (xy - wz)) * s[1],
            (1.0 - 2.0 * (xx + zz)) * s[1],
            (2.0 * (yz + wx)) * s[1],
            0.0,
            (2.0 * (xz + wy)) * s[2],
            (2.0 * (yz - wx)) * s[2],
            (1.0 - 2.0 * (xx + yy)) * s[2],
            0.0,
            t[0],
            t[1],
            t[2],
            1.0,
        )
    }

    private fun readVec3(element: JsonElement?, label: String): DoubleArray {
        val arr = element?.asArrayOrFail(label) ?: throw GlbBoundsException("Missing $label")
        if (arr.size != 3) {
            throw GlbBoundsException("$label must have length 3, got ${arr.size}")
        }
        return DoubleArray(3) { i ->
            val v = arr[i].jsonPrimitive.doubleOrNull
                ?: throw GlbBoundsException("Non-numeric value at $label[$i]")
            if (!v.isFinite()) {
                throw GlbBoundsException("Non-finite value at $label[$i]: $v")
            }
            v
        }
    }

    private fun readVec4(element: JsonElement, label: String): DoubleArray {
        val arr = element.asArrayOrFail(label)
        if (arr.size != 4) {
            throw GlbBoundsException("$label must have length 4, got ${arr.size}")
        }
        return DoubleArray(4) { i ->
            val v = arr[i].jsonPrimitive.doubleOrNull
                ?: throw GlbBoundsException("Non-numeric value at $label[$i]")
            if (!v.isFinite()) {
                throw GlbBoundsException("Non-finite value at $label[$i]: $v")
            }
            v
        }
    }

    private fun JsonElement.asArrayOrFail(label: String): JsonArray =
        try {
            jsonArray
        } catch (e: IllegalArgumentException) {
            throw GlbBoundsException("Expected JSON array for $label", e)
        }

    private fun identityMatrix(): DoubleArray = doubleArrayOf(
        1.0, 0.0, 0.0, 0.0,
        0.0, 1.0, 0.0, 0.0,
        0.0, 0.0, 1.0, 0.0,
        0.0, 0.0, 0.0, 1.0,
    )

    private fun multiply4x4(a: DoubleArray, b: DoubleArray): DoubleArray {
        val out = DoubleArray(16)
        for (col in 0..3) {
            for (row in 0..3) {
                out[col * 4 + row] =
                    a[0 * 4 + row] * b[col * 4 + 0] +
                    a[1 * 4 + row] * b[col * 4 + 1] +
                    a[2 * 4 + row] * b[col * 4 + 2] +
                    a[3 * 4 + row] * b[col * 4 + 3]
            }
        }
        return out
    }

    private class BoundsAccumulator {
        var hasBounds = false
            private set
        private var minX = Double.POSITIVE_INFINITY
        private var minY = Double.POSITIVE_INFINITY
        private var minZ = Double.POSITIVE_INFINITY
        private var maxX = Double.NEGATIVE_INFINITY
        private var maxY = Double.NEGATIVE_INFINITY
        private var maxZ = Double.NEGATIVE_INFINITY

        fun include(x: Double, y: Double, z: Double) {
            hasBounds = true
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (z < minZ) minZ = z
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
            if (z > maxZ) maxZ = z
        }

        fun toModelBounds(): ModelBounds = ModelBounds(
            minX = roundDownFloat(minX),
            minY = roundDownFloat(minY),
            minZ = roundDownFloat(minZ),
            maxX = roundUpFloat(maxX),
            maxY = roundUpFloat(maxY),
            maxZ = roundUpFloat(maxZ),
        )

        private fun roundDownFloat(value: Double): Float {
            val f = value.toFloat()
            return if (f.toDouble() > value) Math.nextDown(f) else f
        }

        private fun roundUpFloat(value: Double): Float {
            val f = value.toFloat()
            return if (f.toDouble() < value) Math.nextUp(f) else f
        }
    }
}
