# ARVR Virtual Room Architecture & Execution Plan (Collaborative Draft)

> **Status:** **Locked Blueprint v1.0** (Converged after Round 1 Gemini Helium High, Round 2 Claude Opus 5.6 medium, Round 3 GPT 6.2 Astra medium — zero unresolved contradictions; awaiting owner go-ahead)
> **North-Star UX (Owner-Confirmed):** A user takes **only 2–5 pictures** of a room -> gets an editable virtual 3D version of the room -> places catalogue objects while moving/orbiting around comfortably in that space (no live phone holding required).
> **Owner-Confirmed Decisions:**
> 1. **Product pivot:** Primary experience is a camera-free, *Sims*-like 3D virtual room on Android. Live AR remains optional/secondary.
> 2. **Progression:** **Route B (Editable Parametric Room + Proxy Obstacles)** -> **Route A (2–5 Photo Multi-View Auto-Population Backend)**.
> 3. **Cost trade-off:** **Prefer false blocks / explicit uncertainty warnings over false fits** (a user buying a sofa that does not fit is far worse than a cautious warning).
> 4. **Goal:** Prioritize **effectiveness, geometric reliability, and industry-standard patterns** over rushing implementation time.

---

## 1. Architecture Overview (v1 — Lead Draft)

### 1.1 Reuse vs. Replace
- **Keep (~80% of repo):**
  - `app/src/main/java/com/arvr/app/model/`: `ModelProvider`, `RemoteMarketplaceModelProvider`, `GlbDiskCache`, `GlbHeader`, `ModelCredits`, 1:1 SI metric `.glb` units (`scaleToUnits = null`).
  - `app/src/main/java/com/arvr/app/ui/`: `ModelPickerSheet`, thumbnails, loading/error states, credits.
  - Filament rendering via `io.github.sceneview` (swap `ARSceneView` -> `Scene` with orbit/pan/zoom camera).
  - Pure JVM math under `ar/` (`PlaneMath`, `DepthEvaluator`).
- **Replace / Isolate:**
  - Primary room surface moves from live ARCore camera tracking -> **`RoomScene` data model** persisted locally as JSON (`room.json`) + optional imported visual mesh (`room_scan.glb`).
  - Live ARCore mode stays behind a separate mode switch (`RoomPlanMode` vs `LiveArMode`) so we never break existing hardware capability while building the virtual room.

### 1.2 Core Domain Schema (`com.arvr.app.room` — Proposed New Package)
```kotlin
data class Vec2m(val x: Float, val z: Float) // meters, Y-up floor plane
data class RoomOpening(val wallIndex: Int, val offsetMeters: Float, val widthMeters: Float, val heightMeters: Float, val sillHeightMeters: Float, val kind: OpeningKind)
data class ObstacleBox(val id: String, val label: String, val center: Vec2m, val widthMeters: Float, val depthMeters: Float, val heightMeters: Float, val yawDegrees: Float, val source: GeometrySource, val uncertaintyMeters: Float)
data class RoomScanArtifact(val glbPath: String, val scaleMetersPerUnit: Float, val alignmentTransform: FloatArray, val calibratedBy: String, val verificationErrorMeters: Float?)
data class RoomLayout(
    val id: String,
    val schemaVersion: Int = 1,
    val floorPolygon: List<Vec2m>,       // ordered CCW; v1 UI starts with rectangle, schema supports L-shapes
    val ceilingHeightMeters: Float,
    val openings: List<RoomOpening>,     // doors, windows
    val obstacles: List<ObstacleBox>,    // existing bed/desk/sofa/walls — editable!
    val placements: List<PlacedFurniture>, // catalogue items placed by user
    val unknownRegions: List<PolygonRegion>, // unseen / occluded / low-confidence zones (NEVER treated as free space)
    val scanArtifact: RoomScanArtifact?, // optional textured mesh from Route A backend
    val floorToleranceMeters: Float = 0.05f, // 5 cm conservative provisional margin
)
```
- **Why editable `ObstacleBox`es instead of a single fused `.glb`:** Users can nudge/resize/delete their real bed or desk inside the *Sims* viewport, and collision checks are exact, fast, conservative, and inspectable.

### 1.3 Two-Stage Pipeline (Route B -> Route A)
1. **Route B — Editable Parametric Room Shell & Manual Proxy Obstacles:**
   - Pure 3D `SceneView` `Scene` viewport with cutaway/back-face-culled walls (like *The Sims*) and orbit/pan/zoom camera.
   - Room setup wizard: enter `W × L × H`, mark doorway(s)/window(s), add/edit manual obstacle boxes (`bed`, `desk`, `sofa`, `radiator`).
   - Optionally import measurements from an AR ruler capture later, **always editable** before saving.
   - Full local persistence (`room.json` via kotlinx.serialization or org.json).
2. **Route A — Sparse-Photo Multi-View Auto-Population Backend:**
   - User captures **6–12 overlapping photos** sweeping the room (CameraX guided capture).
   - Python **FastAPI** GPU worker (owner's **RTX 5060 Laptop GPU** first; containerized for cloud GPU later) runs:
     - **VGGT** (or **MASt3R** as A/B benchmark candidate) -> camera poses + dense pointmaps + per-pixel confidence maps.
     - **Plane/Manhattan-world fitting** -> floor plane (`y = 0`), dominant wall polygon, ceiling height.
     - **3D object detection / open-vocab segmentation (e.g., GroundingDINO/SAM2 or oriented bounding box clustering)** -> proposes editable `ObstacleBox`es with explicit `uncertaintyMeters`!
     - **Optional textured mesh export** (`room_scan.glb`) decimated for Filament mobile rendering (visual backdrop only; **conservative proxy boxes drive fit/collision**).
     - **Scale calibration vs. independent verification:** Calibrate metric scale using one known reference (e.g., user-entered room width *or* standard doorway height/width), and **require a separate withheld measurement** (e.g., second wall or doorway) to report `verificationErrorMeters`. If missing or exceeded, mark room uncertainty high.
   - **Never silently overwrite manual edits:** Imported Route A suggestions land as `GeometrySource.AUTO_PROPOSED` with visible confidence/uncertainty coloring until the user confirms or adjusts them.

### 1.4 Collision, Clearance & Conservative Fit Semantics
- **3-state classification (strictly no collapsing `UNKNOWN` into `FREE`):**
  - `CLEAR`: Entire swept footprint (including `safetyMargin = uncertaintyMeters + modelTolerance`) stays inside `floorPolygon`, clears all `OPENING` swing arcs/doorways if flagged, and does not intersect any confirmed `ObstacleBox` or `unknownRegion`.
  - `CAUTION / UNCERTAIN`: Overlaps an `AUTO_PROPOSED` / high-uncertainty obstacle, touches an `unknownRegion`, or clears by `< 0.05 m` (5 cm provisional gap target). **Warn visibly; allow manual override only with explicit banner.**
  - `BLOCKED`: Intersects a wall boundary or confirmed `ObstacleBox` (hard-stop or red highlight + snap to last clear pose along swept segment).
- **Swept-path collision:** Sample/intersect the full 2D OBB/SAT motion segment from `prevPose -> nextPose` so fast drags never tunnel through thin walls/tables.
- **Exact mesh-derived footprint:** Compute each `.glb` furniture item's **real horizontal bounding box (width × depth × height in meters)** from glTF accessors at load time — replace hardcoded `0.35 m` radius!

### 1.5 Track Split (Conflict-Free Ownership)
- **Shared Contract:** `com.arvr.app.room.RoomLayout` schema + FastAPI OpenAPI JSON contract (frozen in `.agent-tasks/DECISIONS.md`).
- **Track A (Owner / AR & Geometry Backend):**
  - `com.arvr.app.room` core geometry, swept 2D OBB/SAT collision, glTF bounds extractor.
  - `services/room-recon/` Python FastAPI worker (VGGT vs MASt3R benchmark on `data/my_room/` + withheld tape measurements).
- **Track B (Mir / Android UI, Catalog & Viewport Polish):**
  - `com.arvr.app.model`: Poly Haven CC0 furniture catalog + real metric dimensions metadata + online search.
  - `com.arvr.app.ui`: *Sims*-style room editor wizard, orbit viewport HUD, obstacle box editor, visual `CLEAR` / `CAUTION` / `BLOCKED` tinting, doorway swing warnings.

### 1.6 Open Questions for Round 2 (Claude Opus 5.6) & Round 3 (GPT 6.2 Astra)
1. **Claude (`gh-worker`, Opus 5.6 medium):** Critique the architecture seams, `RoomLayout` schema completeness, Track A/B ownership boundaries, Android UX/SceneView `Scene` risks (cutaway walls, Filament lighting, undo/redo, persistence format), and Route A backend ergonomics (sync vs async job polling, offline mode, provenance pinning). **Append/revise directly below in a `## Round 2: Claude Opus 5.6 Review & Revisions` section.**
2. **Codex (`collision-audit`, GPT 6.2 Astra medium):** Critique the 3D geometry & math rigorously — coordinate conventions, glTF bounds vs rotated OBBs, continuous swept SAT collision, doorway/clearance modeling, scale calibration vs independent verification, VGGT/MASt3R failure modes (textureless walls, mirrors, glass, rolling shutter, low overlap), and quantitative pilot/acceptance gates (false-fit vs false-block metrics). **Append/revise directly below after Claude in a `## Round 3: GPT 6.2 Astra Geometric & Verification Review` section.**

---

## Round 2: Claude Opus 5.6 Review & Revisions
**Verdict:** Keep the editable parametric room as the product core. Change the default from "known unless marked unknown" to "unknown unless observed or attested". Without that change, a 2–5 photo room produces false fits.

**Input constraint (owner update):** The user takes **only 2–5 photos**. This replaces every "6–12 photos" reference in v1.

**Evidence labels:** `[repo]` = read in this repo. `[jar]` = read from the cached SceneView 4.30.0 / Filament 1.72.1 class signatures. `[web]` = search result, linked in 2.8. `[spike]` = not proven, must be tested. No code was run on a device for this review.

### 2.0 What 2–5 photos really means

| Fact | Design consequence |
|---|---|
| Large areas are never seen: behind furniture, behind the camera, at least part of one wall. | Most rooms arrive incomplete. Unknown is the default state, not an exception. |
| Overlap is thin. Two photos may share no usable texture. | Registration can fail outright. "Could not combine these photos" is a normal result with a retry path. |
| Furniture backs and depths are not visible. | A box from photos has a measured front and a **guessed depth**. The guess must be visible and must widen the box. |
| Image-only scale is ambiguous or weakly learned. | One user measurement is required. A second, withheld measurement is required for any `CLEAR` result. |
| Novel views of a sparse mesh show holes and smears. | Do not orbit around a reconstructed mesh. Orbit around the clean parametric shell. |

**Resulting UX:** 2–5 photos -> draft shell and boxes -> **one short review screen** -> furnish and orbit. The review screen asks for one wall length, one check length, and confirmation of guessed walls. A user may skip the check length, but the room then stays at `CAUTION`.

**Best cheap improvement:** Offer in-app capture that records ARCore camera pose and intrinsics with each of the 2–5 photos. The app already runs an ARCore session `[repo]`. This gives a metric baseline that gallery photos lack. Treat it as a scale **prior**, never as verification. Gallery import stays available with lower confidence.

### 2.1 Architecture seams and the SceneView viewport

**Feasible. Four v1 assumptions need correction.**

1. **Use `SceneView { }`, not `Scene { }`.** `Scene` is deprecated in 4.30 with the message "Use SceneView instead" `[jar]`.
2. **The app cannot open a camera-free room today.** `MainActivity.ArvrApp()` blocks all UI behind the camera permission and the ARCore check. `AndroidManifest.xml` also sets `android.hardware.camera.ar` to `required="true"` `[repo]`. A mode switch inside `ArExperience` is therefore not enough. Room mode must sit above both gates. Also check the merged manifest for a library-added ARCore `required` entry `[spike]`.
3. **"Keep ~80% of the repo" is too optimistic.** `model/` and the picker carry over well. `ArCoordinator` and `ARSceneHost` mix session, placement, depth, gestures and rendering in one 881-line file `[repo]`. Do not refactor them for reuse. Build the room editor beside them.
4. **`PlacementController` and `PlacedItem` are ARCore-bound.** `PlacedItem` holds an `Anchor` `[repo]`. Room mode needs its own state holder with no ARCore imports.

**Target dependency direction:** `room/` (pure Kotlin) <- `roomui/` (Compose + SceneView). `ar/` and `room/` never import each other. `RoomEditorState` owns an immutable `RoomLayout`. Filament nodes are only a projection of it.

| Risk | Decision |
|---|---|
| **Cutaway walls** | Build each wall as its own node. Hide it when the camera is on its outer side. Use a small angle hysteresis to stop flicker. Prefer this over back-face culling, because walls need thickness and openings. `MaterialInstance.setCullingMode` exists as a fallback `[jar]`. |
| **Openings** | Build a wall from box segments around each opening. Do not add mesh boolean operations. |
| **Hidden is not absent** | Cutaway changes visibility only. Collision always uses all walls. |
| **Orbit vs. drag** | Reuse the current overlay pattern from `ARSceneHost`. One arbiter owns all touches. Down on the **selected** item drags it. One finger elsewhere orbits. Two fingers pan and zoom. Rotation uses a HUD handle or ±15° buttons, not a twist that competes with zoom. The arbiter locks its choice at touch slop until all fingers lift. |
| **Camera control** | `CameraManipulator` is a public interface with `grabBegin/Update/End` and `scrollBegin/Update/End` `[jar]`. The arbiter can call it directly. Clamp pitch above the floor and clamp zoom. Confirm the screen-Y direction `[spike]`. |
| **Picking** | `CameraNode.screenPointToRay` exists `[jar]`. Intersect that ray with proxy boxes in `room/`. Do not use render-mesh hits for fit logic. |
| **Auto-framing** | Set `autoCenterContent = false` and `autoFitContent = false` explicitly. Content shifts would corrupt metre coordinates. Frame the camera with `fitDistanceForBounds` instead `[jar]`. |
| **Lighting** | Start with the bundled `neutral_ibl.ktx`, one directional light and `ContactShadow` `[jar]`. Walls do not cast shadows, so cutaway does not change the lighting. |
| **Lights inside GLBs** | `glam_velvet_sofa.glb` embeds a "Key Light" node `[repo]`. Each placed sofa may relight the room. Turn off imported lights through `ModelNode.getLightNodes()` `[spike]`. |
| **Two renderers** | Never compose `ARSceneView` and room `SceneView` together. Dispose of one before opening the other. |

**Gate before any wizard work (Spike S0, on a physical phone):** 4 cutaway walls, 1 opening, 10 placed models, orbit, drag, rotate, rotate the phone or background the app, and return. Proposed pass: no accidental orbit during 20 drags, no leaked engine after 10 mode switches, and p95 frame time under 33 ms.

### 2.2 `RoomLayout` schema

**Main defects in v1:**

- **`unknownRegions` fails open.** If the backend omits a region, the app treats it as free. Store **observed floor** instead, and derive unknown as `floorPolygon - observedFloor`.
- **`GeometrySource` mixes origin with trust.** `AUTO_PROPOSED` becomes meaningless after confirmation. Keep `source` and `review` as separate fields.
- **`wallIndex` breaks when a corner is added.** Use a stable wall ID.
- **`ObstacleBox` has no vertical position.** A wall shelf would block the floor beneath it.
- **`PlacedFurniture`, `PolygonRegion`, `OpeningKind` and `GeometrySource` are undefined.** The contract cannot be frozen yet.
- **`FloatArray` inside a data class compares by reference.** This breaks equality, undo de-duplication and tests.
- **`floorToleranceMeters = 0.05` is policy, not room data.** Move it to a versioned `FitPolicy`.

**Replacement contract (v1, freeze after Round 3 confirms the maths):**

```kotlin
@Serializable data class RoomLayout(
    val schemaVersion: Int,              // required, no default
    val id: String,
    val name: String,
    val revision: Long,                  // +1 per committed edit
    val corners: List<Corner>,           // CCW; Corner(id, x, z); UI is rectangle-only in v1
    val walls: List<Wall>,               // Wall(id, startCornerId, endCornerId, evidence)
    val ceilingHeight: Measured,
    val openings: List<Opening>,
    val obstacles: List<Obstacle>,
    val placements: List<Placement>,
    val observedFloor: List<Polygon>,    // empty = nothing is known to be free
    val scale: ScaleEvidence,
    val reconstruction: ReconstructionRef? = null,
)

@Serializable data class Evidence(
    val source: Source,                  // USER_MEASURED, PHOTO_OBSERVED, MODEL_INFERRED
    val review: Review,                  // PROPOSED, CONFIRMED
    val uncertaintyM: Float? = null,     // null = unknown, never zero
)
@Serializable data class Measured(val valueM: Float, val evidence: Evidence)

@Serializable data class Opening(
    val id: String, val wallId: String, val kind: OpeningKind,  // DOOR, WINDOW, PASSAGE
    val offsetM: Float, val widthM: Float, val sillM: Float, val heightM: Float,
    val swing: Swing? = null,            // hingeSide START|END, opensInto ROOM|OUTSIDE, maxAngleDeg
    val evidence: Evidence,
)
@Serializable data class Obstacle(
    val id: String, val label: String,
    val centerX: Float, val centerZ: Float, val yawDeg: Float,
    val widthM: Float, val depthM: Float,
    val bottomM: Float, val topM: Float, // height band above the floor
    val evidence: Evidence,
)
@Serializable data class Placement(
    val id: String, val modelId: String, // never store assetPath
    val x: Float, val z: Float, val elevationM: Float, val yawDeg: Float,
    val bounds: ModelBounds,             // min/max XYZ in model space, snapshot at placement
    val assetSha256: String,
)
@Serializable data class ScaleEvidence(
    val calibration: ReferenceLength?,   // sets the scale
    val verification: ReferenceLength?,  // independent, never used to set the scale
    val verificationErrorM: Float? = null,
)
```

**Rules that go with the schema:**

- **Units:** metres and degrees, Y-up, floor at `y = 0`. The `M` and `Deg` suffixes make this explicit. Round 3 must fix the yaw sign and wall-offset direction with worked numeric examples.
- **Height bands:** store one solid band per obstacle. A desk is solid from floor to top in v1. That gives a false block, which the owner prefers. Model knee space later as several boxes.
- **Doorway swing:** a missing `swing` on a `DOOR` means unknown. Block the worst-case swing on both hinges and report `CAUTION`.
- **Manual rooms:** a user who measures the room can attest "I added everything on the floor". That action sets `observedFloor` to the full polygon. Without it, a manual room also stays at `CAUTION`.
- **Bounds:** keep `min` and `max`, not only width and depth. Model origins are not centred. The bundled sofa spans X `-1.114..1.074` and Z `-0.628..0.395` `[repo]`. It is **2.19 m wide**, while the current overlap circle is 0.70 m wide.
- **Asset path:** remote paths are `file:` URIs into a cache directory `[repo]`. They are not stable identifiers. Resolve by `modelId`, then check the hash. A missing model keeps its bounds and renders as a grey box.
- **Scale:** room mode has no pinch-to-resize. A resized sofa is not the product being bought.

**Persistence:**

- **Use `kotlinx.serialization`.** Do not use `org.json`. This repo sets `unitTests.isReturnDefaultValues = true`, so stubbed `org.json` calls return defaults in JVM tests `[repo]`. Tests could pass without parsing anything. Pin the plugin to the Kotlin version, now `2.4.10`.
- **Write atomically** with a temporary file and rename. Save when a gesture ends, not on every frame.
- **Migrate on `JsonElement`** before decoding. Step one version at a time. Refuse a newer version and leave its file untouched. Add one golden JSON file per version.
- **Validate on load:** simple polygon, valid references, finite numbers and openings inside their walls.
- **Undo/redo stays out of the schema.** Keep up to 50 immutable `RoomLayout` snapshots in memory. One drag is one entry. Do not build a command framework.
- **Exclude rooms from cloud backup.** The manifest sets `allowBackup="true"` `[repo]`. Use `noBackupFilesDir`, or add backup exclusion rules.

### 2.3 Track A and Track B boundaries

**v1 is not conflict-free.** PR #8 is open and written by Mir. It edits `ARSceneHost.kt`, `MLDepthSource.kt`, `MainActivity.kt` and `app/build.gradle.kts` `[repo]`. The first two belong to Track A on paper. The last two have no clear owner. The room pivot needs both of the unowned files at once.

| Area | Owner | Rule |
|---|---|---|
| `room/` (schema, geometry, fit, undo, storage) | A | Pure Kotlin. No Compose, SceneView or ARCore imports. |
| `services/room-recon/` | A | Its only shared surface is the JSON contract. |
| `model/` (including `GlbBounds`) | B | **Move the bounds extractor from A to B.** It extends `GlbHeader`, which Mir owns. |
| `roomui/` (viewport, wizard, HUD, photo review) | B | Reads `RoomLayout` and sends edits. Contains no fit rules. |
| `ar/` | A | Frozen after PR #8, except for crash fixes. |
| `MainActivity.kt`, manifest, Gradle files | A, one small PR at a time | Announce before editing. |

**Merge order:**

1. Finish the PR #8 device check, then the owner merges it or explicitly parks it. Do not start the shell change first.
2. **PR-A0 (small):** app shell with room mode above the AR gates, manifest change, serialization plugin and an empty `roomui` entry point.
3. **PR-A1:** schema, validation, golden JSON files and a `FitEvaluator` interface with a conservative fake that returns `CAUTION`.
4. Tracks then run in parallel. Track B builds on the fake. Track A replaces it.

**Keep from PR #8:** the interpreter shutdown fix, loading states and memory mapping. **Do not carry forward** its 0.35 m circular outline into room mode.

**Process gap:** `.gitignore` ignores `.agent-tasks/*` except four named files `[repo]`. This plan is not one of them, so Mir cannot see it in Git. The locked contract must go into `DECISIONS.md`, or the lead must add this file to the exception list. `DECISIONS.md` sections 2 and 5 also conflict with current code or this pivot and need superseding notes.

### 2.4 Route A backend

**API: an async job from day one.** A phone screen can lock, and the GPU handles one job at a time. A synchronous request ties the result to a fragile connection.

| Call | Behaviour |
|---|---|
| `POST /v1/reconstructions` | Multipart: 2–5 photos, plus JSON for intrinsics, optional ARCore poses and the reference length. Needs an `Idempotency-Key`. Returns `202` and a job ID. |
| `GET /v1/reconstructions/{id}` | State, stage and typed error. Client polls every 2 s, then backs off. |
| `GET /v1/reconstructions/{id}/result` | A `RoomProposal`, **not** a `RoomLayout`. |
| `DELETE /v1/reconstructions/{id}` | Cancels, then deletes photos and results. Safe to repeat. |

- **States:** `QUEUED`, `RUNNING`, `SUCCEEDED`, `FAILED`, `CANCELLED`, `EXPIRED`.
- **Typed failures:** `TOO_FEW_USABLE_PHOTOS`, `PHOTOS_DO_NOT_OVERLAP`, `NO_FLOOR_FOUND`, `GPU_OUT_OF_MEMORY`, `INTERNAL`. Each maps to one user action.
- **Partial success is valid.** Return the registered photos, observed floor and visible walls. List the rejected photos.
- **Worker:** one FastAPI process, one GPU subprocess, queue length one, SQLite job table. Cancel by ending the subprocess, because a running CUDA call cannot be stopped cleanly from a thread. No Redis, Celery or Kubernetes.
- **Merge rule:** the app compares the proposal with the current revision. It never replaces a `CONFIRMED` element. The user accepts proposals one by one or all together, and can undo.
- **Offline:** Route B and all editing work with no server. Keep photos and the job ID locally, then resume polling at next launch. Defer `WorkManager`.

**Privacy and access:**

- Home photos show people, documents and valuables. Ask for consent and name the machine that receives them.
- Strip EXIF location on the phone. Send the needed intrinsics as separate fields.
- Delete server photos when the job ends. Expire results after 24 h. Never log image content.
- Use a per-device bearer token, a size cap, a pixel cap and image re-encoding on the server.
- Do not expose the laptop port to the internet. Android blocks plain HTTP by default at this target SDK, so plan for HTTPS. A private Tailscale network with HTTPS is the simplest pilot route.

**Model choice and licences** `[web]`:

| Candidate | Position |
|---|---|
| **MapAnything, Apache checkpoint** | **Test first.** Licensed Apache 2.0, predicts metric geometry, and accepts optional intrinsics and poses. That suits 2–5 photos with ARCore data. |
| **VGGT-1B-Commercial** | Test second. Commercial use is allowed under its own licence, and access is gated. The original VGGT-1B weights are non-commercial. Scale must come from the user. |
| **MASt3R** | **Benchmark only.** CC BY-NC-SA 4.0 plus training-data terms. It must not enter the shipped path. |

This is not legal advice. The owner must read each licence at the pinned revision.

**RTX 5060 Laptop reality:** the GPU has 8,151 MiB, and 2,799 MiB was already in use during this review. That leaves about 5.2 GiB on a normal desktop session. One third-party source reports a 9.4 GiB peak for VGGT at 3 frames `[web]`, and official figures were not confirmed. So fit is **unproven**, even at 2–5 photos. Load geometry and detection models one after another, never together. Close other GPU apps for benchmarks. Record peak VRAM, cold time and warm time for 2, 3, 4 and 5 photos. Publish no latency promise before that.

**Reproducibility:** pin the code commit, weight revision, weight SHA-256, Python lockfile and container digest. Follow the existing `RemoteModelSource` pattern, which already pins size, hash and licence `[repo]`. Return all of these in `ReconstructionRef`. Benchmark natively first, then add one CUDA container for the cloud move.

### 2.5 Prior art: adopt, defer, cut

**Adopt**

- **RoomPlan's shape, not its accuracy claims.** It returns surfaces and objects with category, dimensions, transform and confidence. Our schema follows that split. RoomPlan relies on a guided scan with LiDAR. We have 2–5 photos, so our confidence must be lower.
- **IFC's idea that an opening belongs to a wall.** Use only that idea.
- **Floor-plan editor habits:** wall-relative openings, typed dimensions, snapping, and numeric entry beside every drag handle.
- **Contract tests over generated code.** FastAPI publishes OpenAPI for free. Commit that file. Kotlin and Python both parse the same golden JSON files in tests.

**Defer:** textured mesh display, L-shaped room editing, several rooms, `WorkManager`, cloud GPU, glTF export with `extras`, category-shaped proxy models, and AR ruler import.

**Cut:** IFC support, a generated Kotlin client for four endpoints, custom glTF extensions, accounts and sync, physics, realtime job streams, and generated imagery that fills unseen areas. Invented geometry must never look like observed geometry.

### 2.6 Required edits for the Final Locked Plan

1. **Replace** "6–12 overlapping photos" in 1.3 with "2–5 photos, with optional ARCore pose and intrinsics".
2. **State the target flow:** photos -> draft -> short review -> furnish and orbit. Route B is the review and editing surface for Route A, not a separate product.
3. **Replace** `unknownRegions` with `observedFloor`. Derive unknown space. An empty list means nothing is known to be free.
4. **Replace** the 1.2 schema with the 2.2 contract. Freeze it only after Round 3 fixes signs and conventions.
5. **Tighten `CLEAR`.** It requires verified scale, confirmed walls nearby, observed floor under the full footprint, and no unresolved door swing. Anything else caps at `CAUTION`.
6. **Show guesses.** Inferred walls and guessed box depths use a distinct hatched style and a text label, not colour alone.
7. **Replace** `Scene` with `SceneView`. Disable auto-centre and auto-fit.
8. **Add Spike S0** as a hard gate before the wizard.
9. **Move room mode above** the camera and ARCore gates. Make AR hardware optional in the manifest.
10. **Specify one gesture arbiter** and remove scaling from room mode.
11. **Choose `kotlinx.serialization`**, atomic writes, stepwise migrations and in-memory undo. Remove the `org.json` option.
12. **Move the GLB bounds extractor** to Track B as `model/GlbBounds`. Apply node transforms and keep min/max.
13. **Adopt the 2.3 ownership table** and merge order. Resolve PR #8 first.
14. **Remove `room_scan.glb` from v1.** Keep an optional result reference for later. Sparse photos do not give an orbit-worthy mesh.
15. **Make the backend return `RoomProposal`** through the async job contract in 2.4.
16. **Reorder the model benchmark:** MapAnything Apache, then VGGT-1B-Commercial. MASt3R is a research baseline only.
17. **Stage Route A:** A1 = scale, floor, visible walls and observed floor. A2 = obstacle boxes. Start A2 only after A1 passes its gate.
18. **Add the privacy rules** from 2.4 before any photo leaves the phone.
19. **Publish the contract** in `DECISIONS.md` and supersede sections 2 and 5 there.

**Delivery order:** PR #8 decision -> S0 and PR-A0 -> schema -> Route B usable end to end -> Route A1 benchmark -> Route A1 in the app -> Route A2. The VRAM benchmark can start now, because it touches no app code.

### 2.7 Questions for Round 3 (GPT 6.2 Astra)

1. Define yaw sign, wall-offset direction and polygon winding, with numeric test vectors.
2. How should scale error, wall error and guessed box depth combine? A single flat margin is weak, because scale error grows with distance.
3. How is `observedFloor` computed from 2–5 views, so that floor hidden behind furniture is never marked observed?
4. What verification error should cap a room at `CAUTION`? Propose a value and a test set.
5. Is one withheld length enough when only two walls are visible? Consider lengths in two directions.
6. What minimum overlap and baseline should reject a photo set before upload?
7. Must `CLEAR` cover only the final pose, or also a path from the door? A sofa that fits but cannot enter is also a false fit. My advice: final pose in v1, with the limit stated in the UI.
8. Set gates for 2, 3, 4 and 5 photos **separately**. An average would hide failure at two photos.

### 2.8 Sources and limits

- Repo and dependency facts come from the local working tree, PR #8 and the cached 4.30.0 artifacts.
- Web facts come from search summaries. The licence files themselves were not opened: [VGGT-1B-Commercial](https://huggingface.co/facebook/VGGT-1B-Commercial), [third-party VGGT-1B packaging](https://huggingface.co/oxide-lab/VGGT-1B) (likely origin of the 9.4 GiB figure, page not opened), [MASt3R](https://github.com/naver/mast3r), [MapAnything Apache](https://huggingface.co/facebook/map-anything-apache), [MapAnything paper](https://arxiv.org/abs/2509.13414), [RoomPlan `CapturedRoom`](https://developer.apple.com/documentation/roomplan/capturedroom).
- Frame-time, gesture and retention numbers are proposals, not measurements.

---

## Round 3: GPT 6.2 Astra Geometric & Verification Review
**Decision.** Ship an orbitable draft from 2–5 photos. Let users furnish it immediately, including when verification fails. Reserve “CLEAR at this location” for a particular product, room revision, pose and evidence set. Display “Delivery path unchecked” beside that result. A successful drag certifies only its modeled motion. Never infer entry through the door, stairwell, packaging clearance or permissible tilt from final-pose clearance.

**Repository boundary.** In `app/src/main/java/com/arvr/app/ar/`, `PlaneMath.screenPointToRay` unprojects display coordinates. `ARSceneHost.drag` converts hits through the anchor inverse. `refreshOverlaps` uses a scaled 0.35 m radius. `KeyframeDepth.isFootprintClear` samples an image neighborhood. `DepthEvaluator.inverseDepthToRelativeDepth` explicitly returns relative depth. None establishes metric free volume. In sibling `model/`, `GlbHeader.validate` checks the container and `ModelRepository.loadModel` loads an instance. Add independent scene-geometry validation before approving catalogue bounds.

### 3.1 Freeze frame fixtures before sharing geometry (2.7 Q1)

Use column vectors. Write T_AB for a transform from B into A. Camera optical axes point right, down and forward. Undistort sensor pixels using their own intrinsics. For axial depth d, p_O = d K⁻¹[u,v,1]ᵀ. For range, normalize the ray first. With ARCore physical camera-to-world pose, p_W = T_WC diag(1,−1,−1,1) p_O in homogeneous coordinates. Identity camera maps optical (1,2,3) to world (1,−2,−3). Undo image crop, EXIF rotation and model resize before using sensor K. Record exposure timestamp, pose direction, depth convention and image transform per view. Invert world-to-camera extrinsics once. Normalize arbitrary reconstruction units with one fitted similarity before room tests. Never scale metric ARCore translations twice.

Choose origin o on the floor at a stable reference corner. Let y be upward gravity opposition, x the normalized first wall projected horizontally, z=x×y. B=[x y z] must satisfy BᵀB=I and det B=+1. Then p_R=Bᵀ(p_W−o), p_W=o+B p_R. Reject degenerate axes and inconsistent floor residuals. A reflected fit reverses hinges. Missing gravity leaves vertical scale checks and shelf clearance unresolved.

glTF locals use metres, right-handed Y-up. Compose child-to-room as T_RP M_parent … M_child. Store active Hamilton quaternions (x,y,z,w), normalize, compose parent⊗child. q and −q represent one orientation. Positive yaw θ sends +X toward −Z; q=(0,sin(θ/2),0,cos(θ/2)). At +90°, local (1,0,0) at pivot (2,0,3) lands at (2,0,2). Inverse placement sends room points back to glTF root coordinates. Use radians internally and persist degrees.

Define CCW in top-view chart (x,−z), with +X right. Outer rings have negative signed shoelace area in stored (x,z); holes have positive area. Example outer corners (0,0),(4,0),(4,−3),(0,−3) give −12 m². For wall start a, end b, t=(b−a)/length, inward n=(t.z,−t.x). Offset 1 m on the first edge gives (1,0); width 0.9 ends at (1.9,0). Build inward-facing triangles [bottomStart,topStart,bottomEnd] on that edge (up×t). Reversing endpoints requires offset′=length−offset−width and swapping hinge labels. Reject self-intersections, zero edges, invalid holes and ambiguous winding before collision.

### 3.2 Certify visibility locally (2.7 Q3)

Initialize every cell UNKNOWN. Keep signed shell provenance and per-height free evidence. Proposed pilot grid: 20 mm cubes, conservative whole-cell coverage. For each registered view project the entire cube through its calibrated frustum. Require positive camera depth, valid pixels and complete coverage after accounting for pose and pixel uncertainty. For every covered pixel require the farthest cube depth below the nearest plausible opaque first return. Shorten rays by the depth-error bound. Stop at silhouettes, masked glass, mirrors, people, invalid depth or conflicting foreground. Never carve beyond a first hit. A center-ray pass cannot certify corners.

For floor support, require visible floor-class first hits in two translated views. Require the entire floor tile within their eroded floor masks and within 20 mm of the fitted plane after uncertainty. For free volume, require two qualifying viewing cones per cube, valid parallax and consistent projected first surfaces (pilot residual ≤2 px at 1024 px long edge). Learn confidence cutoffs separately per checkpoint, range and photo count on development rooms. Demand a held-out lower 95% bound ≥99% for correct free labels at independent sampled sites; disable unsupported bins. Raw network confidence has no common probability scale. Reject conflicting measurements even when both scores pass.

Union certified floor tiles into observedFloor without bridging holes. Derive unknown floor as shell minus that union. Certify the entire object envelope separately against free-volume evidence above support. Keep the slab touching the floor as a boundary case: certify free interior above the supported face using floor-hit intervals. A bed front terminates rays; unseen space behind it stays unknown even if another view sees adjacent floor. A shelf above visible floor can still block a tall cabinet. Retain measured exterior as forbidden; inferred closure gives a display boundary only. Clip evidence to the candidate interior. Never extrapolate through open doors or assume missing walls complete a rectangle. Allow local, height-specific manual measurements; a floor-only attestation cannot certify overhead clearance.

### 3.3 Metric verification and error budget (2.7 Q2, Q4, Q5)

For reference reconstruction length a and actual tape length A, s=A/a. Rechecking the door gives |sa−A|=0 for every positive a, including a biased estimate. A nominal door size cannot calibrate a particular door. With absolute bounds δA,δa, enclose scale in [(A−δA)/(a+δa),(A+δA)/(a−δa)]; require positive denominators. Set e=max(|s_low/s−1|,|s_high/s−1|). A 2% error over 4 m consumes 80 mm before fitting uncertainties.

Withhold at least two independent horizontal tape spans across the placement region, with acute axis separation ≥60°. Use independent endpoints and separate observations. Never tune pose, scale or model selection with these checks. One transverse check can miss stretch along its perpendicular. For each withheld pair require |s b−L| plus bounded tape and endpoint error ≤ min(0.03 m,0.02 L), provisionally. Require an independent vertical check wherever headroom, tabletop, shelf or lintel controls fit. Neither two lengths nor a vertical check rules out shear or remote warp. Require locally bounded registration residuals and distributed support across the query; otherwise cap at CAUTION. Photos alone can produce the full editing experience. Measurements unlock confidence.

For each separating direction add bounded errors: relative scale eD, local surface position, pose translation, angular displacement, catalogue dimensional error and operational clearance (pilot 50 mm horizontally). Use D as the separation of reconstructed features sharing one scale; for independent frames sum lever arms to their registration origins. Do not charge shared translation twice. Rotate an uncertain feature of radius r by at most α: add 2r sin(min(α,π)/2). Treat guessed depth as a one-sided interval from the observed face. Reserve its entire possible extent; an unbounded back face leaves the shadow UNKNOWN to the shell. Apply the same bound construction vertically with measured support contact exempt. Sum worst-case bounds unless dependence justifies a tighter joint bound. Verification residual alone is no global error bound.

### 3.4 Placement, door sectors and swept motion (2.7 Q7)

Use Double predicates with outward-rounded intervals; numerical ambiguity yields CAUTION. Represent each upright solid by a footprint and closed [bottom,top] interval. Compare bands only when intervals overlap after vertical inflation. Treat intentional floor support separately. Split measured desks into legs and tabletop; retain a floor-to-top envelope when knee space lacks evidence. Model shelves and brackets separately or bound their union. Apply to existing placements, skirting, ceilings and wall openings.

For two rectangles test unit axes from both boxes. On axis n, radius h=Σᵢ halfExtentᵢ |axisᵢ·n|. Intersection requires |(cA−cB)·n|≤hA+hB on every axis. For fixed yaw and linear displacement v, intersect [0,1] with all time slabs −h≤d+t(v·n)≤h. A zero-speed axis either rejects the whole interval or imposes no limit. Include the vertical slab for changing elevation. This is exact continuous SAT for translating prisms. Touch counts as contact. For true circular clearance use configuration obstacle B⊕(−A)⊕disk(m) and intersect the pivot segment with its rounded boundary/interior. Simply adding m to SAT radii gives a conservative polygonal bound, not exact Euclidean clearance.

During combined drag and yaw, split the actual unwrapped rotation trajectory. Over a subinterval of angular width Δ≤π, freeze yaw at its midpoint. Sweep the translated proxy at this yaw with additional disk radius 2r sin(Δ/4), using the furthest vertex from the **pivot**. A disjoint bound proves the interval safe. Otherwise bisect, test actual poses for contact, and stop at 1 mm angular-displacement bound or 20 levels. Unresolved intervals yield CAUTION and stop certified motion at the last proven prefix. Endpoint sampling alone tunnels. Never silently choose the short arc for an intentionally long rotation.

For an L-room, require full swept-envelope containment in the inward-offset polygon including holes. Compute polygon difference against admissible floor and test boundary contact explicitly. Corner inclusion misses a crossing of the reentrant notch. Apply uncertainty and clearance once per pair through Minkowski dilation or room erosion. For a hinged leaf reserve the union of rotated leaf rectangles across its physical angle interval and vertical band. For a thin leaf this is a radius-width sector. Dilate by thickness, handle protrusion and hinge uncertainty for a conservative proxy. Tessellated arcs must circumscribe or add chord sagitta R(1−cos(Δ/2)). Unknown handing reserves the union over feasible hinges, directions and angles; overlap yields CAUTION. Include jambs, sill and lintel. Distinguish confirmed solid penetration (BLOCKED), possible penetration or short clearance (CAUTION), and fully certified separation (CLEAR).

Traverse every instance in the rendered glTF scene. Compose each node matrix or T·R·S down its parent chain. Transform all eight primitive POSITION accessor-box corners, then union in model-root space. This encloses static geometry; exact tight extrema require transformed referenced vertices. Decode sparse/compressed data or reject unsupported assets. Require validated pose-specific bounds or a conservative envelope for skins, morphs and animation. Verify real product dimensions and variant against catalogue evidence; SI metadata alone cannot verify physical size. Persist asset hash and root min/max. Compute local center (min+max)/2; rotate that offset about the render pivot. Set pivot height to supportY−minY for upright placement. Never recenter just the collider. Test negative node scale, instancing, nested rotations and asymmetric origins. [glTF specification](https://registry.khronos.org/glTF/specs/2.0/glTF-2.0.html)

### 3.5 Capture gates (2.7 Q6)

Use 2–5 retained photos. Guide a sideways step of roughly 0.3–0.8 m while keeping the same furniture and floor seam visible. Prompt for an oblique view of the intended placement area. Before upload build a connected graph of usable pairs. Proposed edge gates at 1024 px: ≥50% estimated common image area, ≥40 geometric inliers spanning ≥6 of 12 image tiles in each view, median triangulation angle ≥3°, positive depths and median reprojection error ≤2 px. Estimate overlap from supported correspondence coverage; a planar homography alone cannot establish depth. Require translated pose support or nondegenerate two-view geometry; reject pure rotation even at 100% overlap. A baseline b at range Z gives approximate angle atan(b/Z) for lateral motion. A metric baseline alone cannot establish parallax. Replace a failed view within the five-photo cap; permit local draft editing after failure.

White walls lack correspondence: include floor seams, door trim and textured static objects. Repetitive patterns require cross-view consistency. Mask mirrors and glass plus uncertain edges in every view; photograph side-on context or leave masked volume unknown. Pause before shutter; reject motion with predicted exposure smear >1 px or rolling-readout displacement >2 px at analysis resolution. Use synchronized gyro and calibrated timing where available; otherwise reject visible skew or row-dependent residuals. Lock physical lens and zoom. Record actual intrinsics, crop, distortion and orientation per image; reject unsupported gallery calibration for certification. Wide-angle distortion biases wall angles near image edges. Metric priors, inferred pointmaps and dense matches can all agree on a plausible wrong room. Apply identical geometric gates to all candidates. [MapAnything](https://github.com/facebookresearch/map-anything), [VGGT](https://github.com/facebookresearch/vggt), [MASt3R](https://github.com/naver/mast3r)

### 3.6 Pilot, acceptance and stop rules (2.7 Q4, Q8)

All thresholds above and below are proposed gates. No reconstruction, physical measurement or device accuracy experiment ran during this review.

| Retained photos | Minimum qualifying registration edges | Minimum CLEAR yield on independently confirmed, adequately measured safe placements |
|---|---:|---:|
| 2 | 1 | 20% |
| 3 | 2, connected | 30% |
| 4 | 3, connected | 40% |
| 5 | 4, connected | 50% |

Measure yield over all submitted eligible trials, including failed registrations. Count rejected photos separately; score the retained count and report attrition by submitted count. Each row independently requires **zero observed false fits among CLEAR** and ≤10% hard BLOCKED decisions among physically safe trials. Report CAUTION separately, including on unsafe trials. Label truth by independent tape/laser survey of actual solids, gaps, pivot, height bands and door reach. Include measurement intervals. Exclude indeterminate truth from scored denominators and publish its count. Freeze policies on development rooms, then hold out entire rooms, products and camera sessions. Stratify borderline gaps above/below the margin, hidden shelves, mirrors, L-rooms and wrong catalogue dimensions. Include unmeasured photo-only trials; require zero CLEAR where scale checks are missing.

For a one-sided 95% false-fit upper bound below 1%, require ≥299 independent CLEAR trials with zero errors **per row** (upper bound 1−0.05^(1/n)). Use one prespecified independent room-level trial per room per row for this claim. Repeated poses in one room do not increase independent n. Report room-cluster intervals for exploratory repeated trials. Zero observed errors cannot establish zero population risk. Stop the affected certification tier on its first false CLEAR. Diagnose and rerun on fresh held-out rooms. Missed yield, insufficient sample size or excessive false blocks keeps that tier in preview with uncertainty labels.

Use exact synthetic scenes with ray-traced ground truth. Run ≥10,000 seeded motion pairs against an independent interval/subdivision oracle; count ambiguous oracle cases separately. Require zero certified sweeps with oracle contact. Include submillimetre walls between frames, simultaneous yaw/translation, offset pivots, tangencies, vertical separation, reentrant corners and door arc tips. Check rigid-transform invariance, q/−q equivalence, reversal of a fixed trajectory, and monotonicity under increasing uncertainty or removing evidence. A reflected camera fixture must fail. A pure pan, hidden bed-back and floating shelf must never yield unearned free volume. Replay all three pairs and the triple from the three JPEGs in `data/my_room/`. Record masks, poses, residuals, bounds, peak VRAM and outcomes. This fixture supplies no four/five-photo trial or independent room replicate. Acquire separate tape-surveyed rooms for all rows. OOM, invalid bounds or disconnected evidence must preserve an editable draft and expose the failure.

### 3.7 Disposition of every Round 2 edit

| §2.6 | Verdict | Locked-plan instruction |
|---:|---|---|
| 1 | Accept | Cap retained photos at five; keep pose and intrinsics per image. |
| 2 | Accept | Make photo draft, review and orbit one flow. |
| 3 | Modify | Store floor support and height-resolved visibility with provenance. |
| 4 | Modify | Add frame contract, validity bounds, multiple withheld checks and local evidence revisions. |
| 5 | Modify | Certify the entire volume and drag path; label delivery separately. |
| 6 | Accept | Hatch guesses and explain the missing observation. |
| 7 | Accept | Preserve metre coordinates; frame the camera independently. |
| 8 | Accept | Verify gestures, lifecycle and rendering on hardware before wizard integration. |
| 9 | Accept | Launch saved-room editing without camera permission or AR hardware. |
| 10 | Accept | Use one gesture owner and fixed product dimensions. |
| 11 | Accept | Validate before atomic persistence; migrate evidence conservatively. |
| 12 | Modify | Track B owns extraction; Track A consumes validated pivot-aware bounds and product tolerance. |
| 13 | Accept | Keep §2.3 ownership and PR sequencing. |
| 14 | Accept | Orbit the parametric shell in v1. |
| 15 | Modify | Return per-view rejection, evidence masks, spatial error bounds and frame metadata with each proposal. |
| 16 | Accept | Benchmark in the proposed order; pin checkpoint terms before deployment. |
| 17 | Modify | A1 can ship editable drafts. Enable CLEAR only after volume or scoped manual evidence passes §3.6. |
| 18 | Accept | Run consent and privacy controls before upload. |
| 19 | Accept | Lead publishes these conventions and golden fixtures with the locked contract. |

Lock §§3.1–3.6 as additional edits. Invalidate dependent certificates after geometry, scale, policy, asset or evidence changes. Preserve each reason for CAUTION so the user knows which measurement can resolve it.

---

## Final Locked Plan (Synthesis)

> **Convergence:** All 19 edits from Round 2 (§2.6) are **Accepted (13)** or **Sharpened (6)** by Round 3 (§3.7). Zero unresolved contradictions remain. Thresholds marked *provisional* await held-out tape-surveyed room trials.

### 1. Locked Architecture & UX Flow
1. **Single end-to-end flow:** **2–5 photos** (with optional ARCore pose + intrinsics prior) -> **Route A async draft** (`RoomProposal`) -> **one short editable review screen** (Route B parametric shell + editable proxy boxes) -> **camera-free *Sims*-style orbit/furnish viewport** (`SceneView { }`, NOT deprecated `Scene`).
2. **Never block furnishing:** Photos alone always yield an editable, orbitable draft capped at `CAUTION` until verified.
3. **Never fake certainty:** Store **`observedFloor` + height-resolved free-volume evidence**, deriving `UNKNOWN` as the complement. `CLEAR` is emitted only for a specific product, room revision, pose, and evidence set with verified metric scale (two independent withheld horizontal lengths >=60° apart + vertical check where height matters). Always display **"Delivery path unchecked"** beside `CLEAR`.
4. **Coordinate & geometry contract (§3.1, §3.4):** Right-handed Y-up metres, CCW outer rings in `(x, -z)`, active Hamilton quaternions, positive yaw sending `+X -> -Z`, Double precision + outward-rounded intervals, continuous swept 2D SAT + angular bisection for drag/yaw, height-banded solids, and worst-case doorway swing sectors when handing is unknown.
5. **Rendering invariants (§2.1):** Room mode sits **above** camera permission and ARCore gates (`android.hardware.camera.ar` `required="false"`). One touch arbiter (drag selected item, orbit elsewhere, pan/zoom two-finger, HUD handle/buttons for yaw; no pinch-to-resize). Per-wall cutaway with angle hysteresis (collision always uses all walls). `autoCenterContent = false`, `autoFitContent = false`. Disable embedded glTF lights (e.g., `glam_velvet_sofa.glb` `"Key Light"`).
6. **Persistence & contracts (§2.2):** `kotlinx.serialization` (never `org.json`), `noBackupFilesDir`, atomic temp+rename writes, stepwise `JsonElement` migrations with golden JSON files, 50-snapshot in-memory undo/redo. Split `Evidence(source, review, uncertaintyM?)`. Use stable `wallId` and `modelId` + `assetSha256` (never cache `file:` URIs).

### 2. Locked Ownership & Sequencing
- **Track A (Owner / `gh-worker`):** `room/` (pure Kotlin schema, geometry, swept SAT, persistence), `services/room-recon/` (FastAPI async GPU job + SQLite queue + OpenAPI + privacy/EXIF-strip/Tailscale HTTPS), `MainActivity`/manifest/Gradle (small announced PRs). `ar/` frozen after PR #8 except crash fixes.
- **Track B (Mir):** `model/` (including `GlbBounds` with full scene-graph transforms & min/max), `roomui/` (viewport, wizard, review UI, hatched uncertainty styling, `CLEAR`/`CAUTION`/`BLOCKED` HUD).

**Execution Order (Gated):**
1. **Resolve PR #8** (phone test -> merge or park).
2. **Parallel immediately (zero app conflict):** Run RTX 5060 **VRAM + latency benchmark** on `data/my_room/` (2 and 3 photos) for **MapAnything (Apache-2.0)** first, **VGGT-1B-Commercial** second, **MASt3R** benchmark-only. Verify exact checkpoint licence files before pinning.
3. **Spike S0 (hard phone gate):** 4 cutaway walls, 1 opening, 10 models, orbit/drag/rotate/background/resume (0 accidental orbits in 20 drags, 0 leaked engines in 10 switches, p95 < 33 ms).
4. **PR-A0 (shell):** Room mode above AR/camera gates, manifest optional ARCore, `kotlinx.serialization` plugin.
5. **PR-A1 (contract):** Frozen `RoomLayout` schema, validation, golden JSON fixtures, `FitEvaluator` interface with conservative `CAUTION` fake. **Publish contract into `.agent-tasks/DECISIONS.md`** (superseding sections 2 & 5) so Mir sees it in Git.
6. **Parallel build:** Track B builds `GlbBounds` + `roomui/` against `FitEvaluator` fake; Track A builds exact swept SAT + visibility certifier + `services/room-recon/` A1 (floor/walls/observedFloor/scale).
7. **Pilot gate (§3.6):** Tape-surveyed held-out rooms for 2, 3, 4, and 5 retained photos separately. Target: **0 observed false fits on `CLEAR`**, <=10% hard `BLOCKED` on safe placements, minimum `CLEAR` yield 20%/30%/40%/50%. Start **A2 (auto obstacle boxes)** only after A1 passes.

### 3. Explicit Non-Goals (Deferred / Cut)
- **Deferred:** Textured `room_scan.glb` display, L-room UI editing, multi-room, `WorkManager`, cloud GPU, category-shaped proxy meshes, AR ruler import, AI chat planner.
- **Cut:** IFC export/import, generated Kotlin OpenAPI client, accounts/sync, physics engine, generative fill for unseen areas, pinch-to-resize in room mode.

### 4. Immediate Verification Note
- This file is currently gitignored under `.agent-tasks/*`. Before Mir starts Track B work against it, either publish the locked contract into `.agent-tasks/DECISIONS.md` or add `!.agent-tasks/VIRTUAL_ROOM_PLAN.md` to `.gitignore` with owner approval.
