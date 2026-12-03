# task-148 PoC: offline verification of the file-form component loader.
#   - compiles the Android-facing loader against android.jar (proves the API usage compiles)
#   - compiles the 3 pure-Java classes WITHOUT android.jar (proves they have no Android dependency)
#   - runs VerifyJvm (manifest / zip extraction / zip-slip / class loading / reflection / failure codes)
# No gradle, no adb, no device. Everything lands in output/file-comp-poc-20261116/verify/.
#
# Usage:
#   pwsh -File tools\fixtures\file-component\verify-jvm.ps1
#   pwsh -File tools\fixtures\file-component\verify-jvm.ps1 -JavaHome 'C:/Program Files/Microsoft/jdk-17.0.19.10-hotspot'
param(
    [string]$JavaHome = "",
    [string]$AndroidSdk = "",
    [string]$OrgJsonJar = ""
)

$ErrorActionPreference = 'Continue'   # native tools write to stderr; we check $LASTEXITCODE ourselves
# VerifyJvm prints Chinese; force UTF-8 so console/log capture is readable on Windows.
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false) } catch { }
try { $env:JAVA_TOOL_OPTIONS = '' } catch { }
# verify-jvm.ps1 lives in <repo>/tools/fixtures/file-component => repo is 3 levels up
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..')).Path
$compRoot = Join-Path $repo 'modules\engine\src\main\java\com\stardust\autojs\components'
$out = Join-Path $repo 'output\file-comp-poc-20261116\verify'
$fixture = Join-Path $repo 'tools\fixtures\file-component'
if (Test-Path $out) { Remove-Item -Recurse -Force $out }
New-Item -ItemType Directory -Force -Path $out | Out-Null

function Resolve-JavaHome {
    param([string]$Explicit)
    if ($Explicit -and (Test-Path (Join-Path $Explicit 'bin\javac.exe'))) { return (Resolve-Path $Explicit).Path }
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\javac.exe'))) { return (Resolve-Path $env:JAVA_HOME).Path }
    $msc = 'C:\Program Files\Microsoft'
    if (Test-Path $msc) {
        $candidate = Get-ChildItem $msc -Directory | Where-Object { $_.Name -like 'jdk-17*' } | Sort-Object Name -Descending | Select-Object -First 1
        if ($candidate -and (Test-Path (Join-Path $candidate.FullName 'bin\javac.exe'))) { return $candidate.FullName }
    }
    return $null
}

function Resolve-AndroidJar {
    param([string]$Explicit)
    $candidates = @()
    if ($Explicit) { $candidates += $Explicit }
    if ($env:ANDROID_HOME) { $candidates += $env:ANDROID_HOME }
    $localProps = Join-Path $repo 'local.properties'
    if (Test-Path $localProps) {
        foreach ($line in Get-Content $localProps) {
            if ($line.Trim().StartsWith('sdk.dir=')) { $candidates += $line.Split('=', 2)[1].Trim() }
        }
    }
    $candidates += 'C:\Android'
    foreach ($sdk in $candidates) {
        if (-not (Test-Path $sdk)) { continue }
        $jar = Get-ChildItem (Join-Path $sdk 'platforms') -Directory -ErrorAction SilentlyContinue |
            Sort-Object Name -Descending |
            ForEach-Object { Join-Path $_.FullName 'android.jar' } |
            Where-Object { Test-Path $_ } |
            Select-Object -First 1
        if ($jar) { return $jar }
    }
    return $null
}

function Resolve-OrgJsonJar {
    param([string]$Explicit)
    if ($Explicit -and (Test-Path $Explicit)) { return (Resolve-Path $Explicit).Path }
    $cache = Join-Path $env:USERPROFILE '.gradle\caches\modules-2\files-2.1\org.json\json'
    if (Test-Path $cache) {
        $jar = Get-ChildItem $cache -Recurse -Filter 'json-*.jar' -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -notmatch 'sources|javadoc' } |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if ($jar) { return $jar.FullName }
    }
    return $null
}

$javaHomePath = Resolve-JavaHome $JavaHome
if (-not $javaHomePath) { Write-Host 'FAIL: no JDK 17 found (pass -JavaHome)'; exit 2 }
$androidJar = Resolve-AndroidJar $AndroidSdk
if (-not $androidJar) { Write-Host 'FAIL: no android.jar found (pass -AndroidSdk)'; exit 2 }
$jsonJar = Resolve-OrgJsonJar $OrgJsonJar
if (-not $jsonJar) { Write-Host 'FAIL: no org.json jar found (pass -OrgJsonJar)'; exit 2 }

$javac = Join-Path $javaHomePath 'bin\javac.exe'
$java = Join-Path $javaHomePath 'bin\java.exe'
Write-Host "javac      = $javac"
Write-Host "android.jar= $androidJar"
Write-Host "org.json   = $jsonJar"
Write-Host "out        = $out"
Write-Host ''

# ---- A) Android-facing compile: all 4 classes against android.jar (Context/DexClassLoader/Log must resolve)
$aOut = Join-Path $out 'classes-android'
New-Item -ItemType Directory -Force -Path $aOut | Out-Null
$allSources = @(Get-ChildItem $compRoot -Filter '*.java' | ForEach-Object { $_.FullName })
& $javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -nowarn "-cp" "$androidJar;$jsonJar" -d $aOut @allSources
if ($LASTEXITCODE -ne 0) { Write-Host 'FAIL: step A (Android-facing compile)'; exit 1 }
Write-Host "OK  step A: Android-facing loader compiles against android.jar ($($allSources.Count) files)"

# ---- B) Pure-Java compile: only the 3 Android-free classes, WITHOUT android.jar on the classpath
$bOut = Join-Path $out 'classes-pure'
New-Item -ItemType Directory -Force -Path $bOut | Out-Null
$pureSources = @(
    (Join-Path $compRoot 'ComponentManifest.java'),
    (Join-Path $compRoot 'ComponentArchive.java'),
    (Join-Path $compRoot 'ComponentEntryProbe.java')
)
& $javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -nowarn "-cp" $jsonJar -d $bOut @pureSources
if ($LASTEXITCODE -ne 0) { Write-Host 'FAIL: step B (pure classes must not need android.jar)'; exit 1 }
$androidRefs = Select-String -Path (Join-Path $bOut '*.class') -Pattern 'android/' -SimpleMatch -ErrorAction SilentlyContinue
if ($androidRefs) { Write-Host 'FAIL: pure classes still reference android/*'; exit 1 }
Write-Host 'OK  step B: ComponentManifest/Archive/EntryProbe compile with no android.jar (no Android dependency)'

# ---- C) fixture component classes (plain JVM classes; the device artifact ships dex instead)
$cOut = Join-Path $out 'fixture-classes'
New-Item -ItemType Directory -Force -Path $cOut | Out-Null
$fixtureSources = @(Get-ChildItem (Join-Path $fixture 'src') -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
& $javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -nowarn -d $cOut @fixtureSources
if ($LASTEXITCODE -ne 0) { Write-Host 'FAIL: step C (fixture compile)'; exit 1 }
Write-Host 'OK  step C: fixture ComponentEntry compiles'

# ---- D) verifier
$vOut = Join-Path $out 'verify-classes'
New-Item -ItemType Directory -Force -Path $vOut | Out-Null
& $javac -encoding UTF-8 -nowarn "-cp" "$bOut;$jsonJar" -d $vOut (Join-Path $PSScriptRoot 'verify\VerifyJvm.java')
if ($LASTEXITCODE -ne 0) { Write-Host 'FAIL: step D (verify compile)'; exit 1 }
Write-Host 'OK  step D: VerifyJvm compiles'
Write-Host ''

# ---- E) run
$componentZip = Join-Path $repo 'output\file-comp-poc-20261116\poc-component.zip'
$componentJson = Join-Path $fixture 'component.json'
& $java "-Dfile.encoding=UTF-8" "-cp" "$bOut;$jsonJar;$vOut" VerifyJvm $cOut $componentJson $componentZip
$code = $LASTEXITCODE
Write-Host ''
if ($code -ne 0) { Write-Host "FAIL: VerifyJvm exit=$code"; exit $code }
Write-Host 'ALL OFFLINE CHECKS PASSED'
exit 0
