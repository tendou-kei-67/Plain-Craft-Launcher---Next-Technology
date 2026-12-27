#Requires -Version 5.1
<#
.SYNOPSIS
    Builds PCL-NT for Windows, Linux and macOS.

.DESCRIPTION
    Runs Maven per target and publishes EXE, DMG and Linux JARs under dist/<version>/.
    The Windows and macOS JARs remain available for modpack exports.
    Each jar contains the application, its resources, Gson, JNA and the JavaFX
    runtime (classes + native libraries) of that platform, so the target machine
    only needs Java 21 or newer.

    PCL-2/ and PCL-CE/ are not part of the Maven build at all (only src/main is
    packaged), so they can never end up inside the jars or the source archive.

.PARAMETER Platform
    One or more target platforms. Defaults to all of them.

.PARAMETER JdkHome
    JDK 21+ installation directory. Defaults to a JDK found through JAVA_HOME or
    the usual install locations.

.PARAMETER Maven
    Maven executable or its installation directory. Defaults to mvn on PATH,
    MAVEN_HOME, or IntelliJ IDEA's bundled Maven on Windows.

.PARAMETER MavenRepoLocal
    Optional path to Maven's local repository.

.PARAMETER MavenOffline
    Set to true to use only dependencies already in the local repository.

.PARAMETER NoSources
    Skip the source zip (PCL-NT-<version>-sources.zip, without PCL-2/PCL-CE).

.EXAMPLE
    pwsh -File tools/package-multi-platform.ps1

.EXAMPLE
    & ./tools/package-multi-platform.ps1 -Platform linux-x64,macos-arm64
#>
[CmdletBinding()]
param(
    [ValidateSet('windows-x64', 'linux-x64', 'linux-aarch64', 'macos-x64', 'macos-arm64')]
    [string[]]$Platform = @('windows-x64', 'linux-x64', 'linux-aarch64', 'macos-x64', 'macos-arm64'),

    [string]$JdkHome,

    [string]$Maven,

    [string]$MavenRepoLocal,

    [ValidateSet('true', 'false')]
    [string]$MavenOffline = 'false',

    [switch]$NoSources
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$root = Split-Path -Parent $PSScriptRoot
$windows = [Environment]::OSVersion.Platform -eq [PlatformID]::Win32NT
$javaCommand = if ($windows) { 'java.exe' } else { 'java' }
$javacCommand = if ($windows) { 'javac.exe' } else { 'javac' }
$mavenCommand = if ($windows) { 'mvn.cmd' } else { 'mvn' }

function Get-JavaMajorVersion {
    param([string]$JdkDirectory)
    $releaseFile = Join-Path $JdkDirectory 'release'
    if (!(Test-Path -LiteralPath $releaseFile -PathType Leaf)) { return 0 }
    $versionLine = Get-Content -LiteralPath $releaseFile | Where-Object { $_ -like 'JAVA_VERSION=*' } | Select-Object -First 1
    if ($versionLine -match '^JAVA_VERSION="(?:1\.)?(\d+)') {
        return [int]$Matches[1]
    }
    return 0
}

function Resolve-Jdk {
    param([string]$Preferred)

    $candidates = New-Object System.Collections.Generic.List[string]
    if ($Preferred) {
        if ((Test-Path -LiteralPath (Join-Path $Preferred "bin/$javacCommand") -PathType Leaf) -and
            (Get-JavaMajorVersion $Preferred) -ge 21) { return (Resolve-Path -LiteralPath $Preferred).Path }
        throw "Pass the root directory of an installed JDK 21 or newer: $Preferred"
    }
    if ($env:JAVA_HOME) { $candidates.Add(($env:JAVA_HOME -replace '[\\/]bin[\\/]?$', '')) }

    $javac = Get-Command $javacCommand -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($javac) {
        $link = Get-Item -LiteralPath $javac.Source
        if (-not $windows) {
            $destination = [IO.File]::ResolveLinkTarget($link.FullName, $true)
            if ($destination) { $link = $destination }
        }
        $candidates.Add($link.Directory.Parent.FullName)
    }

    $searchRoots = @(Join-Path ([Environment]::GetFolderPath('UserProfile')) '.jdks')
    if ($windows) {
        $searchRoots += @(
            (Join-Path $env:ProgramFiles 'Java'),
            (Join-Path $env:ProgramFiles 'Eclipse Adoptium'),
            (Join-Path $env:ProgramFiles 'Microsoft'),
            (Join-Path $env:LOCALAPPDATA 'Programs/Eclipse Adoptium')
        )
    } else {
        $searchRoots += '/usr/lib/jvm', '/Library/Java/JavaVirtualMachines'
    }

    foreach ($searchRoot in $searchRoots) {
        if (Test-Path $searchRoot) {
            Get-ChildItem $searchRoot -Directory -ErrorAction SilentlyContinue |
                Sort-Object Name -Descending |
                ForEach-Object {
                    $candidates.Add($_.FullName)
                    if ($_.Name -like '*.jdk') { $candidates.Add((Join-Path $_.FullName 'Contents/Home')) }
                }
        }
    }

    # Prefer an exact JDK 21 (the release this project is built and tested with),
    # fall back to any newer JDK because maven.compiler.release still targets 21.
    $fallback = $null
    foreach ($jdkCandidate in ($candidates | Select-Object -Unique)) {
        $java = Join-Path $jdkCandidate "bin/$javaCommand"
        $javac = Join-Path $jdkCandidate "bin/$javacCommand"
        if ((Test-Path $java) -and (Test-Path $javac)) {
            $major = Get-JavaMajorVersion $jdkCandidate
            if ($major -eq 21) {
                return (Resolve-Path $jdkCandidate).Path
            }
            if ($major -gt 21 -and -not $fallback) {
                $fallback = (Resolve-Path $jdkCandidate).Path
            }
        }
    }
    if ($fallback) { return $fallback }

    throw 'No JDK 21+ found. Set JAVA_HOME or pass -JdkHome.'
}

function Resolve-Maven {
    param([string]$Preferred)

    if ($Preferred) {
        $candidate = if (Test-Path -LiteralPath $Preferred -PathType Container) {
            Join-Path $Preferred "bin/$mavenCommand"
        } else { $Preferred }
        if (Test-Path -LiteralPath $candidate -PathType Leaf) { return (Resolve-Path -LiteralPath $candidate).Path }
        throw "Maven executable not found: $candidate"
    }

    $command = Get-Command $mavenCommand -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($command) { return $command.Source }

    if ($env:MAVEN_HOME) {
        $candidate = Join-Path $env:MAVEN_HOME "bin/$mavenCommand"
        if (Test-Path $candidate) { return (Resolve-Path $candidate).Path }
    }

    if (!$windows) { throw 'Maven not found. Install Maven or pass -Maven.' }
    $ideaBins = @()
    foreach ($ideaRoot in @((Join-Path $env:ProgramFiles 'JetBrains'), (Join-Path $env:LOCALAPPDATA 'Programs'))) {
        if (Test-Path $ideaRoot) {
            $ideaBins += Get-ChildItem $ideaRoot -Directory -Filter 'IntelliJ IDEA*' -ErrorAction SilentlyContinue |
                Sort-Object Name -Descending |
                ForEach-Object { Join-Path $_.FullName 'plugins\maven\lib\maven3\bin\mvn.cmd' }
        }
    }
    foreach ($candidate in $ideaBins) {
        if (Test-Path $candidate) { return (Resolve-Path $candidate).Path }
    }

    throw "Maven not found. Install Maven or pass -Maven 'C:\path\to\mvn.cmd'."
}

$jdk = Resolve-Jdk $JdkHome
$mvn = Resolve-Maven $Maven
$env:JAVA_HOME = $jdk

[xml]$pom = Get-Content (Join-Path $root 'pom.xml')
$version = $pom.project.version
$dist = Join-Path $root "dist/$version"
$loginSource = [IO.File]::ReadAllText((Join-Path $root 'src/main/java/io/pclnt/minecraft/MicrosoftLogin.java'))
$hasClientId = $loginSource -match 'DEFAULT_CLIENT_ID\s*=\s*"([^"]+)"'
if ($hasClientId -and !$NoSources) {
    Write-Warning 'The source contains a built-in Microsoft client ID. Skipping the source ZIP.'
    $NoSources = $true
}

$javafxClassifiers = @{
    'windows-x64'   = 'win'
    'linux-x64'     = 'linux'
    'linux-aarch64' = 'linux-aarch64'
    'macos-x64'     = 'mac'
    'macos-arm64'   = 'mac-aarch64'
}

$nativeLibraries = @{
    'windows-x64'   = 'glass.dll'
    'linux-x64'     = 'libglass.so'
    'linux-aarch64' = 'libglass.so'
    'macos-x64'     = 'libglass.dylib'
    'macos-arm64'   = 'libglass.dylib'
}

$mediaLibraries = @{
    'windows-x64' = 'jfxmedia.dll'
    'linux-x64' = 'libjfxmedia.so'
    'linux-aarch64' = 'libjfxmedia.so'
    'macos-x64' = 'libjfxmedia.dylib'
    'macos-arm64' = 'libjfxmedia.dylib'
}

function Assert-NativeArchitecture {
    param($Entry, [string]$Target)
    $reader = [IO.BinaryReader]::new($Entry.Open())
    try {
        $header = $reader.ReadBytes(64)
        $machine = switch ($Target) {
            'windows-x64' {
                $offset = [BitConverter]::ToInt32($header, 60)
                if ([BitConverter]::ToUInt16($header, 0) -eq 0x5a4d -and $offset -ge 64 -and $offset -le 65536) {
                    $null = $reader.ReadBytes($offset - 64)
                    if ($reader.ReadUInt32() -eq 0x4550) { $reader.ReadUInt16() }
                }
            }
            { $_.StartsWith('linux') } {
                if ([BitConverter]::ToUInt32($header, 0) -eq 0x464c457f -and $header[4] -eq 2 -and $header[5] -eq 1) {
                    [BitConverter]::ToUInt16($header, 18)
                }
            }
            { $_.StartsWith('macos') } {
                if ([BitConverter]::ToString($header, 0, 4) -eq 'CF-FA-ED-FE') { [BitConverter]::ToUInt32($header, 4) }
            }
        }
        $expected = @{
            'windows-x64' = 0x8664; 'linux-x64' = 0x3e; 'linux-aarch64' = 0xb7
            'macos-x64' = 0x01000007; 'macos-arm64' = 0x0100000c
        }
        if ($machine -ne $expected[$Target]) {
            throw "$($Entry.FullName) contains a native binary for a different architecture than $Target."
        }
    } finally { $reader.Dispose() }
}

function Confirm-LauncherJar {
    param([string]$Jar, [string]$Target)
    $zip = [IO.Compression.ZipFile]::OpenRead($Jar)
    try {
        $entries = @(
            'META-INF/MANIFEST.MF', 'io/pclnt/Main.class', 'io/pclnt/LauncherApp.class',
            'io/pclnt/ui/launcher.fxml', 'io/pclnt/ui/pcl-icon-32.png', 'io/pclnt/ui/pcl-icon-48.png',
            'io/pclnt/ui/pcl-shortcut.ico', $nativeLibraries[$Target], $mediaLibraries[$Target]
        )
        foreach ($path in $entries) {
            $entry = $zip.GetEntry($path)
            if (!$entry -or !$entry.Length) { throw "$Jar is missing $path." }
        }
        # A stale build directory must not mix the two launcher variants.
        $login = $zip.GetEntry('io/pclnt/minecraft/MicrosoftLogin.class')
        if (!$login) { throw "$Jar is missing MicrosoftLogin.class." }
        $reader = [IO.StreamReader]::new($login.Open(), [Text.Encoding]::ASCII)
        try { $hasDefault = $reader.ReadToEnd().Contains('DEFAULT_CLIENT_ID') } finally { $reader.Dispose() }
        if ($hasDefault -ne $hasClientId) {
            throw "Microsoft login configuration mismatch in $Jar. Recompile this project before publishing."
        }
        $reader = [IO.StreamReader]::new($zip.GetEntry('META-INF/MANIFEST.MF').Open())
        try { $manifest = $reader.ReadToEnd() } finally { $reader.Dispose() }
        if ($manifest -notmatch '(?m)^Main-Class: io\.pclnt\.Main\r?$' -or
            $manifest -notmatch ('(?m)^PCL-NT-Platform: ' + [regex]::Escape($Target) + '\r?$')) {
            throw "$Jar has an incorrect launch manifest."
        }
        $glass = @($nativeLibraries.Values | Select-Object -Unique | Where-Object { $zip.GetEntry($_) })
        $media = @($mediaLibraries.Values | Select-Object -Unique | Where-Object { $zip.GetEntry($_) })
        if ($glass.Count -ne 1 -or $media.Count -ne 1) { throw "$Jar mixes JavaFX native platforms." }
        Assert-NativeArchitecture ($zip.GetEntry($nativeLibraries[$Target])) $Target
        Assert-NativeArchitecture ($zip.GetEntry($mediaLibraries[$Target])) $Target
    } finally { $zip.Dispose() }
}

Write-Host "PCL-NT $version"
Write-Host "  JDK  : $jdk"
Write-Host "  Maven: $mvn"
Write-Host "  Dest : $dist"
Write-Host ''

New-Item -ItemType Directory -Force -Path $dist | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem
$built = New-Object System.Collections.Generic.List[object]

foreach ($name in ($Platform | Select-Object -Unique)) {
    $classifier = $javafxClassifiers[$name]
    Write-Host "==> Building $name (JavaFX classifier: $classifier)"

    $mavenArgs = @(
        '-B',
        '--no-transfer-progress',
        '-f',
        (Join-Path $root 'pom.xml'),
        '-DskipTests',
        "-Djavafx.platform=$classifier",
        "-Dpclnt.platform=$name"
    )
    if ($MavenRepoLocal) { $mavenArgs += "-Dmaven.repo.local=$MavenRepoLocal" }
    if ($MavenOffline -eq 'true') { $mavenArgs += '-o' }
    $mavenArgs += 'package'
    Push-Location -LiteralPath $root
    try { & $mvn @mavenArgs } finally { Pop-Location }
    if ($LASTEXITCODE -ne 0) {
        throw "Maven build failed for $name (exit code $LASTEXITCODE)."
    }

    $sourceJar = Join-Path $root "target/pcl-nt-$version-$name.jar"
    if (-not (Test-Path $sourceJar)) {
        throw "Expected jar was not produced: $sourceJar"
    }

    Confirm-LauncherJar $sourceJar $name

    $labels = if ($name -eq 'linux-x64') { 'ubuntu-debian-x64', 'arch-linux-x64' } else { $name }
    foreach ($label in $labels) {
        $destJar = Join-Path $dist "PCL-NT-$version-$label.jar"
        Copy-Item -LiteralPath $sourceJar -Destination $destJar -Force
        $item = Get-Item -LiteralPath $destJar
        $built.Add([pscustomobject]@{
                Platform = $label
                File     = $item.Name
                SizeMB   = [math]::Round($item.Length / 1MB, 1)
            })
    }
    Write-Host ''
}

& (Join-Path $PSScriptRoot 'packaging/package-native.ps1') -Platform $Platform -Version $version -Dist $dist

if (-not $NoSources) {
    Write-Host '==> Building source archive (without PCL-2/PCL-CE)'
    $sourceZip = Join-Path $dist "PCL-NT-$version-sources.zip"
    if (Test-Path $sourceZip) { Remove-Item $sourceZip -Force }

    $archive = [System.IO.Compression.ZipFile]::Open($sourceZip, [System.IO.Compression.ZipArchiveMode]::Create)
    try {
        $include = @('pom.xml', 'README.md', 'LICENSE', '.gitignore', 'src', 'tools', '.run')
        foreach ($entry in $include) {
            $path = Join-Path $root $entry
            if (-not (Test-Path $path)) { continue }
            if (Test-Path $path -PathType Leaf) {
                [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $path, $entry) | Out-Null
                continue
            }
            Get-ChildItem $path -Recurse -File | ForEach-Object {
                $relative = $_.FullName.Substring($root.Length + 1) -replace '\\', '/'
                [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $_.FullName, $relative) | Out-Null
            }
        }
    }
    finally {
        $archive.Dispose()
    }
    $sourceItem = Get-Item $sourceZip
    Write-Host ("    {0} ({1} MB)" -f $sourceItem.Name, [math]::Round($sourceItem.Length / 1MB, 1))
    Write-Host ''
}

Write-Host 'Built artifacts:'
$built | Format-Table -AutoSize | Out-String | Write-Host
Write-Host "Output directory: $dist"
