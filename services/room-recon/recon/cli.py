"""Run an offline MapAnything diagnostic and conservative proposal."""

import argparse
import json
from pathlib import Path

from .pipeline import MapAnythingRunner, reconstruct


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("photos", type=Path)
    parser.add_argument("measurements", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--count", type=int, default=5, choices=range(2, 6))
    parser.add_argument("--warm-runs", type=int, default=0)
    parser.add_argument("--dataset-role", default="unspecified")
    args = parser.parse_args()
    if args.warm_runs < 0:
        parser.error("--warm-runs must be nonnegative")
    photos = sorted(path for path in args.photos.iterdir() if path.suffix.lower() in {".jpg", ".jpeg", ".png"})[:args.count]
    args.output.mkdir(parents=True, exist_ok=True)
    metadata = json.loads(args.measurements.read_text(encoding="utf-8"))
    metadata["datasetRole"] = args.dataset_role
    proposal, metrics = reconstruct(photos, metadata, MapAnythingRunner(args.warm_runs), args.output / "preview.png")
    (args.output / "proposal.json").write_text(proposal.model_dump_json(indent=2), encoding="utf-8", newline="\n")
    (args.output / "room_proposal.json").write_text(proposal.model_dump_json(indent=2), encoding="utf-8", newline="\n")
    (args.output / "metrics.json").write_text(json.dumps(metrics, indent=2), encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
