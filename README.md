# ARVR — Android AR Furniture Visualizer

An offline-first Android augmented reality (AR) application built with Kotlin, Jetpack Compose, ARCore, SceneView 4.30 (Filament 3D rendering), and on-device ML depth estimation.

---

## Features
- **Surface Plane Detection & Tracking**: Real-time horizontal and vertical plane tracking via Google ARCore.
- **3D Asset Placement & Manipulation**: Interactive furniture placement (`.glb` models) with support for surface dragging, pinch-to-scale, and yaw rotation.
- **Dual Depth Pipeline**:
  - **ARCore Depth API**: Hardware depth map generation for real-world geometry occlusion.
  - **ML Depth Fallback**: On-device monocular depth estimation powered by Depth Anything V2 Small Float TFLite model (~94.3 MB).
- **Extensible Model Provider**: Clean `ModelProvider` layer supporting bundled assets and a fixed catalog of checksum-verified remote GLBs cached on disk.
- **Declarative Compose UI**: Reactive Material 3 interface overlays for model browsing, live status diagnostics, crosshair alignment, and depth mode switching.

---

## Project Structure
```
├── android/                     # Native Android project (Gradle, Kotlin, Jetpack Compose, SceneView)
│   ├── app/
│   │   ├── src/
│   │   │   ├── main/
│   │   │   │   ├── assets/
│   │   │   │   │   ├── ml/      # Depth Anything V2 TFLite model (gitignored)
│   │   │   │   │   └── models/  # Bundled 3D GLB furniture assets
│   │   │   │   └── java/com/arvr/app/
│   │   │   │       ├── room/    # Camera-free room schema, cutaway, swept fit evaluator
│   │   │   │       ├── roomui/  # Sims-style 3D room editor, minimap, Wi-Fi scan client
│   │   │   │       ├── ar/      # Legacy live AR mode (ARSceneHost, DepthManager, MLDepthSource)
│   │   │   │       ├── model/   # FurnitureModel, ModelRepository, ModelProvider
│   │   │   │       └── ui/      # ModelPickerSheet, TopBar, Overlays
│   │   │   ├── test/            # Local JVM unit tests (JUnit + Mockk)
│   │   │   └── androidTest/     # Instrumented AndroidX / Compose UI tests
│   ├── gradle/                  # Gradle wrapper configuration
│   ├── build.gradle.kts         # Top-level Android build configuration
│   └── settings.gradle.kts      # Android module settings
├── ios/                         # Native iOS project (Xcode, Swift) — placeholder
├── shared/                      # Shared API contract (openapi.json) & cross-platform notes
├── services/room-recon/         # Shared RTX GPU backend (FastAPI + MapAnything + RF-DETR)
├── docs/                        # Architecture notes and setup guides
├── scripts/                     # Helper scripts (recon server launcher, floorplan evaluator)
└── legacy-web-app/              # Archived web version
```

---

## Prerequisites
- **JDK**: OpenJDK 17 or newer (JDK 25 supported).
- **Android SDK**: Min SDK 29 (Android 10), Target SDK 34 (Android 14).
- **Target Device**: Physical Android device with Google Play Services for AR (ARCore) installed.

---

## Build & Test Commands

### Run Android JVM Unit Tests
```powershell
cd android
.\gradlew.bat :app:testDebugUnitTest --no-daemon
```

### Build Debug APK
```powershell
cd android
.\gradlew.bat :app:assembleDebug --no-daemon
```
The resulting APK is written to:
`android/app/build/outputs/apk/debug/app-debug.apk`

### Install on Connected Device
```powershell
adb install -r android\app\build\outputs\apk\debug\app-debug.apk
```

### Run Instrumented Tests (on attached device)
```powershell
cd android
.\gradlew.bat :app:connectedDebugAndroidTest
```

### Run Python Reconstruction Tests
```powershell
cd services/room-recon
..\..\benchmark_out\mapanything\.venv\Scripts\python.exe -m pytest tests -p no:cacheprovider -q
```
