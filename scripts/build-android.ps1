#Requires -Version 5.1

[CmdletBinding()]
param(
    [switch]$Install,
    [string]$Device,
    [switch]$SkipTests
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RootDir = Split-Path -Parent $ScriptDir
$LocalProperties = Join-Path $RootDir "android\local.properties"
. (Join-Path $ScriptDir "lib\Common.ps1")

& (Join-Path $ScriptDir "preflight.ps1") android
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

$javaHome = Get-MnemoJavaHome
$sdkRoot = Get-MnemoAndroidSdk -LocalProperties $LocalProperties
$env:JAVA_HOME = $javaHome
$env:ANDROID_SDK_ROOT = $sdkRoot
$env:ANDROID_HOME = $sdkRoot

if (-not (Test-Path $LocalProperties -PathType Leaf)) {
    $escapedSdk = ConvertTo-MnemoPropertiesPath -Path $sdkRoot
    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($LocalProperties, "sdk.dir=$escapedSdk`r`n", $utf8NoBom)
    Write-Host "Created ignored android/local.properties for this machine."
}

$javaMajor = Get-MnemoJavaMajor -JavaHome $javaHome
Write-Host ""
Write-Host "Building Mnemo with JDK $javaMajor and SDK $sdkRoot"

$gradle = Join-Path $RootDir "android\gradlew.bat"
$gradleArgs = @("--no-daemon", "--stacktrace")
if (-not $SkipTests) {
    $gradleArgs += "testDebugUnitTest"
}
$gradleArgs += "assembleDebug"

Push-Location (Join-Path $RootDir "android")
try {
    & $gradle @gradleArgs
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle failed with exit code $LASTEXITCODE."
    }
} finally {
    Pop-Location
}

$apk = Join-Path $RootDir "android\app\build\outputs\apk\debug\app-debug.apk"
if (-not (Test-Path $apk -PathType Leaf)) {
    throw "Gradle reported success, but the expected APK is missing: $apk"
}

Write-Host ""
Write-Host "SUCCESS: APK created"
Write-Host "  $apk"

if (-not $Install -and -not $Device) {
    Write-Host "Install later with: .\scripts\build-android.ps1 -Install"
    exit 0
}

$adb = Join-Path $sdkRoot "platform-tools\adb.exe"
if (-not (Test-Path $adb -PathType Leaf)) {
    throw "adb is missing. Install Android SDK Platform-Tools in SDK Manager."
}

if (-not $Device) {
    $connected = @()
    foreach ($line in (& $adb devices)) {
        if ($line -match '^(\S+)\s+device$') {
            $connected += $Matches[1]
        }
    }

    if ($connected.Count -eq 0) {
        throw "No authorized phone or emulator found. Enable USB debugging and accept the RSA prompt."
    }
    if ($connected.Count -gt 1) {
        Write-Host "Connected devices:"
        $connected | ForEach-Object { Write-Host "  $_" }
        throw "More than one device is connected. Rerun with -Device SERIAL."
    }
    $Device = $connected[0]
}

$state = (& $adb -s $Device get-state 2>$null | Out-String).Trim()
if ($state -ne "device") {
    throw "adb device '$Device' is not connected and authorized."
}

& $adb -s $Device install -r $apk
if ($LASTEXITCODE -ne 0) {
    throw "adb could not install the APK on $Device."
}
Write-Host "SUCCESS: Mnemo was installed on $Device."
