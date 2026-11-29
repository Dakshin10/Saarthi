$ErrorActionPreference = "Continue"

Write-Host "=== Saarthi Doctor (Windows) ==="

Write-Host "`n[1] Docker Compose Containers"
docker compose ps

Write-Host "`n[2] Environment Key Check"
$groqState = "missing"
if ($env:GROQ_API_KEY -and $env:GROQ_API_KEY.Trim().Length -gt 0) {
    $groqState = "set"
} elseif (Test-Path ".env") {
    $line = Get-Content ".env" | Where-Object { $_ -match '^\s*GROQ_API_KEY\s*=' } | Select-Object -First 1
    if ($line) {
        $val = ($line -split '=', 2)[1].Trim()
        if ($val.Length -gt 0 -and $val -ne "ci-placeholder" -and $val -ne "dev-placeholder") {
            $groqState = "set"
        }
    }
}
Write-Host "GROQ_API_KEY: $groqState"

function Test-HealthUrl {
    param([string]$Url)
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    try {
        $resp = Invoke-WebRequest -Uri $Url -TimeoutSec 3 -UseBasicParsing
        $sw.Stop()
        Write-Host ("{0} -> HTTP {1} ({2:N1} ms) {3}" -f $Url, $resp.StatusCode, $sw.Elapsed.TotalMilliseconds, $resp.Content)
    } catch {
        $sw.Stop()
        $status = if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { "ERR" }
        Write-Host ("{0} -> HTTP {1} ({2:N1} ms) {3}" -f $Url, $status, $sw.Elapsed.TotalMilliseconds, $_.Exception.Message)
    }
}

Write-Host "`n[3] Health Endpoints"
Test-HealthUrl "http://127.0.0.1:8010/v1/health/live"
Test-HealthUrl "http://127.0.0.1:8010/v1/health/ready"

Write-Host "`n[4] ADB Devices & Reverse Tunnels"
$devices = adb devices 2>$null
if ($devices) {
    $devices
} else {
    Write-Host "adb not available"
}
$rev = adb reverse --list 2>$null
if ($LASTEXITCODE -eq 0 -and $rev) {
    $has8010 = ($rev | Select-String -Pattern "tcp:8010") -ne $null
    Write-Host "adb reverse has tcp:8010 = $has8010"
    $rev
} else {
    Write-Host "adb reverse: no device connected (or adb reverse empty)"
}
