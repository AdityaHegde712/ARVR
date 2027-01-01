"""Persistent inference process; diagnostics never include photo content.

Reads one JSON-encoded job folder per stdin line and answers "ok" or "failed" on
stdout. It exits without answering when its GPU state can no longer be trusted,
and as soon as stdin closes, even during a scan, so it never outlives the server.
"""

import json
import os
import queue
import sys
import threading
from pathlib import Path

from .pipeline import MapAnythingRunner, code_state, reconstruct

PHOTO_ERRORS = {"TOO_FEW_USABLE_PHOTOS", "PHOTOS_DO_NOT_OVERLAP", "NO_FLOOR_FOUND"}


def run_job(folder: Path, runner) -> str | None:
    """Write result.json or error.json. Returns the error code, or None on success."""
    try:
        metadata = json.loads((folder / "metadata.json").read_text(encoding="utf-8"))
        metadata["jobId"] = folder.name
        proposal, _ = reconstruct(sorted(folder.glob("*.jpg")), metadata, runner)
        (folder / "result.json").write_text(proposal.model_dump_json(indent=2), encoding="utf-8", newline="\n")
        return None
    except Exception as error:
        code = str(error) if str(error) in PHOTO_ERRORS else "GPU_OUT_OF_MEMORY" if type(error).__name__ == "OutOfMemoryError" else "INTERNAL"
        (folder / "error.json").write_text(json.dumps({"code": code, "message": "Reconstruction failed"}), encoding="utf-8", newline="\n")
        return code


def warm_up(runner) -> None:
    """Load everything that outlives a job. A failure is left for the next job to report."""
    try:
        code_state()
        runner.load()
    except Exception as error:
        print(f"Warm-up failed: {type(error).__name__}", file=sys.stderr)


def serve(requests, replies, runner) -> None:
    warm_up(runner)
    for line in requests:
        runner.release_cache()
        code = run_job(Path(json.loads(line)), runner)
        if code is not None and code not in PHOTO_ERRORS:
            raise SystemExit(1)
        runner.release_cache()
        print("ok" if code is None else "failed", file=replies, flush=True)


def read_requests(stream):
    """Yield request lines, watching for end of input even while a scan is running."""
    lines = queue.Queue()

    def read():
        for line in stream:
            lines.put(line)
        os._exit(0)

    threading.Thread(target=read, daemon=True).start()
    return iter(lines.get, None)


def main() -> None:
    # Libraries print to stdout, so keep the real one for replies only.
    replies = os.fdopen(os.dup(1), "w", encoding="utf-8")
    os.dup2(2, 1)
    # A pending read on the real stdin can block DLL loading and child processes on Windows.
    requests = os.fdopen(os.dup(0), encoding="utf-8")
    null = os.open(os.devnull, os.O_RDONLY)
    os.dup2(null, 0)
    os.close(null)
    serve(read_requests(requests), replies, MapAnythingRunner())


if __name__ == "__main__":
    main()
