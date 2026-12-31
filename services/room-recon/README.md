# Room reconstruction prototype

Run from the repository root with the MapAnything environment:

```powershell
$env:PYTHONPATH = "services/room-recon"
benchmark_out/mapanything/.venv/Scripts/python.exe -m uvicorn recon.app:app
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
for each run. Dirty working-tree state appears in metrics because the Kotlin
`ReconstructionRef` contract has no dirty flag.
