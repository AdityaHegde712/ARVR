import asyncio
import io
import json
import subprocess
import sys
from pathlib import Path
from types import SimpleNamespace

import httpx
import pytest
from fastapi.testclient import TestClient
from PIL import Image

from recon import app, geometry
from recon.pipeline import sanitize_image


def test_openapi():
    path = Path(__file__).parents[3] / "shared" / "openapi.json"
    assert json.loads(path.read_text(encoding="utf-8")) == app.app.openapi()


def test_exif_rotation(tmp_path):
    source = Image.new("RGB", (40, 20), "blue")
    source.paste("red", (0, 0, 20, 20))
    exif = source.getexif()
    exif[274] = 6  # 90 degrees clockwise
    data = io.BytesIO()
    source.save(data, format="JPEG", exif=exif)
    sanitize_image(data.getvalue(), tmp_path / "upright.jpg")
    with Image.open(tmp_path / "upright.jpg") as stored:
        assert stored.size == (20, 40)
        assert stored.getpixel((10, 5))[0] > 240
        assert stored.getpixel((10, 35))[2] > 240
        assert not stored.getexif()


@pytest.mark.parametrize("error", [FileNotFoundError(), subprocess.CalledProcessError(1, "smi"),
                                   subprocess.TimeoutExpired("smi", 1)])
def test_health(tmp_path, monkeypatch, error):
    calls = []

    def fail(*args, **kwargs):
        calls.append(kwargs["timeout"])
        raise error

    app.gpu_info.cache_clear()
    monkeypatch.setattr(subprocess, "check_output", fail)
    monkeypatch.setattr(app, "find_spec", lambda name: None)
    client = TestClient(app.create_app(tmp_path, token="test"))
    assert client.get("/health").status_code == 401
    assert client.get("/health", headers={"Authorization": "Bearer wrong"}).status_code == 401
    assert not calls
    response = client.get("/health", headers={"Authorization": "Bearer test"})
    assert response.status_code == 200
    assert response.json() == {
        "status": "ok", "service": "room-recon", "api_version": "1.0",
        "auth_required": True, "model_ready": False,
        "gpu": {"available": False, "name": None, "memory_total_mib": None, "memory_used_mib": None},
        "queue": {"running": 0, "queued": 0, "accepting": True},
    }
    assert calls == [1]
    app.gpu_info.cache_clear()


def test_model_ready_checks_pinned_cache(tmp_path, monkeypatch):
    weight = tmp_path / "model.safetensors"

    def lookup(model, filename, revision):
        assert (model, filename, revision) == (app.MODEL, weight.name, app.REVISION)
        return str(weight)

    monkeypatch.setattr(app, "find_spec", lambda name: name == "mapanything" or None)
    monkeypatch.setitem(sys.modules, "huggingface_hub", SimpleNamespace(try_to_load_from_cache=lookup))
    assert not app.model_ready()
    weight.touch()
    assert app.model_ready()


@pytest.mark.parametrize("length", [None, "1", "500"])
def test_upload_limit(tmp_path, monkeypatch, length):
    monkeypatch.setattr(app, "MAX_BODY", 100)
    transport = httpx.ASGITransport(app=app.create_app(tmp_path, token=""))
    headers = {"Content-Type": "multipart/form-data; boundary=abc"}
    if length:
        headers["Content-Length"] = length

    async def body():
        assert length != "500"
        yield b'--abc\r\nContent-Disposition: form-data; name="photos"; filename="a.jpg"\r\n\r\n'
        yield b"x" * 50
        pytest.fail("Read past the upload limit")

    async def send():
        async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
            return await client.post(app.UPLOAD, content=body(), headers=headers)

    response = asyncio.run(send())
    assert response.status_code == 413
    assert isinstance(response.json()["detail"], str)


def test_bad_photo(tmp_path, monkeypatch):
    monkeypatch.setattr(app, "MAX_BYTES", 10)
    client = TestClient(app.create_app(tmp_path, token=""))
    for size, expected in [(11, 413), (10, 422)]:
        response = client.post(app.UPLOAD, files=[("photos", ("a.jpg", b"x" * size))] * 2,
                               data={"metadata": "{}"}, headers={"Idempotency-Key": "test"})
        assert response.status_code == expected
        assert isinstance(response.json()["detail"], str)


def test_resolve_point(tmp_path, monkeypatch):
    server = app.create_app(tmp_path, token="")
    client = TestClient(server)
    job_id = "a" * 32
    url = f"{app.UPLOAD}/{job_id}/resolve-point"
    point = {"photo_id": 0, "u": 0.25, "v": 1}
    assert client.post(url, json=point).status_code == 404
    assert server.state.store.get("..\\outside") is None
    db = server.state.store.db
    with db:
        db.execute("INSERT INTO jobs VALUES (?, 'key', 'RUNNING', 'inference', NULL, ?)", (job_id, 1e11))
    assert client.post(url, json=point).status_code == 409
    with db:
        db.execute("UPDATE jobs SET status='SUCCEEDED'")
    monkeypatch.delattr(geometry, "resolve_point", raising=False)
    assert client.post(url, json=point).status_code == 501
    for bad in ({"photo_id": -1}, {"u": -0.1}, {"v": 1.1}, {"extra": 1}):
        response = client.post(url, json=point | bad)
        assert response.status_code == 422
        assert isinstance(response.json()["detail"], str)

    def resolve(folder, photo_id, u, v):
        assert (folder, u, v) == (tmp_path / job_id, 0.25, 1)
        if photo_id == 1:
            raise LookupError()
        if photo_id == 2:
            raise ValueError()
        return {"x": 1, "y": 2, "z": 3}

    monkeypatch.setattr(geometry, "resolve_point", resolve, raising=False)
    assert client.post(url, json=point).json() == {"x": 1, "y": 2, "z": 3, "error_m": None}
    for index in (1, 2):
        assert client.post(url, json=point | {"photo_id": index}).status_code == 422
