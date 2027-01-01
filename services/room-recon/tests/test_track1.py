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


def test_http_resolve_point_adapts_real_cache(tmp_path):
    from fastapi.testclient import TestClient
    from recon.app import create_app

    server = create_app(tmp_path, token="")
    job_id = "a" * 32
    with server.state.store.db:
        server.state.store.db.execute("INSERT INTO jobs VALUES (?, 'key', 'SUCCEEDED', 'done', NULL, ?)", (job_id, 1e11))
    folder = tmp_path / job_id
    points = np.ones((3, 3, 3), dtype=np.float32)
    mask = np.ones((3, 3), bool)
    mask[0, 0] = False
    save_point_cache(folder, {"0.jpg": (points, mask)}, np.eye(3), np.zeros(3))
    client = TestClient(server, raise_server_exceptions=False)
    url = f"/v1/reconstructions/{job_id}/resolve-point"
    result = client.post(url, json={"photo_id": 0, "u": .5, "v": .5})
    assert result.status_code == 200
    assert result.json() == {"x": 1., "y": 1., "z": 1., "error_m": .03}
    missing = client.post(url, json={"photo_id": 1, "u": .5, "v": .5})
    assert missing.status_code == 404
    invalid = client.post(url, json={"photo_id": 0, "u": 0, "v": 0})
    assert invalid.status_code == 422


def test_three_observed_walls_form_cuboid_with_inferred_side():
    from recon.geometry import fit_cuboid_shell, signed_area_xz

    segments = [(np.array(a, float), np.array(b, float), index) for a, b, index in [
        ((0, 0), (4, 0), 0), ((4, 0), (4, -3), 1), ((4, -3), (0, -3), 0),
    ]]
    points = np.array([[x, 0, z] for x in np.linspace(0, 4, 20) for z in np.linspace(-3, 0, 20)])
    shell, corners, walls = fit_cuboid_shell(segments, points, ceiling_height_m=2.7)
    assert shell.widthM == pytest.approx(4)
    assert shell.lengthM == pytest.approx(3)
    assert shell.heightM == pytest.approx(2.7)
    assert len(corners) == len(walls) == 4
    assert signed_area_xz(np.array([(corner.x, corner.z) for corner in corners])) < 0
    edges = np.diff(np.array([(c.x, c.z) for c in corners + corners[:1]]), axis=0)
    assert all(abs(edges[i] @ edges[(i + 1) % 4]) < 1e-8 for i in range(4))
    assert [wall.evidence.source for wall in walls].count("PHOTO_OBSERVED") == 3
    assert [wall.evidence.source for wall in walls].count("MODEL_INFERRED") == 1
    assert all(wall.evidence.review == "PROPOSED" and wall.evidence.uncertaintyM is None for wall in walls)


def test_cuboid_preserves_legacy_proposal_roundtrip():
    data = json.loads((Path(__file__).parent / "golden_proposal_v1.json").read_text(encoding="utf-8"))
    parsed = RoomProposal.model_validate(data)
    assert parsed.shellBounds is None
    assert parsed.model_dump() == data


def test_rfdetr_offline_fallback(tmp_path):
    from recon.detector import RfDetrSegDetector

    detector = RfDetrSegDetector(allow_download=False, weights_dir=tmp_path)
    assert detector.detect(tmp_path / "missing.jpg") == []
    assert detector.last_error


def test_annotation_unloads_detector_after_batch(tmp_path):
    photo = tmp_path / "photo.png"
    Image.fromarray(np.full((10, 10, 3), [100, 80, 60], np.uint8)).save(photo)
    grid = torch.zeros((1, 10, 10, 3))
    grid[:, :, :, 1] = .5
    prediction = {"pts3d": grid, "mask": torch.ones(1, 10, 10, 1)}

    class BatchDetector:
        def __init__(self):
            self.detected = 0
            self.unloaded = 0

        def detect(self, path):
            self.detected += 1
            return []

        def unload(self):
            self.unloaded += 1

    detector = BatchDetector()
    annotate_obstacles([obstacle()], [photo, photo], [prediction, prediction], np.eye(3), np.zeros(3), detector)
    assert detector.detected == 2
    assert detector.unloaded == 1
