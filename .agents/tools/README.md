# ARVR Project-Level Agent Tooling (Phone-Free)

This directory contains project-scoped tools and MCP configuration for autonomous Android testing without a physical phone over wireless ADB.

Global `~/.gemini/` config is intentionally untouched.

## Files

- `../mcp.json` — Project-level MCP config for `@mobilenext/mobile-mcp` (runs via `npx`).
- `start_emulator.ps1` — Starts the local `arvr_pixel_api36` AVD headlessly with `-gpu host` (RTX 5060 via WHPX/gfxstream) and waits for `sys.boot_completed=1`.
- `verify_room_ui.ps1` — One-command phone-free runner: boots emulator, installs APK, captures 4 camera angles + Walls-off + UI XML + logcat errors + `summary.json` into `android/scratch/debugging_screenshots/`.
- `../skills/android-room-ui-testing/SKILL.md` — Project-level agent skill documenting the 3-tier verification loop, screenshot storage, `resource-id` anchors, and known pitfalls.

## Quick Start (Phone-Free)

```powershell
# 1. Start headless RTX 5060 emulator (first boot takes ~20-40s)
.\.agents\tools\start_emulator.ps1

# 2. Verify emulator device serial
adb devices -l

# 3. Run with window (optional visual inspection)
.\.agents\tools\start_emulator.ps1 -ShowWindow
```

## Stop Emulator

```powershell
adb -s emulator-5554 emu kill
```

## Fallback Software GPU

If `-gpu host` fails on a driver update or headless session, use SwiftShader+ANGLE:

```powershell
.\.agents\tools\start_emulator.ps1 -GpuMode swangle
```

## Bonus: Official Google Android CLI (`android.exe`)

Installed at `%LOCALAPPDATA%\Android\Sdk\cmdline-tools\latest\bin\android.exe` (`1.1.17205650`):

- `android preview` — Renders Jetpack Compose `@Preview` functions to PNG + JSON component tree (no device/IDE).
- `android layout` — Returns the live UI layout tree of an app.
- `android input` — Sends gestures and key events to UI elements.
- `android screen` — Captures and inspects device/emulator screenshots.
- `android install` — Incremental APK deploy (faster than `adb install`).
- `android emulator` — Start, stop, list, and create AVDs.
