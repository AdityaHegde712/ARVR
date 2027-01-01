"""Render side-by-side top-down floorplans:
  - Left:  semantic map (green floor, coral elevated, blue walls, orange obstacles, cameras)
  - Right: true-color RGB point-cloud top-down view with identical blue walls,
           orange ObstacleBox overlays, yellow cameras, and 1m metric grid.

Uses the exact services/room-recon pipeline + MapAnything bf16 predictions so
overlays align pixel-for-pixel with the generated semantic panel.
"""

import sys
import json
import argparse
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "services" / "room-recon"))

from recon.geometry import align_frame, lowest_floor_plane  # noqa: E402
from recon.detector import RfDetrSegDetector, TorchvisionMaskRcnnDetector  # noqa: E402
from recon.pipeline import MapAnythingRunner, prediction_mask, reconstruct  # noqa: E402


def _extract_rgb(prediction: dict) -> np.ndarray:
    if "img_no_norm" in prediction:
        rgb = prediction["img_no_norm"][0].float().cpu().numpy()
        if rgb.max() <= 1.5:
            rgb = rgb * 255.0
        return np.clip(rgb, 0, 255).astype(np.uint8)
    h, w = prediction["pts3d"][0].shape[:2]
    return np.full((h, w, 3), 180, dtype=np.uint8)


def _draw_overlays(
    draw: ImageDraw.ImageDraw,
    proposal,
    cameras: np.ndarray,
    directions: np.ndarray,
    lo: np.ndarray,
    scale: float,
    x_offset: int,
    header: str,
    width: int = 720,
    height: int = 720,
) -> None:
    def to_px(x: float, z: float) -> tuple[int, int]:
        return int(x_offset + 40 + (x - lo[0]) * scale), int(height - 40 - (z - lo[1]) * scale)

    # 1m metric grid
    span_m = 640.0 / scale
    for tick in np.arange(np.ceil(lo[0]), np.floor(lo[0] + span_m) + 1):
        px = int(x_offset + 40 + (tick - lo[0]) * scale)
        if x_offset + 40 <= px <= x_offset + width - 40:
            draw.line((px, 40, px, height - 40), fill=(90, 90, 90, 120))
            draw.text((px - 4, height - 34), f"{tick:g}", fill="white")
    for tick in np.arange(np.ceil(lo[1]), np.floor(lo[1] + span_m) + 1):
        py = int(height - 40 - (tick - lo[1]) * scale)
        if 40 <= py <= height - 40:
            draw.line((x_offset + 40, py, x_offset + width - 40, py), fill=(90, 90, 90, 120))
            draw.text((x_offset + 8, py - 6), f"{tick:g}", fill="white")

    # Proposed ObstacleBox overlays (same geometry as Android RoomLayout)
    for obs in proposal.proposedObstacles:
        rad = np.radians(obs.yawDeg)
        # Positive yaw sends +X toward -Z
        ax_x = np.array([np.cos(rad), -np.sin(rad)])
        ax_z = np.array([np.sin(rad), np.cos(rad)])
        hw, hd = obs.widthM / 2.0, obs.depthM / 2.0
        c = np.array([obs.centerX, obs.centerZ])
        corners = [
            to_px(*(c - hw * ax_x - hd * ax_z)),
            to_px(*(c + hw * ax_x - hd * ax_z)),
            to_px(*(c + hw * ax_x + hd * ax_z)),
            to_px(*(c - hw * ax_x + hd * ax_z)),
        ]
        color = tuple(bytes.fromhex(obs.colorHex[1:])) if obs.colorHex else (255, 130, 50)
        draw.polygon(corners, fill=(*color, 55), outline=(*color, 255))
        for i in range(4):
            draw.line((corners[i], corners[(i + 1) % 4]), fill=(*color, 255), width=2)
        cx, cy = to_px(obs.centerX, obs.centerZ)
        label = f"{obs.label} ({obs.category})" if obs.category else obs.label
        draw.rectangle((cx - 32, cy - 7, cx - 26, cy - 1), fill=(*color, 255))
        draw.text((cx - 24, cy - 6), f"{label}\n{obs.widthM:.2f}x{obs.depthM:.2f}m", fill=(255, 255, 255), stroke_width=1, stroke_fill=(0, 0, 0))

    # Proposed Manhattan walls (blue)
    corner_map = {c.id: (c.x, c.z) for c in proposal.proposedCorners}
    for wall in proposal.proposedWalls:
        a = corner_map.get(wall.startCornerId)
        b = corner_map.get(wall.endCornerId)
        if a and b:
            draw.line((to_px(*a), to_px(*b)), fill=(60, 165, 255, 255), width=4)

    # Camera triangles + forward look arrows
    for cam, direction in zip(cameras, directions):
        cx, cy = to_px(float(cam[0]), float(cam[2]))
        draw.polygon([(cx, cy - 6), (cx - 5, cy + 5), (cx + 5, cy + 5)], fill="yellow")
        h_dir = direction[[0, 2]]
        norm = np.linalg.norm(h_dir)
        if norm > 1e-9:
            h_dir = h_dir / norm
            draw.line((cx, cy, cx + int(18 * h_dir[0]), cy - int(18 * h_dir[1])), fill="yellow", width=2)

    draw.text((x_offset + 40, 10), header, fill="white")
    draw.text((x_offset + 40, 23), "Blue: proposed walls   Orange: proposed obstacles   Yellow: camera", fill=(210, 210, 210, 220))


def render_room_pair(name: str, photo_dir: Path, out_dir: Path, runner: MapAnythingRunner,
                     detector=None, flat: bool = False) -> Path:
    photos = sorted(p for p in photo_dir.iterdir() if p.suffix.lower() in {".jpg", ".jpeg", ".png"})
    captured = {}

    class CapturingRunner:
        def run(self, paths):
            preds, mets = runner.run(paths)
            captured["preds"] = preds
            return preds, mets

    room_out = out_dir if flat else out_dir / name
    room_out.mkdir(parents=True, exist_ok=True)
    measurement = ROOT / "data" / ("room1" if name == "room_1_5" else "room2") / "measurements.json"
    metadata = json.loads(measurement.read_text(encoding="utf-8"))
    metadata.update({"jobId": name, "baseRevision": 0, "datasetRole": "development"})
    proposal, metrics = reconstruct(photos, metadata, CapturingRunner(), preview=room_out / "preview.png", detector=detector)
    (room_out / "metrics.json").write_text(json.dumps(metrics, indent=2), encoding="utf-8", newline="\n")
    (room_out / "room_proposal.json").write_text(proposal.model_dump_json(indent=2), encoding="utf-8", newline="\n")

    preds = captured["preds"]
    all_pts, all_rgb, strict_pts = [], [], []
    for pred in preds:
        xyz = pred["pts3d"][0].float().cpu().numpy().reshape(-1, 3)
        mask, _ = prediction_mask(pred)
        relaxed, _ = prediction_mask(pred, relaxed=True)
        rgb = _extract_rgb(pred).reshape(-1, 3)
        strict_pts.append(xyz[mask.reshape(-1)])
        keep = relaxed.reshape(-1)
        all_pts.append(xyz[keep])
        all_rgb.append(rgb[keep])

    pts = np.concatenate(all_pts)
    strict = np.concatenate(strict_pts)
    rgbs = np.concatenate(all_rgb)
    cams = np.array([p["camera_poses"][0].float().cpu().numpy() for p in preds])
    up = -cams[:, :3, 1].mean(axis=0)
    normal, offset, _ = lowest_floor_plane(strict, up, cams[:, :3, 3])
    basis = align_frame(normal, cams[0, :3, 0])
    origin = -offset * normal

    aligned = (pts - origin) @ basis
    strict_aligned = (strict - origin) @ basis
    cam_centers = (cams[:, :3, 3] - origin) @ basis
    cam_dirs = cams[:, :3, 2] @ basis

    # Match exact viewport framing from pipeline.render_plan
    lo, hi = np.percentile(strict_aligned[:, [0, 2]], [1, 99], axis=0)
    lo = np.minimum(lo, cam_centers[:, [0, 2]].min(axis=0))
    hi = np.maximum(hi, cam_centers[:, [0, 2]].max(axis=0))
    span = max(float((hi - lo).max()), 1.0)
    center = (lo + hi) / 2.0
    lo = center - span * 0.55
    scale = 640.0 / (span * 1.1)

    # Sort by height ascending so higher objects (beds/desks/walls) paint over floor pixels
    keep_h = (aligned[:, 1] >= -0.15) & (aligned[:, 1] <= 1.85)
    a_h = aligned[keep_h]
    r_h = rgbs[keep_h]
    order = np.argsort(a_h[:, 1])
    a_h, r_h = a_h[order], r_h[order]

    # Build true-color right panel (720x720 RGBA)
    rgb_canvas = np.full((720, 720, 3), 30, dtype=np.uint8)
    px = np.round(40 + (a_h[:, 0] - lo[0]) * scale).astype(int)
    py = np.round(680 - (a_h[:, 2] - lo[1]) * scale).astype(int)
    inb = (px >= 40) & (px < 680) & (py >= 40) & (py < 680)
    rgb_canvas[py[inb], px[inb]] = r_h[inb]
    right_panel = Image.fromarray(rgb_canvas).convert("RGBA")

    # Overlay walls, orange obstacle boxes, cameras on right panel
    overlay = Image.new("RGBA", (720, 720), (0, 0, 0, 0))
    _draw_overlays(
        ImageDraw.Draw(overlay, "RGBA"),
        proposal,
        cam_centers,
        cam_dirs,
        lo,
        scale,
        0,
        f"{name}: True-color RGB + proposed walls/obstacles (h<=1.85m)",
    )
    right_panel = Image.alpha_composite(right_panel, overlay).convert("RGB")

    # Left panel uses the strict frame generated by reconstruct().
    left_panel = Image.open(room_out / "floorplan.png").convert("RGB").resize((720, 720))

    combined = Image.new("RGB", (1448, 720), (20, 20, 20))
    combined.paste(left_panel, (0, 0))
    combined.paste(right_panel, (728, 0))
    out_path = room_out / "side_by_side.png"
    combined.save(out_path)
    print(f"[saved] {out_path} | walls={len(proposal.proposedWalls)} obstacles={len(proposal.proposedObstacles)}", flush=True)
    return out_path


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--detect", action="store_true")
    parser.add_argument("--detector", choices=("rfdetr", "maskrcnn"), default="rfdetr")
    parser.add_argument("--allow-download", action="store_true")
    parser.add_argument("--weights-dir", type=Path)
    parser.add_argument("--room", choices=("room_1_5", "room_2_5"))
    parser.add_argument("--out-dir", type=Path, default=ROOT / "benchmark_out" / "room_eval" / "m7_side_by_side")
    parser.add_argument("--flat", action="store_true")
    args = parser.parse_args()
    if args.flat and not args.room:
        parser.error("--flat requires --room")
    detector_class = RfDetrSegDetector if args.detector == "rfdetr" else TorchvisionMaskRcnnDetector
    detector = detector_class(allow_download=args.allow_download, weights_dir=args.weights_dir) if args.detect else None
    runner = MapAnythingRunner(warm_runs=0)
    for name, folder in (("room_1_5", "room_1"), ("room_2_5", "room_2")):
        if args.room is None or args.room == name:
            render_room_pair(name, ROOT / "benchmark_out" / "virtual_room" / folder, args.out_dir, runner, detector, args.flat)


if __name__ == "__main__":
    main()
