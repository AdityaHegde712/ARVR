import json
from pathlib import Path

import numpy as np
import pytest
import torch
from PIL import Image
from pydantic import ValidationError

from recon.detector import Detection, annotate_obstacles, median_matte_color_hex
from recon.geometry import resolve_point, save_point_cache
from recon.schemas import Evidence, Obstacle, RoomProposal


def obstacle(**kwargs):
    return Obstacle(id="a", label="Original", centerX=0, centerZ=0, yawDeg=0,
                    widthM=2, depthM=2, bottomM=0, topM=1,
                    evidence=Evidence(source="PHOTO_OBSERVED", review="PROPOSED"), **kwargs)


def test_additive_fields_and_golden():
    data = json.loads((Path(__file__).parent / "golden_proposal_v1.json").read_text(encoding="utf-8"))
    legacy = RoomProposal.model_validate(data)
    assert legacy.proposedObstacles[0].category is None
    assert legacy.proposedObstacles[0].disposition == "PRESENT"
    assert obstacle(category="BED", colorHex="#AABBCC").colorHex == "#AABBCC"
    with pytest.raises(ValidationError):
        obstacle(colorHex="#abc")


def test_matte_color_excludes_extremes():
    rgb = np.full((8, 8, 3), [120, 80, 60], dtype=np.uint8)
    rgb[0] = 0
    rgb[1] = 255
    assert median_matte_color_hex(rgb, np.ones((8, 8), bool)) == "#78503C"
    assert median_matte_color_hex(rgb, np.eye(8, dtype=bool)) is None


def test_annotations_match_and_fallback(tmp_path):
    photo = tmp_path / "photo.png"
    Image.fromarray(np.full((10, 10, 3), [120, 80, 60], np.uint8)).save(photo)
    grid = torch.zeros((1, 10, 10, 3))
    grid[:, :, :, 1] = .5
    predictions = [{"pts3d": grid, "mask": torch.ones(1, 10, 10, 1)}]

    class FakeDetector:
        def detect(self, path):
            return [Detection("BED", "bed", .9, (0, 0, 10, 10), np.ones((10, 10), bool))]

    matched = annotate_obstacles([obstacle()], [photo], predictions, np.eye(3), np.zeros(3), FakeDetector())
    assert matched[0].category == "BED"
    assert matched[0].colorHex == "#78503C"
    fallback = annotate_obstacles([obstacle()], [photo], predictions, np.eye(3), np.zeros(3))
    assert fallback[0].category is None and fallback[0].label == "Original"
    assert fallback[0].colorHex == "#78503C"


def test_resolve_points_and_failures(tmp_path):
    assert resolve_point(tmp_path, "a", .5, .5).status == "UNAVAILABLE"
    grid = np.ones((3, 3, 3), dtype=np.float32)
    mask = np.ones((3, 3), bool)
    mask[0, 0] = False
    grid[2, 2] = np.nan
    save_point_cache(tmp_path, {"a": (grid, mask)}, np.eye(3), np.zeros(3), frame_id="room")
    result = resolve_point(tmp_path, "a", .5, .5)
    assert result.status == "OK" and result.x == 1 and result.error_bound_m >= .03
    assert resolve_point(tmp_path, "a", 1.1, 0).status == "OUT_OF_BOUNDS"
    assert resolve_point(tmp_path, "b", .5, .5).status == "UNAVAILABLE"
    assert resolve_point(tmp_path, "a", 0, 0).status == "INVALID_DEPTH"
    assert resolve_point(tmp_path, "a", 1, 1).status == "INVALID_DEPTH"
