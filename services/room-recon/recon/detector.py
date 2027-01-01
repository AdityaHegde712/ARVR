"""Optional Mask R-CNN annotations for proposed geometry."""

import gc
from dataclasses import dataclass
from pathlib import Path
from typing import Literal, Protocol
from urllib.parse import urlparse

import numpy as np
from PIL import Image, ImageOps

from .schemas import Obstacle


Category = Literal["BED", "DESK", "SEAT", "STORAGE", "OTHER"]
COCO_CATEGORIES: dict[str, Category] = {
    "bed": "BED", "couch": "SEAT", "chair": "SEAT", "bench": "SEAT",
    "dining table": "DESK", "refrigerator": "STORAGE", "suitcase": "STORAGE",
    "tv": "STORAGE",
    "nightstand": "STORAGE", "table": "DESK",
}
FRIENDLY = {"BED": "Bed", "DESK": "Desk", "SEAT": "Seat", "STORAGE": "Storage", "OTHER": "Other"}


@dataclass(frozen=True)
class Detection:
    category: Category
    label: str
    score: float
    bbox_xyxy: tuple[float, float, float, float]
    mask_bool_2d: np.ndarray


class Detector(Protocol):
    def detect(self, photo_path: Path) -> list[Detection]: ...


class RfDetrSegDetector:
    """Keep RF-DETR loaded for one annotation batch, then release its VRAM."""

    def __init__(self, allow_download: bool = False, score_threshold: float = .5,
                 variant: str = "small", weights_dir: Path | None = None) -> None:
        if variant not in {"small", "nano"}:
            raise ValueError("RF-DETR variant must be small or nano")
        self.allow_download = allow_download
        self.score_threshold = score_threshold
        self.variant = variant
        self.weights_dir = Path(weights_dir) if weights_dir is not None else None
        self.model = None
        self.last_error: str | None = None

    def detect(self, photo_path: Path) -> list[Detection]:
        try:
            import torch
            from rfdetr import RFDETRSegNano, RFDETRSegSmall
            from rfdetr.assets.coco_classes import COCO_CLASSES
            from rfdetr.assets.model_weights import download_pretrain_weights, get_model_cache_dir

            if self.model is None:
                directory = self.weights_dir or Path(get_model_cache_dir())
                checkpoint = directory / f"rf-detr-seg-{self.variant}.pt"
                if not checkpoint.is_file():
                    if not self.allow_download:
                        self.last_error = "RF-DETR weights are not cached and downloads are disabled"
                        return []
                    directory.mkdir(parents=True, exist_ok=True)
                    download_pretrain_weights(str(checkpoint))
                model_class = RFDETRSegSmall if self.variant == "small" else RFDETRSegNano
                self.model = model_class(pretrain_weights=str(checkpoint), device="cuda" if torch.cuda.is_available() else "cpu")
            with Image.open(photo_path) as source:
                image = ImageOps.exif_transpose(source).convert("RGB")
            original = image.size
            image.thumbnail((1024, 1024), Image.Resampling.LANCZOS)
            detections = self.model.predict(np.array(image, copy=True), threshold=self.score_threshold, include_source_image=False)
            if detections.mask is None:
                self.last_error = "RF-DETR returned no segmentation masks"
                return []
            names = detections.data.get("class_name")
            result = []
            factors = np.array([original[0] / image.width, original[1] / image.height] * 2)
            for index, (box, score, class_id, mask) in enumerate(zip(detections.xyxy, detections.confidence, detections.class_id, detections.mask)):
                name = str(names[index]) if names is not None and names[index] else COCO_CLASSES.get(int(class_id), "")
                if not name:
                    continue
                resized = Image.fromarray(np.asarray(mask, dtype=np.uint8) * 255).resize(original, Image.Resampling.NEAREST)
                result.append(Detection(COCO_CATEGORIES.get(name.lower(), "OTHER"), name, float(score),
                                        tuple(map(float, box * factors)), np.asarray(resized) > 0))
            self.last_error = None
            return result
        except Exception as error:
            self.last_error = f"{type(error).__name__}: {error}"
            return []

    def unload(self) -> None:
        self.model = None
        gc.collect()
        try:
            import torch
            if torch.cuda.is_available():
                torch.cuda.empty_cache()
        except (ImportError, RuntimeError):
            return


class TorchvisionMaskRcnnDetector:
    """Load torchvision weights only when detection is explicitly requested."""

    def __init__(self, allow_download: bool = False, score_threshold: float = .7,
                 weights_dir: Path | None = None) -> None:
        self.allow_download = allow_download
        self.score_threshold = score_threshold
        self.weights_dir = weights_dir
        self.model = None
        self.last_error: str | None = None

    def detect(self, photo_path: Path) -> list[Detection]:
        torch = None
        try:
            import torch

            if torch.cuda.is_available():
                torch.cuda.empty_cache()
            from torchvision.models.detection import MaskRCNN_ResNet50_FPN_V2_Weights, maskrcnn_resnet50_fpn_v2
            from torchvision.transforms.functional import pil_to_tensor

            weights = MaskRCNN_ResNet50_FPN_V2_Weights.DEFAULT
            directory = self.weights_dir or Path(torch.hub.get_dir()) / "checkpoints"
            checkpoint = directory / Path(urlparse(weights.url).path).name
            if not self.allow_download and not checkpoint.is_file():
                self.last_error = "Mask R-CNN weights are not cached and downloads are disabled"
                return []
            if self.model is None:
                state = torch.hub.load_state_dict_from_url(weights.url, model_dir=str(directory), map_location="cpu", progress=False, check_hash=True)
                self.model = maskrcnn_resnet50_fpn_v2(weights=None, weights_backbone=None).eval()
                self.model.load_state_dict(state)
            with Image.open(photo_path) as source:
                image = ImageOps.exif_transpose(source).convert("RGB")
            original = image.size
            image.thumbnail((1024, 1024), Image.Resampling.LANCZOS)
            tensor = pil_to_tensor(image).float().div(255)
            device = "cuda" if torch.cuda.is_available() else "cpu"
            self.model.to(device)
            with torch.inference_mode():
                output = self.model([tensor.to(device)])[0]
            scores = output["scores"].cpu().numpy()
            labels = output["labels"].cpu().numpy()
            boxes = output["boxes"].cpu().numpy()
            masks = output["masks"].cpu().numpy()
            names = weights.meta["categories"]
            result = []
            for score, label_id, box, mask in zip(scores, labels, boxes, masks):
                if score < self.score_threshold:
                    continue
                name = names[int(label_id)]
                category = COCO_CATEGORIES.get(name, "OTHER")
                resized = Image.fromarray((mask[0] >= .5).astype(np.uint8) * 255).resize(original, Image.Resampling.NEAREST)
                factors = np.array([original[0] / image.width, original[1] / image.height] * 2)
                result.append(Detection(category, name, float(score), tuple(map(float, box * factors)), np.asarray(resized) > 0))
            self.last_error = None
            return result
        except (ImportError, OSError, RuntimeError, ValueError, IndexError) as error:
            self.last_error = f"{type(error).__name__}: {error}"
            return []
        finally:
            if self.model is not None:
                try:
                    self.model.cpu()
                except RuntimeError as error:
                    self.model = None
                    self.last_error = f"Detector cleanup failed: {error}"
            if torch is not None and torch.cuda.is_available():
                torch.cuda.empty_cache()


def median_matte_color_hex(rgb_uint8: np.ndarray, mask: np.ndarray) -> str | None:
    rgb, mask = np.asarray(rgb_uint8), np.asarray(mask, dtype=bool)
    if rgb.ndim != 3 or rgb.shape[2] != 3 or mask.shape != rgb.shape[:2]:
        raise ValueError("RGB image and mask dimensions do not match")
    value = rgb.max(axis=2) / 255.0
    pixels = rgb[mask & (value >= .12) & (value <= .96)]
    if len(pixels) < 25:
        return None
    red, green, blue = np.rint(np.median(pixels, axis=0)).astype(int)
    return f"#{red:02X}{green:02X}{blue:02X}"


def _aligned_image(image: Image.Image, width: int, height: int, nearest: bool = False) -> np.ndarray:
    scale = max(width / image.width, height / image.height) + 1e-8
    size = (int(np.floor(image.width * scale)), int(np.floor(image.height * scale)))
    method = Image.Resampling.NEAREST if nearest else (Image.Resampling.LANCZOS if scale < 1 else Image.Resampling.BICUBIC)
    image = image.resize(size, method)
    left, top = (image.width - width) // 2, (image.height - height) // 2
    return np.asarray(image.crop((left, top, left + width, top + height)))


def annotate_obstacles(obstacles: list[Obstacle], photos: list[Path], predictions: list[dict],
                       basis: np.ndarray, origin: np.ndarray, detector: Detector | None = None) -> list[Obstacle]:
    try:
        return _annotate_obstacles(obstacles, photos, predictions, basis, origin, detector)
    finally:
        unload = getattr(detector, "unload", None)
        if callable(unload):
            unload()


def _annotate_obstacles(obstacles: list[Obstacle], photos: list[Path], predictions: list[dict],
                        basis: np.ndarray, origin: np.ndarray, detector: Detector | None = None) -> list[Obstacle]:
    """Associate image masks with projected 3D box pixels, retaining unknowns."""
    best: list[tuple[float, Detection, str | None] | None] = [None] * len(obstacles)
    fallback: list[list[np.ndarray]] = [[] for _ in obstacles]
    for path, prediction in zip(photos, predictions):
        grid = prediction["pts3d"][0].float().cpu().numpy()
        valid = prediction["mask"][0].cpu().numpy().astype(bool).squeeze() & np.isfinite(grid).all(axis=2)
        height, width = grid.shape[:2]
        try:
            with Image.open(path) as source:
                image = ImageOps.exif_transpose(source).convert("RGB")
            rgb = _aligned_image(image, width, height)
        except OSError:
            continue
        detections = detector.detect(path) if detector else []
        masks = [_aligned_image(Image.fromarray(item.mask_bool_2d.astype(np.uint8) * 255), width, height, nearest=True) > 0 for item in detections]
        aligned = (grid - origin) @ basis
        for index, obstacle in enumerate(obstacles):
            angle = np.radians(obstacle.yawDeg)
            direction = np.array([np.cos(angle), -np.sin(angle)])
            side = np.array([np.sin(angle), np.cos(angle)])
            delta = aligned[:, :, [0, 2]] - [obstacle.centerX, obstacle.centerZ]
            inside = valid & (np.abs(delta @ direction) <= obstacle.widthM / 2) & (np.abs(delta @ side) <= obstacle.depthM / 2)
            inside &= (aligned[:, :, 1] >= obstacle.bottomM - .05) & (aligned[:, :, 1] <= obstacle.topM + .08)
            if inside.any():
                fallback[index].append(rgb[inside])
            for detection, mask in zip(detections, masks):
                intersection = inside & mask
                count = int(intersection.sum())
                union = int((inside | mask).sum())
                overlap = count / union if union else 0
                if count < 25 or overlap < .05 or (best[index] and overlap <= best[index][0]):
                    continue
                best[index] = (overlap, detection, median_matte_color_hex(rgb, intersection))
    output = []
    for obstacle, match, pixels in zip(obstacles, best, fallback):
        if match:
            _, detection, color = match
            output.append(obstacle.model_copy(update={"category": detection.category, "label": FRIENDLY[detection.category], "colorHex": color}))
        elif pixels:
            rgb = np.concatenate(pixels).reshape(-1, 1, 3)
            color = median_matte_color_hex(rgb, np.ones(rgb.shape[:2], bool))
            output.append(obstacle.model_copy(update={"colorHex": color}))
        else:
            output.append(obstacle)
    return output
