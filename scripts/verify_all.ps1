param(
    [switch]$Live,
    [string]$Serial = "",
    [string]$Oem = "samsung",
    [string]$Locale = "en-IN",
    [string]$OutMatrix = "eval/kb_coverage.md"
)

$RootDir = Resolve-Path (Join-Path $PSScriptRoot "..")
Push-Location $RootDir
try {
    $env:PYTHONPATH = "$RootDir"
    if ($Live) {
        $argsList = @("-m", "tools.kb_verify.cli", "--oem", $Oem, "--locale", $Locale, "--out-matrix", $OutMatrix)
        if ($Serial) { $argsList += @("--serial", $Serial) }
        python @argsList
    } else {
        python -m tools.kb_verify.cli --mock --oem $Oem --locale $Locale --out-matrix $OutMatrix
    }
} finally {
    Pop-Location
}
