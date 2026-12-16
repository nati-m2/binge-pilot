<#
.SYNOPSIS
  Build Binge Pilot and install it on the Shield over ADB (Wi-Fi).

.EXAMPLES
  .\install.bat                  build debug + install + launch
  .\install.bat -Release         build minified release (closest to real memory use)
  .\install.bat -NoBuild         reinstall the newest APK in dist\
  .\install.bat -List            list saved versions in dist\
  .\install.bat -Apk dist\bingepilot-0.1.0-20261208-1530-debug.apk   install an older version
  .\install.bat -Logcat          install, then follow the app's log
  .\install.bat -Mem             print memory use of the running app (no install)
  .\install.bat -Device 192.168.1.30
  The device defaults to the BP_TV environment variable (setx BP_TV 192.168.1.30 once).
#>
param(
    [string]$Device = $env:BP_TV,
    [int]$Port = 5555,
    [string]$Apk,
    [switch]$Release,
    [switch]$NoBuild,
    [switch]$List,
    [switch]$Logcat,
    [switch]$Mem
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$Dist = Join-Path $Root "dist"
$Package = "app.bingepilot"
$Target = "${Device}:$Port"
New-Item -ItemType Directory -Force -Path $Dist | Out-Null

function Find-Adb {
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $env:LOCALAPPDATA "Android\Sdk" }
    $adb = Join-Path $sdk "platform-tools\adb.exe"
    if (Test-Path $adb) { return $adb }
    throw "adb not found. Install Android Studio (SDK Platform-Tools) or add adb to PATH."
}

function Ensure-Java {
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME "bin\java.exe"))) { return }
    foreach ($p in @("$env:ProgramFiles\Android\Android Studio\jbr", "$env:LOCALAPPDATA\Programs\Android Studio\jbr")) {
        if (Test-Path (Join-Path $p "bin\java.exe")) { $env:JAVA_HOME = $p; return }
    }
    if (-not (Get-Command java -ErrorAction SilentlyContinue)) { throw "Java not found. Install Android Studio or set JAVA_HOME." }
}

function Ensure-LocalProperties {
    $lp = Join-Path $Root "local.properties"
    if (Test-Path $lp) { return }
    $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA "Android\Sdk" }
    if (Test-Path $sdk) { "sdk.dir=$($sdk -replace '\\','\\')" | Set-Content -Encoding ASCII $lp }
}

$adb = Find-Adb

# PS 5.1 turns native stderr into a terminating error under "Stop"; run adb through cmd to keep stderr out.
function Get-State { (cmd /c "`"$adb`" -s $Target get-state 2>nul") | Select-Object -First 1 }

function Connect-Device {
    if (-not $Device) { throw "No device: pass -Device <ip> or set BP_TV (setx BP_TV <ip>)." }
    $state = Get-State
    if ($state -ne "device") {
        Write-Host "Connecting to $Target ..." -ForegroundColor Cyan
        cmd /c "`"$adb`" connect $Target 2>&1" | Out-Host
        Start-Sleep -Milliseconds 800
        $state = Get-State
        if ($state -ne "device") {
            throw "Shield at $Target is not connected. Check Network debugging is on (Settings > Device Preferences > Developer options) and accept the prompt on the TV."
        }
    }
}

function Show-Mem {
    Connect-Device
    $pid_ = (& $adb -s $Target shell pidof $Package).Trim()
    if (-not $pid_) { Write-Host "Binge Pilot is not running." -ForegroundColor Yellow; return }
    & $adb -s $Target shell dumpsys meminfo $Package | Select-String -Pattern "TOTAL PSS|TOTAL RSS|Java Heap|Native Heap|Graphics|Code:|TOTAL:" | ForEach-Object { $_.Line.Trim() }
}

if ($List) {
    Get-ChildItem $Dist -Filter *.apk | Sort-Object LastWriteTime -Descending |
        Format-Table @{n="Version";e={$_.Name}}, @{n="Built";e={$_.LastWriteTime}}, @{n="MB";e={[math]::Round($_.Length/1MB,1)}}
    return
}
if ($Mem) { Show-Mem; return }

if (-not $Apk) {
    if (-not $NoBuild) {
        Ensure-Java
        Ensure-LocalProperties
        # Minutes since 1970: always rising, fits in an int. Higher than the old minutes-since-2024 codes,
        # so devices with either kind of build take the update without uninstalling
        $code = [int]([DateTimeOffset]::UtcNow.ToUnixTimeSeconds() / 60)
        $variant = if ($Release) { "Release" } else { "Debug" }
        Write-Host "Building $variant (versionCode $code) ..." -ForegroundColor Cyan
        Push-Location $Root
        try {
            & .\gradlew.bat ":app:assemble$variant" "-PversionCode=$code" --console=plain
            if ($LASTEXITCODE -ne 0) { throw "Build failed" }
        } finally { Pop-Location }
        $out = Join-Path $Root "app\build\outputs\apk\$($variant.ToLower())"
        $built = Get-ChildItem $out -Filter *.apk | Sort-Object LastWriteTime -Descending | Select-Object -First 1
        $stamp = Get-Date -Format "yyyyMMdd-HHmm"
        $Apk = Join-Path $Dist "bingepilot-0.1.0-$stamp-$($variant.ToLower()).apk"
        Copy-Item $built.FullName $Apk
        Write-Host "Saved $Apk" -ForegroundColor Green
    } else {
        $Apk = (Get-ChildItem $Dist -Filter *.apk | Sort-Object LastWriteTime -Descending | Select-Object -First 1).FullName
        if (-not $Apk) { throw "No APK in dist\. Run without -NoBuild first." }
    }
}

# Builds from before the rename (playlon-*.apk) install the old app.playlon as a second app
if ((Split-Path -Leaf $Apk) -like "playlon-*") { throw "$(Split-Path -Leaf $Apk) is the old app.playlon build. Use a bingepilot-*.apk." }

Connect-Device
Write-Host "Installing $(Split-Path -Leaf $Apk) on $Target ..." -ForegroundColor Cyan
# -r replace, -d allow older versionCode (rolling back)
& $adb -s $Target install -r -d $Apk | Out-Host
if ($LASTEXITCODE -ne 0) {
    Write-Host "Install failed. If the signature changed, uninstall first:  adb -s $Target uninstall $Package" -ForegroundColor Red
    exit 1
}
& $adb -s $Target shell am force-stop $Package | Out-Null
$started = & $adb -s $Target shell am start -n "$Package/.MainActivity" | Out-String
if ($started -match "Error") {
    Write-Host "Installed, but the app did not start:`n$started" -ForegroundColor Red
    exit 1
}
Write-Host "Binge Pilot started on the TV." -ForegroundColor Green

if ($Logcat) {
    Start-Sleep -Seconds 1
    $pid_ = (& $adb -s $Target shell pidof $Package).Trim()
    & $adb -s $Target logcat -v time --pid=$pid_
}
