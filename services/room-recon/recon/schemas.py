"""Wire models for conservative room reconstruction proposals."""

from enum import StrEnum
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, model_serializer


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
    category: Literal["BED", "DESK", "SEAT", "STORAGE", "OTHER"] | None = None
    colorHex: str | None = Field(default=None, pattern=r"^#[0-9A-F]{6}$")
    disposition: Literal["PRESENT", "PLANNED_REMOVAL"] = "PRESENT"

    @model_serializer(mode="wrap")
    def serialize_legacy_defaults(self, handler):
        data = handler(self)
        for field in ("category", "colorHex", "disposition"):
            if field not in self.model_fields_set:
                data.pop(field, None)
        return data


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


class ShellBounds(Model):
    widthM: float = Field(gt=0)
    lengthM: float = Field(gt=0)
    heightM: float = Field(gt=0)
    yawDeg: float = 0.0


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
    shellBounds: ShellBounds | None = None

    @model_serializer(mode="wrap")
    def serialize_legacy_defaults(self, handler):
        data = handler(self)
        if "shellBounds" not in self.model_fields_set:
            data.pop("shellBounds", None)
        return data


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


class Submitted(Model):
    job_id: str


class GPU(Model):
    available: bool = False
    name: str | None = None
    memory_total_mib: int | None = None
    memory_used_mib: int | None = None


class QueueState(Model):
    running: int
    queued: int
    accepting: bool


class Health(Model):
    status: Literal["ok"]
    service: Literal["room-recon"]
    api_version: str
    auth_required: bool
    gpu: GPU
    model_ready: bool
    queue: QueueState


class PhotoPoint(Model):
    photo_id: int = Field(strict=True, ge=0)
    u: float = Field(strict=True, ge=0, le=1)
    v: float = Field(strict=True, ge=0, le=1)


class ResolvedPoint(Model):
    x: float
    y: float
    z: float
    error_m: float | None = None


class Detail(Model):
    detail: str
