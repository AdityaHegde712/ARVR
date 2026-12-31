param(
    [ValidateRange(1, 65535)][int]$Port = 8000,
    [string]$BindHost = '0.0.0.0',
    [string]$Python = "$PSScriptRoot\..\benchmark_out\mapanything\.venv\Scripts\python.exe",
    [string]$Token,
    [switch]$NoToken
)

$ErrorActionPreference = 'Stop'
if (-not (Test-Path -LiteralPath $Python -PathType Leaf)) {
    throw "Python not found at $Python. Use -Python with the path to your environment's python.exe."
}
if ($NoToken -and $PSBoundParameters.ContainsKey('Token')) {
    throw 'Choose either -Token or -NoToken.'
}
if ($BindHost -notmatch '^[a-zA-Z0-9.:-]+$') { throw 'Invalid bind address.' }
$service = (Resolve-Path "$PSScriptRoot\..\services\room-recon").Path
if (-not $NoToken) {
    if (-not $PSBoundParameters.ContainsKey('Token')) {
        $runtime = New-Item -ItemType Directory -Force -Path "$service\runtime"
        $file = Join-Path $runtime.FullName 'server-token.txt'
        if (-not (Test-Path -LiteralPath $file)) {
            $alphabet = 'abcdefghijkmnpqrstuvwxyz23456789'
            $bytes = New-Object byte[] 12
            $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
            try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
            $generated = -join ($bytes | ForEach-Object { $alphabet[$_ -band 31] })
            Set-Content -LiteralPath $file -Value $generated -Encoding Ascii -NoNewline
        }
        $Token = Get-Content -LiteralPath $file -Raw
    }
    if (-not $Token -or $Token -match '[^\x21-\x7e]') { throw 'Use a nonempty ASCII token without spaces.' }
    Write-Host "Token: $Token"
}
else { Write-Warning 'Authentication disabled.' }

$addresses = @($BindHost)
if ($BindHost -eq '0.0.0.0') {
    $addresses = foreach ($adapter in [Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()) {
        if ($adapter.OperationalStatus -ne 'Up' -or $adapter.NetworkInterfaceType -notin 'Ethernet','Wireless80211' -or
            "$($adapter.Name) $($adapter.Description)" -match 'virtual|vEthernet|VMware|VPN|TAP-|Docker|WSL|Hyper-V|Tailscale|ZeroTier') { continue }
        foreach ($entry in $adapter.GetIPProperties().UnicastAddresses) {
            if ($entry.Address.AddressFamily -eq 'InterNetwork' -and $entry.Address -notmatch '^(127\.|169\.254\.|0\.)') {
                $entry.Address.IPAddressToString
            }
        }
    }
    if (-not $addresses) { Write-Warning 'No LAN IPv4 address found. Check your Wi-Fi connection.' }
}
foreach ($ip in $addresses) { Write-Host "Server URL: http://$($ip):$Port" }
Write-Host 'If Windows Firewall prompts, allow Python on Private networks only.'

$start = New-Object System.Diagnostics.ProcessStartInfo
$start.FileName = (Resolve-Path -LiteralPath $Python).Path
$start.UseShellExecute = $false
$start.Arguments = "-m uvicorn recon.app:app --host $BindHost --port $Port --workers 1"
$start.EnvironmentVariables['PYTHONPATH'] = $service
$start.EnvironmentVariables.Remove('ROOM_RECON_BEARER_TOKEN')
if (-not $NoToken) { $start.EnvironmentVariables['ROOM_RECON_BEARER_TOKEN'] = $Token }
$server = [Diagnostics.Process]::Start($start)
try {
    $server.WaitForExit()
    $exitCode = $server.ExitCode
}
finally {
    if (-not $server.HasExited) { $server.Kill() }
    $server.Dispose()
}
exit $exitCode
