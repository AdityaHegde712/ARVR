"""Single-process SQLite queue feeding one persistent, replaceable inference subprocess."""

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

WORKER_COMMAND = [sys.executable, "-m", "recon.worker"]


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
        self.keep_warm = False
        self.closed = False
        with self.db:
            self.db.execute("CREATE TABLE IF NOT EXISTS jobs (id TEXT PRIMARY KEY, idem TEXT UNIQUE, status TEXT, stage TEXT, error TEXT, created REAL)")
            interrupted = self.db.execute("SELECT id FROM jobs WHERE status IN ('QUEUED','RUNNING')").fetchall()
            self.db.execute("UPDATE jobs SET status='FAILED', stage='interrupted', error=? WHERE status IN ('QUEUED','RUNNING')", (json.dumps({"code": "INTERNAL", "message": "Worker interrupted"}),))
        for row in interrupted:
            shutil.rmtree(root / row["id"], ignore_errors=True)
        self.cleanup()

    def warm(self):
        """Start the worker now, and restart it after a crash or cancel, so scans find the model loaded."""
        with self.lock:
            self.keep_warm = True
            try:
                self._ensure_worker()
            except OSError:
                pass  # The next job retries and reports the failure.

    def close(self):
        with self.lock:
            self.closed = True
            self._stop_worker()

    def _ensure_worker(self):
        if self.process and self.process.poll() is None:
            return
        self.process = subprocess.Popen(WORKER_COMMAND, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                        stderr=subprocess.DEVNULL, text=True, encoding="utf-8",
                                        creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))

    def _stop_worker(self):
        if self.process:
            self.process.terminate()
            self.process.wait()

    def cleanup(self):
        with self.lock, self.db:
            rows = self.db.execute("SELECT id FROM jobs WHERE created < ? AND status NOT IN ('EXPIRED','CANCELLED')", (time.time() - 86400,)).fetchall()
            for row in rows:
                if row["id"] == self.active:
                    self._stop_worker()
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
        if self.active or self.closed:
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
            self._ensure_worker()
            self.process.stdin.write(json.dumps(str(folder)) + "\n")
            self.process.stdin.flush()
        except OSError:
            self.active = None
            with self.db:
                self.db.execute("UPDATE jobs SET status='FAILED', stage='failed', error=? WHERE id=?", (json.dumps({"code": "INTERNAL", "message": "Could not start worker"}), job_id))
            shutil.rmtree(folder, ignore_errors=True)
            self._start_next()
            return
        threading.Thread(target=self._wait, args=(job_id, self.process), daemon=True).start()

    def _wait(self, job_id, process):
        reply = process.stdout.readline().strip()
        if not reply:
            process.wait()
        with self.lock:
            try:
                self._finish(job_id, reply)
            finally:
                self.active = None
                self._start_next()
                if self.keep_warm and not self.closed:
                    self.warm()

    def _finish(self, job_id, reply):
        folder = self.root / job_id
        row = self.db.execute("SELECT status FROM jobs WHERE id=?", (job_id,)).fetchone()
        if row and row["status"] == "RUNNING":
            try:
                error = json.dumps(json.loads((folder / "error.json").read_text(encoding="utf-8")))
            except (OSError, ValueError):
                error = json.dumps({"code": "INTERNAL", "message": "Worker failed"})
            status = "SUCCEEDED" if reply == "ok" and (folder / "result.json").exists() else "FAILED"
            with self.db:
                self.db.execute("UPDATE jobs SET status=?, stage=?, error=? WHERE id=?", (status, status.lower(), None if status == "SUCCEEDED" else error, job_id))
            for path in (*folder.glob("*.jpg"), folder / "metadata.json"):
                try:
                    path.unlink(missing_ok=True)
                except OSError:
                    pass  # Another program has it open; expiry removes the folder.

    def delete(self, job_id):
        if not re.fullmatch("[0-9a-f]{32}", job_id):
            return
        with self.lock:
            row = self.db.execute("SELECT status FROM jobs WHERE id=?", (job_id,)).fetchone()
            if row and self.active == job_id:
                self._stop_worker()
            if row:
                with self.db:
                    self.db.execute("UPDATE jobs SET status='CANCELLED', stage='cancelled', error=NULL WHERE id=?", (job_id,))
                shutil.rmtree(self.root / job_id, ignore_errors=True)
