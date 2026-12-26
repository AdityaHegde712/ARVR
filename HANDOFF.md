# Project Handoff

> Schema version: 1

## Handoff metadata

- **Project:** `ARVR` (`origin`: `https://github.com/AdityaHegde712/ARVR.git`)
- **Last updated:** `2026-12-26 01:45 UTC`
- **Status:** `In progress`
- **Evidence boundary:** Verified via Gradle JVM unit tests (`81/81`), debug APK build (`assembleDebug`), and Git inspection. Hardware verification of the newly built anchor rework APK is pending.

## Mission and scope

- **Goal:** Build an Android AR app that searches online furniture listings, retrieves/reconstructs 3D AR `.glb` models, and places/plans them reliably in a room.
- **In scope (2-Track Parallel Split):**
  - **Track A (Aditya — Owner):** [.agent-tasks/TRACK_A_AR_FOUNDATION.md](.agent-tasks/TRACK_A_AR_FOUNDATION.md) — `app/src/main/java/com/arvr/app/ar/`, `app/src/test/java/com/arvr/app/ar/`, physical device testing, ground-truth depth benchmark.
  - **Track B (Mir — Collaborator):** [.agent-tasks/TRACK_B_CATALOG_UI.md](.agent-tasks/TRACK_B_CATALOG_UI.md) — `app/src/main/java/com/arvr/app/model/`, `app/src/main/java/com/arvr/app/ui/`, fixed GLB vendor sources, online search, UI cleanup.
- **Out of scope:** Modifying the shared `ModelProvider` / `FurnitureModel` contract without updating `.agent-tasks/DECISIONS.md`; editing locked test assertions without explicit owner approval; direct merges by AI agents.

## Current state

- **Owner-confirmed (Prior APK Test Findings on `894a475`):**
  - Working: smooth camera feed, initial pre-loaded object placement.
  - Broken before rework: inconsistent orientation/size, object drift, broken drag, deadlocked ML depth toggle, clunky UI, missing online search and fixed GLB vendors.
- **Workspace-confirmed (Post-Test Rework Applied):**
  - `PlaneMath.kt`: pure JVM upward-normal validation, locked horizontal ray-plane intersection, screen-to-world rays, and tap-to-select bounding-sphere hit testing.
  - `PlacementController.kt`: strictly accepts tracked `HORIZONTAL_UPWARD_FACING` ARCore `Plane` hits (polygon first, then extent). Removed `InstantPlacementPoint`, `DepthPoint`, and raw feature-point fallbacks.
  - `ARSceneHost.kt`: `planeFindingMode = HORIZONTAL`, `instantPlacementMode = DISABLED`, anchor-local `(localX, localZ)` ray-plane drag inside a single stable `AnchorNode`, gravity-locked Y-up `ModelNode`, and tap-to-select.
  - `DepthEvaluator.kt`: pure ground-truth RGB-D evaluator (`absRel`, `sqRel`, `rmse`, `rmseLog`, `delta1/2/3`, median-scale alignment).
  - Project skills installed under `.agents/skills/{git-workflow,clean-code}/SKILL.md` with pointer files under `.claude/skills/{git-workflow,clean-code}/SKILL.md`.
- **Workspace-confirmed (Verification):**
  - `:app:testDebugUnitTest` — **81 passed, 0 failed** (69 prior locked tests + 12 new `PlaneMathTest` & `DepthEvaluatorTest` tests).
  - `:app:assembleDebug` — **BUILD SUCCESSFUL in 24s** (`app/build/outputs/apk/debug/app-debug.apk`).

## Decisions to preserve

- **Git Workflow (`main`-central Full Mode)** — See [.agents/skills/git-workflow/SKILL.md](.agents/skills/git-workflow/SKILL.md). Central branch is `main`; branch off `main`, rebase onto `origin/main`, open PRs into `main`. Agents never merge branches.
- **Clean Code** — See [.agents/skills/clean-code/SKILL.md](.agents/skills/clean-code/SKILL.md).
- **Locked immutable tests** — Do not modify, weaken, or delete existing test assertions under `app/src/test/` or `app/src/androidTest/` without explicit owner permission.
- **1:1 SI metric scale** — Preserve GLTF metric units (`scaleToUnits = null`); scale only via user pinch factors (`model.defaultScale`).
- **UTF-8 with LF line endings** — Enforce UTF-8 encoding and LF line endings across written files.

## Relevant files

- [.agent-tasks/PLAN.md](.agent-tasks/PLAN.md) — Central 4-phase roadmap and 2-track split.
- [.agent-tasks/TRACK_A_AR_FOUNDATION.md](.agent-tasks/TRACK_A_AR_FOUNDATION.md) — Aditya's track (`ar/`).
- [.agent-tasks/TRACK_B_CATALOG_UI.md](.agent-tasks/TRACK_B_CATALOG_UI.md) — Mir's track (`model/`, `ui/`).
- [.agent-tasks/DECISIONS.md](.agent-tasks/DECISIONS.md) — Architectural decision log.
- [.agents/skills/git-workflow/SKILL.md](.agents/skills/git-workflow/SKILL.md) — Canonical `main`-central Git workflow skill.
- [.agents/skills/clean-code/SKILL.md](.agents/skills/clean-code/SKILL.md) — Canonical clean-code skill.
- [.claude/skills/git-workflow/SKILL.md](.claude/skills/git-workflow/SKILL.md) — Pointer for Claude Code.
- [.claude/skills/clean-code/SKILL.md](.claude/skills/clean-code/SKILL.md) — Pointer for Claude Code.
- [CODEBASE.md](CODEBASE.md) — System overview and package layout.

## Open items & unresolved risks

- **Unresolved:** On-device verification of the reworked anchor foundation APK (`PlaneMath`, horizontal-only planes, ray-plane drag, tap-to-select).
- **Open (Deferred to Phase 2):** Collecting ground-truth room depth data (5–10 tape-measured captures or RGB-D dataset subset) and deciding whether to keep ARCore Depth API only or wire `depth_anything_v2_small_float.tflite` into occlusion / offline 2–3 photo room matrix mode.
- **Open (Requires Owner Approval):** Retiring old mock depth-sensing unit tests once replaced by ground-truth tests.

## Immediate next action

> Pull latest `main`, create your feature branch (`feat/ar-foundation` for Aditya or `feat/catalog-ui` for Mir), and start Phase 1 in your track artifact.
