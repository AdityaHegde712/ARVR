<#
.SYNOPSIS
    Starts a local phone-free headless Android Emulator using WHPX + host GPU (RTX 5060).
.DESCRIPTION
    Resolves Android SDK path (ANDROID_HOME -> ANDROID_SDK_ROOT -> %LOCALAPPDATA%\Android\Sdk),
    starts the specified AVD headlessly if not already running, and waits for boot completion.
#>
[CmdletBinding()]
param(
    [string]$AvdName = "arvr_pixel_api36",
    [string]$GpuMode = "host",
    [switch]$ShowWindow,
    [int]$BootTimeoutSec = 180
)

$ErrorActionPreference = "Stop"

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
$emulatorExe = Join-Path $sdkRoot "emulator\emulator.exe"
$adbExe = Join-Path $sdkRoot "platform-tools\adb.exe"

if (-not (Test-Path $emulatorExe)) { throw "emulator.exe not found at $emulatorExe" }
if (-not (Test-Path $adbExe)) { throw "adb.exe not found at $adbExe" }

$running = & $adbExe devices | Select-String "^emulator-\d+\s+device"
if ($running) {
    $serial = ($running.Line -split "\s+")[0]
    Write-Host "Emulator already running and booted: $serial"
    exit 0
}

$avds = & $emulatorExe -list-avds
if ($avds -notcontains $AvdName) {
    throw "AVD '$AvdName' not found. Available AVDs: $($avds -join ', ')"
}

$argsList = @(
    "-avd", $AvdName,
    "-gpu", $GpuMode,
    "-no-audio",
    "-no-boot-anim",
    "-no-snapshot-save"
)
if (-not $ShowWindow) {
    $argsList += "-no-window"
}

$logDir = Join-Path $PSScriptRoot "logs"
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
$logFile = Join-Path $logDir "emulator-$AvdName.log"
$errFile = Join-Path $logDir "emulator-$AvdName.err.log"

Write-Host "Starting AVD '$AvdName' (gpu=$GpuMode, headless=$(-not $ShowWindow))..."
$proc = Start-Process -FilePath $emulatorExe -ArgumentList $argsList `
    -RedirectStandardOutput $logFile -RedirectStandardError $errFile `
    -WindowStyle Hidden -PassThru
Write-Host "Emulator PID: $($proc.Id) | Log: $logFile"

$deadline = (Get-Date).AddSeconds($BootTimeoutSec)
$serial = $null
while ((Get-Date) -lt $deadline) {
    if ($proc.HasExited) {
        $errTail = if (Test-Path $errFile) { Get-Content -Tail 20 $errFile -Raw } else { "" }
        throw "Emulator exited early with code $($proc.ExitCode).`n$errTail"
    }
    $match = & $adbExe devices | Select-String "^(emulator-\d+)\s+device"
    if ($match) {
        $serial = $match.Matches[0].Groups[1].Value
        $boot = (& $adbExe -s $serial shell getprop sys.boot_completed 2>$null).Trim()
        if ($boot -eq "1") {
            Write-Host "Emulator ready: $serial (sys.boot_completed=1)"
            exit 0
        }
    }
    Start-Sleep -Seconds 2
}

throw "Timed out after ${BootTimeoutSec}s waiting for AVD '$AvdName' to boot. Check $logFile and $errFile."
