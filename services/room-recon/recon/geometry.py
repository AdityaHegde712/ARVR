"""Geometry primitives for room reconstruction, using column-vector frames."""

from dataclasses import dataclass
from pathlib import Path
from typing import Literal
from zipfile import BadZipFile

import numpy as np
from numpy.typing import NDArray

from .schemas import Corner, Evidence, ShellBounds, Wall


@dataclass(frozen=True)
class ResolvedPoint:
    status: Literal["OK", "OUT_OF_BOUNDS", "INVALID_DEPTH", "UNAVAILABLE"]
    x: float | None = None
    y: float | None = None
    z: float | None = None
    error_bound_m: float | None = None
    frame_id: str | None = None
    reason: str | None = None


def fit_cuboid_shell(segments: list[tuple[NDArray, NDArray, int]], points_aligned: NDArray,
                     ceiling_height_m: float = 2.5) -> tuple[ShellBounds, list[Corner], list[Wall]]:
    """Enclose robust point extents without treating unsupported edges as observed."""
    points = np.asarray(points_aligned, dtype=float)
    if points.ndim != 2 or points.shape[1] != 3:
        raise ValueError("Expected aligned 3D points")
    points = points[np.isfinite(points).all(axis=1)]
    valid_segments = []
    for start, end, _ in segments:
        start, end = np.asarray(start, dtype=float), np.asarray(end, dtype=float)
        if start.shape == (2,) and end.shape == (2,) and np.isfinite(start).all() and np.isfinite(end).all() and np.linalg.norm(end - start) > 1e-9:
            valid_segments.append((start, end))
    if not len(points) and not valid_segments:
        raise ValueError("No points or wall segments")
    direction = max(valid_segments, key=lambda segment: np.linalg.norm(segment[1] - segment[0])) if valid_segments else None
    angle = float(np.arctan2(*(direction[1] - direction[0])[::-1])) if direction else 0.0
    axes = np.array([[np.cos(angle), np.sin(angle)], [-np.sin(angle), np.cos(angle)]])
    extents = []
    if len(points):
        extents.extend(np.percentile(points[:, [0, 2]] @ axes.T, [2, 98], axis=0))
    if valid_segments:
        extents.extend(np.array([point for segment in valid_segments for point in segment]) @ axes.T)
    low, high = np.min(extents, axis=0), np.max(extents, axis=0)
    width, length = high - low
    shell = ShellBounds(widthM=float(width), lengthM=float(length), heightM=ceiling_height_m, yawDeg=float(-np.degrees(angle)))
    local = np.array([[low[0], low[1]], [low[0], high[1]], [high[0], high[1]], [high[0], low[1]]])
    world = local @ axes
    corners = [Corner(id=f"corner-{index}", x=float(point[0]), z=float(point[1])) for index, point in enumerate(world)]
    observed = set()
    for start, end in valid_segments:
        direction = end - start
        direction /= np.linalg.norm(direction)
        candidates = []
        for index in range(4):
            a, b = world[index], world[(index + 1) % 4]
            tangent = (b - a) / np.linalg.norm(b - a)
            if abs(direction @ tangent) < np.cos(np.radians(20)):
                continue
            normal = np.array([-tangent[1], tangent[0]])
            distance = abs(((start + end) / 2 - a) @ normal)
            if distance <= .35:
                candidates.append((distance, index))
        if candidates:
            observed.add(min(candidates)[1])
    walls = [Wall(id=f"wall-{index}", startCornerId=corners[index].id,
                  endCornerId=corners[(index + 1) % 4].id,
                  evidence=Evidence(source="PHOTO_OBSERVED" if index in observed else "MODEL_INFERRED",
                                    review="PROPOSED", uncertaintyM=None)) for index in range(4)]
    return shell, corners, walls


def save_point_cache(job_dir: Path, photos: dict[str, tuple[NDArray, NDArray]],
                     basis: NDArray, origin: NDArray, frame_id: str = "room") -> None:
    """Persist indexed world pointmaps and their room frame without pickle."""
    basis, origin = np.asarray(basis, float), np.asarray(origin, float)
    if basis.shape != (3, 3) or origin.shape != (3,) or not np.isfinite(basis).all() or not np.isfinite(origin).all():
        raise ValueError("Invalid room frame")
    payload = {"photo_ids": np.array(list(photos), dtype=str), "basis": basis,
               "origin": origin, "frame_id": np.array(frame_id)}
    for index, (points, mask) in enumerate(photos.values()):
        points, mask = np.asarray(points, dtype=np.float32), np.asarray(mask, dtype=bool)
        if points.ndim != 3 or points.shape[2] != 3 or mask.shape != points.shape[:2]:
            raise ValueError("Pointmap and mask dimensions do not match")
        payload[f"points_{index}"] = points
        payload[f"mask_{index}"] = mask
    Path(job_dir).mkdir(parents=True, exist_ok=True)
    np.savez_compressed(Path(job_dir) / "points_cache.npz", **payload)


def resolve_point(job_dir: Path, photo_id: str, u: float, v: float) -> ResolvedPoint:
    try:
        u, v = float(u), float(v)
    except (TypeError, ValueError, OverflowError):
        return ResolvedPoint("OUT_OF_BOUNDS", reason="UV must be finite normalized coordinates")
    if not np.isfinite((u, v)).all() or not (0 <= u <= 1 and 0 <= v <= 1):
        return ResolvedPoint("OUT_OF_BOUNDS", reason="UV must be between zero and one")
    try:
        with np.load(Path(job_dir) / "points_cache.npz", allow_pickle=False) as cache:
            ids = cache["photo_ids"].tolist()
            if photo_id not in ids:
                return ResolvedPoint("UNAVAILABLE", reason="Photo is not in the point cache")
            index = ids.index(photo_id)
            points, mask = cache[f"points_{index}"], cache[f"mask_{index}"]
            basis, origin = cache["basis"], cache["origin"]
            frame_id = str(cache["frame_id"].item())
            if points.ndim != 3 or points.shape[2] != 3 or mask.shape != points.shape[:2] or not points.shape[0] or not points.shape[1] or basis.shape != (3, 3) or origin.shape != (3,) or not np.isfinite(basis).all() or not np.isfinite(origin).all():
                return ResolvedPoint("UNAVAILABLE", reason="Point cache has invalid dimensions or frame")
            row, col = round(v * (points.shape[0] - 1)), round(u * (points.shape[1] - 1))
            if not mask[row, col] or not np.isfinite(points[row, col]).all():
                return ResolvedPoint("INVALID_DEPTH", reason="No valid depth at this pixel")
            value = (points[row, col] - origin) @ basis
            if not np.isfinite(value).all():
                return ResolvedPoint("INVALID_DEPTH", reason="Transformed depth is not finite")
            nearby = points[max(0, row - 1):row + 2, max(0, col - 1):col + 2]
            nearby_mask = mask[max(0, row - 1):row + 2, max(0, col - 1):col + 2] & np.isfinite(nearby).all(axis=2)
            neighbors = nearby[nearby_mask]
            spread = float(np.max(np.linalg.norm(neighbors - points[row, col], axis=1)))
            return ResolvedPoint("OK", *(float(x) for x in value), error_bound_m=.03 + spread, frame_id=frame_id)
    except (OSError, ValueError, KeyError, TypeError, IndexError, EOFError, BadZipFile):
        return ResolvedPoint("UNAVAILABLE", reason="Point cache is missing or invalid")


def _unit(vector: NDArray) -> NDArray:
    vector = np.asarray(vector, dtype=float)
    norm = np.linalg.norm(vector)
    if vector.shape != (3,) or not np.isfinite(norm) or norm < 1e-9:
        raise ValueError("Expected a finite, nonzero three-dimensional vector")
    return vector / norm


def align_frame(up: NDArray, first_wall: NDArray) -> NDArray:
    """Return B=[x y z], mapping room column vectors to world vectors."""
    y = _unit(up)
    x = _unit(np.asarray(first_wall, dtype=float) - np.dot(first_wall, y) * y)
    z = _unit(np.cross(x, y))
    return np.column_stack((x, y, z))


def floor_plane(points: NDArray, up: NDArray, tolerance: float = 0.02,
                iterations: int = 500, seed: int = 0) -> tuple[NDArray, float, NDArray]:
    """Fit a horizontal plane, requiring upward orientation and nondegenerate support."""
    points = np.asarray(points, dtype=float)
    up = _unit(up)
    if points.ndim != 2 or points.shape[1] != 3 or len(points) < 3 or tolerance <= 0:
        raise ValueError("At least three points and a positive tolerance are required")
    if not np.isfinite(points).all():
        raise ValueError("Points must be finite")
    rng = np.random.default_rng(seed)
    best = np.zeros(len(points), dtype=bool)
    for _ in range(iterations):
        a, b, c = points[rng.choice(len(points), 3, replace=False)]
        normal = np.cross(b - a, c - a)
        if np.linalg.norm(normal) < 1e-9:
            continue
        normal = _unit(normal)
        if abs(normal @ up) < 0.9:
            continue
        mask = np.abs((points - a) @ normal) <= tolerance
        if mask.sum() > best.sum():
            best = mask
    if best.sum() < 3:
        raise ValueError("NO_FLOOR_FOUND")
    center = points[best].mean(axis=0)
    _, singular, vh = np.linalg.svd(points[best] - center, full_matrices=False)
    if singular[1] < 1e-9:
        raise ValueError("NO_FLOOR_FOUND")
    normal = vh[-1]
    if normal @ up < 0:
        normal = -normal
    if normal @ up < 0.9:
        raise ValueError("NO_FLOOR_FOUND")
    offset = -float(normal @ center)
    return normal, offset, np.abs(points @ normal + offset) <= tolerance


def lowest_floor_plane(points: NDArray, up: NDArray, cameras: NDArray,
                       tolerance: float = .02) -> tuple[NDArray, float, NDArray]:
    """Find the lowest supported horizontal candidate below all camera centres."""
    points = np.asarray(points, dtype=float)
    cameras = np.asarray(cameras, dtype=float)
    up = _unit(up)
    if points.ndim != 2 or points.shape[1] != 3 or cameras.ndim != 2 or cameras.shape[1] != 3 or not len(cameras):
        raise ValueError("Invalid points or cameras")
    points = points[np.isfinite(points).all(axis=1)]
    if len(points) < 50 or not np.isfinite(cameras).all():
        raise ValueError("NO_FLOOR_FOUND")
    rng = np.random.default_rng(0)
    sample = points[rng.choice(len(points), min(len(points), 6000), replace=False)]
    height = sample @ up
    eligible = height < (cameras @ up).min() - .1
    sample, height = sample[eligible], height[eligible]
    if len(sample) < 50:
        raise ValueError("NO_FLOOR_FOUND")
    bins = np.floor(height / (2 * tolerance)).astype(int)
    minimum = max(40, int(len(sample) * .01))
    candidates = []
    bin_ids, counts = np.unique(bins, return_counts=True)
    for bin_id in bin_ids[counts >= max(10, minimum // 4)]:
        selection = np.abs(height - (bin_id + .5) * 2 * tolerance) <= 3 * tolerance
        subset = sample[selection]
        if len(subset) < minimum:
            continue
        try:
            normal, offset, inliers = floor_plane(subset, up, tolerance, iterations=40)
        except ValueError:
            continue
        if inliers.sum() < minimum:
            continue
        center = subset[inliers].mean(axis=0)
        projected = subset[inliers] - center
        singular = np.linalg.svd(projected, compute_uv=False)
        if singular[1] / np.sqrt(inliers.sum()) < .1:
            continue
        candidates.append((float(center @ up), normal, offset))
    if not candidates:
        raise ValueError("NO_FLOOR_FOUND")
    _, normal, offset = min(candidates, key=lambda candidate: candidate[0])
    return normal, offset, np.abs(points @ normal + offset) <= tolerance


def tile_rectangles(tiles: NDArray, size: float = .1, origin: tuple[float, float] = (0., 0.)) -> list[tuple[float, float, float, float]]:
    """Create exact row runs; unknown cells, including holes, are never bridged."""
    tiles = np.asarray(tiles, dtype=bool)
    if tiles.ndim != 2 or size <= 0:
        raise ValueError("Invalid tile grid")
    rectangles = []
    for row, line in enumerate(tiles):
        col = 0
        while col < len(line):
            if not line[col]:
                col += 1
                continue
            start = col
            while col < len(line) and line[col]:
                col += 1
            rectangles.append((origin[0] + start * size, origin[1] + row * size,
                               origin[0] + col * size, origin[1] + (row + 1) * size))
    return rectangles


def observed_tiles(whole_tile_masks: NDArray, residuals: NDArray, camera_centers: NDArray,
                   baseline: float = .03, tolerance: float = .02) -> NDArray:
    """Intersect already-eroded whole-tile floor support from translated views."""
    masks = np.asarray(whole_tile_masks, dtype=bool)
    residuals = np.asarray(residuals, dtype=float)
    centers = np.asarray(camera_centers, dtype=float)
    if masks.ndim != 3 or residuals.shape != masks.shape or centers.shape != (len(masks), 3):
        raise ValueError("Invalid view evidence")
    if baseline <= 0 or tolerance <= 0 or not np.isfinite(centers).all():
        raise ValueError("Invalid visibility thresholds")
    supported = masks & np.isfinite(residuals) & (np.abs(residuals) <= tolerance)
    result = np.zeros(masks.shape[1:], dtype=bool)
    for first in range(len(masks)):
        for second in range(first + 1, len(masks)):
            if np.linalg.norm(centers[first] - centers[second]) >= baseline:
                result |= supported[first] & supported[second]
    return result


def extract_wall_segments(points: NDArray, normals: NDArray, min_support: int = 30,
                          max_gap: float = .25) -> list[tuple[NDArray, NDArray, int]]:
    """Extract supported Manhattan-aligned segments without extending their endpoints."""
    points, normals = np.asarray(points, float), np.asarray(normals, float)
    if points.ndim != 2 or points.shape[1] != 3 or normals.shape != points.shape:
        raise ValueError("Expected matching 3D points and normals")
    lengths = np.linalg.norm(normals, axis=1)
    valid = np.isfinite(points).all(axis=1) & np.isfinite(normals).all(axis=1) & (lengths > 1e-9)
    valid &= (points[:, 1] >= .3) & (points[:, 1] <= 2.)
    valid &= np.abs(normals[:, 1]) <= .25 * lengths
    points, normals = points[valid], normals[valid]
    if len(points) < min_support * 2:
        return []
    angles = np.arctan2(normals[:, 2], normals[:, 0])
    average = np.mean(np.exp(4j * angles))
    if abs(average) < .15:
        return []
    theta = np.angle(average) / 4
    axes = (np.array([np.cos(theta), np.sin(theta)]), np.array([-np.sin(theta), np.cos(theta)]))
    horizontal_normals = normals[:, [0, 2]]
    horizontal_normals /= np.maximum(np.linalg.norm(horizontal_normals, axis=1, keepdims=True), 1e-9)
    segments = []
    for axis_index, axis in enumerate(axes):
        selected = np.abs(horizontal_normals @ axis) >= .95
        plane_points = points[selected][:, [0, 2]]
        if len(plane_points) < min_support:
            continue
        tangent = np.array([-axis[1], axis[0]])
        offsets = plane_points @ axis
        bins = np.floor(offsets / .1).astype(int)
        unique, counts = np.unique(bins, return_counts=True)
        for bin_id in unique[counts >= min_support]:
            subset = plane_points[bins == bin_id]
            along = np.sort(subset @ tangent)
            groups = np.split(along, np.flatnonzero(np.diff(along) > max_gap) + 1)
            for group in groups:
                if len(group) < min_support or group[-1] - group[0] < .4:
                    continue
                offset = float(np.median(subset @ axis))
                segments.append((offset * axis + group[0] * tangent,
                                 offset * axis + group[-1] * tangent, axis_index))
    return segments if len({segment[2] for segment in segments}) == 2 else []


def refine_wall_line(points: NDArray, seed: NDArray, floor: NDArray, center: NDArray) -> tuple[NDArray, NDArray] | None:
    """Fit an independently oriented side and reject substantial exterior floor."""
    points = np.asarray(points, float)
    if len(points) < 3:
        return None
    seed = np.asarray(seed, float) / np.linalg.norm(seed)
    rng = np.random.default_rng(42)
    best = np.zeros(len(points), dtype=bool)
    for _ in range(100):
        a, b = points[rng.choice(len(points), 2, replace=False)]
        tangent = b - a
        length = np.linalg.norm(tangent)
        if length < .5:
            continue
        normal = np.array([-tangent[1], tangent[0]]) / length
        if abs(normal @ seed) < np.cos(np.radians(10)):
            continue
        mask = np.abs((points - a) @ normal) <= .04
        if mask.sum() > best.sum():
            best = mask
    if best.sum() < 3:
        return None
    fitted = points[best]
    origin = fitted.mean(axis=0)
    _, _, vh = np.linalg.svd(fitted - origin, full_matrices=False)
    tangent = vh[0]
    normal = np.array([-tangent[1], tangent[0]])
    if abs(normal @ seed) < np.cos(np.radians(10)):
        return None
    if normal @ (origin - center) < 0:
        normal = -normal
    if len(floor) and np.mean((floor - origin) @ normal > .25) >= .12:
        return None
    along = (fitted - origin) @ tangent
    low, high = np.percentile(along, [1, 99])
    if high - low < .85:
        return None
    return origin + low * tangent, origin + high * tangent


def clean_perimeter(points: NDArray, normals: NDArray, center: NDArray,
                    min_support: int = 30, floor_points: NDArray | None = None) -> list[tuple[NDArray, NDArray, int]]:
    """Find supported outer wall lines; do not add missing sides."""
    points, normals = np.asarray(points, float), np.asarray(normals, float)
    center = np.asarray(center, float)
    lengths = np.linalg.norm(normals, axis=1)
    valid = (np.isfinite(points).all(axis=1) & np.isfinite(normals).all(axis=1)
             & (lengths > 1e-9) & (np.abs(normals[:, 1]) <= .25 * lengths)
             & (points[:, 1] >= .50) & (points[:, 1] <= 2.2))
    points, normals = points[valid], normals[valid]
    if len(points) < min_support:
        return []
    angles = np.mod(np.arctan2(normals[:, 2], normals[:, 0]), np.pi / 2)
    histogram, edges = np.histogram(angles, bins=90, range=(0, np.pi / 2))
    theta = (edges[np.argmax(histogram)] + edges[np.argmax(histogram) + 1]) / 2
    axes = np.array([[np.cos(theta), np.sin(theta)], [-np.sin(theta), np.cos(theta)]])
    horiz = normals[:, [0, 2]]
    horiz /= np.maximum(np.linalg.norm(horiz, axis=1, keepdims=True), 1e-9)
    result = []
    for axis_index, axis in enumerate(axes):
        keep = np.abs(horiz @ axis) >= .95
        plane, offset = points[keep], points[keep][:, [0, 2]] @ axis
        if len(plane) < min_support:
            continue
        bins = np.floor(offset / .02).astype(int)
        ids, counts = np.unique(bins, return_counts=True)
        peaks = ids[counts >= max(3, min_support // 8)]
        groups = np.split(peaks, np.flatnonzero(np.diff(peaks) * .02 > .15) + 1)
        candidates = []
        tangent = np.array([-axis[1], axis[0]])
        for group in groups:
            if not len(group):
                continue
            selected = np.isin(bins, group)
            subset = plane[selected]
            if len(subset) < min_support:
                continue
            along = subset[:, [0, 2]] @ tangent
            low, high = np.percentile(along, [1, 99])
            hmin, hmax = np.percentile(subset[:, 1], [2, 98])
            if high - low < .85 or hmax - hmin < .45:
                continue
            median = float(np.median(offset[selected]))
            candidates.append((median, subset[:, [0, 2]]))
        midpoint = float(center @ axis)
        for sign in (-1, 1):
            side = sorted((candidate for candidate in candidates if sign * (candidate[0] - midpoint) > .15),
                          key=lambda item: sign * item[0], reverse=True)
            floor = np.empty((0, 2)) if floor_points is None else np.asarray(floor_points)[:, [0, 2]]
            for _, subset in side:
                line = refine_wall_line(subset, axis, floor, center)
                if line is not None:
                    result.append((*line, axis_index))
                    break
    if len({segment[2] for segment in result}) != 2:
        return []
    # Intersections are accepted only near both observed segment endpoints.
    result = [(start.copy(), end.copy(), axis) for start, end, axis in result]
    for first in range(len(result)):
        for second in range(first + 1, len(result)):
            a, b, axis_a = result[first]
            c, d, axis_b = result[second]
            if axis_a == axis_b:
                continue
            direction_a, direction_b = b - a, d - c
            matrix = np.column_stack((direction_a, -direction_b))
            try:
                t, _ = np.linalg.solve(matrix, c - a)
            except np.linalg.LinAlgError:
                continue
            cross = a + t * direction_a
            index_a = int(np.argmin([np.linalg.norm(cross - a), np.linalg.norm(cross - b)]))
            index_b = int(np.argmin([np.linalg.norm(cross - c), np.linalg.norm(cross - d)]))
            if np.linalg.norm(cross - result[first][index_a]) <= .25 and np.linalg.norm(cross - result[second][index_b]) <= .25:
                result[first][index_a][:] = cross
                result[second][index_b][:] = cross
    return result


def project_floor_tiles(views: list[tuple[NDArray, NDArray, NDArray, NDArray]],
                        origin: tuple[float, float], shape: tuple[int, int], size: float = .1) -> NDArray:
    """Project five tile samples into two translated views as a draft diagnostic."""
    from scipy.ndimage import binary_erosion

    rows, cols = np.indices(shape)
    x = origin[0] + cols.ravel() * size
    z = origin[1] + rows.ravel() * size
    offsets = np.array([[0, 0], [size, 0], [0, size], [size, size], [size / 2, size / 2]])
    samples = np.empty((len(x), 5, 3))
    samples[:, :, 0] = x[:, None] + offsets[None, :, 0]
    samples[:, :, 1] = 0
    samples[:, :, 2] = z[:, None] + offsets[None, :, 1]
    masks, centers = [], []
    for pose, intrinsics, xyz, valid in views:
        pose, intrinsics, xyz = map(lambda value: np.asarray(value, float), (pose, intrinsics, xyz))
        valid = binary_erosion(np.asarray(valid, bool), iterations=2, border_value=0)
        centers.append(pose[:3, 3])
        camera = (samples - pose[:3, 3]) @ pose[:3, :3]
        uvw = camera @ intrinsics.T
        depth = camera[:, :, 2]
        with np.errstate(divide="ignore", invalid="ignore"):
            uv = uvw[:, :, :2] / uvw[:, :, 2:3]
        finite = np.isfinite(uv).all(axis=2) & (depth > 0)
        uv = np.where(np.isfinite(uv), uv, -1)
        pixel = np.rint(uv).astype(int)
        inside = finite & (pixel[:, :, 0] >= 0) & (pixel[:, :, 0] < valid.shape[1]) & (pixel[:, :, 1] >= 0) & (pixel[:, :, 1] < valid.shape[0])
        u = np.clip(pixel[:, :, 0], 0, valid.shape[1] - 1)
        v = np.clip(pixel[:, :, 1], 0, valid.shape[0] - 1)
        observed = xyz[v, u]
        consistent = np.isfinite(observed).all(axis=2) & (np.abs(observed[:, :, 1]) <= .03)
        consistent &= np.linalg.norm(observed[:, :, [0, 2]] - samples[:, :, [0, 2]], axis=2) <= .08
        masks.append((inside & valid[v, u] & consistent).all(axis=1).reshape(shape))
    if len(masks) < 2:
        return np.zeros(shape, dtype=bool)
    return observed_tiles(np.array(masks), np.zeros_like(masks, dtype=float), np.array(centers), baseline=.08, tolerance=.03)


def foreground_tile_veto(tiles: NDArray, origin: tuple[float, float], points: NDArray, size: float = .1) -> NDArray:
    result = np.asarray(tiles, bool).copy()
    points = np.asarray(points, float)
    points = points[np.isfinite(points).all(axis=1) & (points[:, 1] >= .15) & (points[:, 1] <= 1.85)]
    coords = np.floor((points[:, [0, 2]] - origin) / size).astype(int)
    valid = (coords[:, 0] >= 0) & (coords[:, 0] < result.shape[1]) & (coords[:, 1] >= 0) & (coords[:, 1] < result.shape[0])
    counts = np.zeros(result.shape, dtype=int)
    np.add.at(counts, (coords[valid, 1], coords[valid, 0]), 1)
    result[counts >= 3] = False
    return result


def obstacle_grid(points: NDArray, axes: NDArray, bounds: tuple[float, float, float, float], cameras: NDArray) -> tuple[NDArray, NDArray]:
    points, axes = np.asarray(points, float), np.asarray(axes, float)
    u0, u1, v0, v1 = bounds
    shape = tuple(np.ceil((np.array([u1, v1]) - [u0, v0]) / .05).astype(int) + 1)
    if min(shape) <= 0 or np.prod(shape) > 2_000_000:
        raise ValueError("Invalid obstacle bounds")
    uv = points[:, [0, 2]] @ axes.T
    valid = (np.isfinite(points).all(axis=1) & (uv[:, 0] >= u0 + .12) & (uv[:, 0] <= u1 - .12)
             & (uv[:, 1] >= v0 + .12) & (uv[:, 1] <= v1 - .12))
    indices = np.zeros((len(points), 2), dtype=int)
    indices[valid] = np.floor((uv[valid] - [u0, v0]) / .05).astype(int)
    elevated, floor = np.zeros(shape, int), np.zeros(shape, int)
    high = valid & (points[:, 1] >= .20) & (points[:, 1] <= 1.85)
    low = valid & (np.abs(points[:, 1]) <= .05)
    np.add.at(elevated, (indices[high, 0], indices[high, 1]), 1)
    np.add.at(floor, (indices[low, 0], indices[low, 1]), 1)
    grid = (elevated >= 7) & (floor <= 1.5 * elevated)
    row, col = np.indices(shape)
    centers = np.stack((u0 + (row + .5) * .05, v0 + (col + .5) * .05), axis=-1)
    for camera in np.asarray(cameras).reshape(-1, 3):
        camera_uv = camera[[0, 2]] @ axes.T
        grid[np.linalg.norm(centers - camera_uv, axis=2) <= .22] = False
    return grid, indices


def split_component(cells: NDArray, depth: int = 0) -> list[NDArray]:
    cells = np.asarray(cells, int)
    low, high = cells.min(axis=0), cells.max(axis=0)
    fill = len(cells) / np.prod(high - low + 1)
    if fill >= .52 or depth >= 1:
        return [cells]
    axis = int(np.argmax(high - low))
    options = []
    for cut in range(low[axis], high[axis]):
        left, right = cells[cells[:, axis] <= cut], cells[cells[:, axis] > cut]
        if len(left) >= 60 and len(right) >= 60:
            options.append((min(np.sum(cells[:, axis] == cut), np.sum(cells[:, axis] == cut + 1)), cut))
    if not options:
        return [cells]
    _, cut = min(options, key=lambda item: (item[0], abs(item[1] - (low[axis] + high[axis]) / 2)))
    return split_component(cells[cells[:, axis] <= cut], depth + 1) + split_component(cells[cells[:, axis] > cut], depth + 1)


def minimum_area_box(points: NDArray, padding: float = .02) -> tuple[float, float, float, float, float]:
    from scipy.spatial import ConvexHull, QhullError

    points = np.asarray(points, float)
    try:
        hull = points[ConvexHull(points).vertices]
    except QhullError:
        hull = points
    edges = np.roll(hull, -1, axis=0) - hull
    angles = np.unique(np.mod(np.arctan2(edges[:, 1], edges[:, 0]), np.pi / 2))
    best = None
    for angle in angles:
        axes = np.array([[np.cos(angle), np.sin(angle)], [-np.sin(angle), np.cos(angle)]])
        uv = points @ axes.T
        low, high = uv.min(axis=0), uv.max(axis=0)
        area = np.prod(high - low)
        if best is None or area < best[0]:
            best = (area, axes, low, high, angle)
    _, axes, low, high, angle = best
    center = ((low + high) / 2) @ axes
    return float(center[0]), float(center[1]), float(high[0] - low[0] + 2 * padding), float(high[1] - low[1] + 2 * padding), float(-np.degrees(angle))


def extract_obstacles(points: NDArray, axes: NDArray, bounds: tuple[float, float, float, float],
                      ceiling: float = 2.5, cameras: NDArray | None = None) -> list[tuple[float, float, float, float, float, float, float]]:
    from scipy.ndimage import binary_opening, generate_binary_structure, label

    points = np.asarray(points, float)
    cameras = np.empty((0, 3)) if cameras is None else cameras
    grid, indices = obstacle_grid(points, axes, bounds, cameras)
    grid = binary_opening(grid, structure=generate_binary_structure(2, 1))
    labels, count = label(grid)
    boxes = []
    for component in range(1, count + 1):
        cells = np.argwhere(labels == component)
        if len(cells) < 60:
            continue
        for group in split_component(cells):
            membership = np.zeros(grid.shape, bool)
            membership[group[:, 0], group[:, 1]] = True
            member = membership[indices[:, 0], indices[:, 1]] & (points[:, 1] >= .20) & (points[:, 1] <= 1.85)
            if not member.any():
                continue
            # Cell corners bound all occupancy, rather than only sampled centres.
            uv = np.array([bounds[0], bounds[2]]) + group * .05
            corners = np.concatenate([uv + offset for offset in ([0, 0], [.05, 0], [0, .05], [.05, .05])]) @ axes
            x, z, width, depth, yaw = minimum_area_box(corners)
            top = min(ceiling, float(np.percentile(points[member, 1], 98)) + .05)
            fill = min(1., len(group) * .05**2 / (width * depth))
            boxes.append((x, z, width, depth, top, yaw, float(fill)))
    return boxes


@dataclass(frozen=True)
class ScaleResult:
    scale: float
    relative_error: float
    verification_errors: tuple[float, ...]
    caution: bool


def calibrate_scale(reconstructed: float, measured: float, reconstructed_error: float,
                    measured_error: float, checks: list[tuple[float, float, float]]) -> ScaleResult:
    """Calibrate once; checks contain independent (model, tape, total error) spans.

    Scale remains caution: spans alone do not establish local registration bounds.
    """
    values = (reconstructed, measured, reconstructed_error, measured_error)
    if not np.isfinite(values).all() or reconstructed_error < 0 or measured_error < 0:
        raise ValueError("Invalid calibration uncertainty")
    if reconstructed <= reconstructed_error or measured <= measured_error:
        raise ValueError("Calibration bounds must be positive")
    scale = measured / reconstructed
    lower = (measured - measured_error) / (reconstructed + reconstructed_error)
    upper = (measured + measured_error) / (reconstructed - reconstructed_error)
    relative_error = max(1 - lower / scale, upper / scale - 1)
    errors = []
    for model_length, tape_length, uncertainty in checks:
        if not np.isfinite((model_length, tape_length, uncertainty)).all() or min(model_length, tape_length) <= 0 or uncertainty < 0:
            raise ValueError("Invalid verification span")
        errors.append(abs(scale * model_length - tape_length) + uncertainty)
    return ScaleResult(scale, relative_error, tuple(errors), True)


def observed_floor() -> list:
    """Return no certified floor until whole-tile multi-view evidence exists."""
    return []


def signed_area_xz(points: NDArray) -> float:
    """Outer boundaries have negative area in stored x,z coordinates."""
    points = np.asarray(points, dtype=float)
    if points.ndim != 2 or points.shape[1] != 2 or len(points) < 3 or not np.isfinite(points).all():
        raise ValueError("Expected at least three finite x,z points")
    return float(np.sum(points[:, 0] * np.roll(points[:, 1], -1) - points[:, 1] * np.roll(points[:, 0], -1)) / 2)


def error_bound(distance: float, scale_error: float, surface_error: float,
                pose_error: float, radius: float, angle_rad: float,
                catalogue_error: float, clearance: float) -> float:
    """Add worst-case independent bounds, including rotational displacement."""
    bounds = np.array([distance, scale_error, surface_error, pose_error, radius,
                       angle_rad, catalogue_error, clearance], dtype=float)
    if not np.isfinite(bounds).all() or np.any(bounds < 0):
        raise ValueError("Error bounds must be finite and nonnegative")
    rotation = 2 * radius * np.sin(min(angle_rad, np.pi) / 2)
    return float(distance * scale_error + surface_error + pose_error + rotation + catalogue_error + clearance)
