# Architectural & Technical Decisions

## 1. Node & Anchor Lifecycle Separation
- **Decision**: In `ARSceneHost.kt`, nodes are keyed by stable `PlacedItem.id` instead of `item.anchor`. The 3D model instance loader (`rememberModelInstance`) is executed outside `AnchorNode`.
- **Rationale**: Re-anchoring occurs at 60Hz during touch drag. Keying by anchor caused Compose to unmount and remount `ModelNode` every frame, asynchronously reloading the 3D model and causing it to vanish while dragging.

## 2. Industry Standard Instant Placement for Non-ToF Devices
- **Decision**: Enable `config.instantPlacementMode = Config.InstantPlacementMode.LOCAL_Y_UP` in ARCore session configuration and use a multi-tier fallback hit-testing sequence (`Plane (Polygon)` -> `Plane (Extent)` -> `InstantPlacementPoint` -> `DepthPoint`).
- **Rationale**: Non-ToF smartphones (e.g. standard Android devices without LiDAR/ToF hardware) require instant estimated plane anchors that ARCore refines over time as motion parallax data accumulates, matching the UX of IKEA Place and Wayfair.

## 3. Scale Preservation
- **Decision**: Preserve GLTF 1:1 SI metric units (`scaleToUnits = null`) and allow user scaling only via relative pinch factors (`model.defaultScale`).

## 4. Sole ML Keyframe Depth Route & On-Device Collision (Active)
- **Decision**: Drop ARCore Depth API dependency; use bundled `depth_anything_v2_small_float.tflite` with raw `[0, 1]` input (graph already bakes ImageNet normalization; verified on NYU Depth v2: `AbsRel = 0.069`, `delta1 = 94.7%`). Run on-demand keyframe capture with 4-thread XNNPACK CPU inference (GPU delegate deferred pending `CompatibilityList` hardware checks). Enforce read-only surface-gradient floor detection (`FloorDetectionResult`) for on-device tap/drag obstacle collision.

## 5. Multi-Angle True 3D Room Mesh Backend (Deferred)
- **Decision**: Defer desktop/cloud multi-angle 3D reconstruction (e.g., VGGT / MASt3R / DUSt3R FastAPI GPU worker returning a metric room `.glb` collision + occlusion mesh) until the standalone Android single-keyframe version works stably on hardware.
- **Rationale**: Keeps v1 self-contained on Android without server setup, network latency, or GPU deployment dependencies. Revisit once Track A placement/collision and Track B catalog/search are stable.

## 6. Fetch Before Placement for Remote Models
- **Decision**: `ModelProvider` and `FurnitureModel` signatures are unchanged, but `assetPath` may now be a `file:` URI into the download cache. That file exists only after `ModelProvider.fetch(id)` succeeds, so a model becomes active for placement only after its fetch returns.
- **Requires (Track A)**: `ARSceneHost.kt` must load models with `rememberModelInstance(modelLoader, fileLocation = item.model.assetPath)`. (Satisfied in `ARSceneHost.kt:590` via PR #3.)

## 7. Pivot to Camera-Free 2–5 Photo Virtual Room (Supersedes #2 and #5)
- **Decision**: Primary UX pivots from live ARCore camera placement to a *Sims*-like camera-free 3D virtual room (`SceneView { }`, not deprecated `Scene`) built from **2–5 photos** -> editable draft (`RoomProposal`) -> short review screen -> orbit/furnish. Live AR (`ar/`) is frozen as a secondary/optional mode (PR #8 parked).
- **Cost trade-off**: Prefer false blocks / explicit `CAUTION` warnings over false fits. Derive `UNKNOWN` as the complement of `observedFloor` + height-resolved free-volume evidence.
- **Full locked plan**: See [VIRTUAL_ROOM_PLAN.md](VIRTUAL_ROOM_PLAN.md) (3-model consensus: Gemini Helium High, Claude Opus 5.6, GPT 6.2 Astra).
- **Note**: Decision #2 (Instant Placement) and Decision #5 (deferred multi-angle backend) are superseded by this pivot.
