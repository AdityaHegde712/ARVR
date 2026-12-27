"""Benchmark FP32 vs FP16 quantization for Depth Anything V2 Small.

Uses the exact same 6 NYU Depth v2 indoor frames (data/rgbd_sample/) and
3 owner room photos (data/my_room/) used in scripts/benchmark_depth.py.

Saves side-by-side heatmaps and JSON metrics to benchmark_out/fp16_*.
"""

import json
import time
from pathlib import Path

import cv2
import matplotlib
import numpy as np
import torch
import transformers.utils.import_utils as _tf_import_utils
from PIL import Image

# Work around transformers 5.24.1 bug when torchvision is not installed (version=None).
_tf_import_utils.is_torchvision_greater_or_equal = lambda *args, **kwargs: False

from transformers import AutoModelForDepthEstimation

matplotlib.use("Agg")
import matplotlib.pyplot as plt


MODEL_ID = "depth-anything/Depth-Anything-V2-Small-hf"
IMAGENET_MEAN = np.array([0.485, 0.456, 0.406], dtype=np.float32)
IMAGENET_STD = np.array([0.229, 0.224, 0.225], dtype=np.float32)


def affine_align(pred: np.ndarray, gt: np.ndarray, min_depth: float = 0.1, max_depth: float = 10.0) -> np.ndarray:
    mask = np.isfinite(gt) & np.isfinite(pred) & (gt >= min_depth) & (gt <= max_depth)
    if np.sum(mask) < 10:
        return pred
    p = pred[mask].astype(np.float64)
    g = gt[mask].astype(np.float64)
    A = np.stack([p, np.ones_like(p)], axis=1)
    s, t = np.linalg.lstsq(A, g, rcond=None)[0]
    return np.clip(pred * float(s) + float(t), min_depth, max_depth)


def compute_metrics(pred: np.ndarray, gt: np.ndarray, min_depth: float = 0.1, max_depth: float = 10.0) -> dict:
    mask = np.isfinite(gt) & np.isfinite(pred) & (gt >= min_depth) & (gt <= max_depth) & (pred > 0)
    gt_v = gt[mask].astype(np.float64)
    pr_v = np.clip(pred[mask].astype(np.float64), min_depth, max_depth)
    diff = pr_v - gt_v
    ratio = np.maximum(gt_v / pr_v, pr_v / gt_v)
    return {
        "valid_count": int(gt_v.size),
        "abs_rel": float(np.mean(np.abs(diff) / gt_v)),
        "rmse": float(np.sqrt(np.mean(diff ** 2))),
        "delta1": float(np.mean(ratio < 1.25)),
        "delta2": float(np.mean(ratio < 1.25 ** 2)),
    }


def predict(model, rgb: np.ndarray, device: torch.device, dtype: torch.dtype) -> tuple[np.ndarray, float]:
    h, w = rgb.shape[:2]
    resized = cv2.resize(rgb, (518, 518), interpolation=cv2.INTER_LINEAR).astype(np.float32) / 255.0
    norm = (resized - IMAGENET_MEAN) / IMAGENET_STD
    tensor = torch.from_numpy(norm).permute(2, 0, 1).unsqueeze(0).to(device=device, dtype=dtype)

    if device.type == "cuda":
        torch.cuda.synchronize()
    t0 = time.perf_counter()
    with torch.inference_mode():
        outputs = model(pixel_values=tensor)
        pred = outputs.predicted_depth
    if device.type == "cuda":
        torch.cuda.synchronize()
    ms = (time.perf_counter() - t0) * 1000.0

    pred_np = pred.squeeze().float().cpu().numpy()
    return cv2.resize(pred_np, (w, h), interpolation=cv2.INTER_LINEAR), ms


def robust_imshow(ax, arr: np.ndarray, cmap: str = "plasma") -> None:
    lo, hi = np.percentile(arr[np.isfinite(arr)], [2, 98])
    if hi <= lo:
        hi = lo + 1e-4
    ax.imshow(arr, cmap=cmap, vmin=lo, vmax=hi)


def main() -> None:
    root = Path(__file__).resolve().parent.parent
    rgbd_dir = root / "data" / "rgbd_sample"
    room_dir = root / "data" / "my_room"
    out_dir = root / "benchmark_out"
    out_dir.mkdir(parents=True, exist_ok=True)

    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    print(f"[device] {device} ({torch.cuda.get_device_name(0) if device.type == 'cuda' else 'CPU'})", flush=True)

    print(f"[load] {MODEL_ID}", flush=True)
    model_fp32 = AutoModelForDepthEstimation.from_pretrained(MODEL_ID).to(device=device, dtype=torch.float32).eval()
    model_fp16 = AutoModelForDepthEstimation.from_pretrained(MODEL_ID).to(device=device, dtype=torch.float16).eval()

    # Warmup once on CUDA so latency reflects steady state.
    dummy = np.zeros((480, 640, 3), dtype=np.uint8)
    predict(model_fp32, dummy, device, torch.float32)
    predict(model_fp16, dummy, device, torch.float16)

    rgb_files = sorted(rgbd_dir.glob("nyu_*_rgb.png"))
    metrics_fp32, metrics_fp16 = [], []
    lat_fp32, lat_fp16 = [], []
    rel_diffs = []

    print(f"\n[eval] Comparing FP32 vs FP16 on {len(rgb_files)} NYU Depth v2 frames...", flush=True)
    for rgb_path in rgb_files:
        stem = rgb_path.name.replace("_rgb.png", "")
        gt = np.load(rgbd_dir / f"{stem}_depth.npy")
        rgb = np.array(Image.open(rgb_path).convert("RGB"))

        d32, ms32 = predict(model_fp32, rgb, device, torch.float32)
        d16, ms16 = predict(model_fp16, rgb, device, torch.float16)
        lat_fp32.append(ms32)
        lat_fp16.append(ms16)

        gt_inv = 1.0 / np.maximum(gt, 0.1)
        m32 = compute_metrics(1.0 / np.maximum(affine_align(d32, gt_inv), 0.05), gt)
        m16 = compute_metrics(1.0 / np.maximum(affine_align(d16, gt_inv), 0.05), gt)
        metrics_fp32.append(m32)
        metrics_fp16.append(m16)

        rel_diff = float(np.mean(np.abs(d16 - d32) / (np.abs(d32) + 1e-4)))
        rel_diffs.append(rel_diff)

        if stem == "nyu_00":
            fig, axes = plt.subplots(1, 4, figsize=(16, 4))
            axes[0].imshow(rgb); axes[0].set_title("RGB Input")
            robust_imshow(axes[1], gt, cmap="plasma_r"); axes[1].set_title("Ground Truth (m)")
            robust_imshow(axes[2], d32, cmap="plasma"); axes[2].set_title(f"FP32 ({ms32:.1f}ms)")
            robust_imshow(axes[3], d16, cmap="plasma"); axes[3].set_title(f"FP16 ({ms16:.1f}ms)")
            for ax in axes:
                ax.axis("off")
            fig.suptitle(f"{stem} | FP32 vs FP16 (mean rel diff={rel_diff * 100:.2f}%)")
            fig.tight_layout()
            fig.savefig(out_dir / "fp16_nyu_00_comparison.png", dpi=120)
            plt.close(fig)

    def avg(rows, key):
        return float(np.mean([r[key] for r in rows]))

    summary = {
        "model_id": MODEL_ID,
        "device": str(device),
        "nyu_frames": len(rgb_files),
        "fp32": {
            "abs_rel": avg(metrics_fp32, "abs_rel"),
            "rmse": avg(metrics_fp32, "rmse"),
            "delta1": avg(metrics_fp32, "delta1"),
            "delta2": avg(metrics_fp32, "delta2"),
            "avg_ms": float(np.mean(lat_fp32)),
        },
        "fp16": {
            "abs_rel": avg(metrics_fp16, "abs_rel"),
            "rmse": avg(metrics_fp16, "rmse"),
            "delta1": avg(metrics_fp16, "delta1"),
            "delta2": avg(metrics_fp16, "delta2"),
            "avg_ms": float(np.mean(lat_fp16)),
        },
        "mean_output_rel_diff_pct": float(np.mean(rel_diffs) * 100.0),
        "room_photos": [],
    }

    print("\n=== FP32 vs FP16 on NYU Depth v2 ===", flush=True)
    print(f"{'Precision':<10} {'AbsRel':>8} {'RMSE(m)':>8} {'delta1':>8} {'delta2':>8} {'Avg(ms)':>9}", flush=True)
    for k in ("fp32", "fp16"):
        r = summary[k]
        print(f"{k.upper():<10} {r['abs_rel']:>8.4f} {r['rmse']:>8.4f} {r['delta1']:>8.4f} {r['delta2']:>8.4f} {r['avg_ms']:>9.1f}", flush=True)
    print(f"Mean raw output diff (FP16 vs FP32): {summary['mean_output_rel_diff_pct']:.3f}%", flush=True)

    # Room photos check
    room_files = sorted(room_dir.glob("*.jpg")) + sorted(room_dir.glob("*.png"))
    for idx, img_path in enumerate(room_files):
        rgb = np.array(Image.open(img_path).convert("RGB"))
        d32, ms32 = predict(model_fp32, rgb, device, torch.float32)
        d16, ms16 = predict(model_fp16, rgb, device, torch.float16)
        rd = float(np.mean(np.abs(d16 - d32) / (np.abs(d32) + 1e-4))) * 100.0
        summary["room_photos"].append({"file": img_path.name, "fp32_ms": ms32, "fp16_ms": ms16, "rel_diff_pct": rd})
        print(f"[room] {img_path.name}: fp32={ms32:.1f}ms fp16={ms16:.1f}ms diff={rd:.3f}%", flush=True)
        if idx == 0:
            fig, axes = plt.subplots(1, 3, figsize=(14, 4.2))
            axes[0].imshow(rgb); axes[0].set_title(img_path.name)
            robust_imshow(axes[1], d32, cmap="plasma"); axes[1].set_title(f"FP32 ({ms32:.1f}ms)")
            robust_imshow(axes[2], d16, cmap="plasma"); axes[2].set_title(f"FP16 ({ms16:.1f}ms)")
            for ax in axes:
                ax.axis("off")
            fig.suptitle(f"Room FP32 vs FP16 (mean rel diff={rd:.3f}%)")
            fig.tight_layout()
            fig.savefig(out_dir / "fp16_room_comparison.png", dpi=120)
            plt.close(fig)

    out_json = out_dir / "fp16_summary.json"
    out_json.write_text(json.dumps(summary, indent=2), encoding="utf-8")
    print(f"[done] Saved {out_json}", flush=True)


if __name__ == "__main__":
    main()
