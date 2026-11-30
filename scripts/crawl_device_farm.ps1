# Device-farm BFS crawl + KB ingest script (Phase 10)
param(
    [string]$PackageName = "com.whatsapp",
    [string]$OutputJson = "crawl_output.json",
    [string]$BackendUrl = "http://localhost:8000"
)

Write-Host "Starting debug ScreenCrawler for $PackageName..."
adb shell am broadcast -a ai.saarthi.CRAWL_START --es package $PackageName
Write-Host "Waiting for crawl export ($OutputJson)..."
adb pull "/sdcard/Android/data/ai.saarthi/files/$OutputJson" $OutputJson
if (Test-Path $OutputJson) {
    Write-Host "Ingesting crawl graph into $BackendUrl..."
    python -m app.nav.ingest --file $OutputJson
} else {
    Write-Warning "No crawl file found at $OutputJson"
}
