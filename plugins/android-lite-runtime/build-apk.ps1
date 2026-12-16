# SPDX-License-Identifier: GPL-3.0-only
[CmdletBinding()]
param(
    [string]$Lab = (Join-Path $PSScriptRoot 'build'),
    [string]$Sdk = 'C:\Android',
    [string]$Jdk = $env:JAVA_HOME,
    [string]$KeyStore = (Join-Path $HOME '.android\debug.keystore'),
    [string]$Upstream,
    [switch]$RebuildNative
)
$ErrorActionPreference = 'Stop'
if (-not $Upstream) {
    $Upstream = Join-Path $PSScriptRoot 'wayondroid'
    if (-not (Test-Path -LiteralPath $Upstream)) { $Upstream = Join-Path $Lab 'wayondroid' }
}
if (-not $Jdk -or -not (Test-Path -LiteralPath (Join-Path $Jdk 'bin\javac.exe'))) {
    throw '请在 JAVA_HOME 或 -Jdk 中指定 JDK 17。'
}
$options = @('-B', (Join-Path $PSScriptRoot 'build-apk.py'), '--lab', $Lab, '--sdk', $Sdk, '--jdk', $Jdk,
    '--keystore', $KeyStore, '--source', $Upstream)
if ($RebuildNative) { $options += '--rebuild-native' }
& python @options
if ($LASTEXITCODE -ne 0) { throw "轻量 Android 配套 APK 构建失败，退出码 $LASTEXITCODE" }

