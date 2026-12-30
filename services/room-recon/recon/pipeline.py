"""Image sanitation and a pinned MapAnything inference adapter."""

import dataclasses
import hashlib
import subprocess
import time
import uuid
from pathlib import Path
from typing import Protocol

import numpy as np
from PIL import Image, ImageOps

from .geometry import align_frame, extract_wall_segments, lowest_floor_plane
from .schemas import Corner, Evidence, ReconstructionRef, RoomProposal, Wall

MODEL = "facebook/map-anything-apache"
REVISION = "00f9c245bbcb60522d1ed7f9e9d88462c6e3f38a"
MAX_BYTES = 15 * 1024 * 1024
MAX_PIXELS = 40_000_000


def sanitize_image(data: bytes, destination: Path) -> None:
    """Re-encode oriented pixels without copying metadata."""
    from io import BytesIO

    if len(data) > MAX_BYTES:
        raise ValueError("Image exceeds byte limit")
    with Image.open(BytesIO(data)) as image:
        if image.width * image.height > MAX_PIXELS:
            raise ValueError("Image exceeds pixel limit")
        image = ImageOps.exif_transpose(image).convert("RGB")
        image.thumbnail((2048, 2048))
        image.save(destination, format="JPEG", quality=90)


class Runner(Protocol):
    def run(self, photos: list[Path]) -> tuple[list[dict], dict]: ...


def _float32(value):
    import torch

    if isinstance(value, torch.Tensor):
        return value.float() if value.is_floating_point() else value
    if isinstance(value, (list, tuple)):
        return type(value)(_float32(item) for item in value)
    if dataclasses.is_dataclass(value):
        return dataclasses.replace(value, **{field.name: _float32(getattr(value, field.name)) for field in dataclasses.fields(value)})
    return value


class MapAnythingRunner:
    def __init__(self, warm_runs: int = 0):
        self.warm_runs = warm_runs

    def run(self, photos: list[Path]) -> tuple[list[dict], dict]:
        import torch
        from mapanything.models import MapAnything
        from mapanything.utils.image import load_images

        start = time.perf_counter()
        model = MapAnything.from_pretrained(MODEL, revision=REVISION).eval()
        for trunk in (model.encoder, model.info_sharing):
            trunk.to(torch.bfloat16)
            trunk.register_forward_hook(lambda _module, _inputs, output: _float32(output))
        model.to("cuda")
        torch.cuda.synchronize()
        load_s = time.perf_counter() - start
        views = load_images([str(photo) for photo in photos])
        torch.cuda.reset_peak_memory_stats()
        timings = []
        predictions = None
        for _ in range(1 + self.warm_runs):
            del predictions
            torch.cuda.synchronize()
            start = time.perf_counter()
            predictions = model.infer([dict(view) for view in views], memory_efficient_inference=True, minibatch_size=1, use_amp=True, amp_dtype="bf16")
            torch.cuda.synchronize()
            timings.append(time.perf_counter() - start)
        return predictions, {"load_s": load_s, "inference_s": timings[0],
                             "warm_median_s": float(np.median(timings[1:])) if self.warm_runs else None,
                             "warm_inference_s": timings[1:],
                             "peak_allocated_mib": torch.cuda.max_memory_allocated() / 1024**2,
                             "peak_reserved_mib": torch.cuda.max_memory_reserved() / 1024**2}


def provenance(job_id: str) -> tuple[ReconstructionRef, bool]:
    from huggingface_hub import hf_hub_download

    path = Path(hf_hub_download(MODEL, "model.safetensors", revision=REVISION, local_files_only=True))
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(8 * 1024 * 1024), b""):
            digest.update(block)
    root = Path(__file__).resolve().parents[3]
    commit = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()
    status = subprocess.check_output(["git", "status", "--porcelain", "--untracked-files=normal"], cwd=root, text=True, stderr=subprocess.DEVNULL)
    return ReconstructionRef(jobId=job_id, codeCommit=commit, modelId=MODEL,
                             weightRevision=REVISION, weightSha256=digest.hexdigest()), bool(status.strip())


def reconstruct(photos: list[Path], metadata: dict, runner: Runner, preview: Path | None = None) -> tuple[RoomProposal, dict]:
    if not 2 <= len(photos) <= 5:
        raise ValueError("TOO_FEW_USABLE_PHOTOS")
    predictions, metrics = runner.run(photos)
    if len(predictions) != len(photos):
        raise ValueError("PHOTOS_DO_NOT_OVERLAP")
    points = []
    for prediction in predictions:
        xyz = prediction["pts3d"][0].float().cpu().numpy().reshape(-1, 3)
        mask = prediction["mask"][0].cpu().numpy().reshape(-1).astype(bool)
        points.append(xyz[mask & np.isfinite(xyz).all(axis=1)])
    points = np.concatenate(points)
    if not len(points):
        raise ValueError("NO_FLOOR_FOUND")
    cameras = np.array([prediction["camera_poses"][0].float().cpu().numpy() for prediction in predictions])
    floor_status = "unavailable"
    centers = cameras[:, :3, 3]
    aligned = points
    basis = None
    origin = None
    directions = cameras[:, :3, 2]
    try:
        up = -cameras[:, :3, 1].mean(axis=0)
        normal, offset, _ = lowest_floor_plane(points, up, centers)
        basis = align_frame(normal, cameras[0, :3, 0])
        origin = -offset * normal
        aligned = (points - origin) @ basis
        centers = (centers - origin) @ basis
        directions = directions @ basis
        floor_status = "candidate only; no independent gravity or floor classification"
        metrics["frame_determinant"] = float(np.linalg.det(basis))
    except ValueError:
        floor_status = "no supported floor candidate"
    if preview:
        lo, hi = np.percentile(points[:, [0, 2]], [1, 99], axis=0)
        span = np.maximum(hi - lo, 1e-6)
        pixels = np.clip((points[:, [0, 2]] - lo) / span * 511, 0, 511).astype(int)
        canvas = np.zeros((512, 512, 3), dtype=np.uint8)
        canvas[511 - pixels[:, 1], pixels[:, 0]] = [150, 200, 255]
        Image.fromarray(canvas).save(preview)
    reference, dirty = provenance(str(metadata.get("jobId") or uuid.uuid4()))
    proposal = RoomProposal(baseRevision=int(metadata.get("baseRevision", 0)), reconstruction=reference)
    diagnostic_segments = []
    if basis is not None:
        wall_points, wall_normals = [], []
        for prediction in predictions:
            grid = prediction["pts3d"][0].float().cpu().numpy()
            mask = prediction["mask"][0].cpu().numpy().astype(bool).squeeze()
            if grid.ndim != 3 or grid.shape[-1] != 3 or mask.shape != grid.shape[:2]:
                continue
            grid = (grid - origin) @ basis
            normal = np.cross(grid[1:, :-1] - grid[:-1, :-1], grid[:-1, 1:] - grid[:-1, :-1])
            valid = mask[:-1, :-1] & mask[1:, :-1] & mask[:-1, 1:]
            wall_points.append(grid[:-1, :-1][valid][::4])
            wall_normals.append(normal[valid][::4])
        if wall_points:
            diagnostic_segments = extract_wall_segments(np.concatenate(wall_points), np.concatenate(wall_normals))
    if diagnostic_segments:
        proposal.proposedCorners, proposal.proposedWalls = proposed_walls(diagnostic_segments)
    if preview:
        render_plan(preview.with_name("floorplan.png"), aligned, centers, directions,
                    diagnostic_segments, aligned_frame=basis is not None)
    metrics.update({"valid_points": len(points), "registration": "not verified", "floor_status": floor_status,
                    "floor_tiles_observed": 0, "observed_floor_m2": 0, "wall_count": len(proposal.proposedWalls),
                    "corner_count": len(proposal.proposedCorners), "verificationErrorM": None,
                    "diagnostic_wall_segments": len(diagnostic_segments),
                    "scale_check": "unavailable: reconstructed measurement endpoints not supplied", "caution": True,
                    "code_dirty": dirty, "weight_sha256": reference.weightSha256})
    return proposal, metrics


def proposed_walls(segments: list[tuple[np.ndarray, np.ndarray, int]]) -> tuple[list[Corner], list[Wall]]:
    """Keep measured endpoints and wall IDs; angular ordering does not certify a shell."""
    coordinates = list(dict.fromkeys(tuple(map(float, endpoint)) for start, end, _ in segments for endpoint in (start, end)))
    midpoint = np.mean(coordinates, axis=0)
    coordinates.sort(key=lambda point: np.arctan2(-(point[1] - midpoint[1]), point[0] - midpoint[0]))
    corners = [Corner(id=f"corner-{index}", x=point[0], z=point[1]) for index, point in enumerate(coordinates)]
    ids = {point: corner.id for point, corner in zip(coordinates, corners)}
    evidence = Evidence(source="PHOTO_OBSERVED", review="PROPOSED", uncertaintyM=None)
    walls = [Wall(id=f"wall-{index}", startCornerId=ids[tuple(map(float, start))],
                  endCornerId=ids[tuple(map(float, end))], evidence=evidence)
             for index, (start, end, _) in enumerate(segments)]
    return corners, walls


def render_plan(path: Path, points: np.ndarray, cameras: np.ndarray, directions: np.ndarray,
                segments: list[tuple[np.ndarray, np.ndarray, int]], aligned_frame: bool) -> None:
    """Draw unverified point and wall suggestions, never certified floor coverage."""
    from PIL import ImageDraw

    lo, hi = np.percentile(points[:, [0, 2]], [1, 99], axis=0)
    lo = np.minimum(lo, cameras[:, [0, 2]].min(axis=0))
    hi = np.maximum(hi, cameras[:, [0, 2]].max(axis=0))
    span = max(float((hi - lo).max()), 1.)
    center = (lo + hi) / 2
    lo = center - span * .55
    scale = 640 / (span * 1.1)
    image = Image.new("RGB", (720, 720), (45, 45, 45))
    draw = ImageDraw.Draw(image)
    for axis in range(2):
        for tick in np.arange(np.ceil(lo[axis]), np.floor(lo[axis] + span * 1.1) + 1):
            pixel = int(40 + (tick - lo[axis]) * scale)
            if axis == 0:
                draw.line((pixel, 40, pixel, 680), fill=(65, 65, 65))
                draw.text((pixel, 685), f"{tick:g}", fill="white")
            else:
                draw.line((40, 720 - pixel, 680, 720 - pixel), fill=(65, 65, 65))
                draw.text((5, 715 - pixel), f"{tick:g}", fill="white")
    if aligned_frame:
        for mask, color in ((np.abs(points[:, 1]) <= .04, (105, 165, 120)),
                            ((points[:, 1] >= .25) & (points[:, 1] <= 1.), (183, 102, 96))):
            selected = points[mask][:, [0, 2]]
            pixels = np.column_stack((40 + (selected[:, 0] - lo[0]) * scale,
                                      680 - (selected[:, 1] - lo[1]) * scale)).astype(int)
            valid = (pixels[:, 0] >= 40) & (pixels[:, 0] <= 680) & (pixels[:, 1] >= 40) & (pixels[:, 1] <= 680)
            draw.point([tuple(pixel) for pixel in pixels[valid]], fill=color)
    for start, end, _ in segments:
        a = (int(40 + (start[0] - lo[0]) * scale), int(680 - (start[1] - lo[1]) * scale))
        b = (int(40 + (end[0] - lo[0]) * scale), int(680 - (end[1] - lo[1]) * scale))
        draw.line((a, b), fill=(65, 140, 255), width=3)
    for camera, direction in zip(cameras, directions):
        x = int(40 + (camera[0] - lo[0]) * scale)
        z = int(680 - (camera[2] - lo[1]) * scale)
        draw.polygon([(x, z - 6), (x - 5, z + 5), (x + 5, z + 5)], fill="yellow")
        horizontal = direction[[0, 2]]
        norm = np.linalg.norm(horizontal)
        if norm > 1e-9:
            horizontal = horizontal / norm
            draw.line((x, z, x + int(18 * horizontal[0]), z - int(18 * horizontal[1])), fill="yellow", width=2)
    draw.text((40, 5), "DRAFT PROPOSAL (CAUTION): verify walls & scale", fill="white")
    draw.text((40, 20), "Model units unverified; green points are not certified free floor", fill="white")
    image.save(path)
