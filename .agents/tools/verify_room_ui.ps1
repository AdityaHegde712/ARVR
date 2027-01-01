<#
.SYNOPSIS
    Self-contained phone-free UI & 3D perspective verification runner for ARVR Android.
.DESCRIPTION
    Boots the local headless RTX 5060 emulator (arvr_pixel_api36), optionally builds/installs
    the debug APK, waits for Filament first draw, captures 4 camera perspectives + Walls-off
    state + UI hierarchy XML + logcat errors, and emits a structured summary.json for agents.

    All outputs are written to: android/scratch/debugging_screenshots/<Label>_<timestamp>/
#>
[CmdletBinding()]
param(
    [string]$Label = "verify",
    [string]$AvdName = "arvr_pixel_api36",
    [string]$GpuMode = "host",
    [string]$OutDir = "",
    [string]$ProposalJson = "",
    [switch]$Build,
    [switch]$SkipInstall,
    [switch]$KeepRunning,
    [switch]$ShowWindow,
    [int]$SettleSec = 9,
    [int]$BootTimeoutSec = 180
)

$ErrorActionPreference = "Stop"

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$androidDir = Join-Path $repoRoot "android"
$apkPath = Join-Path $androidDir "app\build\outputs\apk\debug\app-debug.apk"
$timestamp = Get-Date -Format "yyyyMMdd_HHmmss"

if ([string]::IsNullOrWhiteSpace($OutDir)) {
    $OutDir = Join-Path $repoRoot "android\scratch\debugging_screenshots\${Label}_${timestamp}"
}
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$sdkCandidates = @(
    @(
        $env:ANDROID_HOME,
        $env:ANDROID_SDK_ROOT,
        (Join-Path $env:LOCALAPPDATA "Android\Sdk")
    ) | Where-Object { $_ -and (Test-Path $_) }
)
if ($sdkCandidates.Count -eq 0) {
    throw "Android SDK not found. Set ANDROID_HOME or install SDK at %LOCALAPPDATA%\Android\Sdk."
}
$sdkRoot = $sdkCandidates[0]
$adb = Join-Path $sdkRoot "platform-tools\adb.exe"
$emulatorExe = Join-Path $sdkRoot "emulator\emulator.exe"
if (-not (Test-Path $adb)) { throw "adb.exe not found at $adb" }
if (-not (Test-Path $emulatorExe)) { throw "emulator.exe not found at $emulatorExe" }
if (-not [string]::IsNullOrWhiteSpace($ProposalJson) -and -not (Test-Path $ProposalJson)) {
    throw "ProposalJson not found at $ProposalJson"
}

if ($Build) {
    Write-Host "[1/6] Building :app:assembleDebug..."
    Push-Location $androidDir
    try {
        & ".\gradlew.bat" ":app:assembleDebug" "--no-daemon"
        if ($LASTEXITCODE -ne 0) { throw "Gradle assembleDebug failed ($LASTEXITCODE)" }
    } finally {
        Pop-Location
    }
}

$startedEmulator = $false
$emuProc = $null
$existing = & $adb devices | Select-String "^(emulator-\d+)\s+device"
$serial = $null

if ($existing) {
    $serial = $existing.Matches[0].Groups[1].Value
    Write-Host "[2/6] Reusing running emulator: $serial"
} else {
    $avds = & $emulatorExe -list-avds
    if ($avds -notcontains $AvdName) {
        throw "AVD '$AvdName' not found. Available: $($avds -join ', ')"
    }
    $emuArgs = @("-avd", $AvdName, "-gpu", $GpuMode, "-no-audio", "-no-boot-anim", "-no-snapshot-save")
    if (-not $ShowWindow) { $emuArgs += "-no-window" }
    $emuLog = Join-Path $OutDir "emulator.log"
    $emuErr = Join-Path $OutDir "emulator.err.log"
    Write-Host "[2/6] Starting AVD '$AvdName' (gpu=$GpuMode, headless=$(-not $ShowWindow))..."
    $emuProc = Start-Process -FilePath $emulatorExe -ArgumentList $emuArgs `
        -RedirectStandardOutput $emuLog -RedirectStandardError $emuErr `
        -WindowStyle Hidden -PassThru
    $startedEmulator = $true

    $deadline = (Get-Date).AddSeconds($BootTimeoutSec)
    while ((Get-Date) -lt $deadline) {
        if ($emuProc.HasExited) {
            $errTail = if (Test-Path $emuErr) { Get-Content -Tail 20 $emuErr -Raw } else { "" }
            throw "Emulator exited early with code $($emuProc.ExitCode).`n$errTail"
        }
        $match = & $adb devices | Select-String "^(emulator-\d+)\s+device"
        if ($match) {
            $candidate = $match.Matches[0].Groups[1].Value
            $boot = (& $adb -s $candidate shell getprop sys.boot_completed 2>$null).Trim()
            if ($boot -eq "1") {
                $serial = $candidate
                break
            }
        }
        Start-Sleep -Seconds 2
    }
    if (-not $serial) {
        throw "Timed out waiting for AVD '$AvdName' to boot after ${BootTimeoutSec}s."
    }
    Write-Host "      Emulator ready: $serial"
}

function Save-Screenshot {
    param([string]$FileName)
    $remote = "/sdcard/arvr_cap_$FileName"
    $local = Join-Path $OutDir $FileName
    & $adb -s $serial shell screencap -p $remote | Out-Null
    & $adb -s $serial pull $remote $local | Out-Null
    & $adb -s $serial shell rm -f $remote | Out-Null
    $bytes = if (Test-Path $local) { (Get-Item $local).Length } else { 0 }
    return [ordered]@{
        file = $FileName
        path = $local
        bytes = $bytes
        suspected_blank = ($bytes -lt 150000)
    }
}

$captures = @()
$resourceIds = @()
$errorLines = @()
$wallsToggled = $false
$proposalRemotePath = $null

try {
    # Wait for external storage (/sdcard/Download) to mount after sys.boot_completed=1
    $storageDeadline = (Get-Date).AddSeconds(30)
    $storageReady = $false
    while ((Get-Date) -lt $storageDeadline) {
        & $adb -s $serial shell "test -d /sdcard/Download && touch /sdcard/Download/.arvr_ready && rm -f /sdcard/Download/.arvr_ready" 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) {
            $storageReady = $true
            break
        }
        Start-Sleep -Seconds 2
    }
    if (-not $storageReady) {
        throw "Timed out waiting for /sdcard/Download to mount on $serial."
    }

    if (-not [string]::IsNullOrWhiteSpace($ProposalJson)) {
        $proposalName = Split-Path -Leaf $ProposalJson
        $proposalRemotePath = "/sdcard/Download/$proposalName"
        Write-Host "[2b/6] Pushing proposal JSON to $proposalRemotePath..."
        & $adb -s $serial push $ProposalJson $proposalRemotePath | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "adb push failed for $ProposalJson ($LASTEXITCODE)" }
        # Refresh mtime so DocumentsUI sorts it to the top of Recent files
        & $adb -s $serial shell "touch '$proposalRemotePath'" | Out-Null
    }
    if (-not $SkipInstall) {
        if (-not (Test-Path $apkPath)) {
            throw "APK not found at $apkPath. Pass -Build to compile it first."
        }
        Write-Host "[3/6] Installing APK onto $serial..."
        & $adb -s $serial install -r $apkPath | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "adb install failed ($LASTEXITCODE)" }
    } else {
        Write-Host "[3/6] Skipping APK install (-SkipInstall)."
    }

    Write-Host "[4/6] Launching MainActivity and waiting ${SettleSec}s for Filament first draw..."
    & $adb -s $serial logcat -c | Out-Null
    & $adb -s $serial shell am force-stop com.arvr.app | Out-Null
    & $adb -s $serial shell am start -n com.arvr.app/.MainActivity | Out-Null
    Start-Sleep -Seconds $SettleSec

    # Capture 1: Initial default view (retry once if blank mid-draw frame detected)
    $cap1 = Save-Screenshot "01_initial.png"
    if ($cap1.suspected_blank) {
        Write-Host "      01_initial.png looked blank ($($cap1.bytes) B); waiting 4s and retrying..."
        Start-Sleep -Seconds 4
        $cap1 = Save-Screenshot "01_initial.png"
    }
    $captures += $cap1

    # Dump UI hierarchy once settled
    $uiXmlPath = Join-Path $OutDir "ui_hierarchy.xml"
    & $adb -s $serial shell uiautomator dump /sdcard/arvr_ui.xml | Out-Null
    & $adb -s $serial pull /sdcard/arvr_ui.xml $uiXmlPath | Out-Null
    & $adb -s $serial shell rm -f /sdcard/arvr_ui.xml | Out-Null

    $resourceIds = @(
        Select-String -Path $uiXmlPath -Pattern 'resource-id="(room_[^"]+|switch_to_live_ar_button)"' -AllMatches |
            ForEach-Object { $_.Matches | ForEach-Object { $_.Groups[1].Value } } |
            Sort-Object -Unique
    )

    Write-Host "[5/6] Capturing orbit, tilt, and Walls-off views..."
    # Capture 2: Orbit left (swipe right-to-left across 3D canvas)
    & $adb -s $serial shell input swipe 820 1200 220 1120 600 | Out-Null
    Start-Sleep -Seconds 2
    $captures += (Save-Screenshot "02_orbit_left.png")

    # Capture 3: Orbit right (swipe left-to-right past center)
    & $adb -s $serial shell input swipe 220 1120 900 1120 700 | Out-Null
    Start-Sleep -Seconds 2
    $captures += (Save-Screenshot "03_orbit_right.png")

    # Capture 4: Top-down dollhouse tilt
    & $adb -s $serial shell input swipe 540 950 540 1500 600 | Out-Null
    Start-Sleep -Seconds 2
    $captures += (Save-Screenshot "04_top_down.png")

    # Capture 5: Toggle Walls via live resource-id bounds
    $xml = [xml](Get-Content -Raw $uiXmlPath)
    $wallsNode = $xml.SelectSingleNode('//*[@resource-id="room_walls_toggle"]')
    if ($wallsNode -and $wallsNode.bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
        $cx = [int](([int]$matches[1] + [int]$matches[3]) / 2)
        $cy = [int](([int]$matches[2] + [int]$matches[4]) / 2)
        & $adb -s $serial shell input tap $cx $cy | Out-Null
        Start-Sleep -Seconds 2
        $captures += (Save-Screenshot "05_walls_toggled.png")
        $wallsToggled = $true
    }

    # Capture logcat error slice
    $logcatPath = Join-Path $OutDir "logcat_errors.txt"
    $rawLog = & $adb -s $serial logcat -d -s "AndroidRuntime:E" "Filament:E" "SceneView:E" "System.err:W"
    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($logcatPath, (($rawLog -join "`n") + "`n"), $utf8NoBom)
    $errorLines = @($rawLog | Where-Object { $_ -match '\S' })

    $summary = [ordered]@{
        label = $Label
        timestamp = $timestamp
        avd = $AvdName
        gpu_mode = $GpuMode
        serial = $serial
        out_dir = $OutDir
        ui_xml = $uiXmlPath
        logcat_errors = $logcatPath
        logcat_error_lines = $errorLines.Count
        walls_toggled = $wallsToggled
        proposal_remote_path = $proposalRemotePath
        resource_id_count = $resourceIds.Count
        resource_ids = $resourceIds
        suspected_blank_count = @($captures | Where-Object { $_.suspected_blank }).Count
        captures = $captures
    }

    $summaryPath = Join-Path $OutDir "summary.json"
    [System.IO.File]::WriteAllText($summaryPath, ($summary | ConvertTo-Json -Depth 5), $utf8NoBom)

    Write-Host "[6/6] Done! Summary: $summaryPath"
    Write-Host "      Captures: $($captures.Count) | Suspected blanks: $($summary.suspected_blank_count) | Resource IDs: $($resourceIds.Count) | Logcat error lines: $($errorLines.Count)"
} finally {
    if ($startedEmulator -and -not $KeepRunning -and $serial) {
        Write-Host "Stopping emulator $serial..."
        & $adb -s $serial emu kill 2>$null | Out-Null
    }
}
