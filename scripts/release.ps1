# Requires AdvanceCOMP. Recompress a copy of the shaded jar with Zopfli.
$ErrorActionPreference = 'Stop'
$projectDir = Split-Path -Parent $PSScriptRoot
if (-not (Get-Command advzip -ErrorAction SilentlyContinue)) {
    throw 'Install AdvanceCOMP and put advzip on PATH to build a release jar.'
}

$properties = Get-Content -Raw -LiteralPath (Join-Path $projectDir 'gradle.properties')
$version = [regex]::Match($properties, '(?m)^\s*pluginVersion\s*=(.*)$').Groups[1].Value.Trim()
if (-not $version) { throw 'pluginVersion was not found in gradle.properties' }

$wrapper = if ($PSVersionTable.Platform -eq 'Unix') { 'gradlew' } else { 'gradlew.bat' }
& (Join-Path $projectDir $wrapper) -p $projectDir build '-Poraxen_compiled=true' "-PpluginVersion=$version"
if ($LASTEXITCODE -ne 0) { throw "Gradle build failed with exit code $LASTEXITCODE" }

$jar = "oraxen-$version.jar"
$sourceJar = Get-Item -LiteralPath (Join-Path $projectDir "build/libs/$jar")
$releaseDir = Join-Path $projectDir 'build/release'
$releaseJar = Join-Path $releaseDir $jar
$tempDir = Join-Path $releaseDir ([System.IO.Path]::GetRandomFileName())
$tempJar = Join-Path $tempDir $jar
New-Item -ItemType Directory -Path $tempDir -Force | Out-Null
try {
    Copy-Item -LiteralPath $sourceJar.FullName -Destination $tempJar
    Write-Host "Compressing $jar with Zopfli. This may take a few minutes."
    & advzip -q -z -4 $tempJar
    if ($LASTEXITCODE -ne 0) { throw 'Could not compress the release jar' }
    & advzip -q -t $tempJar
    if ($LASTEXITCODE -ne 0) { throw 'The release jar failed its integrity check' }
    Move-Item -LiteralPath $tempJar -Destination $releaseJar -Force
    $releaseSize = (Get-Item -LiteralPath $releaseJar).Length
    Write-Host "The Gradle jar is $($sourceJar.Length) bytes. The release jar is $releaseSize bytes."
    Write-Host "Saved the release jar to $releaseJar"
} finally {
    Remove-Item -LiteralPath $tempDir -Recurse -Force
}
