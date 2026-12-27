#Requires -Version 5.1
# Wrap the already validated, platform-specific Maven artifacts.
param(
    [Parameter(Mandatory)][string[]]$Platform,
    [Parameter(Mandatory)][string]$Version,
    [Parameter(Mandatory)][string]$Dist
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$icon = Join-Path $root 'src/main/resources/io/pclnt/ui/pcl-icon-48.png'
$utf8 = [Text.UTF8Encoding]::new($false)
$windowsHost = [Environment]::OSVersion.Platform -eq [PlatformID]::Win32NT
if ($Platform -like 'linux-*') {
    Copy-Item -LiteralPath $icon -Destination (Join-Path $Dist 'PCL-NT.png') -Force
    $install = [IO.File]::ReadAllText((Join-Path $PSScriptRoot 'install-linux.sh'))
    [IO.File]::WriteAllText((Join-Path $Dist 'install-linux.sh'), $install.Replace('@VERSION@',$Version).Replace("`r`n","`n"), $utf8)
}
$native = @($Platform | Where-Object { $_ -notlike 'linux-*' } | Select-Object -Unique)
if (!$native.Count) { return }
$work = if ($env:PCLNT_PACKAGING_HOME) { [IO.Path]::GetFullPath($env:PCLNT_PACKAGING_HOME) } else { Join-Path $root 'target/native-pack-tools' }
New-Item -ItemType Directory -Path $work -Force | Out-Null

function Find-PackagingGo {
    $local = Join-Path $work 'go/bin/go.exe'
    if ($windowsHost -and (Test-Path -LiteralPath $local)) { return $local }
    $installed = Get-Command go -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($installed) { return $installed.Source }
    if (!$windowsHost -or ![Environment]::Is64BitOperatingSystem) {
        throw 'Install Go 1.26+ to package Windows and macOS artifacts.'
    }
    $archive = Join-Path $work 'go.zip'
    $sha256 = '9c7ccefaccc9865cc5493fb02f6eddc053d45acbc6e86f30ab6c400613d7fcf4'
    if (!(Test-Path -LiteralPath $archive) -or (Get-FileHash -LiteralPath $archive).Hash -ne $sha256) {
        Write-Host 'Downloading Go 1.26.12 for packaging only...'
        $ProgressPreference = 'SilentlyContinue'
        Invoke-WebRequest -UseBasicParsing -Uri 'https://go.dev/dl/go1.26.12.windows-amd64.zip' -OutFile $archive
    }
    if ((Get-FileHash -LiteralPath $archive).Hash -ne $sha256) { throw 'Go SDK checksum mismatch.' }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [IO.Compression.ZipFile]::ExtractToDirectory($archive, $work)
    return $local
}

$before = @{}
foreach ($key in 'PATH','GOWORK','GOPATH','GOCACHE','TEMP','TMP') {
    $before[$key] = [Environment]::GetEnvironmentVariable($key)
}
Push-Location -LiteralPath $PSScriptRoot
try {
    $go = Find-PackagingGo
    $env:PATH = (Split-Path -Parent $go) + [IO.Path]::PathSeparator + $env:PATH
    $env:GOWORK = 'off'
    if ($windowsHost) {
        $env:GOPATH = Join-Path $work 'gopath'
        $env:GOCACHE = Join-Path $work 'gocache'
        $env:TEMP = $work
        $env:TMP = $work
    }
    $tool = Join-Path $work 'packager'
    if ($windowsHost) { $tool += '.exe' }
    $argsBuild = @('build','-mod=readonly','-buildvcs=false','-trimpath','-o',$tool)
    if ($windowsHost) {
        # NTFS has no POSIX execute bit. Set the modes in a disposable build
        # copy of the pinned writer, leaving the verified module cache untouched.
        $build = Join-Path $work 'packager-build'
        New-Item -ItemType Directory -Path $build -Force | Out-Null
        Copy-Item -LiteralPath 'main.go','go.mod','go.sum' -Destination $build -Force
        & $go mod vendor -o (Join-Path $build 'vendor')
        if ($LASTEXITCODE) { throw 'Cannot prepare packaging dependencies.' }
        $source = Join-Path $build 'vendor/github.com/jetbrains/go-dmg-writer/dmg.go'
        $original = [IO.File]::ReadAllText($source)
        $patched = $original.Replace('return uint16(info.Mode().Perm())',
            'if info.IsDir() || info.Name() == "PCL-NT" { return 0o755 }; return 0o644')
        if ($original -ceq $patched) { throw 'Check DMG file permissions after updating the writer.' }
        [IO.File]::WriteAllText($source,$patched,$utf8)
        $argsBuild = @('build','-C',$build,'-mod=vendor','-buildvcs=false','-trimpath','-o',$tool)
    }
    & $go @argsBuild .
    if ($LASTEXITCODE) { throw 'Native packaging tool build failed.' }
    foreach ($platformName in $native) {
        $base = Join-Path $Dist "PCL-NT-$Version-$platformName"
        $ext = if ($platformName -eq 'windows-x64') { 'exe' } else { 'dmg' }
        & $tool $platformName $Version "$base.jar" $icon "$base.$ext"
        if ($LASTEXITCODE) { throw "Packaging failed: $platformName" }
        Write-Host "Created $base.$ext"
    }
} finally {
    Pop-Location
    foreach ($key in $before.Keys) { [Environment]::SetEnvironmentVariable($key, $before[$key]) }
}
