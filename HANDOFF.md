# Project Handoff

> Schema version: 1

## Handoff metadata

- **Project:** `C:\Users\hifia\Projects\ARVR` (`origin`: `https://github.com/AdityaHegde712/ARVR.git`)
- **Last updated:** `2026-12-30 03:43 -08:00`
- **Status:** `In progress`
- **Evidence boundary:** Verified via read-only Git/GitHub CLI checks (`git status -s`, `git log`, `git ls-remote`, `gh pr list`, `gh issue list`), `python -m pytest services/room-recon/tests -p no:cacheprovider -q` (`32 passed`), existing Android JVM test XML reports (`app/build/test-results/testDebugUnitTest/`, `171 passed`), existing APK metadata (`app/build/outputs/apk/debug/app-debug.apk`), benchmark JSON outputs (`benchmark_out/`), and `.agent-tasks/` docs. Gradle build/tests were not re-run in this session, and live Herdr worker panes were not inspected directly.

## Mission and scope

- **Goal:** Build a camera-free, *Sims*-style Android 3D virtual room planner that turns 2–5 room photos into an editable draft room (`RoomProposal` -> `RoomLayout`), imports `.glb` furniture at metric scale, and checks swept 2D fit conservatively (`CAUTION` / `UNKNOWN` over false `CLEAR`).
- **In scope:**
  - Branch `feat/virtual-room-mvp` (11 commits off `main` at `9684af4`, pushed to `origin`, **no PR yet**).
  - Android camera-free room mode (`app/src/main/java/com/arvr/app/room/`, `roomui/`, `model/GlbBounds.kt`).
  - Python reconstruction worker (`services/room-recon/`: FastAPI + MapAnything `bf16` Apache-2.0 GPU worker, geometry extraction, `openapi.json`, tests).
  - Evaluation/visualization scripts (`scripts/benchmark_mapanything.py`, `scripts/render_side_by_side_floorplan.py`).
- **Out of scope:**
  - Direct merges by AI agents; editing locked test assertions without explicit owner approval; committing secrets/`.env` files or personal room photos (`data/`, `benchmark_out/`); AI attribution in commits/PRs.
  - Restoring Live AR (`app/src/main/java/com/arvr/app/ar/`) as the primary UX (frozen; PR #8 parked).

## Current state

- **Workspace-confirmed (Branch & Remote):** On branch `feat/virtual-room-mvp` at tip `cfe6c6d` (`11` commits ahead of `main` `9684af4`, `52` files changed, `+9151 / -19`). Remote `origin/feat/virtual-room-mvp` points to `cfe6c6de7b40082e4003bb8b1a983b81e8741aaf`. No PR is open for `feat/virtual-room-mvp`.
- **Workspace-confirmed (Working Tree):** No tracked modifications. `git status -s` shows untracked `scratch/` (`2.jpg`, `3.jpg`, `collision.jpg`) and a permission warning on `.pytest_cache/`.
- **Workspace-confirmed (PRs & Issues on GitHub):**
  - Merged on `main`: PR #1 (`feature/depth-sensing`), PR #2 (`feat/catalog-ui`), PR #3 (`feat/ar-foundation`), PR #6 (`fix/device-tests`), PR #7 (`feat/ar-selection-overlap`, includes `61fca22`).
  - Open PR: **PR #8** (`Pumkin01:feat/ar-feedback` — `feat(ar): scan loading state, overlap outlines, floor grid and a scan crash fix`). **Owner-confirmed:** Parked due to pivot; its interpreter-shutdown fix is worth revisiting only if Live AR restarts.
  - Open issues (for Mir): **#4** (loading overlay / disable Scan during ~17s depth model load), **#5** (red overlap tint and persistent flat-surface mesh display).
- **Workspace-confirmed (Dataset Hygiene):** `room_1` and `room_2` are now **development data** (both tuned against during `m1`–`m7`, documented in `.agent-tasks/OVERNIGHT_DECISIONS.md` `OD-07`). A fresh held-out `room_3` capture is required before any future `CLEAR` certification claim.
- **Workspace-confirmed (Active Artifacts):** `m7_side_by_side` true-color overlays exist at `benchmark_out/room_eval/m7_side_by_side/room_1_5/side_by_side.png` and `benchmark_out/room_eval/m7_side_by_side/room_2_5/side_by_side.png` (gitignored).
- **Owner-confirmed (Herdr Worker Roster — panes not directly verified here):**
  - `code-claude` (`t7p`, Sonnet 5.6 medium — hit Late-Night Soft-Lock hook per `OD-04`)
  - `code-codex` (`t7q`, GPT 6.1 Terra medium)
  - `code-agy` (`t7v`, Gemini Helium medium)
  - `plan-claude` (`t7s`, Opus 5.6 medium)
  - `plan-codex` (`t7r`, GPT 6.2 Astra medium)
  - `overnight-plan-prep` (`t7t`)

## Completed work

All 11 commits on `feat/virtual-room-mvp` (off `main` `9684af4`), **Workspace-confirmed**:

- `7c75de0` — Camera-free Room Mode shell (`MainActivity.kt`, `AndroidManifest.xml`, `RoomHomePlaceholder.kt`) and pure Kotlin schema contract (`RoomSchema.kt`, `RoomStorage.kt`, `RoomValidator.kt`, `UndoHistory.kt`, `FitEvaluator.kt`, `golden_room_v1.json`).
- `b232cec` — glTF root bounds extractor (`app/src/main/java/com/arvr/app/model/GlbBounds.kt`) and swept 2D SAT fit evaluator (`SweptFitEvaluator.kt`, `2,000`-trial fuzz oracle).
- `e565123` — *Sims*-style `SceneView { }` viewport (`RoomViewportScreen.kt`), `RoomEditorState.kt`, `RoomSetupDialog.kt`, `RoomReconClient.kt`.
- `b4d6034` — Interior floor-hole check in `SweptFitEvaluator.kt`, strict `RoomProposal` JSON parity, light-safe `SceneView`.
- `36b8413` — `services/room-recon/` FastAPI + MapAnything `bf16` Apache-2.0 GPU worker (`app.py`, `cli.py`, `jobs.py`, `pipeline.py`, `geometry.py`, `schemas.py`, `worker.py`, `openapi.json`, `golden_proposal_v1.json`).
- `5ea5fbe` — `PROPOSED` Manhattan walls and colour-coded draft floorplan PNGs (`PROPOSED / CAUTION` banner).
- `f627575` — Open-side 3-wall rendering, offline `.json` proposal import, and review controls in `roomui/`.
- `c341c93` — Deterministic `RoomCutaway.kt` hysteresis and live 2D `RoomMinimap.kt`.
- `8933150` — End-to-end strict JSON integration tests (`RoomProposalIntegrationTest.kt`) against real recon proposals.
- `ca680b1` — Tuned wall band (`0.55–2.2 m`) and denoised `ObstacleBox` extraction (wire `proposedObservedFloor` kept `[]`).
- `cfe6c6d` — Dual-confidence filtering (strict `p25/0.5` for walls & floor veto; relaxed `p10` for elevated obstacle recall), foreground floor veto, per-wall angle RANSAC refinement, and rotating-calipers tight OBBs + `scripts/benchmark_mapanything.py` and `scripts/render_side_by_side_floorplan.py`.

## In-flight work

- **End-of-night pause; no code edit left half-applied.** `feat/virtual-room-mvp` is clean (tracked files) and pushed to `origin` at `cfe6c6d` without a PR.
- **Pending product/capture decisions (brainstormed, not implemented):** Recorded in gitignored `.agent-tasks/HYBRID_CAPTURE_NOTES.md`:
  1. **Native 2-tap ARCore ruler vs. AR-ruler screenshot -> LLM** (`Proposed` `5/5` hybrid vs. `2/5` screenshot->VLM): save exact 3D endpoints + uncertainty as a scale prior into `RoomLayout`, keep MapAnything `bf16` for geometry, limit any opt-in VLM to semantic labels (`PROPOSED` only).
  2. **AI furniture visuals (`Proposed`):** Skeletal room frame + photos -> staged upgrade path (accurate boxes -> labels/photo textures -> category-shaped parametric/catalogue GLBs -> optional single-object `TripoSR` / `Hunyuan3D-2 mini` spike on RTX 5060 8 GB).
  3. **LiDAR / ToF hardware reality (`Proposed`):** Even LiDAR fails on occluded backs, glass/mirrors, and matte black surfaces; keep `MapAnything`, `ARCore tracked depth`, and future `iOS RoomPlan` behind the single `RoomProposal` adapter seam.
  4. **`fraunhoferhhi/spvloc` (ECCV 2024 Oral) prior-art review (`Proposed`):** 6D pose localization into semantic 3D room shells — candidate for deferred Live AR restoration (NOT a MapAnything replacement). Caveats: `license: NOASSERTION` (must check before commercial/shipped use), Windows `redner` build requires VS C++ Build Tools, ZinD/Structured3D domain gap on cluttered bedrooms.
  5. **IKEA Kreativ *"Scan your room"* UX target (`Proposed`):** 2 capture tiers (LiDAR vs. wide-angle photos), auto-outline existing furniture, optional *"Erase / Hide furniture"* visual toggle while keeping hidden real objects labeled `UNKNOWN` / `PROPOSED` (never silently `CLEAR`).

## Decisions to preserve

- **Pivot to camera-free 2–5 photo virtual room** — Supersedes prior Decision #2 (Instant Placement) and #5 (deferred multi-angle backend); see [.agent-tasks/DECISIONS.md](.agent-tasks/DECISIONS.md) #7 and [.agent-tasks/VIRTUAL_ROOM_PLAN.md](.agent-tasks/VIRTUAL_ROOM_PLAN.md).
- **Safety cost trade-off** — Prefer false blocks / explicit `CAUTION` warnings over false fits. Derive `UNKNOWN` as the complement of `observedFloor` + height-resolved free-volume evidence. Hidden/erased or unverified geometry never certifies `CLEAR`.
- **Wire parity & `proposedObservedFloor = []`** — Kotlin `Polygon` carries no `Evidence` field, so unverified floor tiles stay diagnostic-only and are not emitted in wire `proposedObservedFloor` (`OD-08`).
- **Git workflow (`main`-central Full Mode)** — See [.agents/skills/git-workflow/SKILL.md](.agents/skills/git-workflow/SKILL.md). Agents never merge PRs. No AI attribution.
- **Locked immutable tests** — Never modify, weaken, or delete existing test assertions without explicit owner permission. (Note: `61fca22` `UNKNOWN != OBSTACLE` update in `KeyframeDepthTest.kt` was already owner-approved and merged in PR #7.)
- **1:1 SI metric scale** — Preserve GLTF metric units (`scaleToUnits = null`); scale only via user pinch factors (`model.defaultScale`).
- **File & security discipline** — UTF-8 with LF line endings; never inspect, read, edit, or search `.env` files; do not bypass hooks (`OD-04`).
- **Overnight engineering ledger** — `OD-01` through `OD-10` preserved in [.agent-tasks/OVERNIGHT_DECISIONS.md](.agent-tasks/OVERNIGHT_DECISIONS.md) (gitignored).

## Verification evidence

| Check | Command or manual procedure | Result | Evidence level |
| --- | --- | --- | --- |
| Git branch & remote push | `git rev-list --count main..HEAD; git ls-remote origin feat/virtual-room-mvp` | `11` commits ahead of `main` (`9684af4`); `origin/feat/virtual-room-mvp` = `cfe6c6de7b40082e4003bb8b1a983b81e8741aaf` | `Workspace-confirmed` |
| GitHub PR / Issue state | `gh pr list --state all --limit 10; gh issue list --state all --limit 10` | PR #1, #2, #3, #6, #7 merged; PR #8 open; no PR for `feat/virtual-room-mvp`; Issues #4 & #5 open | `Workspace-confirmed` |
| Python recon tests | `$env:PYTHONPATH="...\services\room-recon"; python -m pytest services/room-recon/tests -p no:cacheprovider -q --basetemp="<scratch>"` | `32 passed in 4.47s` | `Workspace-confirmed` |
| Android JVM unit tests | Read XML sum in `app/build/test-results/testDebugUnitTest/TEST-*.xml` | `171` tests, `0` failures, `0` errors across `29` suites (not re-run this turn) | `Workspace-confirmed` |
| Swept 2D SAT fuzz oracle | XML stdout in `TEST-com.arvr.app.room.SweptFitEvaluatorTest.xml` | `trials=2000 CLEAR=1307 CAUTION=48 BLOCKED=645`; `0` oracle hits on `CLEAR` | `Workspace-confirmed` |
| Bundled GLB bounds | XML stdout in `TEST-com.arvr.app.model.GlbBoundsTest.xml` | `glam_velvet_sofa.glb` size `2.1884432 x 0.7875415 x 1.0228286 m` | `Workspace-confirmed` |
| Debug APK build | `Get-Item app/build/outputs/apk/debug/app-debug.apk` | Exists (`198,760,686` bytes, built `2026-12-30 01:50:46 AM` — predates `cfe6c6d` Python-only commits; Kotlin/Android last changed at `8933150`) | `Workspace-confirmed` |
| RTX 5060 `bf16` sweep (`room_1`/`room_2`, 2–5 photos) | Inspected `benchmark_out/room_eval/room_{1,2}_{2..5}/metrics.json` | Peak reserved `3130.0–3356.0 MiB` (`3.06–3.28 GiB`); single-shot inference `1.001–2.651 s` (`warm_median_s: null`) | `Workspace-confirmed` |
| `m7` side-by-side runs (`room_1_5`, `room_2_5`) | Inspected `benchmark_out/room_eval/m7_side_by_side/*/metrics.json` | `room_1_5`: `3356.0 MiB` (`3.28 GiB`), `1.716 s`, `3` walls, `47/51` tiles, `2` obstacles. `room_2_5`: `3500.0 MiB` (`3.42 GiB`), `1.123 s`, `3` walls, `74/105` tiles, `2` obstacles. `caution: true`, `code_dirty: true` | `Workspace-confirmed` |
| Early `bf16` warm benchmark (2–3 photos) | Inspected `benchmark_out/mapanything/metrics_bf16.json` | 2 photos (`392x518`): `0.646 s` warm median, `3426 MiB` (`3.35 GiB`). 3 photos (`518x518`): `1.325 s` warm median, `3870 MiB` (`3.78 GiB`). | `Workspace-confirmed` |
| Hardware / phone smoke test of Room Mode APK | Not yet run on physical device | Pending | `Unresolved` |

## Relevant files and durable state

- [.agent-tasks/VIRTUAL_ROOM_PLAN.md](.agent-tasks/VIRTUAL_ROOM_PLAN.md) — Locked 2–5 photo virtual room blueprint (tracked).
- [.agent-tasks/DECISIONS.md](.agent-tasks/DECISIONS.md) — Durable project architectural decision log (tracked; see #7).
- [.agent-tasks/PLAN.md](.agent-tasks/PLAN.md) — Earlier 4-phase / 2-track split plan (partially superseded by `VIRTUAL_ROOM_PLAN.md`).
- [.agent-tasks/archive/live-ar/TRACK_A_AR_FOUNDATION.md](.agent-tasks/archive/live-ar/TRACK_A_AR_FOUNDATION.md), [.agent-tasks/archive/live-ar/TRACK_B_CATALOG_UI.md](.agent-tasks/archive/live-ar/TRACK_B_CATALOG_UI.md) — Archived prior track plans (Track A live AR frozen; Track B Issues #4/#5 open).
- [.agent-tasks/TASKS.md](.agent-tasks/TASKS.md) — Legacy short task list (stale relative to `VIRTUAL_ROOM_PLAN.md`).
- [.agent-tasks/OVERNIGHT_DECISIONS.md](.agent-tasks/OVERNIGHT_DECISIONS.md) — Gitignored overnight decision ledger (`OD-01`..`OD-10`).
- [.agent-tasks/HYBRID_CAPTURE_NOTES.md](.agent-tasks/HYBRID_CAPTURE_NOTES.md) — Gitignored brainstorms (hybrid capture, AI 3D assets, LiDAR/ToF, `SPVLoc`, IKEA Kreativ UX).
- [services/room-recon/openapi.json](services/room-recon/openapi.json) & [services/room-recon/tests/golden_proposal_v1.json](services/room-recon/tests/golden_proposal_v1.json) — Python<->Kotlin contract.
- [app/src/main/java/com/arvr/app/room/](app/src/main/java/com/arvr/app/room/) & [app/src/main/java/com/arvr/app/roomui/](app/src/main/java/com/arvr/app/roomui/) — Camera-free virtual room domain logic & Compose/SceneView UI.
- [app/src/main/java/com/arvr/app/model/GlbBounds.kt](app/src/main/java/com/arvr/app/model/GlbBounds.kt) — glTF binary metric bounds extractor.
- `benchmark_out/room_eval/m7_side_by_side/{room_1_5,room_2_5}/side_by_side.png` — Latest true-color visual audit overlays (gitignored).
- [CODEBASE.md](CODEBASE.md) — System overview (predates `room/` and `services/room-recon/` pivot; refresh when PR opens).

## Blockers, conflicts, and assumptions

- **Blockers:** None for code continuation. On-device smoke test of Room Mode APK and fresh held-out `room_3` capture require owner hardware/photos.
- **Conflicts:**
  - **VRAM / latency figures across runs:** Summary notes reported `<= 3.36 GiB` reserved VRAM and `0.44–2.01 s` warm across 2–5 photos; on-disk JSONs show `3.06–3.28 GiB` (`3130–3356 MiB`) and `1.00–2.65 s` single-shot in `room_eval/room_*`, `3.42 GiB` (`3500 MiB`) in `m7` `room_2_5`, and `3.78 GiB` (`3870 MiB`, `518x518`) in `mapanything/metrics_bf16.json`. Both `m7` `metrics.json` files also record `code_dirty: true` (captured before `cfe6c6d` was committed). Re-run one clean post-commit benchmark only if exact published numbers are needed.
  - **Historical `HANDOFF.md` vs. current pivot:** Prior handoff (`2026-12-26`) tracked Live AR (`ar/` + `PlaneMath`, `81/81` tests) before the pivot to camera-free Room Mode (`VIRTUAL_ROOM_PLAN.md`). Preserved above as superseded history.
  - **`.pytest_cache/` permission warning:** `git status -s` emits `warning: could not open directory '.pytest_cache/': Permission denied`, and `services/room-recon/test_tmp` also returned access denied when listing. Use `-p no:cacheprovider` and an external `--basetemp` until folder ACLs are cleaned up.
- **Assumptions:** `room_1` and `room_2` measurement uncertainty (`±27%` doorway, `±0.30 m` verification spans per `OD-03`) remains too wide to certify `CLEAR`; all current proposals remain capped at `CAUTION`.

## Owner-only actions

- Review `m7_side_by_side` PNGs and `.agent-tasks/HYBRID_CAPTURE_NOTES.md`, then decide the next feature slice.
- Install/smoke-test `app/build/outputs/apk/debug/app-debug.apk` on a physical Android device.
- Capture a fresh held-out `room_3` (5 shots: 3 corners at `~2 m` height, tilt `<= 20°`, + 2 bridge views).
- Decide when to open and merge a PR for `feat/virtual-room-mvp` -> `main` (and coordinate PR #8 / Issues #4–#5 with Mir).
- Optionally clean up Windows ACLs on `.pytest_cache/` and `services/room-recon/test_tmp`, and remove or keep untracked `scratch/`.

## Deferred work

- **PR #8 (`feat/ar-feedback`) & Live AR restoration** — Parked during virtual-room pivot; evaluate interpreter-shutdown fix and `SPVLoc` 6D re-localization only if Live AR restarts.
- **Issues #4 & #5 (Mir)** — Still open on GitHub for Live AR feedback UI.
- **Full `TripoSR` / `Hunyuan3D-2 mini` image-to-3D spike** — Deferred until proxy boxes / category-shaped GLBs are evaluated.
- **iOS `RoomPlan` / ARCore tracked-depth adapters** — Deferred behind the shared `RoomProposal` JSON seam.
- **`CODEBASE.md` refresh & `HANDOFF` cleanup** — Update `CODEBASE.md` once `feat/virtual-room-mvp` opens a PR toward `main`.

## Immediate next action

> Open `benchmark_out/room_eval/m7_side_by_side/{room_1_5,room_2_5}/side_by_side.png` alongside [.agent-tasks/HYBRID_CAPTURE_NOTES.md](.agent-tasks/HYBRID_CAPTURE_NOTES.md), then pick one next slice: (a) native 2-tap ARCore ruler for structured scale input, (b) category-shaped proxy boxes / IKEA Kreativ hide-existing-furniture UX, or (c) fresh held-out `room_3` capture (`3 corners at ~2 m height + 2 bridge views`).
