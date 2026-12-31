> **ARCHIVED (2026-12-30):** Superseded by [../../PLAN.md](../../PLAN.md) and [../../DECISIONS.md](../../DECISIONS.md) (#7). Do **not** execute tasks from this file; use the current Track 2 split in `PLAN.md`.

# Track B — Furniture Catalog, Online Search, 3D Sourcing & UI

**Owner:** Mir (Collaborator)  
**Branch:** `feat/catalog-ui` (branched from `main`, rebased onto `origin/main`, PRs into `main`)  
**Owned Directories:**
- `app/src/main/java/com/arvr/app/model/`
- `app/src/main/java/com/arvr/app/ui/`
- `app/src/test/java/com/arvr/app/model/`
- `app/src/test/java/com/arvr/app/ui/`

**Do Not Edit (Owned by Track A):**
- `app/src/main/java/com/arvr/app/ar/`
- `app/src/test/java/com/arvr/app/ar/`

---

## Shared Integration Contract
Both tracks integrate strictly through `ModelProvider` and `FurnitureModel` in `app/src/main/java/com/arvr/app/model/`.
Do not change those signatures without recording the change in `.agent-tasks/DECISIONS.md` and syncing with Track A.

**Important Workflow Rules:**
- Follow `.agents/skills/git-workflow/SKILL.md` (`main`-central Full Mode: branch off `main`, rebase onto `origin/main`, open PRs into `main`).
- Follow `.agents/skills/clean-code/SKILL.md`.
- Do not modify existing locked test assertions under `app/src/test/` or `app/src/androidTest/` without explicit approval.

---

## Phase 1: Fixed GLB Sources & UI Cleanup
- [ ] Implement `RemoteMarketplaceModelProvider` for **fixed GLB-supplying sources** first (e.g., Poly Haven, Khronos glTF Sample Assets, or a curated JSON catalog with local disk caching).
- [ ] Validate downloaded `.glb` payloads (`glTF` magic header, size cap, error handling).
- [ ] Clean up `ModelPickerSheet.kt` and HUD overlays (clearer visual hierarchy, thumbnails/labels, less clutter, disable or clearly mark inactive toggles such as ML depth).
- [ ] Add unit tests for catalog parsing, disk caching, and error states in `app/src/test/java/com/arvr/app/model/`.

**Phase 1 Exit Gate:** Picker loads at least 5 remote `.glb` furniture assets from fixed vendor sources with unit tests passing.

---

## Phase 2: Online Search & Metric Dimensions Metadata
- [ ] Add an online furniture search bar + category filter inside `ModelPickerSheet`.
- [ ] Parse real-world dimension metadata (width, height, depth in meters) so models normalize to accurate 1:1 scale for Track A.
- [ ] Surface download progress, error banners, and offline fallback cleanly in the UI.

**Phase 2 Exit Gate:** Searching returns real furniture listings with valid cached `.glb` assets normalized to metric units.

---

## Phase 3: Listing-to-3D Pipeline (Optional)
- [ ] Integrate an image-to-3D backend worker (e.g., TripoSR / Hunyuan3D / Meshy API) that converts 2D listing photos into cached `.glb` files behind the same `ModelProvider` interface.

**Phase 3 Exit Gate:** Listings without native `.glb` files can generate a scaled mesh and load into live AR.

---

## Verification Command
```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --no-daemon
```
