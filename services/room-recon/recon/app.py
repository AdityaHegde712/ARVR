"""FastAPI interface for the reconstruction queue."""

import json
import os
import secrets
import subprocess
import time
from contextlib import asynccontextmanager
from functools import lru_cache
from importlib.util import find_spec
from pathlib import Path

from fastapi import Depends, FastAPI, File, Form, Header, HTTPException, UploadFile
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse, Response
from PIL import Image
from starlette.datastructures import Headers

from .jobs import JobStore, QueueFull
from . import geometry
from .pipeline import MAX_BYTES, MODEL, REVISION
from .schemas import Detail, GPU, Health, JobStatus, PhotoPoint, ResolvedPoint, RoomProposal, Submitted

MAX_BODY = 5 * MAX_BYTES + 1024 * 1024
UPLOAD = "/v1/reconstructions"


class UploadLimit:
    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http" or scope["method"] != "POST" or scope["path"].rstrip("/") != UPLOAD:
            return await self.app(scope, receive, send)
        detail = "Upload too large. Choose smaller photos."
        length = Headers(scope=scope).get("content-length", "0")
        if not length.isdecimal() or len(length) > 20 or int(length) > MAX_BODY:
            return await JSONResponse({"detail": detail}, 413)(scope, receive, send)
        size = 0

        async def limited_receive():
            nonlocal size
            message = await receive()
            size += len(message.get("body", b""))
            if size > MAX_BODY:
                raise HTTPException(413, detail)
            return message

        await self.app(scope, limited_receive, send)


@lru_cache(maxsize=1)
def gpu_info(time_bucket: int) -> GPU:
    try:
        output = subprocess.check_output(
            ["nvidia-smi", "--query-gpu=name,memory.total,memory.used", "--format=csv,noheader,nounits"],
            text=True, stderr=subprocess.DEVNULL, timeout=1,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        name, total, used = output.splitlines()[0].rsplit(",", 2)
        return GPU(available=True, name=name.strip(), memory_total_mib=int(total), memory_used_mib=int(used))
    except (OSError, subprocess.SubprocessError, ValueError, IndexError):
        return GPU()


def model_ready() -> bool:
    if find_spec("mapanything") is None:
        return False
    try:
        from huggingface_hub import try_to_load_from_cache

        path = try_to_load_from_cache(MODEL, "model.safetensors", revision=REVISION)
        return isinstance(path, str) and Path(path).is_file()
    except (ImportError, OSError, ValueError):
        return False


def create_app(root: Path | None = None, token: str | None = None) -> FastAPI:
    @asynccontextmanager
    async def lifespan(app):
        if model_ready():
            app.state.store.warm()
        try:
            yield
        finally:
            app.state.store.close()

    app = FastAPI(title="Room Reconstruction", version="1.0", lifespan=lifespan,
                  responses={401: {"model": Detail}, 422: {"model": Detail}})
    app.add_middleware(UploadLimit)
    app.state.store = JobStore(root or Path(__file__).resolve().parent.parent / "runtime")
    expected_token = token if token is not None else os.environ.get("ROOM_RECON_BEARER_TOKEN")

    def authorize(authorization: str | None = Header(default=None)):
        if expected_token and not secrets.compare_digest((authorization or "").encode(), f"Bearer {expected_token}".encode()):
            raise HTTPException(status_code=401, detail="Unauthorized")

    @app.exception_handler(RequestValidationError)
    async def invalid_request(request, error):
        detail = "Check the photo number and coordinates." if request.url.path.endswith("/resolve-point") else "Provide photos, metadata and an idempotency key."
        return JSONResponse({"detail": detail}, 422)

    @app.get("/health", response_model=Health, dependencies=[Depends(authorize)])
    def health():
        return Health(status="ok", service="room-recon", api_version=app.version,
                      auth_required=bool(expected_token), gpu=gpu_info(int(time.monotonic() // 5)),
                      model_ready=model_ready(), queue=app.state.store.queue_state())

    @app.post(UPLOAD, status_code=202, response_model=Submitted, dependencies=[Depends(authorize)],
              responses={413: {"model": Detail}, 429: {"model": Detail}})
    def submit(photos: list[UploadFile] = File(...), metadata: str = Form(...), idempotency_key: str = Header(..., alias="Idempotency-Key")):
        if any(photo.size is not None and photo.size > MAX_BYTES for photo in photos):
            raise HTTPException(413, "Each photo must be 15 MiB or smaller.")
        if not idempotency_key.strip() or not 2 <= len(photos) <= 5:
            raise HTTPException(status_code=422, detail="Provide a key and 2–5 photos")
        try:
            parsed = json.loads(metadata)
            if not isinstance(parsed, dict):
                raise ValueError("Metadata must be an object")
            images = [photo.file.read(MAX_BYTES + 1) for photo in photos]
            job_id = app.state.store.create(idempotency_key, images, parsed)
        except QueueFull as error:
            raise HTTPException(status_code=429, detail="Queue full") from error
        except (ValueError, OSError, Image.DecompressionBombError, RecursionError) as error:
            raise HTTPException(status_code=422, detail="Invalid metadata or image") from error
        return {"job_id": job_id}

    @app.get("/v1/reconstructions/{job_id}", response_model=JobStatus, dependencies=[Depends(authorize)])
    def status(job_id: str):
        result = app.state.store.get(job_id)
        if result is None:
            raise HTTPException(status_code=404, detail="Job not found")
        return result

    def completed_folder(job_id: str):
        if status(job_id)["status"] != "SUCCEEDED":
            raise HTTPException(status_code=409, detail="Result unavailable")
        return app.state.store.root / job_id

    @app.get("/v1/reconstructions/{job_id}/result", response_model=RoomProposal, dependencies=[Depends(authorize)])
    def result(job_id: str):
        return RoomProposal.model_validate_json((completed_folder(job_id) / "result.json").read_text(encoding="utf-8"))

    @app.post("/v1/reconstructions/{job_id}/resolve-point", response_model=ResolvedPoint,
              dependencies=[Depends(authorize)], responses={code: {"model": Detail} for code in (404, 409, 501)})
    def resolve_point(job_id: str, point: PhotoPoint):
        folder = completed_folder(job_id)
        resolve = getattr(geometry, "resolve_point", None)
        if resolve is None:
            raise HTTPException(501, "Point lookup is unavailable on this server.")
        try:
            resolved = resolve(folder, f"{point.photo_id}.jpg", point.u, point.v)
            if isinstance(resolved, dict):
                # Older resolver adapters use numeric IDs and return wire dictionaries.
                return resolve(folder, point.photo_id, point.u, point.v)
        except (ValueError, LookupError) as error:
            raise HTTPException(422, "Cannot locate that point. Try another spot.") from error
        if resolved.status == "OK":
            return ResolvedPoint(x=resolved.x, y=resolved.y, z=resolved.z, error_m=resolved.error_bound_m)
        if resolved.status == "OUT_OF_BOUNDS":
            raise HTTPException(422, resolved.reason or "Point out of bounds")
        if resolved.status == "INVALID_DEPTH":
            raise HTTPException(422, resolved.reason or "Invalid depth at point")
        raise HTTPException(404, resolved.reason or "Point cache unavailable")

    @app.delete("/v1/reconstructions/{job_id}", status_code=204, dependencies=[Depends(authorize)])
    def delete(job_id: str):
        app.state.store.delete(job_id)
        return Response(status_code=204)

    return app


app = create_app()
