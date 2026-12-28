param(
    [string]$PcHost = '',
    [int]$Port = 8080,
    [string]$UpdatesDir = '',
    [string]$Artifacts = '',
    [string]$Id = '',
    [string]$Pin = '',
    [string]$BaseUrl = '',
    [switch]$GenerateOnly
)

# task-155：把**组件包 + components.json** 发布到 LAN 静态更新源（.artifacts/updates/components/），
# 让 K40 能直接拉到。**不改** tools/serve-updates.ps1 —— 它默认就服务 .artifacts\updates 整个目录（-Port 8080），
# 所以 /components/... 这条路径天然可访问；本脚本只负责「生成清单 + 拷包 + 发布后自查 + 打印真机验证命令」。
#
# 用法：
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools/components/publish-components-to-lan.ps1
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools/components/publish-components-to-lan.ps1 -Id ocr
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools/components/publish-components-to-lan.ps1 -Pin ocr=<sha256>
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools/components/publish-components-to-lan.ps1 -GenerateOnly
#
# 退出码：0 = 发布并自查通过；1 = 有问题（清单生成/发布/自查失败）。

$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$generator = Join-Path $repoRoot 'tools/components/build-components-manifest.mjs'
if (-not (Test-Path $generator)) {
    Write-Error "找不到生成器：$generator（请在仓库内运行）"
    exit 1
}
if ($UpdatesDir -eq '') { $UpdatesDir = Join-Path $repoRoot '.artifacts/updates' }
if (-not (Test-Path $UpdatesDir)) {
    Write-Error "更新源目录不存在：$UpdatesDir（它由 tools/serve-updates.ps1 维护；先确认路径）"
    exit 1
}
$componentsDir = Join-Path $UpdatesDir 'components'
New-Item -ItemType Directory -Force -Path $componentsDir | Out-Null

# 1) 本机 LAN IP：优先 -PcHost；否则取第一块非 Hyper-V 的 IPv4（vEthernet 是虚拟交换机，不是 LAN）
if ($PcHost -eq '') {
    try {
        $candidates = @(Get-NetIPAddress -AddressFamily IPv4 -ErrorAction Stop |
            Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' -and $_.InterfaceAlias -notlike '*vEthernet*' } |
            Select-Object -ExpandProperty IPAddress)
        if ($candidates.Count -gt 0) { $PcHost = $candidates[0] }
    } catch {
        $PcHost = ''
    }
    if ($PcHost -eq '') { $PcHost = '192.168.10.7' }
}
if ($BaseUrl -eq '') { $BaseUrl = ('http://' + $PcHost + ':' + $Port + '/components/') }
if (-not $BaseUrl.EndsWith('/')) { $BaseUrl = ($BaseUrl + '/') }

$manifestPath = Join-Path $componentsDir 'components.json'
$nodeArgs = @($generator)
if ($Artifacts -ne '') { $nodeArgs += @('--artifacts', $Artifacts) }
if ($Id -ne '') { $nodeArgs += @('--id', $Id) }
if ($Pin -ne '') { $nodeArgs += @('--pin', $Pin) }
$nodeArgs += @('--base-url', $BaseUrl)
if ($GenerateOnly) {
    $outPath = Join-Path $repoRoot ('.artifacts/components-manifest-' + (Get-Date).ToString('yyyyMMdd') + '/components.json')
    $nodeArgs += @('--out', $outPath)
    Write-Host ('== 1/3 生成清单（不发布）: ' + $outPath + ' ==')
} else {
    $nodeArgs += @('--publish', '--updates-dir', $UpdatesDir, '--out', $manifestPath)
    Write-Host ('== 1/3 生成清单 + 拷包到 LAN 更新源: ' + $componentsDir + ' ==')
}
& node @nodeArgs
if ($LASTEXITCODE -ne 0) {
    Write-Error "清单生成/发布失败（node exit=$LASTEXITCODE）"
    exit 1
}

if ($GenerateOnly) {
    Write-Host '== 2/3 发布后自查：跳过（-GenerateOnly） =='
} else {
    Write-Host '== 2/3 发布后自查（清单里每个包在盘上存在且 sha256/大小都对） =='
    $verifyArgs = @($generator, '--verify', $manifestPath, '--updates-dir', $UpdatesDir)
    if ($Artifacts -ne '') { $verifyArgs += @('--artifacts', $Artifacts) }
    & node @verifyArgs
    if ($LASTEXITCODE -ne 0) {
        Write-Error "发布后自查失败（node exit=$LASTEXITCODE）"
        exit 1
    }
}

# 3) 真机可复现的验证命令（K40 与 PC 各给一条；都只读，不改任何东西）
Write-Host ''
Write-Host '== 3/3 验证命令（K40 真机 / PC） =='
Write-Host ('清单（PC 先验）: curl.exe -s http://' + $PcHost + ':' + $Port + '/components/components.json')
Write-Host ('包（PC 先验）  : curl.exe -sI http://' + $PcHost + ':' + $Port + '/components/ocr-component-1.0.1.zip')
Write-Host ('K40 浏览器直接打开: http://' + $PcHost + ':' + $Port + '/components/components.json')
Write-Host 'K40 脚本内（Auto.js）：'
Write-Host ("  let r = http.get('http://" + $PcHost + ':' + $Port + "/components/components.json');")
Write-Host '  log(r.body.string());'
Write-Host '真机端到端（下载器本身，走 Provisioner/UI 或脚本桥）：'
Write-Host ("  ComponentDownloader.downloadFromCatalog(ctx, 'http://" + $PcHost + ':' + $Port + "/components/components.json', 'ocr', appVersionCode, null)")
Write-Host ''
Write-Host '注意：静态服务不是本脚本起的（不改 tools/serve-updates.ps1）。要起服务，用下面任一方式：'
Write-Host ('  python "' + (Join-Path $PSScriptRoot '..\serve_update_ranges.py') + '" ' + $Port + ' --bind 0.0.0.0 --directory "' + $UpdatesDir + '"')
Write-Host '  或在发版时照常跑 tools/serve-updates.ps1（它默认 -Dir .artifacts\updates -Port 8080，components/ 在其下）'
Write-Host ''
Write-Host ('RESULT: COMPONENTS-PUBLISHED base=' + $BaseUrl + ' manifest=' + $manifestPath)
exit 0
