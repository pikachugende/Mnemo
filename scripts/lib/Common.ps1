#Requires -Version 5.1

Set-StrictMode -Version Latest

function Get-MnemoJavaHome {
    $candidates = New-Object System.Collections.Generic.List[string]

    if ($env:JAVA_HOME) {
        $candidates.Add($env:JAVA_HOME)
    }
    if ($env:ProgramFiles) {
        $candidates.Add((Join-Path $env:ProgramFiles "Android\Android Studio\jbr"))
    }
    if ($env:LOCALAPPDATA) {
        $candidates.Add((Join-Path $env:LOCALAPPDATA "Programs\Android Studio\jbr"))
    }

    $javaCommand = Get-Command java.exe -ErrorAction SilentlyContinue
    if (-not $javaCommand) {
        $javaCommand = Get-Command java -ErrorAction SilentlyContinue
    }
    if ($javaCommand) {
        $settings = (& $javaCommand.Source -XshowSettings:properties -version 2>&1 | Out-String)
        if ($settings -match '(?m)^\s*java\.home\s*=\s*([^\r\n]+)') {
            $candidates.Add($Matches[1].Trim())
        }
    }

    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path (Join-Path $candidate "bin\java.exe") -PathType Leaf)) {
            return (Resolve-Path $candidate).Path
        }
    }

    throw "Java was not found. Install Android Studio or set JAVA_HOME."
}

function Get-MnemoJavaMajor {
    param([Parameter(Mandatory = $true)][string]$JavaHome)

    $versionText = (& (Join-Path $JavaHome "bin\java.exe") -version 2>&1 | Out-String)
    if ($versionText -notmatch 'version\s+"(?:1\.)?(\d+)') {
        throw "Could not read the Java version from $JavaHome."
    }
    return [int]$Matches[1]
}

function Get-MnemoAndroidSdk {
    param([Parameter(Mandatory = $true)][string]$LocalProperties)

    $candidates = New-Object System.Collections.Generic.List[string]
    if (Test-Path $LocalProperties -PathType Leaf) {
        $sdkLine = Get-Content $LocalProperties |
            Where-Object { $_ -match '^sdk\.dir=' } |
            Select-Object -Last 1
        if ($sdkLine) {
            $sdkPath = $sdkLine.Substring("sdk.dir=".Length)
            $sdkPath = $sdkPath -replace '\\\\', '\'
            $sdkPath = $sdkPath -replace '\\:', ':'
            $sdkPath = $sdkPath -replace '\\ ', ' '
            $candidates.Add($sdkPath)
        }
    }

    if ($env:ANDROID_SDK_ROOT) {
        $candidates.Add($env:ANDROID_SDK_ROOT)
    }
    if ($env:ANDROID_HOME) {
        $candidates.Add($env:ANDROID_HOME)
    }
    if ($env:LOCALAPPDATA) {
        $candidates.Add((Join-Path $env:LOCALAPPDATA "Android\Sdk"))
    }

    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path $candidate -PathType Container)) {
            return (Resolve-Path $candidate).Path
        }
    }

    throw "Android SDK was not found. Install it in Android Studio or set ANDROID_SDK_ROOT."
}

function ConvertTo-MnemoPropertiesPath {
    param([Parameter(Mandatory = $true)][string]$Path)

    return $Path.Replace('\', '\\').Replace(':', '\:').Replace(' ', '\ ')
}
