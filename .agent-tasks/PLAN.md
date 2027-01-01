# Central Implementation Plan: ARVR *Sims* Virtual Room

> **Updated:** `2026-12-30` · **Status:** Renewed balanced 2-track split (both teammates own backend + Android end-to-end) for post-merge parallel work off `main`.
> **Supersedes:** Earlier Track A (`ar/`) vs. Track B (`model/`/`ui/`) Live AR split (history preserved at the bottom).
> **Deep architecture reference:** [VIRTUAL_ROOM_PLAN.md](VIRTUAL_ROOM_PLAN.md) · [DECISIONS.md](DECISIONS.md) (#7).

---

## North Star & Locked Product Decisions

Build a smooth, toned-down ***Sims*-style 3D room dollhouse** on Android (lighter than a full Airbnb/Matterport scan) from **2–5 normal phone photos**, running locally against either teammate's RTX GPU over Wi-Fi.

1. **Smooth 3D editor first.** Users furnish immediately; unverified spaces show clear `CAUTION` warnings instead of blocking play.
2. **Shape & geometry first.** Neutral matte walls/floor and symmetric furniture silhouettes (`Bed`, `Desk`, `Shelf`, `Seat`) with labels and **median** sampled colours (+ 1-tap swatch tweak). Save photo-colour projection for after geometry stabilizes.
3. **`Plan to remove` for replacing furniture.** `Hide` = visual-only; `Replace or remove` → **`Plan to remove`** (ghost silhouette + yellow *"Requires removing X"* warning) or **`Already gone`** (marks spot `UNKNOWN`, never fake empty floor).
4. **Phone AR ruler + editable popup.** Tap 2 points in the live camera; tweak the number in a simple confirmation box before saving (stays approximate until tape-checked).
5. **Explicit Non-Goals:** No IKEA Kreativ AI background painting, no `SPVLoc` (academic-only license), no `Hunyuan3D-2` (EU/UK/KR territorial restriction), no screenshot-to-LLM geometry, no stretched catalogue GLBs.

### Completed Milestone (`feat/sims-vision-dollhouse` @ `9efe1e9`, PR #10 Merged on `main` @ `e9bbe9a`)
- **PR #10 (Track 2A + 2B, merged on `main`):** `GET /health`, streaming upload limit, `scripts/start_recon_server.ps1`, Android Wi-Fi scan dialog/runner/settings, `Test Connection`, EXIF rotation, debug-only cleartext HTTP, `createPlaceholderRoom()`.
- **PR #11 (Track 2 perf, open & reviewed — zero conflicts with Track 1):** Persistent warm `MapAnything` subprocess (`74–91 s` → `1.4–2.3 s`), cached `weightSha256`, `0.02 s` cancel/respawn.
- **Track 1 (`feat/sims-vision-dollhouse` @ `9efe1e9`, ready for PR after #11):**
  - 4 false-`CLEAR` bugs fixed + shipped app locked to `clearEnabled = false` (`30d06e6`).
  - Additive `Obstacle` schema (`category?`, `colorHex?`, `disposition`), `RoomLayout.unknownPatches`, `RoomProposal.shellBounds`.
  - Default detector upgraded to **`RF-DETR Seg Small` (`Apache-2.0`, `201/220 MiB` peak VRAM — 4.6× less than `Mask R-CNN v2`)** with `--detector maskrcnn` fallback.
  - Pure `resolve_point()` + `fit_cuboid_shell()` (90° CCW rectangle, unseen sides honestly flagged `MODEL_INFERRED / PROPOSED`) + regenerated `openapi.json` & `/resolve-point` adapter.
  - *Sims* dollhouse Android UX: opaque matte back walls + `35%` translucent front walls (centroid-oriented outward normal), **`Walls`** toggle, rotated flush floor slab, symmetric `BED`/`DESK`/`STORAGE`/`SEAT`/`OTHER` silhouettes + 6-swatch colour override, **`Hide` / `Plan to remove` / `Already gone`**, **`Items`** highlight menu, **`Orbit / Pan`** toggle + decoupled pinch zoom + inverted vertical tilt, 2-row top & bottom HUDs (`209/209` JVM tests, `52/52` Python tests).
  - Verified 4-zone floorplan proof (`benchmark_out/room_eval/report2_zones/floorplan_zones.png`: `0.00%` unfilled dark gray, `67.8%` photo-supported, `32.2%` hatched `Assumed interior · CAUTION`).

### Next Up (New Branch Off `main` After #11 + Track 1 Merge)
1. **Track 1 follow-ups:** Triage upcoming visualization bug report; bring 4-zone display colours (`bright green` 2-view / `pale green` 1-view / `muted hatch` assumed) onto the Android minimap (display-only, never `observedFloor`); collect retaken `data/room2/bridge_2_3.jpg` + fresh `data/room1/` photos.
2. **Track 2 remaining:** **2C** Phone AR ruler + editable length popup (`ScaleEvidence`), **2D** end-to-end phone ↔ warm Wi-Fi GPU server QA + fresh captures.

---

## Renewed 2-Track Parallel Split (Vertical End-to-End Ownership)

Both Aditya and Mir own **one full slice across Python backend + Android**, eliminating UI-only imbalance. After `feat/virtual-room-mvp` merges into `main`, branch off `main` as `feat/...` PRs. **Do not merge your own PRs.**

### Track 1 — Smart Vision & *Sims* Dollhouse Experience (`Aditya`)
*Owns turning raw room geometry into an interactive, labelled *Sims* dollhouse end-to-end.*
- **Primary files:**
  - Python: `services/room-recon/recon/{pipeline,geometry,detector}.py`, `services/room-recon/tests/`, `scripts/render_side_by_side_floorplan.py`.
  - Android: `app/src/main/java/com/arvr/app/roomui/{RoomViewportScreen,RoomEditorState}.kt`, `app/src/main/java/com/arvr/app/room/`, `app/src/test/java/com/arvr/app/room/`.

| Module | Tasks | Done When |
| --- | --- | --- |
| **1A. Auto-Label + Median Colour Extractor** | Run one lightweight open-source 2D object detector sequentially after `MapAnything` (`Bed`, `Desk`, `Chair`, `Shelf`, `Cabinet`). Sample **median matte colour** per box (skip extreme shadows/highlights). Emit optional `category?` and `colorHex?` on `RoomProposal` + update golden parity tests. | `room_1` / `room_2` emit named items + plausible hex colours in `<1 s` extra VRAM-safe pass. |
| **1B. *Sims* Shell & Hide / Plan / Gone** | Style neutral matte walls & floor. Render existing furniture as **symmetric parametric silhouettes** (mattress block, desk slab + legs, shelf block; plain box fallback) tinted by `colorHex` when present + label + **1-tap colour swatch override**. Add **`Hide`** (local view state, ghost on approach, hidden count chip) and **`Replace or remove`** → **`Plan to remove`** (ghost + yellow *"Requires removing X"* warning) or **`Already gone`** (undoable removal showing hatched `UNKNOWN` floor). | User replaces a bed with the `2.19 m` sofa smoothly on a physical phone. |
| **1C. Endpoint Geometry & `room_3` Benchmarks** | Implement pure `resolve_point(photo_id, u, v)` helper in `geometry.py` returning room-frame `(x,y,z)` + error bound. Benchmark `room_3` (5 shots: 3 corners `~2 m` + 2 bridges) and Mir's test rooms with side-by-side PNGs + tape error reports. | Helper unit-tested; `room_3` side-by-side + tape report logged. |

### Track 2 — Wi-Fi Scan Pipeline, AR Ruler & Device QA (`Mir`)
*Owns the end-to-end phone ↔ GPU capture/transport loop, scale measurement, and hardware verification.*
- **Primary files:**
  - Python: `services/room-recon/recon/{app,jobs,worker,cli}.py`, `services/room-recon/openapi.json`, `scripts/start_recon_server.ps1`.
  - Android: `app/src/main/java/com/arvr/app/roomui/{RoomReconClient,RoomSetupDialog}.kt`, `app/src/test/java/com/arvr/app/roomui/`, standalone 2-tap AR ruler screen.

| Module | Tasks | Done When |
| --- | --- | --- |
| **2A. Wi-Fi GPU Server (Backend)** | Bind FastAPI for LAN (`0.0.0.0`, optional token guard, upload size limit, EXIF rotation fix, `/health` returning GPU name & queue state). Expose `POST /jobs/{id}/resolve-point` wrapping Track 1C's `geometry.resolve_point(...)`. Add `scripts/start_recon_server.ps1` launcher. | Phone on same Wi-Fi hits `/health` and submits 2–5 photos to either teammate's RTX GPU. |
| **2B. Wi-Fi Scan Client (Android)** | Add **Server URL settings dialog** (IP/port + *Test Connection* against `/health`, persisted locally — no hardcoded IP). Add 2–5 photo picker, upload progress/cancel/error states, keep offline `.json` import fallback. Auto-load returned draft into orbit view. | Select 2–5 phone photos → scan over Wi-Fi → editable 3D room opens automatically. |
| **2C. Phone AR Ruler + Editable Popup** | Lightweight 2-tap ARCore ruler activity/screen (camera-free room editor stays default). Returns measured distance in metres into a **confirmation popup with an editable length field** + label (e.g., `"Doorway"`, `"Bed wall"`), saved to room `ScaleEvidence` as approximate (`CAUTION`). | Measure doorway on phone, tweak value in popup, confirm persisted after app reopen. |
| **2D. Device QA & Fresh Captures** | Smoke-test full Wi-Fi scan → edit → `Plan to remove` → sofa flow on Mir's Android phone. Capture 1–2 fresh 5-photo test rooms + tape measurements for Track 1C benchmarks. | Smoke checklist green; fresh room sets tested side-by-side. |

### Shared Seam (Tiny, Additive Only)
- **API contract:** `shared/openapi.json` (`/health`, `/jobs`, `/jobs/{id}/resolve-point`).
- **Python seam:** Track 1C exports `resolve_point(job_dir, photo_id, u, v)`; Track 2A exposes it over HTTP.
- **Data seam:** Optional fields on `RoomProposal` / `Obstacle`: `category: String?`, `colorHex: String?`, `disposition: PRESENT | PLANNED_REMOVAL` (keep strict Kotlin ↔ Python golden JSON tests green).

---

## Git Workflow & Verification
Follow `.agents/skills/git-workflow/SKILL.md` (`main`-central Full Mode):
- Feature branches off `main` (`feat/...`), rebase onto `origin/main`, PRs into `main`.
- Agents never merge PRs; humans merge on GitHub.

```powershell
# Android JVM tests + debug APK (from android/)
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --no-daemon

# Python reconstruction tests (from services/room-recon)
..\..\benchmark_out\mapanything\.venv\Scripts\python.exe -m pytest tests -p no:cacheprovider -q
```

---

## Superseded History (Pre-Pivot Live AR Split)
Earlier phases split Track A (`app/src/main/java/com/arvr/app/ar/`, `PlaneMath.kt`, `PlacementController.kt`, `DepthEvaluator.kt`) and Track B (`model/`, `ui/`). Merged PRs #1–#3, #6, #7 established that baseline; PR #8 and Issues #4–#5 remain parked during the virtual-room focus (see [DECISIONS.md](DECISIONS.md) #7).
