$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
$subDir = Join-Path $repoRoot "third_party\transcribe.cpp"
$ggmlDir = Join-Path $subDir "ggml"
$mainPatch = Join-Path $repoRoot "patches\indic-canary-and-perf.patch"
$vkPatch = Join-Path $repoRoot "patches\ggml-vulkan-android-mali.patch"

if (-not (Test-Path (Join-Path $subDir "CMakeLists.txt"))) {
    Write-Host "Initializing transcribe.cpp submodule..." -ForegroundColor Cyan
    git -C $repoRoot submodule update --init --recursive --depth 1
}

Write-Host "Applying Indic-Transcribe-Flex + KleidiAI/Q8_0/KV-reuse patch..." -ForegroundColor Cyan
$check1 = git -C $subDir apply --check $mainPatch 2>&1
if ($LASTEXITCODE -eq 0) {
    git -C $subDir apply $mainPatch
    Write-Host "Main transcribe.cpp patch applied cleanly." -ForegroundColor Green
} else {
    Write-Host "Main transcribe.cpp patch already applied (or skipped): $check1" -ForegroundColor Yellow
}

if (Test-Path $vkPatch) {
    Write-Host "Applying ggml-vulkan Android API 26 + ARM Mali optimization patch..." -ForegroundColor Cyan
    $check2 = git -C $ggmlDir apply --check $vkPatch 2>&1
    if ($LASTEXITCODE -eq 0) {
        git -C $ggmlDir apply $vkPatch
        Write-Host "ggml-vulkan patch applied cleanly." -ForegroundColor Green
    } else {
        Write-Host "ggml-vulkan patch already applied (or skipped): $check2" -ForegroundColor Yellow
    }
}
