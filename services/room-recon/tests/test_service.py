import io
import json
import threading
import time

from fastapi.testclient import TestClient
from PIL import Image

from recon.app import create_app
from recon.pipeline import sanitize_image
from recon.schemas import ErrorCode, ReconstructionRef, RoomProposal
from recon.worker import run_job


def image_bytes():
    output = io.BytesIO()
    image = Image.new("RGB", (20, 20), "red")
    exif = image.getexif()
    exif[270] = "private information"
    image.save(output, format="JPEG", exif=exif)
    return output.getvalue()


def example_proposal():
    ref = ReconstructionRef(jobId="job", codeCommit="commit", modelId="model", weightRevision="revision", weightSha256="hash")
    return RoomProposal(baseRevision=0, reconstruction=ref)


class FakeProcess:
    def __init__(self, *args, **kwargs):
        self.event = threading.Event()
        self.returncode = None
        self.reply = ""
        self.stdin = io.StringIO()
        self.stdout = self

    def readline(self):
        self.event.wait(5)
        return self.reply

    def poll(self):
        return self.returncode

    def wait(self):
        return self.returncode

    def terminate(self):
        self.returncode = 1
        self.event.set()


def test_image_reencoding_removes_exif(tmp_path):
    destination = tmp_path / "clean.jpg"
    sanitize_image(image_bytes(), destination)
    with Image.open(destination) as image:
        assert not image.getexif()


def test_auth_idempotency_and_cancellation(tmp_path, monkeypatch):
    monkeypatch.setattr("recon.jobs.subprocess.Popen", FakeProcess)
    client = TestClient(create_app(tmp_path, token="test-token"))
    files = [("photos", (f"{i}.jpg", image_bytes(), "image/jpeg")) for i in range(2)]
    assert client.post("/v1/reconstructions", files=files, data={"metadata": "{}"}, headers={"Idempotency-Key": "one"}).status_code == 401
    headers = {"Authorization": "Bearer test-token", "Idempotency-Key": "one"}
    first = client.post("/v1/reconstructions", files=files, data={"metadata": "{}"}, headers=headers)
    assert first.status_code == 202
    job_id = first.json()["job_id"]
    second = client.post("/v1/reconstructions", files=files, data={"metadata": "{}"}, headers=headers)
    assert second.json()["job_id"] == job_id
    assert client.get(f"/v1/reconstructions/{job_id}", headers=headers).json()["status"] == "RUNNING"
    assert client.get(f"/v1/reconstructions/{job_id}/result", headers=headers).status_code == 409
    assert client.delete(f"/v1/reconstructions/{job_id}", headers=headers).status_code == 204
    assert client.delete(f"/v1/reconstructions/{job_id}", headers=headers).status_code == 204
    assert client.get(f"/v1/reconstructions/{job_id}", headers=headers).json()["status"] == "CANCELLED"
    assert not (tmp_path / job_id).exists()


def test_queue_capacity(tmp_path, monkeypatch):
    monkeypatch.setattr("recon.jobs.subprocess.Popen", FakeProcess)
    monkeypatch.setattr("recon.app.gpu_info", lambda _: {"available": False})
    client = TestClient(create_app(tmp_path))
    files = [("photos", (f"{i}.jpg", image_bytes(), "image/jpeg")) for i in range(2)]
    for index, expected in enumerate((202, 202, 429)):
        response = client.post("/v1/reconstructions", files=files, data={"metadata": "{}"}, headers={"Idempotency-Key": str(index)})
        assert response.status_code == expected
        assert client.get("/health").json()["queue"] == {"running": 1, "queued": int(index > 0), "accepting": index == 0}
    client.delete("/v1/reconstructions/" + client.post("/v1/reconstructions", files=files, data={"metadata": "{}"}, headers={"Idempotency-Key": "0"}).json()["job_id"])


def test_default_proposal_is_conservative():
    proposal = example_proposal()
    assert proposal.proposedObservedFloor == []
    assert len(ErrorCode) == 5


def test_worker_writes_typed_failure(tmp_path, monkeypatch):
    (tmp_path / "metadata.json").write_text("{}", encoding="utf-8")
    def fail(*args):
        raise ValueError("NO_FLOOR_FOUND")
    monkeypatch.setattr("recon.worker.reconstruct", fail)
    assert run_job(tmp_path, None) == "NO_FLOOR_FOUND"
    assert json.loads((tmp_path / "error.json").read_text(encoding="utf-8"))["code"] == "NO_FLOOR_FOUND"


def test_successful_job_removes_photos_and_serves_result(tmp_path, monkeypatch):
    processes = []
    def start(*args, **kwargs):
        process = FakeProcess(*args, **kwargs)
        processes.append(process)
        return process
    monkeypatch.setattr("recon.jobs.subprocess.Popen", start)
    client = TestClient(create_app(tmp_path))
    files = [("photos", (f"{i}.jpg", image_bytes(), "image/jpeg")) for i in range(2)]
    job_id = client.post("/v1/reconstructions", files=files, data={"metadata": "{}"}, headers={"Idempotency-Key": "success"}).json()["job_id"]
    folder = tmp_path / job_id
    (folder / "result.json").write_text(example_proposal().model_dump_json(), encoding="utf-8")
    processes[0].reply = "ok\n"
    processes[0].event.set()
    for _ in range(100):
        status = client.get(f"/v1/reconstructions/{job_id}").json()["status"]
        if status == "SUCCEEDED":
            break
        time.sleep(.01)
    assert status == "SUCCEEDED"
    assert client.get(f"/v1/reconstructions/{job_id}/result").json()["proposedObservedFloor"] == []
    assert not list(folder.glob("*.jpg"))
    assert not (folder / "metadata.json").exists()
