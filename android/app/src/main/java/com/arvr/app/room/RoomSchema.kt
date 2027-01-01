package com.arvr.app.room

import kotlinx.serialization.Serializable

/**
 * Current supported schema version for persisted [RoomLayout] JSON documents.
 */
const val CURRENT_ROOM_SCHEMA_VERSION: Int = 1

@Serializable
data class RoomLayout(
    val schemaVersion: Int,
    val id: String,
    val name: String,
    val revision: Long,
    val corners: List<Corner>,
    val walls: List<Wall>,
    val ceilingHeight: Measured,
    val openings: List<Opening>,
    val obstacles: List<Obstacle>,
    val placements: List<Placement>,
    val observedFloor: List<Polygon>,
    val scale: ScaleEvidence,
    val reconstruction: ReconstructionRef? = null,
    val unknownPatches: List<Polygon> = emptyList(),
)

@Serializable
data class Corner(
    val id: String,
    val x: Float,
    val z: Float,
)

@Serializable
data class Wall(
    val id: String,
    val startCornerId: String,
    val endCornerId: String,
    val evidence: Evidence,
)

@Serializable
data class Evidence(
    val source: Source,
    val review: Review,
    val uncertaintyM: Float? = null,
)

@Serializable
enum class Source {
    USER_MEASURED,
    PHOTO_OBSERVED,
    MODEL_INFERRED,
}

@Serializable
enum class Review {
    PROPOSED,
    CONFIRMED,
}

@Serializable
data class Measured(
    val valueM: Float,
    val evidence: Evidence,
)

@Serializable
data class Opening(
    val id: String,
    val wallId: String,
    val kind: OpeningKind,
    val offsetM: Float,
    val widthM: Float,
    val sillM: Float,
    val heightM: Float,
    val swing: Swing? = null,
    val evidence: Evidence,
)

@Serializable
enum class OpeningKind {
    DOOR,
    WINDOW,
    PASSAGE,
}

@Serializable
data class Swing(
    val hingeSide: HingeSide,
    val opensInto: OpensInto,
    val maxAngleDeg: Float,
)

@Serializable
enum class HingeSide {
    START,
    END,
}

@Serializable
enum class OpensInto {
    ROOM,
    OUTSIDE,
}

@Serializable
enum class ObstacleCategory {
    BED,
    DESK,
    SEAT,
    STORAGE,
    OTHER,
}

@Serializable
enum class ObstacleDisposition {
    PRESENT,
    PLANNED_REMOVAL,
}

@Serializable
data class Obstacle(
    val id: String,
    val label: String,
    val centerX: Float,
    val centerZ: Float,
    val yawDeg: Float,
    val widthM: Float,
    val depthM: Float,
    val bottomM: Float,
    val topM: Float,
    val evidence: Evidence,
    val category: ObstacleCategory? = null,
    val colorHex: String? = null,
    val disposition: ObstacleDisposition = ObstacleDisposition.PRESENT,
)

@Serializable
data class Placement(
    val id: String,
    val modelId: String,
    val x: Float,
    val z: Float,
    val elevationM: Float,
    val yawDeg: Float,
    val bounds: ModelBounds,
    val assetSha256: String,
)

@Serializable
data class ModelBounds(
    val minX: Float,
    val minY: Float,
    val minZ: Float,
    val maxX: Float,
    val maxY: Float,
    val maxZ: Float,
)

@Serializable
data class ScaleEvidence(
    val calibration: ReferenceLength? = null,
    val verification: ReferenceLength? = null,
    val verificationErrorM: Float? = null,
)

@Serializable
data class ReferenceLength(
    val label: String,
    val lengthM: Float,
    val evidence: Evidence,
)

@Serializable
data class ReconstructionRef(
    val jobId: String,
    val codeCommit: String,
    val modelId: String,
    val weightRevision: String,
    val weightSha256: String,
    val containerDigest: String? = null,
)

@Serializable
data class Polygon(
    val vertices: List<Corner>,
)

@Serializable
data class ShellBounds(
    val widthM: Float,
    val lengthM: Float,
    val heightM: Float,
    val yawDeg: Float = 0f,
)

@Serializable
data class RoomProposal(
    val baseRevision: Long,
    val reconstruction: ReconstructionRef,
    val proposedCorners: List<Corner> = emptyList(),
    val proposedWalls: List<Wall> = emptyList(),
    val ceilingHeight: Measured? = null,
    val proposedOpenings: List<Opening> = emptyList(),
    val proposedObstacles: List<Obstacle> = emptyList(),
    val proposedObservedFloor: List<Polygon> = emptyList(),
    val rejectedPhotoIndices: List<Int> = emptyList(),
    val shellBounds: ShellBounds? = null,
)

@Serializable
enum class FitVerdict {
    CLEAR,
    CAUTION,
    BLOCKED,
}

@Serializable
data class FitResult(
    val verdict: FitVerdict,
    val reasons: List<String>,
)
