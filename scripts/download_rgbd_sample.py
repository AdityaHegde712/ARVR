"""Download a small public indoor RGB-D sample (NYU Depth v2) into data/rgbd_sample/.

Streams a bounded subset from Hugging Face (default: 6 validation frames) and saves:
  - <prefix>_rgb.png   (RGB image, uint8)
  - <prefix>_depth.npy (metric depth in meters, float32)
"""

import argparse
from pathlib import Path

import numpy as np
from datasets import load_dataset


CANDIDATE_DATASETS = [
    ("train-org/nyu-depth-v2-val", "validation"),
    ("train-org/nyu-depth-v2-val", "train"),
    ("vikhyatk/nyu_depth_v2", "validation"),
    ("vikhyatk/nyu_depth_v2", "train"),
    ("aradhye/nyu_depth_v2", "validation"),
]


def open_nyu_stream():
    last_err = None
    for repo_id, split in CANDIDATE_DATASETS:
        try:
            print(f"[try] {repo_id} split={split}", flush=True)
            ds = load_dataset(repo_id, split=split, streaming=True)
            # Peek first item to verify it streams cleanly without dataset scripts.
            it = iter(ds)
            first = next(it)
            print(f"[ok] using {repo_id} split={split} keys={list(first.keys())}", flush=True)
            return repo_id, first, it
        except Exception as exc:
            last_err = exc
            print(f"[skip] {repo_id} split={split}: {exc}", flush=True)
    raise RuntimeError(f"Could not stream any NYU Depth v2 dataset: {last_err}")


def extract_depth_meters(sample: dict) -> np.ndarray:
    for key in ("depth_map", "depth", "label"):
        if key in sample:
            arr = np.array(sample[key], dtype=np.float32)
            break
    else:
        raise KeyError(f"No depth column found in keys: {list(sample.keys())}")

    # Some mirrors store 16-bit millimeters (> 20) instead of float meters.
    if np.nanmax(arr) > 20.0:
        arr = arr / 1000.0
    return arr


def download_sample(out_dir: Path, count: int) -> None:
    out_dir.mkdir(parents=True, exist_ok=True)
    repo_id, first, it = open_nyu_stream()

    items = [first]
    for _ in range(count - 1):
        try:
            items.append(next(it))
        except StopIteration:
            break

    saved = 0
    for idx, sample in enumerate(items):
        rgb = sample.get("image") or sample.get("rgb")
        if rgb is None:
            raise KeyError(f"No image column found in keys: {list(sample.keys())}")
        depth_m = extract_depth_meters(sample)

        rgb_path = out_dir / f"nyu_{idx:02d}_rgb.png"
        depth_path = out_dir / f"nyu_{idx:02d}_depth.npy"
        rgb.convert("RGB").save(rgb_path)
        np.save(depth_path, depth_m)
        valid = depth_m[(depth_m >= 0.1) & (depth_m <= 10.0)]
        print(
            f"[saved] {rgb_path.name} ({rgb.size}) | depth range "
            f"{valid.min():.2f}m - {valid.max():.2f}m (valid={valid.size})",
            flush=True,
        )
        saved += 1

    print(f"[done] Saved {saved} NYU Depth v2 frames from {repo_id} into {out_dir}", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Download a small NYU Depth v2 indoor sample.")
    parser.add_argument("--count", type=int, default=6, help="Number of indoor RGB-D frames.")
    args = parser.parse_args()

    project_root = Path(__file__).resolve().parent.parent
    download_sample(project_root / "data" / "rgbd_sample", args.count)
