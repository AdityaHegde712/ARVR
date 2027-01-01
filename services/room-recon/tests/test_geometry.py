import numpy as np
import pytest

from recon.geometry import align_frame, calibrate_scale, error_bound, floor_plane, observed_floor, signed_area_xz


def test_frame_is_right_handed():
    basis = align_frame(np.array([0., 1., 0.]), np.array([1., 0., 0.]))
    assert np.linalg.det(basis) == pytest.approx(1.)
    np.testing.assert_allclose(basis.T @ basis, np.eye(3))


def test_floor_plane_rejects_wall():
    rng = np.random.default_rng(42)
    points = np.column_stack((rng.uniform(-2, 2, 400), rng.normal(0, .002, 400), rng.uniform(-2, 2, 400)))
    normal, offset, inliers = floor_plane(points, np.array([0., 1., 0.]), tolerance=.02)
    assert normal[1] > .99
    assert abs(offset) < .02
    assert inliers.sum() > 390


def test_scale_needs_independent_verification():
    result = calibrate_scale(2., 4., .01, .01, [])
    assert result.scale == pytest.approx(2.)
    assert result.caution


def test_winding_and_unknown_floor():
    assert signed_area_xz(np.array([[0, 0], [4, 0], [4, -3], [0, -3]])) == -12
    assert observed_floor() == []


def test_degenerate_frame_is_rejected():
    with pytest.raises(ValueError):
        align_frame(np.array([0., 1., 0.]), np.array([0., 2., 0.]))


def test_scale_and_error_bounds():
    result = calibrate_scale(2., 4., .01, .01, [(1., 2.2, .02)])
    assert result.verification_errors[0] == pytest.approx(.22)
    assert result.caution
    assert error_bound(4, .02, .01, .01, 0, 0, .01, .05) == pytest.approx(.16)
    with pytest.raises(ValueError):
        calibrate_scale(1, 2, 1, 0, [])
