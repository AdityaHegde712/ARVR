"""Benchmark the bundled Depth Anything V2 Small TFLite model.

Evaluates the EXACT APK asset (app/src/main/assets/ml/depth_anything_v2_small_float.tflite):
  1. Against real indoor RGB-D ground truth (data/rgbd_sample/nyu_*), comparing:
       - current MLDepthSource.kt preprocessing (raw [0, 1], no ImageNet norm)
       - proper Depth Anything V2 preprocessing (ImageNet mean/std)
       - direct depth vs. inverse depth (disparity) output interpretation
  2. Against the owner's room photos (data/my_room/*.jpg), saving visual depth heatmaps.

Also prints a clean JSON summary to benchmark_out/summary.json for record keeping.
"""

import json
import time
from pathlib import Path

import cv2
import matplotlib
import numpy as np
from ai_edge_litert.interpreter import Interpreter
from PIL import Image

matplotlib.use("Agg")
import matplotlib.pyplot as plt


IMAGENET_MEAN = np.array([0.485, 0.456, 0.406], dtype=np.float32)
IMAGENET_STD = np.array([0.229, 0.224, 0.225], dtype=np.float32)


def compute_metrics(
    pred: np.ndarray,
    gt: np.ndarray,
    min_depth: float = 0.1,
    max_depth: float = 10.0,
    median_align: bool = True,
) -> dict:
    mask = np.isfinite(gt) & np.isfinite(pred) & (gt >= min_depth) & (gt <= max_depth) & (pred > 0)
    if not np.any(mask):
        return {"valid_count": 0, "abs_rel": None, "rmse": None, "delta1": None}

    gt_v = gt[mask].astype(np.float64)
    pr_v = pred[mask].astype(np.float64)

    scale = float(np.median(gt_v / pr_v)) if median_align else 1.0
    pr_s = np.clip(pr_v * scale, min_depth, max_depth)

    diff = pr_s - gt_v
    abs_rel = float(np.mean(np.abs(diff) / gt_v))
    sq_rel = float(np.mean((diff ** 2) / gt_v))
    rmse = float(np.sqrt(np.mean(diff ** 2)))
    rmse_log = float(np.sqrt(np.mean((np.log(pr_s) - np.log(gt_v)) ** 2)))

    ratio = np.maximum(gt_v / pr_s, pr_s / gt_v)
    delta1 = float(np.mean(ratio < 1.25))
    delta2 = float(np.mean(ratio < 1.25 ** 2))
    delta3 = float(np.mean(ratio < 1.25 ** 3))

    return {
        "valid_count": int(gt_v.size),
        "scale_factor": scale,
        "abs_rel": abs_rel,
        "sq_rel": sq_rel,
        "rmse": rmse,
        "rmse_log": rmse_log,
        "delta1": delta1,
        "delta2": delta2,
        "delta3": delta3,
    }


def preprocess(rgb: np.ndarray, width: int, height: int, mode: str) -> np.ndarray:
    resized = cv2.resize(rgb, (width, height), interpolation=cv2.INTER_LINEAR)
    x = resized.astype(np.float32) / 255.0
    if mode == "imagenet_norm":
        x = (x - IMAGENET_MEAN) / IMAGENET_STD
    elif mode != "raw_01":
        raise ValueError(f"Unknown preprocess mode: {mode}")
    return np.expand_dims(x, axis=0)


def run_tflite(interpreter: Interpreter, inp: np.ndarray) -> tuple[np.ndarray, float]:
    in_idx = interpreter.get_input_details()[0]["index"]
    out_idx = interpreter.get_output_details()[0]["index"]
    t0 = time.perf_counter()
    interpreter.set_tensor(in_idx, inp)
    interpreter.invoke()
    out = interpreter.get_tensor(out_idx)
    elapsed_ms = (time.perf_counter() - t0) * 1000.0
    return np.squeeze(out).astype(np.float32), elapsed_ms


def to_depth(raw: np.ndarray, interpret_as: str) -> np.ndarray:
    if interpret_as == "inverse_depth":
        # Clip extreme 1% outlier floor before inverting to prevent 1/1e-4 spikes.
        lo = float(np.percentile(raw, 1))
        pos = np.maximum(raw - lo, 0.05)
        return 1.0 / pos
    if interpret_as == "direct_depth":
        return np.maximum(raw, 1e-4)
    raise ValueError(f"Unknown interpret_as: {interpret_as}")


def affine_align(pred: np.ndarray, gt: np.ndarray, min_depth: float = 0.1, max_depth: float = 10.0) -> tuple[np.ndarray, float, float]:
    """Least-squares affine scale+shift alignment (standard for relative depth models)."""
    mask = np.isfinite(gt) & np.isfinite(pred) & (gt >= min_depth) & (gt <= max_depth)
    if np.sum(mask) < 10:
        return pred, 1.0, 0.0
    p = pred[mask].astype(np.float64)
    g = gt[mask].astype(np.float64)
    # Solve min ||s*p + t - g||^2
    A = np.stack([p, np.ones_like(p)], axis=1)
    s, t = np.linalg.lstsq(A, g, rcond=None)[0]
    aligned = np.clip(pred * float(s) + float(t), min_depth, max_depth)
    return aligned, float(s), float(t)


def robust_imshow(ax, arr: np.ndarray, cmap: str = "turbo") -> None:
    lo, hi = np.percentile(arr[np.isfinite(arr)], [2, 98])
    if hi <= lo:
        hi = lo + 1e-4
    ax.imshow(arr, cmap=cmap, vmin=lo, vmax=hi)


def save_rgbd_panel(
    rgb: np.ndarray,
    gt: np.ndarray,
    pred_raw: np.ndarray,
    pred_norm: np.ndarray,
    title: str,
    out_path: Path,
) -> None:
    fig, axes = plt.subplots(1, 4, figsize=(16, 4))
    axes[0].imshow(rgb)
    axes[0].set_title("RGB Input")

    robust_imshow(axes[1], gt, cmap="plasma_r")
    axes[1].set_title("Ground Truth (m)")

    robust_imshow(axes[2], pred_raw, cmap="plasma")
    axes[2].set_title("TFLite raw [0,1] (disparity)")

    robust_imshow(axes[3], pred_norm, cmap="plasma")
    axes[3].set_title("TFLite ImageNet norm (disparity)")

    for ax in axes:
        ax.axis("off")
    fig.suptitle(title, fontsize=11)
    fig.tight_layout()
    fig.savefig(out_path, dpi=120)
    plt.close(fig)


def save_room_panel(rgb: np.ndarray, raw_map: np.ndarray, norm_map: np.ndarray, title: str, out_path: Path) -> None:
    fig, axes = plt.subplots(1, 3, figsize=(14, 4.2))
    axes[0].imshow(rgb)
    axes[0].set_title("Your Room Photo")

    robust_imshow(axes[1], raw_map, cmap="plasma")
    axes[1].set_title("Current App (raw [0,1])")

    robust_imshow(axes[2], norm_map, cmap="plasma")
    axes[2].set_title("Fixed Norm (ImageNet)")

    for ax in axes:
        ax.axis("off")
    fig.suptitle(title, fontsize=11)
    fig.tight_layout()
    fig.savefig(out_path, dpi=120)
    plt.close(fig)


def main() -> None:
    root = Path(__file__).resolve().parent.parent
    model_path = root / "app" / "src" / "main" / "assets" / "ml" / "depth_anything_v2_small_float.tflite"
    rgbd_dir = root / "data" / "rgbd_sample"
    room_dir = root / "data" / "my_room"
    out_dir = root / "benchmark_out"
    out_dir.mkdir(parents=True, exist_ok=True)

    print(f"[load] {model_path} ({model_path.stat().st_size / 1e6:.1f} MB)", flush=True)
    interpreter = Interpreter(model_path=str(model_path))
    interpreter.allocate_tensors()
    in_det = interpreter.get_input_details()[0]
    out_det = interpreter.get_output_details()[0]
    print(f"[tensor] input={in_det['shape']} {in_det['dtype']} | output={out_det['shape']} {out_det['dtype']}", flush=True)

    _, in_h, in_w, _ = in_det["shape"]

    # ── Part 1: Public indoor RGB-D ground truth (NYU Depth v2) ──────────────
    rgb_files = sorted(rgbd_dir.glob("nyu_*_rgb.png"))
    configs = [
        ("raw_01", "direct_depth"),
        ("raw_01", "inverse_depth"),
        ("imagenet_norm", "direct_depth"),
        ("imagenet_norm", "inverse_depth"),
    ]
    results = {f"{m}+{interp}": [] for m, interp in configs}
    latencies = []

    print(f"\n[eval] Running {len(rgb_files)} NYU Depth v2 frames...", flush=True)
    for rgb_path in rgb_files:
        stem = rgb_path.name.replace("_rgb.png", "")
        gt_path = rgbd_dir / f"{stem}_depth.npy"
        if not gt_path.exists():
            continue
        rgb = np.array(Image.open(rgb_path).convert("RGB"))
        gt = np.load(gt_path)
        gt_h, gt_w = gt.shape[:2]

        outs = {}
        for mode in ("raw_01", "imagenet_norm"):
            inp = preprocess(rgb, in_w, in_h, mode)
            raw_out, ms = run_tflite(interpreter, inp)
            latencies.append(ms)
            outs[mode] = cv2.resize(raw_out, (gt_w, gt_h), interpolation=cv2.INTER_LINEAR)

        for mode, interp in configs:
            if interp == "inverse_depth":
                # Depth Anything V2 outputs affine-invariant inverse depth (disparity).
                aligned_disp, _, _ = affine_align(outs[mode], 1.0 / np.maximum(gt, 0.1), min_depth=0.1, max_depth=10.0)
                pred = 1.0 / np.maximum(aligned_disp, 0.05)
                metrics = compute_metrics(pred, gt, median_align=False)
            else:
                pred = to_depth(outs[mode], interp)
                metrics = compute_metrics(pred, gt, median_align=True)
            results[f"{mode}+{interp}"].append(metrics)

        save_rgbd_panel(
            rgb,
            gt,
            outs["raw_01"],
            outs["imagenet_norm"],
            f"{stem} | TFLite Depth Anything V2 Small (brighter = closer)",
            out_dir / f"{stem}_comparison.png",
        )

    summary = {
        "model": str(model_path.relative_to(root)),
        "input_shape": in_det["shape"].tolist(),
        "output_shape": out_det["shape"].tolist(),
        "avg_latency_ms": float(np.mean(latencies)) if latencies else None,
        "nyu_frames": len(rgb_files),
        "nyu_aggregates": {},
        "room_photos": [],
    }

    print("\n=== NYU Depth v2 Aggregate Results (median-scale aligned) ===", flush=True)
    print(f"{'Config':<32} {'AbsRel':>8} {'RMSE(m)':>8} {'delta1':>8} {'delta2':>8}", flush=True)
    for key, rows in results.items():
        if not rows:
            continue
        agg = {
            "abs_rel": float(np.mean([r["abs_rel"] for r in rows])),
            "sq_rel": float(np.mean([r["sq_rel"] for r in rows])),
            "rmse": float(np.mean([r["rmse"] for r in rows])),
            "delta1": float(np.mean([r["delta1"] for r in rows])),
            "delta2": float(np.mean([r["delta2"] for r in rows])),
            "delta3": float(np.mean([r["delta3"] for r in rows])),
        }
        summary["nyu_aggregates"][key] = agg
        print(
            f"{key:<32} {agg['abs_rel']:>8.3f} {agg['rmse']:>8.3f} "
            f"{agg['delta1']:>8.3f} {agg['delta2']:>8.3f}",
            flush=True,
        )

    # ── Part 2: Owner's room photos (qualitative + latency + output stats) ───
    room_files = sorted(room_dir.glob("*.jpg")) + sorted(room_dir.glob("*.png"))
    print(f"\n[room] Running {len(room_files)} room photos from data/my_room/...", flush=True)
    for img_path in room_files:
        rgb = np.array(Image.open(img_path).convert("RGB"))
        h, w = rgb.shape[:2]

        raw_out, ms_raw = run_tflite(interpreter, preprocess(rgb, in_w, in_h, "raw_01"))
        norm_out, ms_norm = run_tflite(interpreter, preprocess(rgb, in_w, in_h, "imagenet_norm"))

        raw_resized = cv2.resize(raw_out, (w, h), interpolation=cv2.INTER_LINEAR)
        norm_resized = cv2.resize(norm_out, (w, h), interpolation=cv2.INTER_LINEAR)

        out_img = out_dir / f"room_{img_path.stem}_comparison.png"
        save_room_panel(
            rgb,
            raw_resized,
            norm_resized,
            f"{img_path.name} | latency raw={ms_raw:.0f}ms norm={ms_norm:.0f}ms",
            out_img,
        )
        entry = {
            "file": img_path.name,
            "latency_ms": float((ms_raw + ms_norm) * 0.5),
            "raw_out_min": float(raw_out.min()),
            "raw_out_max": float(raw_out.max()),
            "norm_out_min": float(norm_out.min()),
            "norm_out_max": float(norm_out.max()),
            "heatmap": str(out_img.relative_to(root)),
        }
        summary["room_photos"].append(entry)
        print(
            f"[room] {img_path.name}: raw=[{raw_out.min():.2f}, {raw_out.max():.2f}] "
            f"norm=[{norm_out.min():.2f}, {norm_out.max():.2f}] avg={entry['latency_ms']:.0f}ms",
            flush=True,
        )

    summary_path = out_dir / "summary.json"
    summary_path.write_text(json.dumps(summary, indent=2), encoding="utf-8")
    print(f"\n[done] Saved report to {summary_path} and heatmaps to {out_dir}", flush=True)


if __name__ == "__main__":
    main()
