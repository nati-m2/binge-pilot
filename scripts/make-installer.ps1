# Builds dist\BingePilot-Setup-<version>.exe: packages the app (its own Java and libmpv inside), then the wizard.
# powershell -File scripts\make-installer.ps1 -Version 0.1.0 (or 0.1.0-beta.1) [-Iscc <path to ISCC.exe of Inno Setup 7>]
param([string]$Version = '0.1.0', [string]$Iscc = '')
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
if (-not $Iscc) {
    $Iscc = @("$env:LOCALAPPDATA\Programs\Inno Setup 7\ISCC.exe", "$env:ProgramFiles\Inno Setup 7\ISCC.exe", "${env:ProgramFiles(x86)}\Inno Setup 7\ISCC.exe") |
        Where-Object { Test-Path $_ } | Select-Object -First 1
}
if (-not $Iscc) { throw 'Inno Setup 7 is missing: https://jrsoftware.org/isdl.php' }
foreach ($f in 'libmpv-2.dll', 'vulkan\vulkan-1.dll') { if (-not (Test-Path "$root\desktop\mpv\windows-x64\$f")) { throw "$f is missing: run scripts\get-mpv.ps1" } }
& "$root\gradlew.bat" -p $root -Pdesktop "-PversionName=$Version" :desktop:createDistributable
if ($LASTEXITCODE) { throw 'The app was not packaged' }
& $Iscc "/DAppVersion=$Version" "/DNumbers=$($Version -replace '-.*$')" "/DAppDir=$root\desktop\build\compose\binaries\main\app\Binge Pilot" "/DOutputDir=$root\dist" "$root\desktop\installer\binge-pilot.iss"
if ($LASTEXITCODE) { throw 'The wizard was not built' }
Get-Item "$root\dist\BingePilot-Setup-$Version.exe" | Select-Object FullName, Length
