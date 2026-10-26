# deploy-device.ps1
# Pushes the GGUF model and installs the debug APK on a connected Android device.
# Usage:
#   .\scripts\deploy-device.ps1
#   .\scripts\deploy-device.ps1 -SkipModel
#
[CmdletBinding()]
param(
    [string]$ModelPath = "C:\Users\SiuSiu\Desktop\work\models\Qwen3-4B-Instruct-2507-Q4_0.gguf",
    [string]$ApkPath = "$PSScriptRoot\..\app\build\outputs\apk\debug\app-debug.apk",
    [string]$RemoteModelDir = "/data/local/tmp/models",
    [string]$RemoteModelName = "qwen3-4b-instruct-2507-q4_0.gguf",
    [switch]$SkipModel
)

$ErrorActionPreference = "Stop"

function Find-Adb {
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $candidates = @(
        "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe",
        "C:\Android\platform-tools\adb.exe"
    )
    foreach ($c in $candidates) {
        if (Test-Path $c) { return $c }
    }
    return $null
}

$adb = Find-Adb
if (-not $adb) {
    Write-Host "[deploy] ERROR: adb not found" -ForegroundColor Red
    exit 1
}
Write-Host "[deploy] adb: $adb"

$devices = @(& $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match "\tdevice$" })
if ($devices.Count -eq 0) {
    Write-Host "[deploy] ERROR: no device connected. Run 'adb devices' to check." -ForegroundColor Red
    exit 2
}
Write-Host "[deploy] device: $devices"

if (-not $SkipModel) {
    if (-not (Test-Path $ModelPath)) {
        Write-Host "[deploy] ERROR: model not found: $ModelPath" -ForegroundColor Red
        exit 3
    }
    $sizeMb = [math]::Round((Get-Item $ModelPath).Length / 1MB, 1)
    Write-Host "[deploy] mkdir -p $RemoteModelDir"
    & $adb shell mkdir -p $RemoteModelDir
    Write-Host "[deploy] push model ($sizeMb MB) -> $RemoteModelDir/$RemoteModelName"
    & $adb push $ModelPath "$RemoteModelDir/$RemoteModelName"
    if ($LASTEXITCODE -ne 0) {
        Write-Host "[deploy] ERROR: adb push failed (exit $LASTEXITCODE)" -ForegroundColor Red
        exit 4
    }
}

if (Test-Path $ApkPath) {
    Write-Host "[deploy] install APK: $ApkPath"
    & $adb install -r -g $ApkPath
    if ($LASTEXITCODE -ne 0) {
        Write-Host "[deploy] ERROR: adb install failed (exit $LASTEXITCODE)" -ForegroundColor Red
        exit 5
    }
} else {
    Write-Host "[deploy] WARN: APK not found: $ApkPath (run gradlew :app:assembleDebug first)" -ForegroundColor Yellow
}

Write-Host "[deploy] verify: model dir"
& $adb shell ls -l $RemoteModelDir
Write-Host "[deploy] verify: package"
& $adb shell pm list packages | Select-String "com.watchaibo"
Write-Host "[deploy] done. Launch the app and check logcat:"
Write-Host "[deploy]   adb logcat -s QwenAgentApplication:V MainViewModel:V NativeLlmEngine:V"
exit 0
