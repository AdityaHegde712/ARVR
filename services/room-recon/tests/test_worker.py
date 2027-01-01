"""Worker lifecycle, using real subprocesses with a stub in place of the model."""

import io
import json
import os
import subprocess
import sys
import time
from types import SimpleNamespace

import pytest
from fastapi.testclient import TestClient
from PIL import Image

from recon import app, jobs, pipeline, worker

STUB = """
import json, os, sys, time
from pathlib import Path
for line in sys.stdin:
    folder = Path(json.loads(line))
    mode = json.loads((folder / "metadata.json").read_text())["mode"]
    (folder / "pid").write_text(str(os.getpid()))
    if mode == "hang":
        time.sleep(60)
    if mode == "crash":
        (folder / "error.json").write_text(json.dumps({"code": "GPU_OUT_OF_MEMORY", "message": "x"}))
        sys.exit(1)
    if mode == "bad":
        (folder / "error.json").write_text(json.dumps({"code": "NO_FLOOR_FOUND", "message": "x"}))
        print("failed", flush=True)
        continue
    (folder / "result.json").write_text("{}")
    print("ok", flush=True)
"""


def photo():
    output = io.BytesIO()
    Image.new("RGB", (8, 8)).save(output, format="JPEG")
    return output.getvalue()


@pytest.fixture
def store(tmp_path, monkeypatch):
    monkeypatch.setattr(jobs, "WORKER_COMMAND", [sys.executable, "-c", STUB])
    store = jobs.JobStore(tmp_path)
    yield store
    store.close()


def submit(store, key, mode):
    return store.create(key, [photo(), photo()], {"mode": mode})


def until(condition):
    deadline = time.monotonic() + 10
    while time.monotonic() < deadline:
        if condition():
            return
        time.sleep(.01)
    raise AssertionError("Timed out")


def finish(store, job_id):
    until(lambda: store.get(job_id)["status"] not in ("QUEUED", "RUNNING"))
    return store.get(job_id)


def pid(store, job_id):
    path = store.root / job_id / "pid"
    until(lambda: path.exists() and path.read_text())
    return path.read_text()


def test_worker_is_reused_across_scans_and_photo_errors(store):
    pids = set()
    for key, mode, status in (("1", "ok", "SUCCEEDED"), ("2", "bad", "FAILED"), ("3", "ok", "SUCCEEDED")):
        job_id = submit(store, key, mode)
        assert finish(store, job_id)["status"] == status
        pids.add(pid(store, job_id))
    assert len(pids) == 1


def test_crash_reports_its_error_and_queued_scan_gets_a_new_worker(store):
    crashed, queued = submit(store, "1", "crash"), submit(store, "2", "ok")
    assert finish(store, crashed)["error"]["code"] == "GPU_OUT_OF_MEMORY"
    assert finish(store, queued)["status"] == "SUCCEEDED"
    assert pid(store, crashed) != pid(store, queued)


def test_cancel_stops_the_worker_and_queued_scan_gets_a_new_one(store):
    hung = submit(store, "1", "hang")
    old = pid(store, hung)
    queued = submit(store, "2", "ok")
    store.delete(hung)
    assert finish(store, queued)["status"] == "SUCCEEDED"
    assert store.get(hung)["status"] == "CANCELLED"
    assert pid(store, queued) != old


def test_warm_store_replaces_a_cancelled_worker_before_the_next_scan(store):
    store.warm()
    first = store.process
    hung = submit(store, "1", "hang")
    assert store.process is first
    pid(store, hung)
    store.delete(hung)
    until(lambda: store.process is not first)
    assert store.process.poll() is None


def test_worker_that_died_while_idle_is_replaced(store):
    store.warm()
    store.process.kill()
    store.process.wait()
    assert finish(store, submit(store, "1", "ok"))["status"] == "SUCCEEDED"


def test_server_starts_and_stops_the_worker(tmp_path, monkeypatch):
    monkeypatch.setattr(jobs, "WORKER_COMMAND", [sys.executable, "-c", STUB])
    monkeypatch.setattr(app, "model_ready", lambda: True)
    api = app.create_app(tmp_path)
    assert api.state.store.process is None
    with TestClient(api):
        process = api.state.store.process
        assert process.poll() is None
    assert process.poll() is not None


def test_locked_photo_does_not_stall_the_queue(store, monkeypatch):
    unlink = jobs.Path.unlink

    def locked(path, missing_ok=False):
        if path.suffix == ".jpg":
            raise PermissionError("in use")
        unlink(path, missing_ok=missing_ok)

    monkeypatch.setattr(jobs.Path, "unlink", locked)
    first, queued = submit(store, "1", "ok"), submit(store, "2", "ok")
    assert finish(store, first)["status"] == "SUCCEEDED"
    assert finish(store, queued)["status"] == "SUCCEEDED"


def test_worker_exits_mid_scan_when_the_server_goes_away():
    code = "import sys, time; from recon.worker import read_requests; next(read_requests(sys.stdin)); print('busy', flush=True); time.sleep(60)"
    process = subprocess.Popen([sys.executable, "-c", code], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
    try:
        process.stdin.write("job\n")
        process.stdin.flush()
        assert process.stdout.readline() == "busy\n"
        process.stdin.close()
        assert process.wait(10) == 0
    finally:
        process.kill()


def test_model_reloads_only_when_the_weights_change(monkeypatch):
    loaded = []

    class Module:
        encoder = info_sharing = property(lambda self: self)

        def __getattr__(self, name):
            return lambda *args, **kwargs: self

    def from_pretrained(*args, **kwargs):
        loaded.append(1)
        return Module()

    torch = SimpleNamespace(bfloat16=None, cuda=SimpleNamespace(synchronize=lambda: None))
    models = SimpleNamespace(MapAnything=SimpleNamespace(from_pretrained=from_pretrained))
    monkeypatch.setitem(sys.modules, "torch", torch)
    monkeypatch.setitem(sys.modules, "mapanything", SimpleNamespace(models=models))
    monkeypatch.setitem(sys.modules, "mapanything.models", models)
    digest = ["a"]
    monkeypatch.setattr(pipeline, "weight_sha256", lambda: digest[0])
    runner = pipeline.MapAnythingRunner()
    runner.load()
    runner.load()
    assert len(loaded) == 1
    digest[0] = "b"
    runner.load()
    assert len(loaded) == 2


class Runner:
    def __init__(self):
        self.loads = 0

    def load(self):
        self.loads += 1

    def release_cache(self):
        pass


@pytest.mark.parametrize("message, survives", [("NO_FLOOR_FOUND", True), ("unexpected", False)])
def test_worker_only_survives_photo_errors(tmp_path, monkeypatch, message, survives):
    def fail(*args):
        raise ValueError(message)

    monkeypatch.setattr(worker, "reconstruct", fail)
    monkeypatch.setattr(worker, "code_state", lambda: None)
    (tmp_path / "metadata.json").write_text("{}", encoding="utf-8")
    requests, replies, runner = [json.dumps(str(tmp_path))] * 2, io.StringIO(), Runner()
    if survives:
        worker.serve(requests, replies, runner)
        assert replies.getvalue() == "failed\nfailed\n"
    else:
        with pytest.raises(SystemExit):
            worker.serve(requests, replies, runner)
        assert replies.getvalue() == ""
        assert json.loads((tmp_path / "error.json").read_text(encoding="utf-8"))["code"] == "INTERNAL"
    assert runner.loads == 1


def test_weights_are_hashed_again_only_when_the_file_changes(tmp_path, monkeypatch):
    hub = pytest.importorskip("huggingface_hub")
    weights = tmp_path / "model.safetensors"
    weights.write_bytes(b"one")
    os.utime(weights, ns=(1, 1))
    monkeypatch.setattr(hub, "hf_hub_download", lambda *args, **kwargs: str(weights))
    pipeline._file_sha256.cache_clear()
    first = pipeline.weight_sha256()
    assert pipeline.weight_sha256() == first
    assert pipeline._file_sha256.cache_info().misses == 1
    weights.write_bytes(b"two")
    os.utime(weights, ns=(2_000_000_000, 2_000_000_000))
    assert pipeline.weight_sha256() != first
    pipeline._file_sha256.cache_clear()
