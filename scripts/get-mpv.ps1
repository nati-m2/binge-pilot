# Downloads libmpv-2.dll (the desktop player's engine) into desktop\mpv\windows-x64. Pinned by SHA-256.
$ErrorActionPreference = 'Stop'
$tag  = '20261210'
$file = 'mpv-dev-x86_64-20261210-git-afd386480c.7z'
$sha  = '9f7cb0c52e4e1297aa5ab2e33fe59273b81646a8d93b9361042d8d4c875d3af5'
$out  = Join-Path $PSScriptRoot '..\desktop\mpv\windows-x64'
$tmp  = Join-Path ([IO.Path]::GetTempPath()) ('bp-mpv-' + [guid]::NewGuid())
New-Item -ItemType Directory -Force $out, $tmp | Out-Null
try {
    $archive = Join-Path $tmp $file
    $ProgressPreference = 'SilentlyContinue'
    Invoke-WebRequest "https://github.com/shinchiro/mpv-winbuild-cmake/releases/download/$tag/$file" -OutFile $archive -UseBasicParsing
    if ((Get-FileHash $archive -Algorithm SHA256).Hash -ne $sha) { throw "Checksum mismatch: $file" }
    # Windows' own tar (bsdtar) reads 7z
    & "$env:SystemRoot\System32\tar.exe" -xf $archive -C $tmp libmpv-2.dll
    if ($LASTEXITCODE -ne 0) { throw "Could not unpack $file" }
    Copy-Item (Join-Path $tmp 'libmpv-2.dll') $out -Force
    Write-Host "libmpv-2.dll is in $((Resolve-Path $out).Path)"
} finally { Remove-Item -Recurse -Force $tmp }
