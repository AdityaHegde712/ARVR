"""Benchmark MapAnything (Apache-2.0 checkpoint) VRAM and latency on real room photos.

Every configuration runs in its own process, so peaks and load times do not leak between runs.
PyTorch is capped at the VRAM that is free at start. Without the cap, Windows can silently
spill into shared system memory, which would hide an out-of-memory result.

Setup (isolated environment, inside the git-ignored output folder):
    uv venv --python 3.12 benchmark_out/mapanything/.venv
    uv pip install --python benchmark_out/mapanything/.venv/Scripts/python.exe \
        torch==2.12.1 torchvision --index-url https://download.pytorch.org/whl/cu130
    uv pip install --python benchmark_out/mapanything/.venv/Scripts/python.exe matplotlib \
        "mapanything @ git+https://github.com/facebookresearch/map-anything.git@b9e220cd778b8559e8a868a553bc6890e684ae94"

Run:
    benchmark_out/mapanything/.venv/Scripts/python.exe scripts/benchmark_mapanything.py
"""

import argparse
import itertools
import json
import os
import subprocess
import sys
import time
import traceback
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUTPUT_DIR = ROOT / "benchmark_out" / "mapanything"
PHOTOS = [ROOT / "data" / "my_room" / f"{name}.jpg" for name in ("1000055692", "1000055693", "1000055694")]

MODEL_ID = "facebook/map-anything-apache"
MODEL_REVISION = "00f9c245bbcb60522d1ed7f9e9d88462c6e3f38a"
MODEL_LICENSE = "apache-2.0"
MIB = 1024**2

# fp32: weights as documented upstream. bf16: transformer trunk stored in half precision.
PRECISIONS = ("fp32", "bf16")
PHOTO_COUNTS = (2, 3)
MAX_POINTS = 400_000


def gpu_memory_mib() -> dict:
    fields = ("total", "used", "free")
    query = ",".join(f"memory.{field}" for field in fields)
    output = subprocess.check_output(
        ["nvidia-smi", f"--query-gpu={query}", "--format=csv,noheader,nounits"], text=True
    )
    return dict(zip(fields, map(int, output.splitlines()[0].split(","))))


def describe(value) -> str:
    if hasattr(value, "shape"):
        return f"{list(value.shape)} {value.dtype}"
    return type(value).__name__


def to_float32(value):
    """Cast every floating tensor in a nested model output, so fp32 heads accept trunk features."""
    import dataclasses

    import torch

    if isinstance(value, torch.Tensor):
        return value.float() if value.is_floating_point() else value
    if isinstance(value, (list, tuple)):
        return type(value)(to_float32(item) for item in value)
    if dataclasses.is_dataclass(value):
        return dataclasses.replace(
            value, **{field.name: to_float32(getattr(value, field.name)) for field in dataclasses.fields(value)}
        )
    return value


def run_worker(precision: str, photo_count: int, repeats: int, size: int | None) -> dict:
    started = time.perf_counter()
    memory_before = gpu_memory_mib()

    import torch
    from mapanything.models import MapAnything
    from mapanything.utils.image import load_images

    result = {
        "precision": precision,
        "photos": photo_count,
        "gpu_before_mib": memory_before,
        "fits": False,
        "stage": "load",
        "import_s": round(time.perf_counter() - started, 2),
    }
    free_bytes, total_bytes = torch.cuda.mem_get_info()
    cap = min(memory_before["free"] * MIB, free_bytes)
    torch.cuda.set_per_process_memory_fraction(cap / total_bytes)
    result["torch_cap_mib"] = round(cap / MIB)

    try:
        load_started = time.perf_counter()
        model = MapAnything.from_pretrained(MODEL_ID, revision=MODEL_REVISION).eval()
        if precision == "bf16":
            # The geometry encoders and heads run with autocast disabled and stay in fp32.
            for trunk in (model.encoder, model.info_sharing):
                trunk.to(torch.bfloat16)
                trunk.register_forward_hook(lambda _module, _inputs, output: to_float32(output))
        model.to("cuda")
        torch.cuda.synchronize()
        result["load_s"] = round(time.perf_counter() - load_started, 2)
        result["weights_mib"] = round(torch.cuda.memory_allocated() / MIB)

        resize = {} if size is None else {"resize_mode": "longest_side", "size": size}
        views = load_images([str(path) for path in PHOTOS[:photo_count]], **resize)
        result["input_shape"] = list(views[0]["img"].shape)

        result["stage"] = "inference"
        torch.cuda.reset_peak_memory_stats()
        timings = []
        for _ in range(repeats + 1):
            run_views = [dict(view) for view in views]
            torch.cuda.synchronize()
            run_started = time.perf_counter()
            predictions = model.infer(
                run_views, memory_efficient_inference=True, minibatch_size=1, use_amp=True, amp_dtype="bf16"
            )
            torch.cuda.synchronize()
            timings.append(round(time.perf_counter() - run_started, 3))

        result.update(
            fits=True,
            stage="done",
            first_inference_s=timings[0],
            warm_inference_s=timings[1:],
            warm_median_s=sorted(timings[1:])[len(timings[1:]) // 2],
            peak_allocated_mib=round(torch.cuda.max_memory_allocated() / MIB),
            peak_reserved_mib=round(torch.cuda.max_memory_reserved() / MIB),
            gpu_after_mib=gpu_memory_mib(),
            outputs={key: describe(value) for key, value in predictions[0].items()},
        )
        save_reconstruction(predictions, result, f"{precision}_{photo_count}photos")
    except torch.cuda.OutOfMemoryError as error:
        result["error"] = f"CUDA out of memory: {error}"
        result["allocated_at_failure_mib"] = round(torch.cuda.memory_allocated() / MIB)
    return result


def find_up_direction(points, camera_up, rng):
    """RANSAC for the strongest plane roughly perpendicular to the first camera's up axis."""
    import numpy as np

    sample = points[rng.choice(len(points), min(len(points), 20_000), replace=False)]
    tolerance = 0.01 * np.linalg.norm(np.percentile(sample, 95, 0) - np.percentile(sample, 5, 0))
    best_count, best_normal = 0, camera_up
    for _ in range(1500):
        a, b, c = sample[rng.choice(len(sample), 3, replace=False)]
        normal = np.cross(b - a, c - a)
        length = np.linalg.norm(normal)
        if length < 1e-9:
            continue
        normal /= length
        if normal @ camera_up < 0:
            normal = -normal
        if normal @ camera_up < 0.6:
            continue
        count = int((np.abs((sample - a) @ normal) < tolerance).sum())
        if count > best_count:
            best_count, best_normal = count, normal
    return best_normal, best_count / len(sample)


def rasterize(horizontal, vertical, depth, colors, bounds, shape):
    """Nearest-point z-buffer with a 2x2 splat. Smaller depth wins."""
    import numpy as np

    height, width = shape
    left, right, bottom, top = bounds
    columns = ((horizontal - left) / (right - left) * (width - 1)).astype(int)
    rows = ((top - vertical) / (top - bottom) * (height - 1)).astype(int)
    canvas = np.full((height, width, 3), 24, np.uint8)
    order = np.argsort(-depth)  # far first, so near points overwrite
    columns, rows, colors = columns[order], rows[order], colors[order]
    for row_offset, column_offset in ((1, 1), (0, 1), (1, 0), (0, 0)):
        r, c = rows + row_offset, columns + column_offset
        inside = (r >= 0) & (r < height) & (c >= 0) & (c < width)
        canvas[r[inside], c[inside]] = colors[inside]
    return canvas


def save_reconstruction(predictions, result: dict, name: str) -> None:
    import matplotlib

    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    import numpy as np
    import trimesh

    points, colors, view_ids, cameras = [], [], [], []
    for index, prediction in enumerate(predictions):
        xyz = prediction["pts3d"][0].float().cpu().numpy().reshape(-1, 3)
        rgb = prediction["img_no_norm"][0].float().cpu().numpy().reshape(-1, 3)
        mask = prediction["mask"][0].cpu().numpy().reshape(-1).astype(bool) & np.isfinite(xyz).all(1)
        points.append(xyz[mask])
        colors.append((rgb[mask].clip(0, 1) * 255).astype(np.uint8))
        view_ids.append(np.full(mask.sum(), index))
        cameras.append(prediction["camera_poses"][0].float().cpu().numpy())
    points, colors, view_ids = map(np.concatenate, (points, colors, view_ids))
    rng = np.random.default_rng(0)
    if len(points) > MAX_POINTS:
        keep = rng.choice(len(points), MAX_POINTS, replace=False)
        points, colors, view_ids = points[keep], colors[keep], view_ids[keep]

    # OpenCV cameras are Y-down. Rebuild a Y-up frame from the dominant horizontal plane.
    up, plane_share = find_up_direction(points, -cameras[0][:3, 1], rng)
    forward = cameras[0][:3, 2] - (cameras[0][:3, 2] @ up) * up
    forward /= np.linalg.norm(forward)
    rotation = np.stack([np.cross(forward, up), up, -forward])
    points = points @ rotation.T
    centers = np.array([rotation @ camera[:3, 3] for camera in cameras])
    views = np.array([rotation @ camera[:3, 2] for camera in cameras])

    low, high = np.percentile(points, 1, 0), np.percentile(points, 99, 0)
    result["reconstruction"] = {
        "valid_points": int(len(points)),
        "extent_xyz_m_p1_p99": (high - low).round(2).tolist(),
        "camera_centers_m": centers.round(3).tolist(),
        "view_angles_from_first_deg": [
            round(float(np.degrees(np.arccos(np.clip(view @ views[0], -1, 1)))), 1) for view in views
        ],
        "metric_scale": [round(float(p["metric_scaling_factor"].flatten()[0]), 4) for p in predictions],
        "mean_confidence": [round(float(p["conf"].float().mean()), 3) for p in predictions],
        "up_plane_inlier_share": round(plane_share, 3),
    }

    # Drop everything above 75% of the height, so a ceiling does not hide the plan view.
    below = points[:, 1] < low[1] + 0.75 * (high[1] - low[1])
    span = max(high[0] - low[0], high[2] - low[2]) * 1.15
    middle = (low + high) / 2
    top_bounds = (middle[0] - span / 2, middle[0] + span / 2, -middle[2] - span / 2, -middle[2] + span / 2)
    palette = np.array([[239, 100, 97], [84, 160, 255], [93, 201, 120]], np.uint8)

    eye = middle + np.array([0.75, 0.75, 1.0]) * span
    look = (middle - eye) / np.linalg.norm(middle - eye)
    right = np.cross(look, [0, 1, 0])
    right /= np.linalg.norm(right)
    relative = points - eye
    distance = relative @ look
    projected = (relative @ right / distance, relative @ np.cross(right, look) / distance)

    figure, axes = plt.subplots(1, 3, figsize=(24, 8.6))
    for axis, tint, title in (
        (axes[0], colors, "Top-down (photo colours, upper 25% removed)"),
        (axes[1], palette[view_ids % 3], "Top-down (one colour per photo)"),
    ):
        image = rasterize(points[below, 0], -points[below, 2], -points[below, 1], tint[below], top_bounds, (800, 800))
        axis.imshow(image, extent=top_bounds)
        axis.scatter(centers[:, 0], -centers[:, 2], c="yellow", marker="^", s=90, edgecolors="black")
        for index, center in enumerate(centers):
            axis.annotate(f"cam {index + 1}", (center[0], -center[2]), color="yellow", fontsize=12)
        axis.set(title=title, xlabel="metres (model scale, unverified)", xlim=top_bounds[:2], ylim=top_bounds[2:])
    image = rasterize(*projected, distance, colors, (-0.5, 0.5, -0.5, 0.5), (800, 800))
    axes[2].imshow(image)
    axes[2].set_title("Perspective from above")
    axes[2].axis("off")
    figure.suptitle(f"MapAnything Apache - {name}")
    figure.tight_layout()
    figure.savefig(OUTPUT_DIR / f"{name}.png", dpi=80)
    trimesh.PointCloud(points, colors).export(OUTPUT_DIR / f"{name}.ply")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--repeats", type=int, default=5, help="warm inference runs per configuration")
    parser.add_argument("--size", type=int, help="longest side in pixels (default: upstream 518 mapping)")
    parser.add_argument("--precision", choices=PRECISIONS, help="run one precision only (default: both)")
    parser.add_argument("--worker", nargs=2, metavar=("PRECISION", "PHOTOS"), help=argparse.SUPPRESS)
    args = parser.parse_args()
    if args.repeats < 1:
        parser.error("--repeats must be at least 1")
    OUTPUT_DIR.mkdir(parents=True, exist_ok=True)

    if args.worker:
        try:
            result = run_worker(args.worker[0], int(args.worker[1]), args.repeats, args.size)
        except Exception as error:
            traceback.print_exc()
            result = {"fits": None, "error": f"{type(error).__name__}: {error}"}
        print("RESULT " + json.dumps(result))
        return 0

    missing = [str(path) for path in PHOTOS if not path.is_file()]
    if missing:
        parser.error(f"missing photos: {missing}")

    precisions = [args.precision] if args.precision else PRECISIONS
    suffix = f"_{args.size}px" if args.size else ""
    summary = {
        "model": MODEL_ID,
        "revision": MODEL_REVISION,
        "license": MODEL_LICENSE,
        "gpu_idle_mib": gpu_memory_mib(),
        "runs": [],
    }
    for precision, count in itertools.product(precisions, PHOTO_COUNTS):
        command = [sys.executable, __file__, "--worker", precision, str(count), "--repeats", str(args.repeats)]
        if args.size:
            command += ["--size", str(args.size)]
        process = subprocess.run(
            command,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            env={**os.environ, "PYTHONIOENCODING": "utf-8"},
        )
        log = OUTPUT_DIR / f"{precision}_{count}photos{suffix}.log"
        log.write_text(process.stdout + "\n--- stderr ---\n" + process.stderr, encoding="utf-8")
        line = next((l for l in process.stdout.splitlines() if l.startswith("RESULT ")), None)
        result = json.loads(line[7:]) if line else {"error": f"worker exited with code {process.returncode}, see {log.name}"}
        summary["runs"].append({"precision": precision, "photos": count, **result})
        shown = ("fits", "stage", "weights_mib", "peak_allocated_mib", "peak_reserved_mib", "load_s", "warm_median_s", "error")
        print(precision, count, {key: result[key] for key in shown if key in result}, flush=True)
    (OUTPUT_DIR / f"metrics_{'_'.join(precisions)}{suffix}.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
