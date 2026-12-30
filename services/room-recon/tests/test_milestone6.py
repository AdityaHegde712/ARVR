import numpy as np
import pytest
import torch

from recon.geometry import foreground_tile_veto, minimum_area_box, obstacle_grid, refine_wall_line, split_component
from recon.pipeline import prediction_mask


def test_foreground_veto_rejects_bed_tile():
    tiles = np.ones((2, 2), dtype=bool)
    points = np.array([[.05, .4, .05], [.02, .5, .02], [.08, .3, .08]])
    result = foreground_tile_veto(tiles, (0., 0.), points)
    assert not result[0, 0]
    assert result.sum() == 3


def test_camera_footprint_removes_occupied_cells():
    points = np.array([[.325, .5, .325]] * 12 + [[.825, .5, .825]] * 12)
    grid, _ = obstacle_grid(points, np.eye(2), (0, 1, 0, 1), np.array([[.325, 1, .325]]))
    assert not grid[6, 6]
    assert grid[16, 16]


def test_skewed_wall_refits_six_degrees():
    z = np.linspace(-1, 1, 200)
    points = np.column_stack((1 + np.tan(np.radians(6)) * z, z))
    result = refine_wall_line(points, np.array([1., 0.]), np.zeros((0, 2)), np.zeros(2))
    assert result is not None
    a, b = result
    assert abs(np.degrees(np.arctan2((b - a)[0], (b - a)[1]))) == pytest.approx(6, abs=.5)


def test_interior_wall_rejected_by_floor_points():
    z = np.linspace(-1, 1, 200)
    wall = np.column_stack((np.ones_like(z), z))
    floor = np.column_stack((np.full(20, 1.5), np.linspace(-1, 1, 20)))
    assert refine_wall_line(wall, np.array([1., 0.]), floor, np.zeros(2)) is None


def test_l_shape_splits_and_rotated_box_is_tight():
    cells = np.array([(x, y) for x in range(20) for y in range(6)] + [(x, y) for x in range(6) for y in range(6, 20)])
    parts = split_component(cells)
    assert len(parts) >= 2
    angle = np.radians(30)
    axes = np.array([[np.cos(angle), -np.sin(angle)], [np.sin(angle), np.cos(angle)]])
    rectangle = np.array([[-1, -.2], [1, -.2], [1, .2], [-1, .2]]) @ axes.T
    _, _, width, depth, _ = minimum_area_box(rectangle, padding=0)
    assert width * depth == pytest.approx(.8, abs=.03)


def test_confidence_and_ambiguity_filter():
    prediction = {"pts3d": torch.zeros(1, 2, 2, 3), "mask": torch.ones(1, 2, 2, 1),
                  "non_ambiguous_mask": torch.tensor([[[1, 1], [1, 0]]]),
                  "conf": torch.tensor([[[[.1], [.6]], [[.8], [1.]]]])}
    mask, mean = prediction_mask(prediction)
    assert mask.tolist() == [[False, True], [True, False]]
    assert mean == pytest.approx(.5)


def test_relaxed_confidence_keeps_dark_valid_points():
    prediction = {"pts3d": torch.zeros(1, 2, 3, 3), "mask": torch.ones(1, 2, 3, 1),
                  "non_ambiguous_mask": torch.tensor([[[1, 1, 1], [1, 1, 0]]]),
                  "conf": torch.tensor([[[[.1], [.2], [.3]], [[.4], [.8], [1.]]]])}
    strict, _ = prediction_mask(prediction)
    relaxed, _ = prediction_mask(prediction, relaxed=True)
    assert strict.sum() == 1
    assert relaxed.sum() == 4
    assert not relaxed[1, 2]


def test_seven_point_obstacle_cell_and_split_limit():
    points = np.array([[.325, .5, .325]] * 7)
    grid, _ = obstacle_grid(points, np.eye(2), (0, 1, 0, 1), np.empty((0, 3)))
    assert grid[6, 6]
    cells = np.array([(x, y) for x in range(20) for y in range(6)] + [(x, y) for x in range(6) for y in range(6, 20)])
    assert len(split_component(cells)) <= 2
