"""Subprocess entry point; diagnostics never include photo content."""

import json
import sys
from pathlib import Path

from .pipeline import MapAnythingRunner, reconstruct


def main(folder: Path):
    try:
        metadata = json.loads((folder / "metadata.json").read_text(encoding="utf-8"))
        metadata["jobId"] = folder.name
        proposal, _ = reconstruct(sorted(folder.glob("*.jpg")), metadata, MapAnythingRunner())
        (folder / "result.json").write_text(proposal.model_dump_json(indent=2), encoding="utf-8", newline="\n")
    except Exception as error:
        name = type(error).__name__
        code = str(error) if str(error) in {"TOO_FEW_USABLE_PHOTOS", "PHOTOS_DO_NOT_OVERLAP", "NO_FLOOR_FOUND"} else "GPU_OUT_OF_MEMORY" if name == "OutOfMemoryError" else "INTERNAL"
        (folder / "error.json").write_text(json.dumps({"code": code, "message": "Reconstruction failed"}), encoding="utf-8", newline="\n")
        raise SystemExit(1) from error


if __name__ == "__main__":
    main(Path(sys.argv[1]))
