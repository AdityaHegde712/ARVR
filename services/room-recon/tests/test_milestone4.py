import numpy as np

from recon.geometry import clean_perimeter, extract_obstacles, project_floor_tiles


def walls_fixture(open_side=False):
    rng = np.random.default_rng(4)
    points, normals = [], []
    for axis, value in ((0, -2), (0, 2), (1, -2), (1, 2)):
        if open_side and axis == 1 and value == 2:
            continue
        for offset in (0, .04, .08):
            xyz = rng.uniform(-1.8, 1.8, (600, 3))
            xyz[:, 1] = rng.uniform(1.1, 2.2, len(xyz))
            xyz[:, [0, 2][axis]] = value + offset
            normal = np.zeros_like(xyz)
            normal[:, [0, 2][axis]] = 1
            points.append(xyz)
            normals.append(normal)
    return np.vstack(points), np.vstack(normals)


def test_duplicate_slabs_merge_to_four_perimeter_walls():
    points, normals = walls_fixture()
    result = clean_perimeter(points, normals, np.zeros(2))
    assert len(result) == 4


def test_missing_wall_stays_open():
    points, normals = walls_fixture(open_side=True)
    result = clean_perimeter(points, normals, np.zeros(2))
    assert len(result) == 3


def test_projected_tiles_preserve_floor_hole():
    rotation = np.array([[1., 0, 0], [0, 0, -1], [0, 1, 0]])
    intrinsic = np.array([[50., 0, 50], [0, 50, 50], [0, 0, 1]])
    views = []
    for x in (0., .2):
        camera = np.eye(4)
        camera[:3, :3] = rotation
        camera[:3, 3] = [x, 1, 0]
        rows, cols = np.indices((100, 100))
        xyz = np.stack(((cols - 50) / 50 + x, np.zeros_like(rows), (rows - 50) / 50), axis=-1)
        mask = np.ones((100, 100), dtype=bool)
        mask[48:53, 48:53] = False
        views.append((camera, intrinsic, xyz, mask))
    tiles = project_floor_tiles(views, (-.3, -.3), (6, 6), size=.1)
    assert tiles.any()
    assert not tiles[2, 2]


def test_obstacle_split_and_wall_exclusion():
    rng = np.random.default_rng(7)
    # A connected L, with a sparse bridge and a separate wall strip.
    a = np.column_stack((rng.uniform(.2, 1.2, 3000), rng.uniform(.2, .8, 3000), rng.uniform(.2, .5, 3000)))
    b = np.column_stack((rng.uniform(.2, .5, 3000), rng.uniform(.2, .8, 3000), rng.uniform(.5, 1.5, 3000)))
    wall = np.column_stack((rng.uniform(-.02, .02, 1000), rng.uniform(.2, .8, 1000), rng.uniform(0, 2, 1000)))
    boxes = extract_obstacles(np.vstack((a, b, wall)), np.eye(2), (0, 2, 0, 2))
    assert len(boxes) >= 2
    assert all(box[0] - box[2] / 2 >= .05 for box in boxes)


def test_waist_height_walls_meet_new_support_limits():
    rng = np.random.default_rng(11)
    points, normals = [], []
    for axis, position in ((0, -1), (0, 1), (1, -1)):
        cloud = np.zeros((1000, 3))
        cloud[:, 1] = rng.uniform(.55, 1.08, len(cloud))
        cloud[:, [2, 0][axis]] = rng.uniform(-.48, .48, len(cloud))
        cloud[:, [0, 2][axis]] = position
        normal = np.zeros_like(cloud)
        normal[:, [0, 2][axis]] = 1
        points.append(cloud)
        normals.append(normal)
    assert len(clean_perimeter(np.vstack(points), np.vstack(normals), np.zeros(2))) == 3


def test_obstacle_opening_removes_thin_bridge():
    cells = [(x, z) for x in range(6, 16) for z in range(6, 16)]
    cells += [(x, z) for x in range(22, 32) for z in range(6, 16)]
    cells += [(x, 10) for x in range(16, 22)]
    points = np.array([[x * .05 + .01, .3, z * .05 + .01] for x, z in cells for _ in range(10)])
    boxes = extract_obstacles(points, np.eye(2), (0, 2, 0, 2))
    assert len(boxes) == 2
