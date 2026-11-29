param(
    [int]$Port = 8010,
    [switch]$Once
)

Write-Host "Saarthi USB Phone Helper — keeping adb reverse tcp:$Port tcp:$Port active."
Write-Host "Press Ctrl+C to stop."

while ($true) {
    adb wait-for-device | Out-Null
    adb reverse "tcp:$Port" "tcp:$Port" | Out-Null
    $list = adb reverse --list 2>$null
    $ok = ($list | Select-String -Pattern "tcp:$Port") -ne $null
    Write-Host ("[{0}] adb reverse tcp:{1} applied={2}" -f (Get-Date -Format "HH:mm:ss"), $Port, $ok)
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
        if (-not ($rev | Select-String -Pattern "tcp:$Port")) {
            adb reverse "tcp:$Port" "tcp:$Port" | Out-Null
            Write-Host ("[{0}] Re-applied adb reverse tcp:{1}" -f (Get-Date -Format "HH:mm:ss"), $Port)
        }
    }
}
