param(
    [string]$ModelPath = "C:\Users\Admin\Desktop\All Reports\AHK Scripts\voice\indic-transcribe-flex-Q8_0.gguf",
    [string]$ApkPath = "$PSScriptRoot\..\app\build\outputs\apk\debug\app-debug.apk",
    [switch]$SkipInstall
)

$ErrorActionPreference = "Stop"

$adb = "C:\Users\Admin\AppData\Local\Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path $adb)) {
    $adb = "adb"
}

Write-Host "Checking connected Android device..." -ForegroundColor Cyan
& $adb devices

if (-not $SkipInstall) {
    if (-not (Test-Path $ApkPath)) {
        throw "APK not found at $ApkPath. Run .\gradlew.bat assembleDebug first."
    }
    Write-Host "Installing NepType Voice APK..." -ForegroundColor Cyan
    & $adb install -r $ApkPath
}

if (-not (Test-Path $ModelPath)) {
    throw "GGUF model not found at $ModelPath"
}

$targetDir = "/sdcard/Android/data/com.neptype.voice/files/models"
$fileName = Split-Path -Leaf $ModelPath
$targetFile = "$targetDir/$fileName"

Write-Host "Launching app once so Android creates app-owned models directory..." -ForegroundColor Cyan
& $adb shell "am start -n com.neptype.voice/.MainActivity"
Start-Sleep -Seconds 2

Write-Host "Pushing $fileName (~1.4 GB) to $targetFile ..." -ForegroundColor Cyan
& $adb push $ModelPath $targetFile

$punctModel = "$PSScriptRoot\..\models\cadence-fast-q8_0.gguf"
if (Test-Path $punctModel) {
    Write-Host "Pushing cadence-fast-q8_0.gguf (~282 MB) to $targetDir/cadence-fast-q8_0.gguf ..." -ForegroundColor Cyan
    & $adb push $punctModel "$targetDir/cadence-fast-q8_0.gguf"
}

Write-Host "Done! Open NepType Voice on your phone and tap Scan (or it will auto-detect)." -ForegroundColor Green
