param(
    [int]$Port = 8010,
    [switch]$Once
)

Write-Host "Saarthi USB Phone Helper — keeping adb reverse tcp:$Port and tcp:8000 -> tcp:$Port active."
Write-Host "Press Ctrl+C to stop."

function Apply-SaarthiReverse {
    param([int]$TargetPort)
    adb reverse "tcp:$TargetPort" "tcp:$TargetPort" | Out-Null
    if ($TargetPort -ne 8000) {
        adb reverse "tcp:8000" "tcp:$TargetPort" | Out-Null
    }
}

while ($true) {
    adb wait-for-device | Out-Null
    Apply-SaarthiReverse -TargetPort $Port
    $list = adb reverse --list 2>$null
    $ok = (($list | Select-String -Pattern "tcp:$Port") -ne $null) -and (($list | Select-String -Pattern "tcp:8000") -ne $null)
    Write-Host ("[{0}] adb reverse tcp:{1} & tcp:8000->tcp:{1} applied={2}" -f (Get-Date -Format "HH:mm:ss"), $Port, $ok)
    if ($Once) { break }

    # Poll lightly while device remains attached; re-run wait-for-device if unplugged
    while ($true) {
        Start-Sleep -Seconds 3
        $devs = adb get-state 2>$null
        if ($LASTEXITCODE -ne 0 -or $devs -ne "device") {
            Write-Host ("[{0}] Device disconnected — waiting for reconnect..." -f (Get-Date -Format "HH:mm:ss"))
            break
        }
        $rev = adb reverse --list 2>$null
        $hasPrimary = ($rev | Select-String -Pattern "tcp:$Port") -ne $null
        $hasLegacy = ($rev | Select-String -Pattern "tcp:8000") -ne $null
        if (-not ($hasPrimary -and $hasLegacy)) {
            Apply-SaarthiReverse -TargetPort $Port
            Write-Host ("[{0}] Re-applied adb reverse tcp:{1} & tcp:8000->tcp:{1}" -f (Get-Date -Format "HH:mm:ss"), $Port)
        }
    }
}
