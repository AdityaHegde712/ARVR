import json
from pathlib import Path

import numpy as np
import pytest
from pydantic import ValidationError

from recon.geometry import extract_wall_segments, lowest_floor_plane, observed_tiles, tile_rectangles
from recon.schemas import RoomProposal


def test_lowest_supported_plane_wins_over_bed():
    rng = np.random.default_rng(5)
    floor = np.column_stack((rng.uniform(-2, 2, 500), rng.normal(0, .002, 500), rng.uniform(-2, 2, 500)))
    bed = np.column_stack((rng.uniform(-2, 2, 1500), rng.normal(.6, .002, 1500), rng.uniform(-2, 2, 1500)))
    normal, offset, _ = lowest_floor_plane(np.vstack((floor, bed)), np.array([0., 1., 0.]), np.array([[0., 1.5, 0.]]))
    assert normal[1] > .99
    assert abs(offset) < .02


def test_tiles_never_bridge_missing_hole():
    supported = np.ones((3, 3), dtype=bool)
    supported[1, 1] = False
    rectangles = tile_rectangles(supported, size=.1)
    area = sum((x1 - x0) * (z1 - z0) for x0, z0, x1, z1 in rectangles)
    assert area == pytest.approx(.08)
    assert not any(x0 < .15 < x1 and z0 < .15 < z1 for x0, z0, x1, z1 in rectangles)


def test_observed_floor_requires_two_translated_views_and_low_residual():
    masks = np.ones((2, 3, 3), dtype=bool)
    masks[:, 1, 1] = False
    residuals = np.zeros((2, 3, 3))
    residuals[1, 0, 0] = .03
    centers = np.array([[0, 1, 0], [.2, 1, 0]])
    tiles = observed_tiles(masks, residuals, centers)
    assert tiles.sum() == 7
    assert not observed_tiles(masks, residuals, np.zeros((2, 3))).any()


def test_walls_do_not_bridge_support_gap():
    z = np.r_[np.linspace(0, 1, 100), np.linspace(2, 3, 100)]
    wall_a = np.column_stack((np.zeros(len(z)), np.full(len(z), 1.), z))
    x = np.linspace(0, 2, 150)
    wall_b = np.column_stack((x, np.full(len(x), 1.), np.zeros(len(x))))
    normals = np.vstack((np.tile([1., 0., 0.], (len(z), 1)), np.tile([0., 0., 1.], (len(x), 1))))
    walls = extract_wall_segments(np.vstack((wall_a, wall_b)), normals)
    assert len(walls) >= 3
    assert not any(index == 0 and min(a[1], b[1]) < 1.5 < max(a[1], b[1]) for a, b, index in walls)


def test_golden_roundtrip_exact_keys():
    data = json.loads((Path(__file__).parent / "golden_proposal_v1.json").read_text(encoding="utf-8"))
    assert RoomProposal.model_validate(data).model_dump() == data
    with pytest.raises(ValidationError):
        RoomProposal.model_validate({**data, "unexpected": True})
    with pytest.raises(ValidationError):
        RoomProposal.model_validate({k: v for k, v in data.items() if k != "reconstruction"})
