# iOS App (Placeholder)

Native iOS client (Xcode, Swift / RealityKit or SceneKit) mirroring the camera-free *Sims*-style 3D room editor built in `../android/`.

## Shared Contract
- Backend API schema: `../shared/openapi.json`
- Room reconstruction GPU worker: `../services/room-recon/`
- Room layout / proposal rules: keep `CAUTION` / `UNKNOWN` conservative; never silently promote unverified floor to `CLEAR`.

## Getting Started
Place the Xcode project (`*.xcodeproj` or `*.xcworkspace`) in this directory. Build artifacts (`DerivedData/`, `*.xcuserstate`, `Pods/`) are already ignored by the root `.gitignore`.
