# Central Implementation Plan: ARVR *Sims* Virtual Room

> **Updated:** `2026-12-30` · **Status:** Active 2-track parallel split after `feat/virtual-room-mvp` merges into `main`.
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

### Completed Baseline (Step 1 — Landing on `main` with `feat/virtual-room-mvp`)
- Camera-free `RoomViewportScreen` (`SceneView 4.30`), `RoomSchema`/`RoomValidator`/`RoomStorage`/`UndoHistory`, `SweptFitEvaluator`, `GlbBounds`, `RoomCutaway`, `RoomMinimap`.
- `services/room-recon/` FastAPI + `MapAnything bf16` (`3.1–3.8 GiB` VRAM, `0.44–2.01 s` warm).
- **4 P0 safety bugs fixed** + shipped app locked to `clearEnabled = false` pending validation.

---

## 2-Track Parallel Split (Zero-Conflict Boundaries)

Both Aditya and Mir have Android phones and local GPUs. After `feat/virtual-room-mvp` merges into `main`, branch off `main` as `feat/...` PRs. **Do not merge your own PRs.**

### Track 1 — Backend GPU Pipeline, Detection & Scale (`Aditya`)
- **Primary scope:** `services/room-recon/`, `scripts/`, shared contract updates in `services/room-recon/openapi.json` (plus additive schema fields coordinated with Track 2).

| Module | Tasks | Done When |
| --- | --- | --- |
| **1A. Wi-Fi GPU Server** | Bind FastAPI for LAN (`0.0.0.0`, optional token guard, upload size limit, EXIF rotation fix, `/health` returning GPU name & queue state). Add `scripts/start_recon_server.ps1` launcher. | Phone on same Wi-Fi hits `/health` and submits 2–5 photos to either teammate's RTX GPU. |
| **1B. Auto-Label + Colour Extraction** | Run one lightweight open-source 2D object detector sequentially after `MapAnything` (`Bed`, `Desk`, `Chair`, `Shelf`, `Cabinet`). Sample **median matte colour** per box (skip extreme shadows/highlights). Emit optional `category?` and `colorHex?` on `RoomProposal` + update golden parity tests. | `room_1` / `room_2` emit named items + plausible hex colours in `<1 s` extra VRAM-safe pass. |
| **1C. Endpoint Resolver & Benchmarks** | Add `POST /jobs/{id}/resolve-point` (`photoId + u,v` → room-frame `(x,y,z)` + error bound before job expiry). Benchmark `room_3` (5 shots: 3 corners `~2 m` + 2 bridges) and Mir's test rooms with side-by-side PNGs + tape error reports. | Endpoint lookup tested; `room_3` side-by-side + tape report logged. |

### Track 2 — Android *Sims* Room Client, UX & AR Ruler (`Mir`)
- **Primary scope:** `app/src/main/java/com/arvr/app/roomui/`, `app/src/main/java/com/arvr/app/model/`, `app/src/main/java/com/arvr/app/ui/`, `app/src/test/java/com/arvr/app/roomui/`, plus a standalone 2-tap ruler screen.

| Module | Tasks | Done When |
| --- | --- | --- |
| **2A. Wi-Fi Scan Client** | Add **Server URL settings dialog** (IP/port + *Test Connection* against `/health`, persisted locally — no hardcoded IP). Add 2–5 photo picker, upload progress/cancel/error states, keep offline `.json` import fallback. Auto-load returned draft into orbit view. | Select 2–5 phone photos → scan over Wi-Fi → editable 3D room opens automatically. |
| **2B. *Sims* Shell & Hide / Plan / Gone** | Style neutral matte walls & floor. Render existing furniture as **symmetric parametric silhouettes** (mattress block, desk slab + legs, shelf block; plain box fallback) tinted by `colorHex` when present + label + **1-tap colour swatch override**. Add **`Hide`** (local view state, ghost on approach, hidden count chip) and **`Replace or remove`** → **`Plan to remove`** (ghost + yellow *"Requires removing X"* warning) or **`Already gone`** (undoable removal showing hatched `UNKNOWN` floor). | User replaces a bed with the `2.19 m` sofa smoothly on a physical phone. |
| **2C. Phone AR Ruler + Editable Popup** | Lightweight 2-tap ARCore ruler activity/screen (camera-free room editor stays default). Returns measured distance in metres into a **confirmation popup with an editable length field** + label (e.g., `"Doorway"`, `"Bed wall"`), saved to room `ScaleEvidence` as approximate (`CAUTION`). | Measure doorway on phone, tweak value in popup, confirm persisted after app reopen. |
| **2D. Device QA & Fresh Captures** | Smoke-test full scan → edit → `Plan to remove` → sofa flow on Mir's Android phone. Capture 1–2 fresh 5-photo test rooms + tape measurements for Track 1C benchmarks. | Smoke checklist green; fresh room sets tested side-by-side. |

### Shared Seam (Coordinate First if Changed)
- `services/room-recon/openapi.json` (`/health`, `/jobs`, `/jobs/{id}/resolve-point`).
- Additive optional fields on `RoomProposal` / `Obstacle`: `category: String?`, `colorHex: String?`, `disposition: PRESENT | PLANNED_REMOVAL` (keep strict Kotlin ↔ Python golden JSON tests green).

---

## Git Workflow & Verification
Follow `.agents/skills/git-workflow/SKILL.md` (`main`-central Full Mode):
- Feature branches off `main` (`feat/...`), rebase onto `origin/main`, PRs into `main`.
- Agents never merge PRs; humans merge on GitHub.

```powershell
# Android JVM tests + debug APK
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --no-daemon

# Python reconstruction tests (from services/room-recon)
..\..\benchmark_out\mapanything\.venv\Scripts\python.exe -m pytest tests -p no:cacheprovider -q
```

---

## Superseded History (Pre-Pivot Live AR Split)
Earlier phases split Track A (`app/src/main/java/com/arvr/app/ar/`, `PlaneMath.kt`, `PlacementController.kt`, `DepthEvaluator.kt`) and Track B (`model/`, `ui/`). Merged PRs #1–#3, #6, #7 established that baseline; PR #8 and Issues #4–#5 remain parked during the virtual-room focus (see [DECISIONS.md](DECISIONS.md) #7).
