param(
    [ValidateSet("debug", "release")]
    [string]$Variant = "debug"
)

$ErrorActionPreference = "Stop"

$sdkDir = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$adb = Join-Path $sdkDir "platform-tools\adb.exe"

if (-not (Test-Path $adb)) {
    Write-Error "adb.exe not found at $adb. Install Android platform-tools or set ANDROID_HOME."
}

$apk = if ($Variant -eq "release") {
    $signed = Join-Path $PSScriptRoot "..\app\build\outputs\apk\release\app-release.apk"
    if (Test-Path $signed) { $signed } else { Join-Path $PSScriptRoot "..\app\build\outputs\apk\release\app-release-unsigned.apk" }
} else {
    Join-Path $PSScriptRoot "..\app\build\outputs\apk\debug\app-debug.apk"
}

if (-not (Test-Path $apk)) {
    Write-Error "APK not found at $apk. Run .\gradlew.bat :app:assembleDebug first."
}

Write-Host "Checking connected devices..."
& $adb devices

Write-Host "Installing $apk ..."
& $adb install -r $apk
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

Write-Host "Launching Skyfall..."
& $adb shell am start -n com.skyfall.android/.ui.MainActivity
Write-Host "Done! Follow the in-app Setup Checklist to enable Restricted Settings & Skyfall Accessibility."
