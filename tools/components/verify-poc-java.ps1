param(
    [Parameter(Mandatory = $true)][string]$Zip,
    [string]$OutDir = ''
)

# task-149：用 PoC 的**真类**（ComponentManifest / ComponentArchive）在 JVM 上离线校验组件 zip。
#
# 为什么单独一个 PowerShell：仓库既有先例就是 tools/fixtures/file-component/verify-jvm.ps1（javac + java），
# 这条链需要 JDK + android.jar 的 org.json 符号 + 一个真 org.json 实现 jar，不适合塞进零依赖的 .mjs。
#
# 用法：
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools/components/verify-poc-java.ps1 -Zip .artifacts/ocr-component-pack-20261116/ocr-component-1.0.1.zip
#
# 环境变量（都可选）：JAVA_HOME / JSON_JAR（org.json 实现 jar 的显式路径）/ OUT_DIR
# 退出码：0 = 通过；1 = 有问题；2 = 工具链缺失（不是包的问题，不会误报成 FAIL）

$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
if (-not (Test-Path (Join-Path $repoRoot 'modules/engine/src/main/java/com/stardust/autojs/components/ComponentManifest.java'))) {
    Write-Error "请在仓库内运行（找不到 components/ComponentManifest.java），repoRoot=$repoRoot"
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

$jdk = Resolve-JdkHome
$jsonJar = Resolve-JsonJar
if (-not $jdk) {
    Write-Host 'SKIP: 找不到 JDK（设 JAVA_HOME 或装 JDK 17）——不是包的问题'
    exit 2
}
if (-not $jsonJar) {
    Write-Host 'SKIP: 找不到 org.json 实现 jar（设 JSON_JAR；通常就在 ~/.gradle/caches 里）——不是包的问题'
    exit 2
}

$zipPath = (Resolve-Path $Zip).Path
$stamp = (Get-Date).ToString('yyyyMMdd')
if ($OutDir -eq '') {
    $OutDir = Join-Path $repoRoot ".artifacts/ocr-component-pack-$stamp/poc-java"
}
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$classesDir = Join-Path $OutDir 'classes'
# 每次都清一遍：避免上一次编出来的 .class 掩盖这一版的编译错误
if (Test-Path $classesDir) { Remove-Item -Recurse -Force $classesDir }
New-Item -ItemType Directory -Force -Path $classesDir | Out-Null

$sources = @(
    (Join-Path $repoRoot 'modules/engine/src/main/java/com/stardust/autojs/components/ComponentManifest.java'),
    (Join-Path $repoRoot 'modules/engine/src/main/java/com/stardust/autojs/components/ComponentArchive.java'),
    (Join-Path $repoRoot 'tools/components/verify/ComponentZipCheck.java')
)

Write-Host "== compile (PoC 真类 + 校验器) =="
& (Join-Path $jdk 'bin/javac.exe') -encoding UTF-8 -source 8 -target 8 -Xlint:-options -cp $jsonJar -d $classesDir @sources
if ($LASTEXITCODE -ne 0) { Write-Error "javac 失败（exit=$LASTEXITCODE）"; exit 2 }

Write-Host "== run ComponentZipCheck =="
$cp = "$classesDir;$jsonJar"
& (Join-Path $jdk 'bin/java.exe') -cp $cp ComponentZipCheck $zipPath
$exit = $LASTEXITCODE
if ($exit -eq 0) {
    Write-Host 'RESULT: POC-JAVA OK（真 ComponentManifest/ComponentArchive 复验通过）'
} else {
    Write-Host "RESULT: POC-JAVA FAILED (exit=$exit)"
}
exit $exit
