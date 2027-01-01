"""Image sanitation and a pinned MapAnything inference adapter."""

import dataclasses
import gc
import hashlib
import subprocess
import time
import uuid
from functools import lru_cache
from pathlib import Path
from typing import Protocol

import numpy as np
from PIL import Image, ImageOps

from .detector import Detector, annotate_obstacles
from .geometry import align_frame, clean_perimeter, extract_obstacles, fit_cuboid_shell, foreground_tile_veto, lowest_floor_plane, project_floor_tiles, save_point_cache, tile_rectangles
from .schemas import Corner, Evidence, Obstacle, ReconstructionRef, RoomProposal, Wall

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
        self.model = None
        self.weights = None

    def load(self) -> None:
        """Put the model on the GPU, again only if the weight file changed, so provenance matches it."""
        weights = weight_sha256()
        if self.model is not None and self.weights == weights:
            return
        self.model = None
        import torch
        from mapanything.models import MapAnything

        model = MapAnything.from_pretrained(MODEL, revision=REVISION).eval()
        for trunk in (model.encoder, model.info_sharing):
            trunk.to(torch.bfloat16)
            trunk.register_forward_hook(lambda _module, _inputs, output: _float32(output))
        model.to("cuda")
        torch.cuda.synchronize()
        self.model = model
        self.weights = weights

    def release_cache(self) -> None:
        """Free cached activations between jobs; the weights stay on the GPU."""
        import torch

        torch.cuda.empty_cache()

    def run(self, photos: list[Path]) -> tuple[list[dict], dict]:
        import torch
        from mapanything.utils.image import load_images

        weight_sha256()  # Cached here so load_s does not include hashing.
        start = time.perf_counter()
        self.load()
        load_s = time.perf_counter() - start
        views = load_images([str(photo) for photo in photos])
        torch.cuda.reset_peak_memory_stats()
        timings = []
        predictions = None
        for _ in range(1 + self.warm_runs):
            del predictions
            torch.cuda.synchronize()
            start = time.perf_counter()
            predictions = self.model.infer([dict(view) for view in views], memory_efficient_inference=True, minibatch_size=1, use_amp=True, amp_dtype="bf16")
            torch.cuda.synchronize()
            timings.append(time.perf_counter() - start)
        return predictions, {"load_s": load_s, "inference_s": timings[0],
                             "warm_median_s": float(np.median(timings[1:])) if self.warm_runs else None,
                             "warm_inference_s": timings[1:],
                             "peak_allocated_mib": torch.cuda.max_memory_allocated() / 1024**2,
                             "peak_reserved_mib": torch.cuda.max_memory_reserved() / 1024**2}


@lru_cache(maxsize=1)
def _file_sha256(path: Path, size: int, mtime_ns: int) -> str:
    """Size and mtime are cache keys, so a replaced file is hashed again."""
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(8 * 1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def weight_sha256() -> str:
    from huggingface_hub import hf_hub_download

    path = Path(hf_hub_download(MODEL, "model.safetensors", revision=REVISION, local_files_only=True))
    stat = path.stat()
    return _file_sha256(path, stat.st_size, stat.st_mtime_ns)


@lru_cache(maxsize=1)
def code_state() -> tuple[str, bool]:
    """Commit and dirty flag, read once: a long-lived process keeps running the code it started with."""
    root = Path(__file__).resolve().parents[3]
    commit = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()
    status = subprocess.check_output(["git", "status", "--porcelain", "--untracked-files=normal"], cwd=root, text=True, stderr=subprocess.DEVNULL)
    return commit, bool(status.strip())


def provenance(job_id: str) -> tuple[ReconstructionRef, bool]:
    commit, dirty = code_state()
    return ReconstructionRef(jobId=job_id, codeCommit=commit, modelId=MODEL,
                             weightRevision=REVISION, weightSha256=weight_sha256()), dirty


def prediction_mask(prediction: dict, relaxed: bool = False) -> tuple[np.ndarray, float | None]:
    """Select finite, valid, non-ambiguous high-confidence pixels per view."""
    xyz = prediction["pts3d"][0].float().cpu().numpy()
    mask = prediction["mask"][0].cpu().numpy().astype(bool).squeeze() & np.isfinite(xyz).all(axis=2)
    if "non_ambiguous_mask" in prediction:
        mask &= prediction["non_ambiguous_mask"][0].cpu().numpy().astype(bool).squeeze()
    mean = None
    if "conf" in prediction:
        confidence = prediction["conf"][0].float().cpu().numpy().squeeze()
        valid = mask & np.isfinite(confidence)
        if valid.any():
            mean = float(np.mean(confidence[valid]))
            threshold = float(np.percentile(confidence[valid], 10 if relaxed else 25))
            if not relaxed:
                threshold = max(.5, threshold)
            mask &= np.isfinite(confidence) & (confidence >= threshold)
        else:
            mask &= False
    return mask, mean


def reconstruct(photos: list[Path], metadata: dict, runner: Runner, preview: Path | None = None,
                detector: Detector | None = None, cache_dir: Path | None = None) -> tuple[RoomProposal, dict]:
    if not 2 <= len(photos) <= 5:
        raise ValueError("TOO_FEW_USABLE_PHOTOS")
    predictions, metrics = runner.run(photos)
    if len(predictions) != len(photos):
        raise ValueError("PHOTOS_DO_NOT_OVERLAP")
    points, relaxed_points, masks, confidences = [], [], [], []
    for prediction in predictions:
        xyz = prediction["pts3d"][0].float().cpu().numpy().reshape(-1, 3)
        mask, mean = prediction_mask(prediction)
        masks.append(mask)
        confidences.append(mean)
        points.append(xyz[mask.reshape(-1)])
        relaxed_mask, _ = prediction_mask(prediction, relaxed=True)
        relaxed_points.append(xyz[relaxed_mask.reshape(-1)])
    points = np.concatenate(points)
    relaxed_points = np.concatenate(relaxed_points)
    if not len(points):
        raise ValueError("NO_FLOOR_FOUND")
    cameras = np.array([prediction["camera_poses"][0].float().cpu().numpy() for prediction in predictions])
    floor_status = "unavailable"
    centers = cameras[:, :3, 3]
    aligned = points
    relaxed_aligned = relaxed_points
    basis = None
    origin = None
    directions = cameras[:, :3, 2]
    try:
        up = -cameras[:, :3, 1].mean(axis=0)
        normal, offset, inliers = lowest_floor_plane(points, up, centers)
        metrics["camera_up_tilt_residual_deg"] = float(np.degrees(np.arccos(np.clip(normal @ (up / np.linalg.norm(up)), -1, 1))))
        metrics["floor_fit_rms"] = float(np.sqrt(np.mean((points[inliers] @ normal + offset) ** 2)))
        basis = align_frame(normal, cameras[0, :3, 0])
        origin = -offset * normal
        aligned = (points - origin) @ basis
        relaxed_aligned = (relaxed_points - origin) @ basis
        centers = (centers - origin) @ basis
        directions = directions @ basis
        floor_status = "candidate only; no independent gravity or floor classification"
        metrics["frame_determinant"] = float(np.linalg.det(basis))
    except ValueError:
        floor_status = "no supported floor candidate"
    if metadata.get("savePointCache") and cache_dir is None:
        if not metadata.get("cacheDir"):
            raise ValueError("cacheDir is required when savePointCache is enabled")
        cache_dir = Path(metadata["cacheDir"])
    if cache_dir is not None and basis is not None:
        if len({photo.name for photo in photos}) != len(photos):
            raise ValueError("Photo names must be unique for the point cache")
        maps = {photo.name: (prediction["pts3d"][0].float().cpu().numpy(), mask)
                for photo, prediction, mask in zip(photos, predictions, masks)}
        save_point_cache(cache_dir, maps, basis, origin, frame_id=str(metadata.get("jobId", "room")))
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
    candidate_rectangles = []
    tiles_before = 0
    views = []
    if basis is not None:
        wall_points, wall_normals = [], []
        for prediction, mask in zip(predictions, masks):
            grid = prediction["pts3d"][0].float().cpu().numpy()
            if grid.ndim != 3 or grid.shape[-1] != 3 or mask.shape != grid.shape[:2]:
                continue
            grid = (grid - origin) @ basis
            if "intrinsics" in prediction:
                camera_pose = prediction["camera_poses"][0].float().cpu().numpy()
                camera_pose = camera_pose.copy()
                camera_pose[:3, :3] = basis.T @ camera_pose[:3, :3]
                camera_pose[:3, 3] = (camera_pose[:3, 3] - origin) @ basis
                intrinsic = prediction["intrinsics"][0].float().cpu().numpy()
                views.append((camera_pose, intrinsic, grid, mask))
            normal = np.cross(grid[1:, :-1] - grid[:-1, :-1], grid[:-1, 1:] - grid[:-1, :-1])
            valid = mask[:-1, :-1] & mask[1:, :-1] & mask[:-1, 1:]
            wall_points.append(grid[:-1, :-1][valid][::4])
            wall_normals.append(normal[valid][::4])
        if wall_points:
            low, high = np.percentile(aligned[:, [0, 2]], [2, 98], axis=0)
            floor_points = aligned[np.abs(aligned[:, 1]) <= .05]
            diagnostic_segments = clean_perimeter(np.concatenate(wall_points), np.concatenate(wall_normals), (low + high) / 2, floor_points=floor_points)
        floor = aligned[np.abs(aligned[:, 1]) <= .03]
        if len(floor) >= 50 and len(views) >= 2:
            low, high = np.percentile(floor[:, [0, 2]], [2, 98], axis=0)
            low = np.floor(low / .1) * .1
            shape = np.ceil((high - low) / .1).astype(int)
            if np.all(shape > 0) and np.prod(shape) <= 10000:
                tiles = project_floor_tiles(views, tuple(low), (int(shape[1]), int(shape[0])))
                tiles_before = int(tiles.sum())
                tiles = foreground_tile_veto(tiles, tuple(low), relaxed_aligned)
                candidate_rectangles = tile_rectangles(tiles, origin=tuple(low))
    if basis is not None and (len(diagnostic_segments) >= 2 or len(aligned) >= 50):
        try:
            shell, corners, walls = fit_cuboid_shell(
                diagnostic_segments, aligned,
                ceiling_height_m=float(metadata.get("ceilingHeight", {}).get("valueM", 2.5)))
            proposal.shellBounds = shell
            proposal.proposedCorners = corners
            proposal.proposedWalls = walls
        except ValueError:
            metrics["shell_error"] = "Insufficient nondegenerate shell geometry"
    boxes = []
    if len(diagnostic_segments) >= 2:
        direction = diagnostic_segments[0][1] - diagnostic_segments[0][0]
        direction /= np.linalg.norm(direction)
        axes = np.array([direction, [-direction[1], direction[0]]])
        uv = aligned[:, [0, 2]] @ axes.T
        lower, upper = np.percentile(uv, [2, 98], axis=0)
        midpoint = (lower + upper) / 2
        for start, end, _ in diagnostic_segments:
            projected = np.array([start, end]) @ axes.T
            axis = int(np.argmin(np.abs(projected[1] - projected[0])))
            value = float(projected[:, axis].mean())
            if value < midpoint[axis]:
                lower[axis] = max(lower[axis], value)
            else:
                upper[axis] = min(upper[axis], value)
        obstacle_points = np.concatenate((aligned[np.abs(aligned[:, 1]) <= .05],
                                          relaxed_aligned[(relaxed_aligned[:, 1] >= .20) & (relaxed_aligned[:, 1] <= 1.85)]))
        boxes = extract_obstacles(obstacle_points, axes, (lower[0], upper[0], lower[1], upper[1]),
                                  ceiling=float(metadata.get("ceilingHeight", {}).get("valueM", 2.5)), cameras=centers)
        evidence = Evidence(source="PHOTO_OBSERVED", review="PROPOSED", uncertaintyM=None)
        proposal.proposedObstacles = [Obstacle(id=f"obstacle-{index}", label=f"Obstacle {index + 1}",
                                               centerX=x, centerZ=z, yawDeg=yaw, widthM=width, depthM=depth,
                                               bottomM=0, topM=top, evidence=evidence)
                                      for index, (x, z, width, depth, top, yaw, _fill) in enumerate(boxes)]
    annotation_count = 0
    if detector is not None and proposal.proposedObstacles and basis is not None:
        import torch

        # Release network outputs from CUDA before loading the detection model.
        for prediction in predictions:
            for key, value in prediction.items():
                if isinstance(value, torch.Tensor):
                    prediction[key] = value.detach().cpu()
        gc.collect()
        if torch.cuda.is_available():
            torch.cuda.empty_cache()
            torch.cuda.reset_peak_memory_stats()
        started = time.perf_counter()
        proposal.proposedObstacles = annotate_obstacles(proposal.proposedObstacles, photos, predictions, basis, origin, detector)
        metrics["detector_s"] = time.perf_counter() - started
        metrics["detector_peak_allocated_mib"] = torch.cuda.max_memory_allocated() / 1024**2 if torch.cuda.is_available() else None
        metrics["detector_peak_reserved_mib"] = torch.cuda.max_memory_reserved() / 1024**2 if torch.cuda.is_available() else None
        metrics["detector_error"] = getattr(detector, "last_error", None)
        annotation_count = sum(obstacle.category is not None for obstacle in proposal.proposedObstacles)
    if preview:
        corners_by_id = {corner.id: np.array([corner.x, corner.z]) for corner in proposal.proposedCorners}
        observed_segments = [(corners_by_id[wall.startCornerId], corners_by_id[wall.endCornerId], 0)
                             for wall in proposal.proposedWalls if wall.evidence.source == "PHOTO_OBSERVED"]
        inferred_segments = [(corners_by_id[wall.startCornerId], corners_by_id[wall.endCornerId], 0)
                             for wall in proposal.proposedWalls if wall.evidence.source == "MODEL_INFERRED"]
        render_plan(preview.with_name("floorplan.png"), aligned, centers, directions,
                    observed_segments, aligned_frame=basis is not None,
                    candidate_rectangles=candidate_rectangles, obstacles=proposal.proposedObstacles,
                    inferred_segments=inferred_segments)
    metrics.update({"valid_points": len(points), "registration": "not verified", "floor_status": floor_status,
                    "floor_tiles_observed": 0, "observed_floor_m2": 0, "wall_count": len(proposal.proposedWalls),
                    "corner_count": len(proposal.proposedCorners), "verificationErrorM": None,
                    "shell_bounds": proposal.shellBounds.model_dump() if proposal.shellBounds else None,
                    "inferred_wall_sides": sum(wall.evidence.source == "MODEL_INFERRED" for wall in proposal.proposedWalls),
                    "diagnostic_wall_segments": len(diagnostic_segments),
                    "missing_wall_sides": max(0, 4 - len(diagnostic_segments)),
                    "candidate_floor_tiles": int(round(sum((x1 - x0) * (z1 - z0) for x0, z0, x1, z1 in candidate_rectangles) / .01)),
                    "candidate_floor_tiles_before_veto": tiles_before,
                    "candidate_floor_m2": float(sum((x1 - x0) * (z1 - z0) for x0, z0, x1, z1 in candidate_rectangles)),
                    "candidate_floor_status": "diagnostic only: five samples do not certify complete tiles or registration",
                    "obstacle_count": len(proposal.proposedObstacles),
                    "detector_annotations_count": annotation_count,
                    "obstacles": [{"label": obstacle.label, "category": obstacle.category, "colorHex": obstacle.colorHex, "widthM": obstacle.widthM, "depthM": obstacle.depthM, "topM": obstacle.topM, "yawDeg": obstacle.yawDeg, "fillRatio": box[6]} for obstacle, box in zip(proposal.proposedObstacles, boxes)],
                    "wall_angles_deg": [float(np.degrees(np.arctan2((end - start)[1], (end - start)[0]))) for start, end, _ in diagnostic_segments],
                    "mean_confidence_per_view": confidences,
                    "dataset_role": metadata.get("datasetRole", "unspecified"),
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
                segments: list[tuple[np.ndarray, np.ndarray, int]], aligned_frame: bool,
                candidate_rectangles: list[tuple[float, float, float, float]] | None = None,
                obstacles: list[Obstacle] | None = None,
                inferred_segments: list[tuple[np.ndarray, np.ndarray, int]] | None = None) -> None:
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
    for x0, z0, x1, z1 in candidate_rectangles or []:
        draw.rectangle((int(40 + (x0 - lo[0]) * scale), int(680 - (z1 - lo[1]) * scale),
                        int(40 + (x1 - lo[0]) * scale), int(680 - (z0 - lo[1]) * scale)), fill=(55, 205, 80))
    if obstacles:
        overlay = Image.new("RGBA", image.size)
        overlay_draw = ImageDraw.Draw(overlay)
        for obstacle in obstacles:
            angle = np.radians(obstacle.yawDeg)
            u = np.array([np.cos(angle), -np.sin(angle)]) * obstacle.widthM / 2
            v = np.array([np.sin(angle), np.cos(angle)]) * obstacle.depthM / 2
            center = np.array([obstacle.centerX, obstacle.centerZ])
            corners = [center - u - v, center + u - v, center + u + v, center - u + v]
            polygon = [(int(40 + (p[0] - lo[0]) * scale), int(680 - (p[1] - lo[1]) * scale)) for p in corners]
            color = tuple(bytes.fromhex(obstacle.colorHex[1:])) if obstacle.colorHex else (255, 115, 35)
            overlay_draw.polygon(polygon, fill=(*color, 90), outline=(*color, 255), width=2)
            label = f"{obstacle.label} ({obstacle.category})" if obstacle.category else obstacle.label
            overlay_draw.text(polygon[0], label, fill=(255, 255, 255, 255), stroke_width=1, stroke_fill=(0, 0, 0, 255))
        image = Image.alpha_composite(image.convert("RGBA"), overlay)
        draw = ImageDraw.Draw(image)
    for start, end, _ in segments:
        a = (int(40 + (start[0] - lo[0]) * scale), int(680 - (start[1] - lo[1]) * scale))
        b = (int(40 + (end[0] - lo[0]) * scale), int(680 - (end[1] - lo[1]) * scale))
        draw.line((a, b), fill=(65, 140, 255), width=3)
    for start, end, _ in inferred_segments or []:
        a = np.array([40 + (start[0] - lo[0]) * scale, 680 - (start[1] - lo[1]) * scale])
        b = np.array([40 + (end[0] - lo[0]) * scale, 680 - (end[1] - lo[1]) * scale])
        steps = max(1, int(np.linalg.norm(b - a) / 8))
        for step in range(0, steps, 2):
            first, last = a + (b - a) * step / steps, a + (b - a) * min(step + 1, steps) / steps
            draw.line((tuple(first), tuple(last)), fill=(255, 165, 40), width=3)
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
    draw.text((40, 33), "Green: candidate tiles; blue: observed walls; dashed orange: inferred", fill="white")
    image.save(path)
