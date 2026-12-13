# Downloads libmpv-2.dll (the desktop player's engine) into desktop\mpv\windows-x64, and the Vulkan loader it needs on a
# computer whose graphics driver has none into vulkan\ there (player/Mpv.kt). Pinned by SHA-256.
# From our own release: the publisher (shinchiro/mpv-winbuild-cmake) deletes old builds. A new one: .github/workflows/libmpv.yml first.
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
    Invoke-WebRequest "https://github.com/nati-m2/binge-pilot/releases/download/libmpv-$tag/$file" -OutFile $archive -UseBasicParsing
    if ((Get-FileHash $archive -Algorithm SHA256).Hash -ne $sha) { throw "Checksum mismatch: $file" }
    # 7-Zip if it is here; else Windows' own tar, which reads 7z on Windows 11 but not on Server 2022 (the CI)
    $7z = Get-Command 7z -ErrorAction SilentlyContinue
    if ($7z) { & $7z.Source e $archive "-o$tmp" libmpv-2.dll -y | Out-Null }
    else { & "$env:SystemRoot\System32\tar.exe" -xf $archive -C $tmp libmpv-2.dll }
    if ($LASTEXITCODE -ne 0) { throw "Could not unpack $file" }
    Copy-Item (Join-Path $tmp 'libmpv-2.dll') $out -Force
    # From LunarG, Vulkan's SDK publisher
    $vk = Join-Path $tmp 'vulkan.zip'
    Invoke-WebRequest 'https://sdk.lunarg.com/sdk/download/1.4.363.0/windows/VulkanRT-X64-1.4.363.0-Components.zip' -OutFile $vk -UseBasicParsing
    if ((Get-FileHash $vk -Algorithm SHA256).Hash -ne 'a25a927aa8b9f0371048f1861cf88ac3b9bc9b1fb332c42d897c8ab32695769a') { throw 'Checksum mismatch: Vulkan' }
    Expand-Archive $vk (Join-Path $tmp 'vk')
    $dll = @(Get-ChildItem (Join-Path $tmp 'vk') -Recurse -Filter vulkan-1.dll | Where-Object { $_.FullName -notmatch '\\x86\\' })
    if ($dll.Count -ne 1) { throw "vulkan-1.dll: $($dll.Count) found" }
    New-Item -ItemType Directory -Force (Join-Path $out 'vulkan') | Out-Null
    Copy-Item $dll[0].FullName (Join-Path $out 'vulkan') -Force
    Write-Host "libmpv-2.dll is in $((Resolve-Path $out).Path)"
} finally { Remove-Item -Recurse -Force $tmp }
