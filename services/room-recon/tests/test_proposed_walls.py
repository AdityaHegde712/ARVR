from pathlib import Path

import numpy as np
import torch

from recon.geometry import signed_area_xz
from recon.pipeline import reconstruct
from recon.schemas import ReconstructionRef


def test_aligned_proposal_walls_remain_unverified(monkeypatch, tmp_path):
    camera = torch.eye(4)
    camera[1, 1] = -1
    camera[1, 3] = 1.5
    grid = torch.zeros((1, 4, 4, 3))
    prediction = {"pts3d": grid, "mask": torch.ones((1, 4, 4), dtype=torch.bool),
                  "camera_poses": camera.unsqueeze(0)}

    class FakeRunner:
        def run(self, photos):
            return [prediction, prediction], {}

    segments = [(np.array(a, dtype=float), np.array(b, dtype=float), axis) for a, b, axis in [
        ((0, 0), (2, 0), 0), ((2, 0), (2, -1), 1),
        ((2, -1), (0, -1), 0), ((0, -1), (0, 0), 1),
    ]]
    ref = ReconstructionRef(jobId="test", codeCommit="test", modelId="test", weightRevision="test", weightSha256="test")
    monkeypatch.setattr("recon.pipeline.lowest_floor_plane", lambda *args: (np.array([0., 1., 0.]), 0., None))
    monkeypatch.setattr("recon.pipeline.clean_perimeter", lambda *args, **kwargs: segments)
    monkeypatch.setattr("recon.pipeline.provenance", lambda _: (ref, False))
    proposal, metrics = reconstruct([Path("a.jpg"), Path("b.jpg")], {}, FakeRunner(), tmp_path / "preview.png")
    assert len(proposal.proposedWalls) == 4
    assert len(proposal.proposedCorners) == 4
    assert signed_area_xz(np.array([(corner.x, corner.z) for corner in proposal.proposedCorners])) < 0
    assert all(wall.evidence.source == "PHOTO_OBSERVED" and wall.evidence.review == "PROPOSED"
               and wall.evidence.uncertaintyM is None for wall in proposal.proposedWalls)
    assert proposal.proposedObservedFloor == []
    assert metrics["verificationErrorM"] is None
    assert metrics["caution"] is True
    assert (tmp_path / "floorplan.png").exists()
