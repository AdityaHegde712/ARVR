import Foundation

// Same JSON as Android's room/RoomSchema.kt and services/room-recon. Optional values are written as
// explicit nulls, like kotlinx.serialization does there, so both apps produce the same document.

/// Current supported schema version for persisted `RoomLayout` JSON documents.
public let currentRoomSchemaVersion = 1

public struct RoomLayout: Codable, Equatable, Sendable {
    public var schemaVersion: Int
    public var id: String
    public var name: String
    public var revision: Int64
    public var corners: [Corner]
    public var walls: [Wall]
    public var ceilingHeight: Measured
    public var openings: [Opening]
    public var obstacles: [Obstacle]
    public var placements: [Placement]
    public var observedFloor: [Polygon]
    public var scale: ScaleEvidence
    public var reconstruction: ReconstructionRef?
    /// Floor nobody has seen, because something that has been removed stood there.
    public var unknownPatches: [Polygon] = []

    enum CodingKeys: String, CodingKey {
        case schemaVersion, id, name, revision, corners, walls, ceilingHeight, openings, obstacles
        case placements, observedFloor, scale, reconstruction, unknownPatches
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(schemaVersion, forKey: .schemaVersion)
        try container.encode(id, forKey: .id)
        try container.encode(name, forKey: .name)
        try container.encode(revision, forKey: .revision)
        try container.encode(corners, forKey: .corners)
        try container.encode(walls, forKey: .walls)
        try container.encode(ceilingHeight, forKey: .ceilingHeight)
        try container.encode(openings, forKey: .openings)
        try container.encode(obstacles, forKey: .obstacles)
        try container.encode(placements, forKey: .placements)
        try container.encode(observedFloor, forKey: .observedFloor)
        try container.encode(scale, forKey: .scale)
        try container.encode(reconstruction, forKey: .reconstruction)
        try container.encode(unknownPatches, forKey: .unknownPatches)
    }

    /// Stays at the highest number, because a room file may contain any number and overflow would crash.
    mutating func advanceRevision() {
        if revision < .max { revision += 1 }
    }
}

extension RoomLayout {
    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        self.init(
            schemaVersion: try container.decode(Int.self, forKey: .schemaVersion),
            id: try container.decode(String.self, forKey: .id),
            name: try container.decode(String.self, forKey: .name),
            revision: try container.decode(Int64.self, forKey: .revision),
            corners: try container.decode([Corner].self, forKey: .corners),
            walls: try container.decode([Wall].self, forKey: .walls),
            ceilingHeight: try container.decode(Measured.self, forKey: .ceilingHeight),
            openings: try container.decode([Opening].self, forKey: .openings),
            obstacles: try container.decode([Obstacle].self, forKey: .obstacles),
            placements: try container.decode([Placement].self, forKey: .placements),
            observedFloor: try container.decode([Polygon].self, forKey: .observedFloor),
            scale: try container.decode(ScaleEvidence.self, forKey: .scale),
            reconstruction: try container.decodeIfPresent(ReconstructionRef.self, forKey: .reconstruction),
            unknownPatches: try container.decode(forKey: .unknownPatches, orIfLeftOut: [])
        )
    }
}

extension KeyedDecodingContainer {
    /// Older documents leave out fields that were added later, but a null in their place is a broken
    /// document.
    fileprivate func decode<T: Decodable>(forKey key: Key, orIfLeftOut fallback: T) throws -> T {
        contains(key) ? try decode(T.self, forKey: key) : fallback
    }
}

/// A point on the floor in metres. The floor plane is (x, z) with Y up.
public struct Corner: Codable, Equatable, Sendable {
    public var id: String
    public var x: Float
    public var z: Float
}

public struct Wall: Codable, Equatable, Sendable {
    public var id: String
    public var startCornerId: String
    public var endCornerId: String
    public var evidence: Evidence
}

public struct Evidence: Codable, Equatable, Sendable {
    public var source: Source
    public var review: Review
    public var uncertaintyM: Float?

    public init(source: Source, review: Review, uncertaintyM: Float? = nil) {
        self.source = source
        self.review = review
        self.uncertaintyM = uncertaintyM
    }

    enum CodingKeys: String, CodingKey {
        case source, review, uncertaintyM
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(source, forKey: .source)
        try container.encode(review, forKey: .review)
        try container.encode(uncertaintyM, forKey: .uncertaintyM)
    }
}

public enum Source: String, Codable, Sendable {
    case userMeasured = "USER_MEASURED"
    case photoObserved = "PHOTO_OBSERVED"
    case modelInferred = "MODEL_INFERRED"
}

public enum Review: String, Codable, Sendable {
    case proposed = "PROPOSED"
    case confirmed = "CONFIRMED"
}

public struct Measured: Codable, Equatable, Sendable {
    public var valueM: Float
    public var evidence: Evidence
}

public struct Opening: Codable, Equatable, Sendable {
    public var id: String
    public var wallId: String
    public var kind: OpeningKind
    public var offsetM: Float
    public var widthM: Float
    public var sillM: Float
    public var heightM: Float
    public var swing: Swing?
    public var evidence: Evidence

    enum CodingKeys: String, CodingKey {
        case id, wallId, kind, offsetM, widthM, sillM, heightM, swing, evidence
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(id, forKey: .id)
        try container.encode(wallId, forKey: .wallId)
        try container.encode(kind, forKey: .kind)
        try container.encode(offsetM, forKey: .offsetM)
        try container.encode(widthM, forKey: .widthM)
        try container.encode(sillM, forKey: .sillM)
        try container.encode(heightM, forKey: .heightM)
        try container.encode(swing, forKey: .swing)
        try container.encode(evidence, forKey: .evidence)
    }
}

public enum OpeningKind: String, Codable, Sendable {
    case door = "DOOR"
    case window = "WINDOW"
    case passage = "PASSAGE"
}

public struct Swing: Codable, Equatable, Sendable {
    public var hingeSide: HingeSide
    public var opensInto: OpensInto
    public var maxAngleDeg: Float
}

public enum HingeSide: String, Codable, Sendable {
    case start = "START"
    case end = "END"
}

public enum OpensInto: String, Codable, Sendable {
    case room = "ROOM"
    case outside = "OUTSIDE"
}

public enum ObstacleCategory: String, Codable, Sendable {
    case bed = "BED"
    case desk = "DESK"
    case seat = "SEAT"
    case storage = "STORAGE"
    case other = "OTHER"
}

public enum ObstacleDisposition: String, Codable, Sendable {
    case present = "PRESENT"
    case plannedRemoval = "PLANNED_REMOVAL"
}

public struct Obstacle: Codable, Equatable, Identifiable, Sendable {
    public var id: String
    public var label: String
    public var centerX: Float
    public var centerZ: Float
    public var yawDeg: Float
    public var widthM: Float
    public var depthM: Float
    public var bottomM: Float
    public var topM: Float
    public var evidence: Evidence
    public var category: ObstacleCategory?
    /// "#RRGGBB"
    public var colorHex: String?
    public var disposition: ObstacleDisposition

    enum CodingKeys: String, CodingKey {
        case id, label, centerX, centerZ, yawDeg, widthM, depthM, bottomM, topM, evidence
        case category, colorHex, disposition
    }

    public init(
        id: String,
        label: String,
        centerX: Float,
        centerZ: Float,
        yawDeg: Float,
        widthM: Float,
        depthM: Float,
        bottomM: Float,
        topM: Float,
        evidence: Evidence,
        category: ObstacleCategory? = nil,
        colorHex: String? = nil,
        disposition: ObstacleDisposition = .present
    ) {
        self.id = id
        self.label = label
        self.centerX = centerX
        self.centerZ = centerZ
        self.yawDeg = yawDeg
        self.widthM = widthM
        self.depthM = depthM
        self.bottomM = bottomM
        self.topM = topM
        self.evidence = evidence
        self.category = category
        self.colorHex = colorHex
        self.disposition = disposition
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        self.init(
            id: try container.decode(String.self, forKey: .id),
            label: try container.decode(String.self, forKey: .label),
            centerX: try container.decode(Float.self, forKey: .centerX),
            centerZ: try container.decode(Float.self, forKey: .centerZ),
            yawDeg: try container.decode(Float.self, forKey: .yawDeg),
            widthM: try container.decode(Float.self, forKey: .widthM),
            depthM: try container.decode(Float.self, forKey: .depthM),
            bottomM: try container.decode(Float.self, forKey: .bottomM),
            topM: try container.decode(Float.self, forKey: .topM),
            evidence: try container.decode(Evidence.self, forKey: .evidence),
            category: try container.decodeIfPresent(ObstacleCategory.self, forKey: .category),
            colorHex: try container.decodeIfPresent(String.self, forKey: .colorHex),
            disposition: try container.decode(forKey: .disposition, orIfLeftOut: .present)
        )
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(id, forKey: .id)
        try container.encode(label, forKey: .label)
        try container.encode(centerX, forKey: .centerX)
        try container.encode(centerZ, forKey: .centerZ)
        try container.encode(yawDeg, forKey: .yawDeg)
        try container.encode(widthM, forKey: .widthM)
        try container.encode(depthM, forKey: .depthM)
        try container.encode(bottomM, forKey: .bottomM)
        try container.encode(topM, forKey: .topM)
        try container.encode(evidence, forKey: .evidence)
        try container.encode(category, forKey: .category)
        try container.encode(colorHex, forKey: .colorHex)
        try container.encode(disposition, forKey: .disposition)
    }
}

public struct Placement: Codable, Equatable, Identifiable, Sendable {
    public var id: String
    public var modelId: String
    public var x: Float
    public var z: Float
    public var elevationM: Float
    public var yawDeg: Float
    public var bounds: ModelBounds
    public var assetSha256: String
}

public struct ModelBounds: Codable, Equatable, Sendable {
    public var minX: Float
    public var minY: Float
    public var minZ: Float
    public var maxX: Float
    public var maxY: Float
    public var maxZ: Float
}

public struct ScaleEvidence: Codable, Equatable, Sendable {
    public var calibration: ReferenceLength?
    public var verification: ReferenceLength?
    public var verificationErrorM: Float?

    enum CodingKeys: String, CodingKey {
        case calibration, verification, verificationErrorM
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(calibration, forKey: .calibration)
        try container.encode(verification, forKey: .verification)
        try container.encode(verificationErrorM, forKey: .verificationErrorM)
    }
}

public struct ReferenceLength: Codable, Equatable, Sendable {
    public var label: String
    public var lengthM: Float
    public var evidence: Evidence
}

public struct ReconstructionRef: Codable, Equatable, Sendable {
    public var jobId: String
    public var codeCommit: String
    public var modelId: String
    public var weightRevision: String
    public var weightSha256: String
    public var containerDigest: String?

    enum CodingKeys: String, CodingKey {
        case jobId, codeCommit, modelId, weightRevision, weightSha256, containerDigest
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(jobId, forKey: .jobId)
        try container.encode(codeCommit, forKey: .codeCommit)
        try container.encode(modelId, forKey: .modelId)
        try container.encode(weightRevision, forKey: .weightRevision)
        try container.encode(weightSha256, forKey: .weightSha256)
        try container.encode(containerDigest, forKey: .containerDigest)
    }
}

public struct Polygon: Codable, Equatable, Sendable {
    public var vertices: [Corner]
}

/// The size of the whole room as the scan estimated it.
public struct ShellBounds: Codable, Equatable, Sendable {
    public var widthM: Float
    public var lengthM: Float
    public var heightM: Float
    public var yawDeg: Float = 0
}

extension ShellBounds {
    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        self.init(
            widthM: try container.decode(Float.self, forKey: .widthM),
            lengthM: try container.decode(Float.self, forKey: .lengthM),
            heightM: try container.decode(Float.self, forKey: .heightM),
            yawDeg: try container.decode(forKey: .yawDeg, orIfLeftOut: 0)
        )
    }
}

/// What a photo scan suggests. Nothing in it counts as measured until the user accepts it.
public struct RoomProposal: Codable, Equatable, Sendable {
    public var baseRevision: Int64
    public var reconstruction: ReconstructionRef
    public var proposedCorners: [Corner] = []
    public var proposedWalls: [Wall] = []
    public var ceilingHeight: Measured?
    public var proposedOpenings: [Opening] = []
    public var proposedObstacles: [Obstacle] = []
    public var proposedObservedFloor: [Polygon] = []
    public var rejectedPhotoIndices: [Int] = []
    public var shellBounds: ShellBounds?

    enum CodingKeys: String, CodingKey {
        case baseRevision, reconstruction, proposedCorners, proposedWalls, ceilingHeight
        case proposedOpenings, proposedObstacles, proposedObservedFloor, rejectedPhotoIndices
        case shellBounds
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(baseRevision, forKey: .baseRevision)
        try container.encode(reconstruction, forKey: .reconstruction)
        try container.encode(proposedCorners, forKey: .proposedCorners)
        try container.encode(proposedWalls, forKey: .proposedWalls)
        try container.encode(ceilingHeight, forKey: .ceilingHeight)
        try container.encode(proposedOpenings, forKey: .proposedOpenings)
        try container.encode(proposedObstacles, forKey: .proposedObstacles)
        try container.encode(proposedObservedFloor, forKey: .proposedObservedFloor)
        try container.encode(rejectedPhotoIndices, forKey: .rejectedPhotoIndices)
        try container.encode(shellBounds, forKey: .shellBounds)
    }
}

extension RoomProposal {
    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        self.init(
            baseRevision: try container.decode(Int64.self, forKey: .baseRevision),
            reconstruction: try container.decode(ReconstructionRef.self, forKey: .reconstruction),
            proposedCorners: try container.decode(forKey: .proposedCorners, orIfLeftOut: []),
            proposedWalls: try container.decode(forKey: .proposedWalls, orIfLeftOut: []),
            ceilingHeight: try container.decodeIfPresent(Measured.self, forKey: .ceilingHeight),
            proposedOpenings: try container.decode(forKey: .proposedOpenings, orIfLeftOut: []),
            proposedObstacles: try container.decode(forKey: .proposedObstacles, orIfLeftOut: []),
            proposedObservedFloor: try container.decode(forKey: .proposedObservedFloor, orIfLeftOut: []),
            rejectedPhotoIndices: try container.decode(forKey: .rejectedPhotoIndices, orIfLeftOut: []),
            shellBounds: try container.decodeIfPresent(ShellBounds.self, forKey: .shellBounds)
        )
    }
}

public enum FitVerdict: String, Codable, Sendable {
    case clear = "CLEAR"
    case caution = "CAUTION"
    case blocked = "BLOCKED"
}

public struct FitResult: Codable, Equatable, Sendable {
    public var verdict: FitVerdict
    public var reasons: [String]
}
