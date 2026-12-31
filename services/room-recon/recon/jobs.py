"""Single-process SQLite queue with one cancellable inference subprocess."""

import json
import re
import shutil
import sqlite3
import subprocess
import sys
import threading
import time
import uuid
from pathlib import Path

from .pipeline import sanitize_image
from .schemas import QueueState


class QueueFull(Exception):
    pass


class JobStore:
    def __init__(self, root: Path):
        self.root = root
        root.mkdir(parents=True, exist_ok=True)
        self.db = sqlite3.connect(root / "jobs.sqlite3", check_same_thread=False)
        self.db.row_factory = sqlite3.Row
        self.lock = threading.RLock()
        self.submit_lock = threading.Lock()
        self.process = None
        self.active = None
        with self.db:
            self.db.execute("CREATE TABLE IF NOT EXISTS jobs (id TEXT PRIMARY KEY, idem TEXT UNIQUE, status TEXT, stage TEXT, error TEXT, created REAL)")
            interrupted = self.db.execute("SELECT id FROM jobs WHERE status IN ('QUEUED','RUNNING')").fetchall()
            self.db.execute("UPDATE jobs SET status='FAILED', stage='interrupted', error=? WHERE status IN ('QUEUED','RUNNING')", (json.dumps({"code": "INTERNAL", "message": "Worker interrupted"}),))
        for row in interrupted:
            shutil.rmtree(root / row["id"], ignore_errors=True)
        self.cleanup()

    def cleanup(self):
        with self.lock, self.db:
            rows = self.db.execute("SELECT id FROM jobs WHERE created < ? AND status NOT IN ('EXPIRED','CANCELLED')", (time.time() - 86400,)).fetchall()
            for row in rows:
                if row["id"] == self.active and self.process:
                    self.process.terminate()
                    self.process.wait()
                shutil.rmtree(self.root / row["id"], ignore_errors=True)
                self.db.execute("UPDATE jobs SET status='EXPIRED', stage='expired' WHERE id=?", (row["id"],))

    def get(self, job_id):
        if not re.fullmatch("[0-9a-f]{32}", job_id):
            return None
        self.cleanup()
        with self.lock:
            row = self.db.execute("SELECT id, status, stage, error FROM jobs WHERE id=?", (job_id,)).fetchone()
            if row is None:
                return None
            return {"job_id": row["id"], "status": row["status"], "stage": row["stage"], "error": json.loads(row["error"]) if row["error"] else None}

    def queue_state(self):
        with self.lock:
            counts = dict(self.db.execute("SELECT status, count(*) FROM jobs WHERE status IN ('RUNNING','QUEUED') GROUP BY status"))
            queued = counts.get("QUEUED", 0)
            return QueueState(running=counts.get("RUNNING", 0), queued=queued, accepting=queued == 0)

    def create(self, key, photos, metadata):
        # Serialize admissions without holding the database lock during image decoding.
        with self.submit_lock:
            with self.lock:
                existing = self.db.execute("SELECT id FROM jobs WHERE idem=?", (key,)).fetchone()
                if existing:
                    return existing["id"]
                if not self.queue_state().accepting:
                    raise QueueFull()
            job_id = uuid.uuid4().hex
            folder = self.root / job_id
            folder.mkdir()
            try:
                for index, data in enumerate(photos):
                    sanitize_image(data, folder / f"{index}.jpg")
                (folder / "metadata.json").write_text(json.dumps(metadata), encoding="utf-8", newline="\n")
                with self.lock, self.db:
                    self.db.execute("INSERT INTO jobs VALUES (?, ?, 'QUEUED', 'queued', NULL, ?)", (job_id, key, time.time()))
            except Exception:
                shutil.rmtree(folder, ignore_errors=True)
                raise
            with self.lock:
                self._start_next()
            return job_id

    def _start_next(self):
        if self.active:
            return
        row = self.db.execute("SELECT id FROM jobs WHERE status='QUEUED' ORDER BY created LIMIT 1").fetchone()
        if not row:
            return
        job_id = row["id"]
        folder = self.root / job_id
        with self.db:
            self.db.execute("UPDATE jobs SET status='RUNNING', stage='inference' WHERE id=?", (job_id,))
        self.active = job_id
        try:
            self.process = subprocess.Popen([sys.executable, "-m", "recon.worker", str(folder)], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        except OSError:
            self.active = None
            with self.db:
                self.db.execute("UPDATE jobs SET status='FAILED', stage='failed', error=? WHERE id=?", (json.dumps({"code": "INTERNAL", "message": "Could not start worker"}), job_id))
            shutil.rmtree(folder, ignore_errors=True)
            self._start_next()
            return
        threading.Thread(target=self._wait, args=(job_id, self.process), daemon=True).start()

    def _wait(self, job_id, process):
        process.wait()
        with self.lock:
            folder = self.root / job_id
            row = self.db.execute("SELECT status FROM jobs WHERE id=?", (job_id,)).fetchone()
            if row and row["status"] == "RUNNING":
                error_file = folder / "error.json"
                error = error_file.read_text(encoding="utf-8") if error_file.exists() else json.dumps({"code": "INTERNAL", "message": "Worker failed"})
                status = "SUCCEEDED" if process.returncode == 0 and (folder / "result.json").exists() else "FAILED"
                with self.db:
                    self.db.execute("UPDATE jobs SET status=?, stage=?, error=? WHERE id=?", (status, status.lower(), None if status == "SUCCEEDED" else error, job_id))
                for photo in folder.glob("*.jpg"):
                    photo.unlink(missing_ok=True)
                (folder / "metadata.json").unlink(missing_ok=True)
            self.active = None
            self.process = None
            self._start_next()

    def delete(self, job_id):
        if not re.fullmatch("[0-9a-f]{32}", job_id):
            return
        with self.lock:
            row = self.db.execute("SELECT status FROM jobs WHERE id=?", (job_id,)).fetchone()
            if row and self.active == job_id and self.process:
                self.process.terminate()
                self.process.wait()
            if row:
                with self.db:
                    self.db.execute("UPDATE jobs SET status='CANCELLED', stage='cancelled', error=NULL WHERE id=?", (job_id,))
                shutil.rmtree(self.root / job_id, ignore_errors=True)
