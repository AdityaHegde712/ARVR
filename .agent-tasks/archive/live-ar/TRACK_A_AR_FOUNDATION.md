> **ARCHIVED (2026-12-30):** Superseded by [../../PLAN.md](../../PLAN.md) and [../../DECISIONS.md](../../DECISIONS.md) (#7). Live AR is frozen; do **not** execute tasks from this file.

# Track A — AR Foundation, Anchor Stability & Depth Ground Truth

**Owner:** Aditya (Repo Owner)  
**Branch:** `feat/ar-foundation` (branched from `main`, rebased onto `origin/main`, PRs into `main`)  
**Owned Directories:**
- `app/src/main/java/com/arvr/app/ar/`
- `app/src/test/java/com/arvr/app/ar/`

**Do Not Edit (Owned by Track B):**
- `app/src/main/java/com/arvr/app/model/`
- `app/src/main/java/com/arvr/app/ui/`

---

## Shared Integration Contract
Both tracks integrate strictly through `ModelProvider` and `FurnitureModel` in `app/src/main/java/com/arvr/app/model/`.
Do not change those signatures without recording the change in `.agent-tasks/DECISIONS.md` and syncing with Track B.

---

## Phase 1: Anchor & Drag Verification on Hardware
- [ ] Install the fresh debug APK built from `main` (`app/build/outputs/apk/debug/app-debug.apk`).
- [ ] Wait for a horizontal upward-facing floor plane to render.
- [ ] Place 2 copies of the same chair side by side; verify consistent Y-up orientation and 1:1 scale.
- [ ] Leave phone still and walk around; verify placed models do not drift.
- [ ] Test tap-to-select on an existing chair (must select, not spawn a duplicate).
- [ ] Test single-finger drag along the locked horizontal plane (`localX`, `localZ` inside stable `AnchorNode`).
- [ ] Log any remaining drift/scale/orientation defects and patch inside `ar/`.
- [ ] Collect 5–10 room photos with tape-measured distances (or pick a small NYU Depth v2 / DIODE subset) as ground truth for `DepthEvaluator`.

**Phase 1 Exit Gate:** Placed objects stay stationary, upright, consistently sized, selectable, and draggable on a real Android device.

---

## Phase 2: Depth Ground-Truth Benchmark & Pipeline Decision
- [ ] Run `DepthEvaluator` (`absRel`, `rmse`, `delta1`, median-scale alignment) comparing ARCore Depth API vs. `depth_anything_v2_small_float.tflite` against ground truth.
- [ ] Decide and record in `.agent-tasks/DECISIONS.md`:
  - Option 1: Keep ARCore Depth API only for live occlusion.
  - Option 2: Wire TFLite into an actual depth texture or offline 2–3 photo room matrix pipeline.
- [ ] After owner explicitly approves, retire ineffective mock depth-sensing unit tests once covered by ground-truth tests.

**Phase 2 Exit Gate:** Depth pipeline decision is backed by recorded `DepthEvaluator` metrics.

---

## Phase 3: Multi-Object Stability & Scale Verification
- [ ] Validate metric scaling across 4+ placed remote `.glb` models from Track B simultaneously.
- [ ] Add optional footprint/bounding-box overlay or collision check if needed.

---

## Verification Command
```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --no-daemon
```
