# Project Handoff

> Schema version: 1

## Handoff metadata

- **Project:** `C:\Users\hifia\Projects\ARVR`
- **Last updated:** `2026-12-26 00:45 UTC`
- **Status:** `In progress`
- **Evidence boundary:** Read-only inspection of Git state, repository docs, `.agent-tasks/`, `final-test-report.txt`, test directory layout, and existing debug APK artifact. No build, test execution, commit, or push was run.

## Mission and scope

- **Goal:** Build an Android AR app that searches online furniture listings, gets/reconstructs 3D AR models of those listings, and places/plans them in a room (live AR already exists; optional 2–3 photo room reconstruction to a depth-aware placement matrix is under discussion).
- **In scope:** Collaborator onboarding to the native Android AR app (`main` branch on `origin`: `https://github.com/AdityaHegde712/ARVR.git`), on-device verification of the existing debug APK, and subsequent planning for online furniture search/3D model sourcing and optional multi-photo room reconstruction.
- **Out of scope:** Running a Gradle build (`assembleDebug` etc.) before the existing APK is tested on-device; modifying or weakening locked tests; inspecting `.env` files or secrets; committing or pushing during this handoff.

## Current state

- **Workspace-confirmed:** Repository is on branch `main`, tracking `origin/main` (`https://github.com/AdityaHegde712/ARVR.git`), with a clean working tree (`git status --short --branch` reported no modified or untracked files).
- **Workspace-confirmed:** Latest commit is `894a475 fix(ar): decouple ModelNode from anchor updates and add instant placement fallback`, preceded by `529894b fix(ar): unify gesture pipeline for drag/pinch/twist and restore 1:1 metric model scale` and `db46a13 Feature/depth sensing (#1)`.
- **Workspace-confirmed:** An existing debug APK is present at `app/build/outputs/apk/debug/app-debug.apk` (`189197705` bytes, last modified `2026-09-09 13:59:26`).
- **Workspace-confirmed:** Native Android stack is documented in [CODEBASE.md](CODEBASE.md) and [README.md](README.md): Kotlin 2.4.10, Jetpack Compose (BOM 2026.06.01), SceneView 4.30.0 (Filament), ARCore 1.54.0, TensorFlow Lite 2.16.1, Min SDK 29 / Target SDK 34.
- **Workspace-confirmed:** Local unit test suite (`app/src/test/`) has 10 test files and instrumented suite (`app/src/androidTest/`) has 10 test files.
- **Owner-confirmed:** Do not rebuild the APK until the existing `app/build/outputs/apk/debug/app-debug.apk` has been tested on-device.
- **Owner-confirmed:** Downstream goal is online furniture listing search, 3D AR model retrieval/reconstruction, and room placement/planning. Live AR placement already exists.
- **Proposed:** Optional 2–3 photo room reconstruction into a depth-aware placement matrix is under discussion and not yet implemented.
- **Unresolved:** On-device visual verification status of the latest APK (`894a475`) has not been independently re-run in this session. `.agent-tasks/TASKS.md` marks it complete, while the owner requested no rebuild before testing the APK on-device.

## Completed work

- **Workspace-confirmed:** Node/anchor lifecycle separation and instant placement fallback committed in `894a475` (`ARSceneHost.kt`, `PlacementController.kt`). Summarized in [.agent-tasks/PLAN.md](.agent-tasks/PLAN.md) and [.agent-tasks/DECISIONS.md](.agent-tasks/DECISIONS.md).
- **Workspace-confirmed:** Unified gesture pipeline (drag, pinch-to-scale, twist rotation) and 1:1 SI metric scale restoration committed in `529894b`.
- **Workspace-confirmed:** Depth sensing feature (`DepthManager`, `MLDepthSource` with Depth Anything V2 Small Float TFLite) merged in `db46a13`.
- **Workspace-confirmed:** Debug APK built at `app/build/outputs/apk/debug/app-debug.apk` (`189197705` bytes, `2026-09-09 13:59:26`).
- **Workspace-confirmed:** All 6 items in [.agent-tasks/TASKS.md](.agent-tasks/TASKS.md) are marked `[x]` (see Conflicts below regarding test report discrepancy).

## In-flight work

- **Owner-confirmed:** On-device testing of the existing debug APK (`app/build/outputs/apk/debug/app-debug.apk`) prior to any new builds.
- **Proposed:** Scoping online furniture listing search, 3D model retrieval/reconstruction (`RemoteMarketplaceModelProvider` is currently stubbed per [CODEBASE.md](CODEBASE.md)), and optional 2–3 photo room reconstruction to a depth-aware placement matrix.

## Decisions to preserve

- **Locked immutable tests** — All test files and assertions in `app/src/test/` and `app/src/androidTest/` are immutable behavioral contracts and must never be modified, weakened, or deleted without explicit owner permission. (Owner-confirmed; [CODEBASE.md](CODEBASE.md))
- **UTF-8 with LF line endings** — Enforce UTF-8 encoding and LF line endings across written files, scripts, and logs. (Owner-confirmed)
- **1:1 SI metric scale** — Preserve GLTF 1:1 metric units (`scaleToUnits = null`); allow user scaling only via relative pinch factors (`model.defaultScale`). (Workspace-confirmed; [.agent-tasks/DECISIONS.md](.agent-tasks/DECISIONS.md))
- **Node & anchor lifecycle separation** — Key Compose nodes by stable `PlacedItem.id` (not `item.anchor`) and execute `rememberModelInstance` outside `AnchorNode` to prevent 60Hz unmount/reload flicker during drag. (Workspace-confirmed; [.agent-tasks/DECISIONS.md](.agent-tasks/DECISIONS.md))
- **Instant placement for non-ToF devices** — Keep `Config.InstantPlacementMode.LOCAL_Y_UP` with multi-tier hit-test fallback (`Plane (Polygon)` -> `Plane (Extent)` -> `InstantPlacementPoint` -> `DepthPoint`). (Workspace-confirmed; [.agent-tasks/DECISIONS.md](.agent-tasks/DECISIONS.md))
- **No rebuild yet** — Do not run `assembleDebug` until the existing APK is tested on-device. (Owner-confirmed)

## Verification evidence

| Check | Command or manual procedure | Result | Evidence level |
| --- | --- | --- | --- |
| `HANDOFF.md` pre-existence | `Test-Path HANDOFF.md` | `False` (created fresh) | `Workspace-confirmed` |
| Git branch & status | `git status --short --branch` | `## main...origin/main` (clean) | `Workspace-confirmed` |
| Git remote | `git remote -v` | `origin https://github.com/AdityaHegde712/ARVR.git` | `Workspace-confirmed` |
| Recent commits | `git log -n 10 --oneline` | HEAD is `894a475` | `Workspace-confirmed` |
| Existing debug APK | `Get-Item "app/build/outputs/apk/debug/app-debug.apk"` | `189197705` bytes, `09-09-2026 01:59:26 PM` | `Workspace-confirmed` |
| Prior unit test log | Read [final-test-report.txt](final-test-report.txt) | `69 tests completed, 1 failed` (`PlacementControllerTest > should clear all placed models()`) under old path `C:/Users/hifia/Projects/ARVR/android/app/...` | `Workspace-confirmed` |
| Test file inventory | `Get-ChildItem -Recurse -File app/src/test, app/src/androidTest` | 10 unit test files, 10 instrumented test files | `Workspace-confirmed` |
| Gradle build | Not run | Skipped per owner instruction (no rebuild yet) | `Owner-confirmed` |

## Relevant files and durable state

- [CODEBASE.md](CODEBASE.md) — Architecture diagram, package/file contracts, gesture mechanics, testing and build commands.
- [README.md](README.md) — Feature overview, project layout, prerequisites, and Gradle/ADB commands.
- [.agent-tasks/PLAN.md](.agent-tasks/PLAN.md) — Implementation plan for drag smoothness, depth sensing, and instant placement.
- [.agent-tasks/DECISIONS.md](.agent-tasks/DECISIONS.md) — Node/anchor separation, instant placement, and 1:1 metric scale decisions.
- [.agent-tasks/TASKS.md](.agent-tasks/TASKS.md) — Task checklist for the latest AR drag/placement iteration.
- [final-test-report.txt](final-test-report.txt) — Historical Gradle test output showing 68/69 passing (1 failure in `PlacementControllerTest`).
- `app/build/outputs/apk/debug/app-debug.apk` — Existing debug APK to test on-device before any rebuild.
- `app/src/test/` & `app/src/androidTest/` — Locked immutable test suites.

## Blockers, conflicts, and assumptions

- **Blockers:** None for reading/planning. A physical ARCore-capable Android device is required for on-device APK testing.
- **Conflicts:** [final-test-report.txt](final-test-report.txt) records `69 tests completed, 1 failed` (`PlacementControllerTest > should clear all placed models() FAILED` at line 163, referencing an older path `.../ARVR/android/app/...`), whereas [CODEBASE.md](CODEBASE.md) and [.agent-tasks/TASKS.md](.agent-tasks/TASKS.md) report `69/69` passing. Both facts are retained; re-running `:app:testDebugUnitTest --no-daemon` later will resolve the current status without editing tests.
- **Assumptions:** Collaborator already has push/pull access to `origin` (`https://github.com/AdityaHegde712/ARVR.git`, branch `main`). No `.env` files or credentials were inspected.

## Owner-only actions

- Test the existing `app/build/outputs/apk/debug/app-debug.apk` on a physical Android device and decide when to authorize the next rebuild.
- Decide whether to include optional 2–3 photo room reconstruction (depth-aware placement matrix) in the next milestone alongside online furniture listing search and 3D model retrieval/reconstruction.
- Approve any future PR merges, pushes, or changes to locked test assertions (none are currently requested).

## Deferred work

- **Online furniture listing search & 3D model retrieval/reconstruction** — Downstream goal; `RemoteMarketplaceModelProvider` is currently stubbed.
- **2–3 photo room reconstruction to depth-aware placement matrix** — Proposed option under discussion.
- **Re-running `:app:testDebugUnitTest` and `:app:assembleDebug`** — Deferred until the existing APK is tested on-device.

## Immediate next action

> Install and test the existing debug APK on an attached ARCore-capable Android device with `adb install -r app\build\outputs\apk\debug\app-debug.apk` (do not rebuild first), then record drag/placement/depth behavior.
