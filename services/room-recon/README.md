# Room reconstruction prototype

## Wi-Fi server

From the repository root in Windows PowerShell 5.1, run

```powershell
.\scripts\start_recon_server.ps1
```

Use the printed LAN URL and token on a phone on the same trusted private Wi-Fi.
HTTP sends photos and credentials unencrypted. Allow Python on Private networks
only if Windows prompts. The script leaves firewall settings alone. It runs one
worker on 0.0.0.0 port 8000 with the benchmark MapAnything environment by
default. Override these with -BindHost, -Port and -Python. The generated token
persists in the ignored services/room-recon/runtime/server-token.txt. Remove
that file while stopped to rotate it. Use -Token for a session override or
-NoToken to explicitly disable authentication.

Send `Authorization: Bearer <token>` on every API request, including GET /health.
GPU readings cover the first GPU and refresh every five seconds. Model readiness
checks only for the MapAnything package and the cached pinned model.safetensors
through huggingface_hub. It does not test inference or download weights.
The queue accepts one running job and one waiting job.

One worker process keeps the model on the GPU between scans. The server starts
it on startup when the model is ready, and loading takes about a minute. A scan
sent before that waits for the load. The model holds GPU memory while the server
runs. Cancelling a running scan, running out of GPU memory, or an internal error
replaces the worker, so the next scan waits for a new load.

POST /v1/reconstructions takes an Idempotency-Key header, a metadata JSON
object as a form field and 2–5 repeated photos fields. The limits are 15 MiB
per photo and 76 MiB for the entire multipart request. Poll GET
/v1/reconstructions/{job_id} and fetch /result after SUCCEEDED.

POST /v1/reconstructions/{job_id}/resolve-point takes
`{"photo_id":0,"u":0.25,"v":0.5}`. Use zero-based upload order and normalized
coordinates from the upright photo's top left, increasing right and down.
The expected geometry.resolve_point(job_dir, photo_id, u, v) return value
is a mapping with numeric x, y, z and an optional error_m in metres (defaults
to null). The route returns 501 until the helper exists. The worker removes
uploaded photos and metadata at completion, so the helper needs saved geometry.

## API-only environment

In a separate Python 3.12 virtual environment, from services/room-recon, run

```powershell
python -m pip install -r requirements-server.txt
python -m pytest tests --ignore=tests/test_milestone6.py --ignore=tests/test_proposed_walls.py
```

These two excluded modules import Torch. Actual inference also requires the
MapAnything environment and weights. For CLI benchmarking from the repo root
use

```powershell
$env:PYTHONPATH = "services/room-recon"
benchmark_out/mapanything/.venv/Scripts/python.exe -m recon.cli PHOTOS MEASUREMENTS OUTPUT --count 2 --warm-runs 3
```

Set `ROOM_RECON_BEARER_TOKEN` to require bearer authentication. Use one server
process. Job state and temporary photos are stored in `services/room-recon/runtime`.

This is an incomplete prototype. The model output is not validated for photo
registration, floor identification, wall extraction, visibility, or metric scale.
Proposals have no certified free floor or room shell. `preview.png` is an
unaligned point-cloud diagnostic. `floorplan.png` shows unknown space and camera
poses, using unverified model scale and a tentative frame. Tape values
alone do not identify corresponding reconstruction endpoints. Do not use this
prototype for fit decisions. The checkpoint revision is pinned; model code,
dependencies, and deployment image are not yet pinned. The weight file is hashed
when the worker starts, and again only if its size or modified time changes. The
recorded commit is the one the worker started with, so restart the server after
changing code. Dirty working-tree state appears in metrics because the Kotlin
`ReconstructionRef` contract has no dirty flag.
