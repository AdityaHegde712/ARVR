# Project Handoff

> Schema version: 1

## Handoff metadata

- **Project:** `C:\Users\hifia\Projects\ARVR` (`origin`: `https://github.com/AdityaHegde712/ARVR.git`)
- **Last updated:** `2026-12-31 18:27 -08:00`
- **Status:** `In progress`
- **Evidence boundary:** Verified via read-only Git/GitHub CLI checks (`git status -s`, `git log -n 10 --oneline`, `git rev-list --count origin/main..HEAD`, `git branch -vv`, `git ls-remote origin feat/sims-vision-dollhouse`, `gh pr list --state open`, `gh pr view 11`, `gh pr list --state merged`), XML test report sums in `app/build/test-results/testDebugUnitTest/`, APK metadata (`app/build/outputs/apk/debug/app-debug.apk`), artifact existence checks (`Test-Path`), and `.agent-tasks/` directory listing. Gradle, pytest, wireless ADB, and GPU benchmarks were not re-run in this handoff pass and are labeled `Owner-confirmed` where reported from the active session.

## Mission and scope

- **Goal:** Build a camera-free, *Sims*-style Android 3D virtual room planner that turns 2–5 room photos into an editable draft room (`RoomProposal` -> `RoomLayout`), imports `.glb` furniture at metric scale, and checks swept 2D fit conservatively (`CAUTION` / `UNKNOWN` over false `CLEAR`).
- **In scope:**
  - Local branch `feat/sims-vision-dollhouse` at `9efe1e9`, rebased cleanly on `origin/main` (`e9bbe9a`, merge of PR #10).
  - Android camera-free room mode (`app/src/main/java/com/arvr/app/room/`, `roomui/`, `model/GlbBounds.kt`).
  - Python reconstruction worker (`services/room-recon/`: FastAPI + MapAnything `bf16` + RF-DETR Seg Small Apache-2.0 defaults, geometry extraction, `openapi.json`, tests).
  - Evaluation/diagnostic artifacts under `benchmark_out/` and `data/` (gitignored).
- **Out of scope:**
  - Direct merges by AI agents; editing locked test assertions without explicit owner approval; committing secrets/`.env` files or personal room photos (`data/`, `benchmark_out/`); AI attribution in commits/PRs.
  - Restoring Live AR (`app/src/main/java/com/arvr/app/ar/`) as the primary UX (frozen; PR #8 parked).

## Current state

- **Workspace-confirmed (Branch & Remote):** On branch `feat/sims-vision-dollhouse` at tip `9efe1e9`, rebased on `origin/main` `e9bbe9a` (PR #10 merge commit). **`7` commits ahead of `origin/main`**. Remote `origin` does not yet have `feat/sims-vision-dollhouse` (`git ls-remote origin feat/sims-vision-dollhouse` returned empty). Local `main` is at `9d3e954` (`behind 3` relative to `origin/main`).
- **Workspace-confirmed (Working Tree):** `git status -s` shows `M .agent-tasks/PLAN.md` (`14 insertions(+), 4 deletions(-)`, unstaged), untracked `scratch/`, and `warning: could not open directory '.pytest_cache/': Permission denied`.
- **Workspace-confirmed (GitHub PRs):**
  - Open **PR #11** (`Pumkin01:feat/warm-recon-worker`, head `ef4cafd45adbed4f829e6e246d761db4c68ba60c`): `perf(recon): keep one warm worker between room scans`.
  - Open **PR #8** (`Pumkin01:feat/ar-feedback`): `feat(ar): scan loading state, overlap outlines, floor grid and a scan crash fix` (**Owner-confirmed:** parked with Live AR).
  - Merged on `main`: **#1** (`feature/depth-sensing`), **#2** (`feat/catalog-ui`), **#3** (`feat/ar-foundation`), **#6** (`fix/device-tests`), **#7** (`feat/ar-selection-overlap`), **#9** (`feat/virtual-room-mvp`), **#10** (`feat/wifi-scan-pipeline`).
- **Owner-confirmed (PR #11 Verification):** Persistent warm worker cuts scan latency from `74–91s` down to `1.4–2.3s`, passes `55` pytest tests, and shows zero merge conflicts with `feat/sims-vision-dollhouse` via dry-run `merge-tree`.
- **Owner-confirmed (Device & GPU State):** RF-DETR Seg Small on RTX 5060 uses `201/220 MiB` peak VRAM vs Mask R-CNN v2 `694/1016 MiB` (`796 MiB` less reserved). Wireless ADB device `10.0.0.221:40571` verified installing APK `9efe1e9` and `cmd notification post`.
- **Workspace-confirmed (Dataset Hygiene):** `room_1` and `room_2` remain development data. **Owner-confirmed:** `t7t` flagged `data/room2/bridge_2_3.jpg` for retake, confirmed by `benchmark_out/room_eval/report2_new_room2/` leaking to `5.85m`.

## Completed work

All `7` commits on `feat/sims-vision-dollhouse` ahead of `origin/main` (`e9bbe9a`), **Workspace-confirmed**:

- `efdbe6f` — `feat(sims): add Track 1 auto-labeling, median colours, silhouettes, and Hide/Plan/Gone`
- `42edb92` — `fix(roomui): fix pinch zoom, invert tilt, proposal import overlap, and item selection` (`replaceWithProposal`, Items menu)
- `6c77289` — `fix(room): decouple pinch zoom, adapt resolve-point response, and sync openapi`
- `7ffbeba` — `feat(room): fit 90-degree cuboid shell with translucent front walls and Walls toggle` (`35%` front walls)
- `d49dd89` — `feat(recon): default --detect to Apache-2.0 RF-DETR Seg Small (4.6x less VRAM)`
- `b08422e` — `fix(roomui): 2-row top HUD, centroid front-wall translucency, Pan toggle, and floor slab key`
- `9efe1e9` — `fix(roomui): separate wall/baseboard keys, rotate cuboid floor slab, fix HUD wrapping` (flush rotated cuboid floor slab, clean 2-row bottom bar; `RoomViewportScreen.kt` `+107/-50`)

## In-flight work

- **Clean branch pause awaiting owner merges and next visualization bug report.** `feat/sims-vision-dollhouse` (`9efe1e9`) is built and device-installed, not yet pushed or PR'd.
- **Unstaged planning edit:** `.agent-tasks/PLAN.md` has unstaged local changes (`+14/-4`) left untouched by this handoff pass.
- **Queued next work (Owner-confirmed):** Upcoming visualization bug report on `9efe1e9`, 4-zone minimap display, Track 2C AR ruler, and retaken room photos (`bridge_2_3.jpg` / held-out `room_3`).

## Multi-Agent Worker Setup & Collaboration Protocol

Tool-agnostic layout describing the supervisor and independent worker threads (each with its own terminal) that collaborate on this repository:

- **Planning collaborators** (read-only brainstorming, cross-critique, design verification):
  - `plan-claude` — Claude Opus 5.6 medium
  - `plan-codex` — GPT 6.2 Astra medium (read-only)
- **Coding execution workers** (non-overlapping scopes, no self-merging, no locked test assertion edits):
  - `code-codex` — GPT 6.1 Terra medium, workspace-write (primary Python/geometry worker)
  - `code-agy` — Gemini Helium medium (fast Android/Kotlin worker)
  - `code-claude` — Claude Sonnet 5.6 medium (quota-sensitive backup coding worker)
- **Specialized prep worker:**
  - `overnight-plan-prep` — GPT 6.1 Terra medium (photo capture & `measurements.json` QA)
- **Working protocol:**
  - Delegate multi-file edits to code-workers in parallel **only** on strictly disjoint file scopes.
  - Consult both plan-workers as teammates on architectural trade-offs and document decisions in `.agent-tasks/DECISIONS.md`.
  - Keep minor (`<30` line) edits in the supervisor thread.
  - Independently verify diffs, tests, and visuals before committing.
  - Never push or merge PRs without owner approval.

## Decisions to preserve

- **Safety cost trade-off** — Prefer false blocks / explicit `CAUTION` warnings over false fits. Hidden/erased or unverified geometry never certifies `CLEAR`.
- **Test Immutability Contract** — Never modify, weaken, or delete existing test assertions without explicit owner permission.
- **Git workflow (`main`-central Full Mode)** — See [.agents/skills/git-workflow/SKILL.md](.agents/skills/git-workflow/SKILL.md). Feature branches branch from `main`, rebase onto `origin/main`, and merge exclusively via PRs. Agents never merge PRs. No AI attribution in commits/PRs.
- **Security & formatting discipline** — Never inspect, read, edit, or search `.env` files (reference `.env.example`). Enforce UTF-8 encoding with LF line endings across written files.
- **1:1 SI metric scale & cuboid shell** — Preserve GLTF metric units; default reconstruction detector is Apache-2.0 RF-DETR Seg Small (`d49dd89`).
- **Pivot record** — Camera-free 2–5 photo virtual room architecture documented in [.agent-tasks/DECISIONS.md](.agent-tasks/DECISIONS.md) and [.agent-tasks/VIRTUAL_ROOM_PLAN.md](.agent-tasks/VIRTUAL_ROOM_PLAN.md).

## Verification evidence

| Check | Command or manual procedure | Result | Evidence level |
| --- | --- | --- | --- |
| Branch, tip, & ahead count | `git branch --show-current; git log -n 1 --oneline; git rev-list --count origin/main..HEAD; git log -n 1 --oneline origin/main` | `feat/sims-vision-dollhouse` at `9efe1e9`, `7` commits ahead of `origin/main` (`e9bbe9a`) | `Workspace-confirmed` |
| Remote branch status | `git ls-remote origin feat/sims-vision-dollhouse` | Empty (local branch not yet pushed) | `Workspace-confirmed` |
| Working tree status | `git status -s` | `M .agent-tasks/PLAN.md` (`+14/-4`), `?? scratch/`, `.pytest_cache/` permission warning | `Workspace-confirmed` |
| Open GitHub PRs | `gh pr list --state open; gh pr view 11` | PR #11 (`ef4cafd45adbed4f829e6e246d761db4c68ba60c`) and PR #8 open | `Workspace-confirmed` |
| PR #11 perf & merge dry-run | Owner session pytest + `git merge-tree` dry-run | `74–91s -> 1.4–2.3s`, `55` pytest passed, zero conflicts with `feat/sims-vision-dollhouse` | `Owner-confirmed` |
| Android JVM unit tests | Sum XMLs in `app/build/test-results/testDebugUnitTest/*.xml` | `31` suites, `209` tests, `0` failures, `0` errors, `2` skipped (`RoomProposalIntegrationTest` needing local benchmark files) | `Workspace-confirmed` |
| Debug APK build | `Get-Item app/build/outputs/apk/debug/app-debug.apk` + owner Gradle run | Exists (`199,282,098` bytes, `2026-12-31 18:01:14`); `:app:assembleDebug` green with zero Kotlin warnings (`Owner-confirmed`) | `Workspace-confirmed` / `Owner-confirmed` |
| Python recon tests (pre-PR #11) | Prior session pytest run | `52` passed | `Owner-confirmed` |
| RF-DETR Seg Small VRAM (RTX 5060) | Owner session GPU benchmark | `201/220 MiB` peak VRAM vs Mask R-CNN v2 `694/1016 MiB` (`796 MiB` less reserved) | `Owner-confirmed` |
| Wireless ADB install & notify | Owner session on `10.0.0.221:40571` | Installed APK `9efe1e9` + verified `cmd notification post` | `Owner-confirmed` |
| Diagnostic artifacts present | `Test-Path` across `benchmark_out/` & `data/` | All verified present (`cuboid_3d_check.png`, `floorplan_zones.png`, `cuboid_room_{1,2}_5/`, `report2_new_room2/`, `data/room2/`, `report{1,2}/`) | `Workspace-confirmed` |
| Artifact metrics summary | Owner diagnostic review | `cuboid_3d_check.png`: valid `3.20 x 3.83 x 2.70m` 90-deg CCW rectangle; `floorplan_zones.png`: `0.00%` unfilled dark gray, `67.8%` photo-supported (`6.27%` 2-view + `43.68%` 1-view + `17.82%` obstacles), `32.23%` hatched Assumed interior `CAUTION`; `report2_new_room2/` leaked to `5.85m` confirming `bridge_2_3.jpg` retake | `Owner-confirmed` |

## Relevant files and durable state

- [.agent-tasks/README.md](.agent-tasks/README.md) — `.agent-tasks/` index.
- [.agent-tasks/PLAN.md](.agent-tasks/PLAN.md) — Active plan (has unstaged `+14/-4` edit).
- [.agent-tasks/DECISIONS.md](.agent-tasks/DECISIONS.md) — Durable architectural decisions.
- [.agent-tasks/VIRTUAL_ROOM_PLAN.md](.agent-tasks/VIRTUAL_ROOM_PLAN.md) — 2–5 photo virtual room blueprint.
- [.agent-tasks/archive/live-ar/TRACK_A_AR_FOUNDATION.md](.agent-tasks/archive/live-ar/TRACK_A_AR_FOUNDATION.md) & [.agent-tasks/archive/live-ar/TRACK_B_CATALOG_UI.md](.agent-tasks/archive/live-ar/TRACK_B_CATALOG_UI.md) — Superseded Live AR track plans.
- `.agent-tasks/archive/brainstorms/` — Gitignored brainstorming archive (`Workspace-confirmed` via `git check-ignore`).
- `benchmark_out/room_eval/report2_diag/cuboid_3d_check.png` — Cuboid geometry check (`cuboid_room_2_5`).
- `benchmark_out/room_eval/report2_zones/floorplan_zones.png` — 4-zone floorplan coverage breakdown.
- `benchmark_out/room_eval/cuboid_room_1_5/` & `benchmark_out/room_eval/cuboid_room_2_5/` — Cuboid evaluation outputs.
- `benchmark_out/room_eval/report2_new_room2/` — Confirms `5.85m` leak from `data/room2/bridge_2_3.jpg`.
- `data/room2/` & `data/app_debug_screenshots/report{1,2}/` — Local room photos & debug screenshots (gitignored).
- [services/room-recon/openapi.json](services/room-recon/openapi.json) — Python<->Kotlin contract.
- [app/src/main/java/com/arvr/app/roomui/RoomViewportScreen.kt](app/src/main/java/com/arvr/app/roomui/RoomViewportScreen.kt) — Latest `9efe1e9` dollhouse/HUD fixes.

## Blockers, conflicts, and assumptions

- **Blockers:** None for code continuation. Merging PR #11 and pushing/merging `feat/sims-vision-dollhouse` are owner actions.
- **Conflicts:**
  - **Commit count note:** The handoff brief referenced `5` commits ahead of `origin/main` while listing `7` commit SHAs (`efdbe6f` through `9efe1e9`); `git rev-list --count origin/main..HEAD` confirms **`7`** commits ahead.
  - **Local `main` vs. `origin/main`:** Local `main` is at `9d3e954` (`behind 3` vs `origin/main` `e9bbe9a`); pull `main` after merges.
  - **Historical handoff superseded:** Prior `HANDOFF.md` (`2026-12-30`) tracked `feat/virtual-room-mvp` at `cfe6c6d` (`11` commits ahead of `9684af4`, no PR). PR #9 and PR #10 have since merged to `origin/main`, and active work moved to `feat/sims-vision-dollhouse` (`9efe1e9`).
  - **Unstaged/untracked items & ACL warning:** `.agent-tasks/PLAN.md` is modified unstaged (`+14/-4`), `scratch/` is untracked, and `.pytest_cache/` triggers a Windows `Permission denied` warning in `git status -s`.
- **Assumptions:** `room_1`/`room_2` remain development data with `CAUTION`-level certainty; unretaken `data/room2/bridge_2_3.jpg` causes the `5.85m` leak seen in `report2_new_room2/`.

## Owner-only actions

- Merge PR #11 (`Pumkin01:feat/warm-recon-worker`) into `main` on GitHub.
- Approve/push and merge `feat/sims-vision-dollhouse` (`9efe1e9`) into `main` via PR.
- Share the upcoming visualization bug report on `9efe1e9`.
- Retake `data/room2/bridge_2_3.jpg` (and optionally capture held-out `room_3`).
- Decide whether to commit or discard the unstaged edit in `.agent-tasks/PLAN.md`, and optionally fix Windows ACLs on `.pytest_cache/`.

## Deferred work

- **PR #8 (`feat/ar-feedback`) & Live AR restoration** — Parked during the virtual-room pivot.
- **4-zone minimap display, Track 2C AR ruler, and photo retakes** — Queued for the next branch after PR #11 and `feat/sims-vision-dollhouse` merge to `main`.
- **Refresh `CODEBASE.md`** — Update after `feat/sims-vision-dollhouse` merges if needed.

## Immediate next action

> Merge PR #11 (`Pumkin01:feat/warm-recon-worker`) into `main` on GitHub, then push and merge `feat/sims-vision-dollhouse` (`9efe1e9`) into `main`, pull `main`, and open a new branch for the owner's upcoming visualization bug report and next steps (4-zone minimap display, Track 2C AR ruler, retaken room photos).
