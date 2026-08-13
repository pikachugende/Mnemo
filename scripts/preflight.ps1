#Requires -Version 5.1

[CmdletBinding()]
param(
    [ValidateSet("backend", "android", "all")]
    [string]$Target = "all"
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RootDir = Split-Path -Parent $ScriptDir
. (Join-Path $ScriptDir "lib\Common.ps1")

$script:Failures = 0

function Write-Ok([string]$Message) {
    Write-Host "  [OK] $Message"
}

function Write-WarningLine([string]$Message) {
    Write-Host "  [!!] $Message"
}

function Write-Failure([string]$Message) {
    Write-Host "  [X]  $Message"
    $script:Failures += 1
}

function Test-MnemoBackend {
    Write-Host "Backend (Docker)"
    if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
        Write-Failure "Docker is missing. Install Docker Desktop or Docker Engine with Compose v2."
        return
    }
    Write-Ok "Docker command found"

    & docker compose version *> $null
    if ($LASTEXITCODE -eq 0) {
        Write-Ok "Docker Compose v2 found"
    } else {
        Write-Failure "'docker compose' is unavailable. Update Docker Desktop or install Compose v2."
    }

    & docker info *> $null
    if ($LASTEXITCODE -eq 0) {
        Write-Ok "Docker engine is running"
    } else {
        Write-Failure "Docker is installed but not running. Start Docker Desktop or the Docker service."
    }

    $rootItem = Get-Item $RootDir
    $drive = Get-PSDrive -Name $rootItem.PSDrive.Name -ErrorAction SilentlyContinue
    if ($drive -and $null -ne $drive.Free) {
        if ($drive.Free -lt 12GB) {
            Write-WarningLine "Less than 12 GiB is free. Images and local models may fill the disk."
        } else {
            Write-Ok "At least 12 GiB of disk space is free"
        }
    }
}

function Test-MnemoAndroid {
    Write-Host "Android APK build"
    try {
        $javaHome = Get-MnemoJavaHome
        $javaMajor = Get-MnemoJavaMajor -JavaHome $javaHome
        if ($javaMajor -ge 17) {
            Write-Ok "JDK $javaMajor found at $javaHome"
        } else {
            Write-Failure "Java at $javaHome is too old. JDK 17 or newer is required."
        }
    } catch {
        Write-Failure $_.Exception.Message
    }

    try {
        $localProperties = Join-Path $RootDir "android\local.properties"
        $sdkRoot = Get-MnemoAndroidSdk -LocalProperties $localProperties
        Write-Ok "Android SDK found at $sdkRoot"

        $platform37Dot0 = Join-Path $sdkRoot "platforms\android-37.0\android.jar"
        $platform37 = Join-Path $sdkRoot "platforms\android-37\android.jar"
        if ((Test-Path $platform37Dot0 -PathType Leaf) -or (Test-Path $platform37 -PathType Leaf)) {
            Write-Ok "Android SDK Platform 37 is installed"
        } else {
            Write-Failure "SDK Platform 37.0 is missing. Install it with Android Studio's SDK Manager."
        }

        $adb = Join-Path $sdkRoot "platform-tools\adb.exe"
        if (Test-Path $adb -PathType Leaf) {
            Write-Ok "Android platform-tools and adb found"
        } else {
            Write-WarningLine "adb is missing. Install Android SDK Platform-Tools to install the APK."
        }
    } catch {
        Write-Failure $_.Exception.Message
    }
}

switch ($Target) {
    "backend" { Test-MnemoBackend }
    "android" { Test-MnemoAndroid }
    "all" {
        Test-MnemoBackend
        Write-Host ""
        Test-MnemoAndroid
    }
}

Write-Host ""
if ($script:Failures -eq 0) {
    Write-Host "READY: all required $Target checks passed."
    exit 0
}

Write-Host "NOT READY: $script:Failures required check(s) failed. Fix the [X] lines and rerun."
exit 1
