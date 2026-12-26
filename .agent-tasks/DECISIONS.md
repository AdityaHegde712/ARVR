# Architectural & Technical Decisions

## 1. Node & Anchor Lifecycle Separation
- **Decision**: In `ARSceneHost.kt`, nodes are keyed by stable `PlacedItem.id` instead of `item.anchor`. The 3D model instance loader (`rememberModelInstance`) is executed outside `AnchorNode`.
- **Rationale**: Re-anchoring occurs at 60Hz during touch drag. Keying by anchor caused Compose to unmount and remount `ModelNode` every frame, asynchronously reloading the 3D model and causing it to vanish while dragging.

## 2. Industry Standard Instant Placement for Non-ToF Devices
- **Decision**: Enable `config.instantPlacementMode = Config.InstantPlacementMode.LOCAL_Y_UP` in ARCore session configuration and use a multi-tier fallback hit-testing sequence (`Plane (Polygon)` -> `Plane (Extent)` -> `InstantPlacementPoint` -> `DepthPoint`).
- **Rationale**: Non-ToF smartphones (e.g. standard Android devices without LiDAR/ToF hardware) require instant estimated plane anchors that ARCore refines over time as motion parallax data accumulates, matching the UX of IKEA Place and Wayfair.

## 3. Scale Preservation
- **Decision**: Preserve GLTF 1:1 SI metric units (`scaleToUnits = null`) and allow user scaling only via relative pinch factors (`model.defaultScale`).
