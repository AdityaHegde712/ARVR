# Central Implementation Plan: ARVR Furniture Visualizer

## Current Baseline (Post Device Test Rework)
On-device testing of `894a475` showed drifting/tilted placement, broken 60Hz anchor-recreating drag, missing tap-to-select, and a deadlocked ML depth toggle. The anchor foundation has since been reworked and verified on JVM:
- `PlaneMath.kt`: upward-normal check, locked horizontal ray-plane intersection, screen-to-world rays, and tap-to-select bounding-sphere hit testing.
- `PlacementController.kt`: strictly accepts tracked `HORIZONTAL_UPWARD_FACING` ARCore `Plane` hits (polygon first, then extent). Removed `InstantPlacementPoint` / `DepthPoint` / raw feature-point fallbacks.
- `ARSceneHost.kt`: `planeFindingMode = HORIZONTAL`, `instantPlacementMode = DISABLED`, anchor-local `(localX, localZ)` ray-plane drag inside one stable `AnchorNode`, gravity-locked Y-up `ModelNode`, and tap-to-select.
- `DepthEvaluator.kt`: pure ground-truth RGB-D evaluator (`absRel`, `sqRel`, `rmse`, `rmseLog`, `delta1/2/3`, median-scale alignment).
- Test suite: **81/81 passing** (`69` prior locked tests + `12` new `PlaneMathTest` & `DepthEvaluatorTest` tests). Debug APK builds cleanly.

---

## 2-Track Parallel Roadmap
To eliminate merge conflicts, work is divided into two non-overlapping tracks behind the shared `ModelProvider` / `FurnitureModel` contract:

- **Track A (Aditya — Owner):** [TRACK_A_AR_FOUNDATION.md](TRACK_A_AR_FOUNDATION.md)
  - Scope: `app/src/main/java/com/arvr/app/ar/`, `app/src/test/java/com/arvr/app/ar/`, physical device verification.
- **Track B (Mir — Collaborator):** [TRACK_B_CATALOG_UI.md](TRACK_B_CATALOG_UI.md)
  - Scope: `app/src/main/java/com/arvr/app/model/`, `app/src/main/java/com/arvr/app/ui/`, `app/src/test/java/com/arvr/app/model/`, `app/src/test/java/com/arvr/app/ui/`.

### Phase Summary
1. **Phase 1 — Stabilize Core & Fixed GLB Sources**
   - Track A: Verify new anchor/drag/select foundation on physical phone; gather 5–10 tape-measured room photos or RGB-D subset.
   - Track B: Implement `RemoteMarketplaceModelProvider` for fixed GLB vendors + clean up `ModelPickerSheet` & HUD.
2. **Phase 2 — Depth Benchmark & Online Search**
   - Track A: Benchmark ARCore Depth API vs. `depth_anything_v2_small_float.tflite` with `DepthEvaluator`; lock live occlusion vs. offline 2–3 photo pipeline decision.
   - Track B: Add online search + real-world dimension normalization + download/error states.
3. **Phase 3 — Listing-to-3D Pipeline (Optional)**
   - Track A: Validate multi-object (4+) stability and metric scaling.
   - Track B: Integrate image-to-3D backend worker behind `ModelProvider`.
4. **Phase 4 — Integration & Release Prep**
   - Merge Track A (`track/ar-foundation`) and Track B (`track/catalog-ui`) into `main` via PRs.
   - Run `:app:testDebugUnitTest`, `:app:assembleDebug`, and on-device smoke walkthrough.

---

## Git Workflow
Follow `.agents/skills/git-workflow/SKILL.md` (`main`-central Full Mode):
- Central branch: `main`.
- Branch off `main`, rebase onto `origin/main`, open PRs into `main`.
- Agents never merge branches; humans merge PRs on GitHub.

## Verification Command
```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --no-daemon
```
