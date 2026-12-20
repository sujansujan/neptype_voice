$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
$subDir = Join-Path $repoRoot "third_party\transcribe.cpp"
$patchFile = Join-Path $repoRoot "patches\indic-canary.patch"

if (-not (Test-Path (Join-Path $subDir "CMakeLists.txt"))) {
    Write-Host "Initializing transcribe.cpp submodule..." -ForegroundColor Cyan
    git -C $repoRoot submodule update --init --recursive --depth 1
}

Write-Host "Applying Indic-Transcribe-Flex Canary prompt patch..." -ForegroundColor Cyan
$check = git -C $subDir apply --check $patchFile 2>&1
if ($LASTEXITCODE -eq 0) {
    git -C $subDir apply $patchFile
    Write-Host "Patch applied cleanly." -ForegroundColor Green
} else {
    Write-Host "Patch already applied (or skipped): $check" -ForegroundColor Yellow
}
