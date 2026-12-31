"""FastAPI interface for the reconstruction queue."""

import json
import os
import secrets
from pathlib import Path

from fastapi import Depends, FastAPI, File, Form, Header, HTTPException, UploadFile
from fastapi.responses import Response

from .jobs import JobStore, QueueFull
from .pipeline import MAX_BYTES
from .schemas import JobStatus, RoomProposal


def create_app(root: Path | None = None, token: str | None = None) -> FastAPI:
    app = FastAPI(title="Room Reconstruction", version="1.0")
    app.state.store = JobStore(root or Path(__file__).resolve().parent.parent / "runtime")
    expected_token = token if token is not None else os.environ.get("ROOM_RECON_BEARER_TOKEN")

    def authorize(authorization: str | None = Header(default=None)):
        if expected_token and not secrets.compare_digest(authorization or "", f"Bearer {expected_token}"):
            raise HTTPException(status_code=401, detail="Unauthorized")

    @app.post("/v1/reconstructions", status_code=202, dependencies=[Depends(authorize)])
    async def submit(photos: list[UploadFile] = File(...), metadata: str = Form(...), idempotency_key: str = Header(..., alias="Idempotency-Key")):
        if not idempotency_key.strip() or not 2 <= len(photos) <= 5:
            raise HTTPException(status_code=422, detail="Provide a key and 2–5 photos")
        try:
            parsed = json.loads(metadata)
            if not isinstance(parsed, dict):
                raise ValueError("Metadata must be an object")
            images = [await photo.read(MAX_BYTES + 1) for photo in photos]
            job_id = app.state.store.create(idempotency_key, images, parsed)
        except QueueFull as error:
            raise HTTPException(status_code=429, detail="Queue full") from error
        except (ValueError, OSError) as error:
            raise HTTPException(status_code=422, detail="Invalid metadata or image") from error
        return {"job_id": job_id}

    @app.get("/v1/reconstructions/{job_id}", response_model=JobStatus, dependencies=[Depends(authorize)])
    def status(job_id: str):
        result = app.state.store.get(job_id)
        if result is None:
            raise HTTPException(status_code=404, detail="Job not found")
        return result

    @app.get("/v1/reconstructions/{job_id}/result", response_model=RoomProposal, dependencies=[Depends(authorize)])
    def result(job_id: str):
        job = app.state.store.get(job_id)
        if job is None:
            raise HTTPException(status_code=404, detail="Job not found")
        if job["status"] != "SUCCEEDED":
            raise HTTPException(status_code=409, detail="Result unavailable")
        return RoomProposal.model_validate_json((app.state.store.root / job_id / "result.json").read_text(encoding="utf-8"))

    @app.delete("/v1/reconstructions/{job_id}", status_code=204, dependencies=[Depends(authorize)])
    def delete(job_id: str):
        app.state.store.delete(job_id)
        return Response(status_code=204)

    return app


app = create_app()
