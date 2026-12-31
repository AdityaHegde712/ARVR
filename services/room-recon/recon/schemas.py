"""Wire models for conservative room reconstruction proposals."""

from enum import StrEnum
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field


class Model(BaseModel):
    model_config = ConfigDict(extra="forbid", allow_inf_nan=False)


class Evidence(Model):
    source: Literal["USER_MEASURED", "PHOTO_OBSERVED", "MODEL_INFERRED"]
    review: Literal["PROPOSED", "CONFIRMED"]
    uncertaintyM: float | None = Field(default=None, ge=0)


class Corner(Model):
    id: str
    x: float
    z: float


class Wall(Model):
    id: str
    startCornerId: str
    endCornerId: str
    evidence: Evidence


class Measured(Model):
    valueM: float = Field(gt=0)
    evidence: Evidence


class Swing(Model):
    hingeSide: Literal["START", "END"]
    opensInto: Literal["ROOM", "OUTSIDE"]
    maxAngleDeg: float = Field(ge=0, le=180)


class Opening(Model):
    id: str
    wallId: str
    kind: Literal["DOOR", "WINDOW", "PASSAGE"]
    offsetM: float = Field(ge=0)
    widthM: float = Field(gt=0)
    sillM: float = Field(ge=0)
    heightM: float = Field(gt=0)
    swing: Swing | None = None
    evidence: Evidence


class Obstacle(Model):
    id: str
    label: str
    centerX: float
    centerZ: float
    yawDeg: float
    widthM: float = Field(gt=0)
    depthM: float = Field(gt=0)
    bottomM: float = Field(ge=0)
    topM: float = Field(gt=0)
    evidence: Evidence


class ModelBounds(Model):
    minX: float
    minY: float
    minZ: float
    maxX: float
    maxY: float
    maxZ: float


class Placement(Model):
    id: str
    modelId: str
    x: float
    z: float
    elevationM: float
    yawDeg: float
    bounds: ModelBounds
    assetSha256: str


class ReferenceLength(Model):
    label: str
    lengthM: float
    evidence: Evidence


class ScaleEvidence(Model):
    calibration: ReferenceLength | None = None
    verification: ReferenceLength | None = None
    verificationErrorM: float | None = None


class ReconstructionRef(Model):
    jobId: str
    codeCommit: str
    modelId: str
    weightRevision: str
    weightSha256: str
    containerDigest: str | None = None


class Polygon(Model):
    vertices: list[Corner]


class RoomProposal(Model):
    baseRevision: int
    reconstruction: ReconstructionRef
    proposedCorners: list[Corner] = Field(default_factory=list)
    proposedWalls: list[Wall] = Field(default_factory=list)
    ceilingHeight: Measured | None = None
    proposedOpenings: list[Opening] = Field(default_factory=list)
    proposedObstacles: list[Obstacle] = Field(default_factory=list)
    proposedObservedFloor: list[Polygon] = Field(default_factory=list)
    rejectedPhotoIndices: list[int] = Field(default_factory=list)


class ErrorCode(StrEnum):
    TOO_FEW_USABLE_PHOTOS = "TOO_FEW_USABLE_PHOTOS"
    PHOTOS_DO_NOT_OVERLAP = "PHOTOS_DO_NOT_OVERLAP"
    NO_FLOOR_FOUND = "NO_FLOOR_FOUND"
    GPU_OUT_OF_MEMORY = "GPU_OUT_OF_MEMORY"
    INTERNAL = "INTERNAL"


class TypedError(Model):
    code: ErrorCode
    message: str


class JobStatus(Model):
    job_id: str
    status: Literal["QUEUED", "RUNNING", "SUCCEEDED", "FAILED", "CANCELLED", "EXPIRED"]
    stage: str
    error: TypedError | None = None
