param(
    [string]$Zip = '',
    [string]$OutDir = '',
    [string]$ExpectSha = '',
    [string]$Catalog = ''
)

# task-155：用**真类**（ComponentDownloader + ComponentInstaller + ComponentStore）在 JVM 上端到端跑一遍
# 「联网下载 → sha256/大小校验 → 解压安装 → 缓存命中 → 断点续传 → 失败码」。
#
# 为什么是 PowerShell：与 tools/components/verify-poc-java.ps1 同一条链（JDK 17 + android.jar 的符号 +
# 真 org.json 实现 jar），不适合塞进零依赖的 .mjs；而且本机 HTTP 服务要用 com.sun.net.httpserver（JDK 自带）。
#
# 用法：
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools/components/verify-downloader-jvm.ps1
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools/components/verify-downloader-jvm.ps1 -Zip <zip>
#
# 退出码：0 = 全部 PASS；1 = 有 FAIL；2 = 工具链缺失（不是代码的问题，不会误报成 FAIL）
# 环境变量（都可选）：JAVA_HOME / JSON_JAR / ANDROID_JAR / OUT_DIR

$ErrorActionPreference = 'Stop'

# 控制台按 UTF-8 输出，否则中文断言名在 PS 5.1 里显示成乱码（本文件本身是 UTF-8 with BOM）
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false) } catch { }

$repoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
if (-not (Test-Path (Join-Path $repoRoot 'modules/engine/src/main/java/com/stardust/autojs/components/ComponentDownloader.java'))) {
    Write-Error "请在仓库内运行（找不到 components/ComponentDownloader.java），repoRoot=$repoRoot"
    exit 2
}

function Resolve-JdkHome {
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin/javac.exe'))) { return $env:JAVA_HOME }
    $roots = @('C:/Program Files/Microsoft', 'C:/Program Files/Java', 'C:/Program Files/Eclipse Adoptium')
    foreach ($root in $roots) {
        if (-not (Test-Path $root)) { continue }
        $candidates = @(Get-ChildItem -Path $root -Directory -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -match 'jdk-(17|21|11)' } | Sort-Object Name -Descending)
        foreach ($candidate in $candidates) {
            if (Test-Path (Join-Path $candidate.FullName 'bin/javac.exe')) { return $candidate.FullName }
        }
    }
    return $null
}

function Resolve-JsonJar {
    if ($env:JSON_JAR -and (Test-Path $env:JSON_JAR)) { return (Resolve-Path $env:JSON_JAR).Path }
    $cacheRoots = @((Join-Path $env:USERPROFILE '.gradle/caches/modules-2/files-2.1/org.json/json'),
                    'E:/.gradle/caches/modules-2/files-2.1/org.json/json')
    foreach ($cacheRoot in $cacheRoots) {
        if (-not (Test-Path $cacheRoot)) { continue }
        $jars = @(Get-ChildItem -Path $cacheRoot -Recurse -Filter 'json-*.jar' -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending)
        if ($jars.Count -gt 0) { return $jars[0].FullName }
    }
    return $null
}

function Resolve-AndroidJar {
    if ($env:ANDROID_JAR -and (Test-Path $env:ANDROID_JAR)) { return (Resolve-Path $env:ANDROID_JAR).Path }
    $platforms = 'C:/Android/platforms'
    if (-not (Test-Path $platforms)) { return $null }
    $candidates = @(Get-ChildItem -Path $platforms -Directory -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending)
    foreach ($candidate in $candidates) {
        $jar = Join-Path $candidate.FullName 'android.jar'
        if (Test-Path $jar) { return $jar }
    }
    return $null
}

$jdk = Resolve-JdkHome
$jsonJar = Resolve-JsonJar
$androidJar = Resolve-AndroidJar
if (-not $jdk) {
    Write-Host 'SKIP: 找不到 JDK（设 JAVA_HOME 或装 JDK 17）——不是代码的问题'
    exit 2
}
if (-not $jsonJar) {
    Write-Host 'SKIP: 找不到 org.json 实现 jar（设 JSON_JAR；通常就在 ~/.gradle/caches 里）——不是代码的问题'
    exit 2
}
if (-not $androidJar) {
    Write-Host 'SKIP: 找不到 android.jar（设 ANDROID_JAR，或在 C:/Android/platforms/*/android.jar）——不是代码的问题'
    exit 2
}

if ($Zip -eq '') {
    $Zip = Join-Path $repoRoot '.artifacts/ocr-component-pack-20261116/ocr-component-1.0.1.zip'
}
if (-not (Test-Path -LiteralPath $Zip)) {
    Write-Error "组件包不存在：$Zip（先用 tools/components/build-ocr-component.mjs 打一个）"
    exit 2
}
$zipPath = (Resolve-Path -LiteralPath $Zip).Path

$stamp = (Get-Date).ToString('yyyyMMdd')
if ($OutDir -eq '') {
    $OutDir = Join-Path $repoRoot ".artifacts/comp-downloader-$stamp/jvm"
}
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$classesDir = Join-Path $OutDir 'classes'
# 每次都清：避免上一次编出来的 .class 掩盖这一版的编译错误
if (Test-Path $classesDir) { Remove-Item -Recurse -Force $classesDir }
New-Item -ItemType Directory -Force -Path $classesDir | Out-Null
$workDir = Join-Path $OutDir 'work'
if (Test-Path $workDir) { Remove-Item -Recurse -Force $workDir }

$componentsDir = Join-Path $repoRoot 'modules/engine/src/main/java/com/stardust/autojs/components'
$sources = @(
    (Join-Path $componentsDir 'ComponentDownloader.java'),
    (Join-Path $repoRoot 'tools/components/verify/ComponentDownloaderCheck.java')
)

Write-Host '== compile (真类 + 校验器) =='
Write-Host "   jdk       = $jdk"
Write-Host "   json.jar  = $jsonJar"
Write-Host "   android   = $androidJar"
$compileCp = "$androidJar;$jsonJar"
$javacArgs = @('-encoding', 'UTF-8', '-source', '8', '-target', '8', '-Xlint:-options',
    '-cp', $compileCp,
    '-sourcepath', (Join-Path $repoRoot 'modules/engine/src/main/java'),
    '-d', $classesDir) + $sources
& (Join-Path $jdk 'bin/javac.exe') @javacArgs
if ($LASTEXITCODE -ne 0) { Write-Error "javac 失败（exit=$LASTEXITCODE）"; exit 2 }

Write-Host '== run ComponentDownloaderCheck =='
# classpath 顺序：自编译类 → 真 org.json（必须先于 android.jar，否则拿到 android 的 Stub 版） → android.jar
$runCp = "$classesDir;$jsonJar;$androidJar"
$runArgs = @($zipPath, $workDir)
# 注意：PowerShell 展开参数数组时会**丢掉空字符串**，所以「不指定期望 sha」必须传占位符 '-'
if ($ExpectSha -ne '') { $runArgs += $ExpectSha } else { $runArgs += '-' }
if ($Catalog -eq '') {
    $defaultCatalog = Join-Path $repoRoot '.artifacts/updates/components/components.json'
    if (Test-Path -LiteralPath $defaultCatalog) { $Catalog = $defaultCatalog }
}
if ($Catalog -ne '') {
    if (-not (Test-Path -LiteralPath $Catalog)) {
        Write-Error "清单不存在：$Catalog"
        exit 2
    }
    $runArgs += (Resolve-Path -LiteralPath $Catalog).Path
    Write-Host "   catalog   = $Catalog"
}
# 显式让 JVM 用 UTF-8 写 stdout/stderr：否则中文断言名在 PS 5.1 控制台是乱码
$javaArgs = @('-Dsun.stdout.encoding=UTF-8', '-Dsun.stderr.encoding=UTF-8',
    '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
    '-cp', $runCp, 'ComponentDownloaderCheck') + $runArgs
& (Join-Path $jdk 'bin/java.exe') @javaArgs
$exit = $LASTEXITCODE
if ($exit -eq 0) {
    Write-Host 'RESULT: DOWNLOADER-JVM OK（下载/校验/安装/缓存/续传/失败码 全部 PASS）'
} else {
    Write-Host "RESULT: DOWNLOADER-JVM FAILED (exit=$exit)"
}
exit $exit
