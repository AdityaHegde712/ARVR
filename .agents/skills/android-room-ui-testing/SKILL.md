---
name: android-room-ui-testing
description: Phone-free testing, bug-hunting, contract verification, and multi-perspective 3D UI validation workflow for the ARVR Android app (Kotlin/Compose/SceneView/Filament + Python room-recon). Use whenever verifying RoomViewportScreen UI, HUD controls, 3D camera angles, wall cutaway, OpenAPI wire parity, or investigating rendering bugs without a physical phone.
---

# Android Room UI & Parity Testing (Phone-Free)

Run all checks locally on Windows 11 + RTX 5060 with **zero dependency on wireless ADB or Tailscale**.

## 1. Screenshot Storage Convention
- Store all verification screenshots, UI XML dumps, and logcat excerpts under:
  `android/scratch/debugging_screenshots/<label>_<yyyyMMdd_HHmmss>/`
- Treat `android/scratch/debugging_screenshots/` as ephemeral debug output (never commit PNGs/XMLs/logs to Git).
- If `.gitignore` does not yet ignore `android/scratch/`, verify before committing (`git status -s`).

## 2. Three-Tier Verification Order (Fastest → Highest Fidelity)

### Tier 1 — Logic & Wire Contract (~2–10 s, No Device)
- **Android pure Kotlin + JUnit 5:**
  ```powershell
  Set-Location android
  .\gradlew.bat :app:testDebugUnitTest --no-daemon
  ```
  Covers `room/` (`RoomSchema`, `RoomValidator`, `SweptFitEvaluator`, `RoomCutaway`, `UndoHistory`, `RoomStorage`), `RoomEditorState`, and real `RoomReconClient` golden fixture decoding.
- **Python ↔ Kotlin OpenAPI contract (`schemathesis` 4.36.5):**
  ```powershell
  Set-Location services/room-recon
  ..\..\benchmark_out\mapanything\.venv\Scripts\python.exe -m pytest tests/test_contract_schemathesis.py -p no:cacheprovider -v
  ```
  Uses `fastapi.testclient.TestClient` + `case.validate_response(...)` against `shared/openapi.json` (Schemathesis 4.x removed `case.call_asgi`).

### Tier 2 — 2D Compose HUD Interaction (~15–30 s, JVM Only)
- **Robolectric `4.16.1` + `junit-vintage-engine`:**
  ```powershell
  Set-Location android
  .\gradlew.bat :app:testDebugUnitTest --tests "*.RoomViewportHudRobolectricTest" --no-daemon
  ```
  Uses `RoomViewportScreen`'s optional `viewportOverride` slot to test real 2D HUD overlays + `RoomMinimap` clicks without Filament JNI libs.
- **Static `@Preview` rendering:** `%LOCALAPPDATA%\Android\Sdk\cmdline-tools\latest\bin\android.exe preview` renders Compose `@Preview` functions to PNG + JSON component trees with no device or IDE.

### Tier 3 — Real Filament 3D & Multi-Perspective Check (~50–90 s, Headless RTX 5060 Emulator)
- **One-command wrapper (preferred):**
  ```powershell
  # Reuse existing debug APK:
  .\.agents\tools\verify_room_ui.ps1 -Label "cutaway_check"

  # Build debug APK first + run full pass:
  .\.agents\tools\verify_room_ui.ps1 -Label "after_fix" -Build

  # Push a proposal JSON (waits for /sdcard/Download mount + touches mtime for Recent files):
  .\.agents\tools\verify_room_ui.ps1 -Label "room_import" -ProposalJson "path\to\proposal.json" -KeepRunning

  # Keep emulator alive for follow-up interactive probing:
  .\.agents\tools\verify_room_ui.ps1 -Label "debug" -KeepRunning
  ```
  Outputs inside `android/scratch/debugging_screenshots/<label>_<timestamp>/`:
  - `01_initial.png` — default dollhouse angle (auto-retries once if blank `<150 KB`)
  - `02_orbit_left.png`, `03_orbit_right.png` — horizontal camera orbit checks
  - `04_top_down.png` — vertical tilt top-down dollhouse check
  - `05_walls_toggled.png` — real tap on `room_walls_toggle` via live XML bounds
  - `ui_hierarchy.xml` — full Android accessibility tree dump
  - `logcat_errors.txt` — `AndroidRuntime:E`, `Filament:E`, `SceneView:E`, `System.err:W`
  - `summary.json` — machine-readable manifest (`suspected_blank_count`, `resource_id_count`, `logcat_error_lines`)
- **Interactive agent exploration (`mobile-mcp`):**
  Configured in `.agents/mcp.json` (`@mobilenext/mobile-mcp@latest`). Use it when a bug needs ad-hoc multi-step tapping/swiping beyond the 5 standard shots.

## 3. Verified `resource-id` Anchors (`testTagsAsResourceId = true`)
Root container of `RoomViewportScreen` exports Compose `testTag`s as Android `resource-id`s:
- **Top bar:** `room_undo_button`, `room_redo_button`, `room_setup_button`, `room_add_box_button`, `room_scan_button`, `room_items_toggle`, `room_walls_toggle`, `room_map_toggle`, `switch_to_live_ar_button`
- **Minimap & obstacle actions:** `room_minimap`, `room_obs_hide_button`, `room_obs_disposition_button`, `room_obs_edit_button`, `room_obs_cat_<label>` (category chips, where supported)
- **Bottom bar:** `room_browse_button`, `room_nav_orbit_button`, `room_nav_pan_button`, `room_rotate_left_button`, `room_rotate_right_button`, `room_delete_button`

## 4. Bug-Hunting Checklist & Known Pitfalls
1. **Always inspect PNGs visually** after running `verify_room_ui.ps1` — check clipping, z-fighting, front-wall cutaway translucency, HUD wrapping/overlap, and contrast on disabled icons.
2. **Wait for Filament first draw:** Capturing immediately after `am start` produces a blank `<100 KB` black surface. Keep `-SettleSec 9` (or higher on cold boots).
3. **Keep emulator inside one shell run:** Some agent shells kill child processes when a command exits. Prefer `verify_room_ui.ps1` (self-contained boot → capture → cleanup) over separate boot/test calls.
4. **Software GPU fallback:** If `-GpuMode host` crashes after a driver update, re-run with `-GpuMode swangle`.
5. **JDK 25 compatibility:** Stay on Robolectric `4.16.1+` (`4.14.1` fails with class file major version `69`).
6. **Binary screenshots in PowerShell 5.1:** Never use `adb exec-out screencap -p > file.png` (PS 5.1 corrupts binary output). Always use `adb shell screencap -p /sdcard/...` followed by `adb pull`.
7. **Wait for `/sdcard/Download` & `touch` pushed JSONs:** Right after `sys.boot_completed=1`, external storage may still be mounting (`remote secure_mkdirs() failed`). `verify_room_ui.ps1` polls until `/sdcard/Download` is writable and runs `touch` after pushing `-ProposalJson` so DocumentsUI sorts it to the top of Recent files.
8. **Target scope:** Focus on `android/`, `services/`, and `shared/`. Do not touch `ios/` unless asked.
