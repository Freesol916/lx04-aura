<#
.SYNOPSIS
    一键部署包自检：解压到含空格/中文的自定义目录，干跑 + 实装 + 验证路径自适应。

.DESCRIPTION
    全程用隔离的 APPDATA，不会碰本机真实的 %APPDATA%\LX04Center\config.json，
    也不会启动桥接和控制中心（-NoBridge -NoHub -NoShortcut）。

    检查项：
      1. zip 能解开、Install-AURA.ps1 在位
      2. 干跑模式不报硬依赖错误、清单校验通过
      3. 真实安装（仅 PC 端）会在隔离 APPDATA 里写出 diyDir = 解压目录
      4. 解压后的控制中心 exe 能自己认出解压目录（--paths）

.PARAMETER Zip
    待测 zip；省略时取项目主目录里最新的 AURA-LX04-v*.zip。

.PARAMETER TestRoot
    解压位置，默认 E:\deploy-test\AURA 副屏 测试（故意带中文和空格）。

.PARAMETER Keep
    测完保留解压目录，便于手动点开看看。
#>
[CmdletBinding()]
param(
    [string]$Zip,
    [string]$TestRoot = 'E:\deploy-test\AURA 副屏 测试',
    [switch]$Keep
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if (-not $Zip) {
    $projDir = Split-Path $root -Parent
    $Zip = Get-ChildItem -Path $projDir -Filter 'AURA-LX04-v*.zip' -File -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
}
if (-not $Zip -or -not (Test-Path -LiteralPath $Zip)) { throw '找不到待测 zip，用 -Zip 指定' }

$results = New-Object System.Collections.Generic.List[object]
function Check([string]$name, [bool]$ok, [string]$detail = '') {
    $results.Add([pscustomobject]@{ 检查项 = $name; 结果 = $(if ($ok) { 'PASS' } else { 'FAIL' }); 说明 = $detail })
    $color = if ($ok) { 'Green' } else { 'Red' }
    Write-Host ("  [{0}] {1} {2}" -f $(if ($ok) { 'PASS' } else { 'FAIL' }), $name, $detail) -ForegroundColor $color
}

Write-Host ''
Write-Host "部署包自检：$Zip" -ForegroundColor Cyan

# 1) 解压
if (Test-Path -LiteralPath $TestRoot) { Remove-Item -LiteralPath $TestRoot -Recurse -Force }
New-Item -ItemType Directory -Force -Path $TestRoot | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem
[IO.Compression.ZipFile]::ExtractToDirectory($Zip, $TestRoot)
$top = Get-ChildItem -LiteralPath $TestRoot -Directory | Select-Object -First 1
$installer = Join-Path $top.FullName 'deploy\Install-AURA.ps1'
$cmd = Join-Path $top.FullName 'AURA-Install.cmd'
Check '解压后 Install-AURA.ps1 在位' (Test-Path -LiteralPath $installer) $top.Name
Check '解压后 AURA-Install.cmd 在位' (Test-Path -LiteralPath $cmd)

# 2) 隔离配置，干跑（注意：.NET 的 ApplicationData 不认 APPDATA 环境变量，得用 LX04_CONFIG 指定）
$appdata = Join-Path $TestRoot '_appdata'
New-Item -ItemType Directory -Force -Path $appdata | Out-Null
$testCfg = Join-Path $appdata 'LX04Center\config.json'
$saved = $env:APPDATA
$savedCfg = $env:LX04_CONFIG
$env:APPDATA = $appdata
$env:LX04_CONFIG = $testCfg
try {
    $dryOut = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $installer -DryRun -SkipApps -NoShortcut -NoHub -NoBridge 2>&1 | Out-String
    $dryCode = $LASTEXITCODE
    Check '干跑退出码为 0' ($dryCode -eq 0) ("exit=" + $dryCode)
    Check '干跑识别出部署包完整' ($dryOut -match '部署包完整' -or $dryOut -match '没有 manifest') ''
    Check '干跑没有硬依赖错误' ($dryOut -notmatch '\[X\]') ''
    Check '干跑写出了执行计划' ($dryOut -match '干跑完成') ''

    # 3) 真实安装（仅 PC 端，不启动任何东西）
    $realOut = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $installer -SkipApps -NoShortcut -NoHub -NoBridge 2>&1 | Out-String
    $realCode = $LASTEXITCODE
    Check '实装（仅 PC 端）退出码为 0' ($realCode -eq 0) ("exit=" + $realCode)
    $cfgFile = $testCfg
    $cfgOk = $false; $diy = ''
    if (Test-Path -LiteralPath $cfgFile) {
        $cfg = Get-Content -LiteralPath $cfgFile -Raw | ConvertFrom-Json
        $diy = $cfg.diyDir
        $cfgOk = ($diy -eq $top.FullName)
    }
    Check '写出控制中心配置且 diyDir 指向自定义目录' $cfgOk $diy

    # 4) 解压后的控制中心能自己认出这个目录
    $hubExe = Join-Path $top.FullName 'deploy\payload\hub\LX04Center.exe'
    $pathsOut = Join-Path $TestRoot 'paths.txt'
    if (Test-Path -LiteralPath $hubExe) {
        # 先删掉配置，逼它自己从 exe 位置往上推
        Remove-Item -LiteralPath $cfgFile -Force -ErrorAction SilentlyContinue
        Start-Process -FilePath $hubExe -ArgumentList @('--paths', "`"$pathsOut`"") -Wait
        $paths = if (Test-Path -LiteralPath $pathsOut) { Get-Content -LiteralPath $pathsOut -Raw } else { '' }
        Check '控制中心能从 exe 位置反推项目根' ($paths -match [regex]::Escape($top.FullName)) ((($paths -split "`n") | Select-Object -First 3) -join ' / ')
    } else {
        Check '控制中心 exe 存在' $false $hubExe
    }

    # 5) 卸载脚本：在位、干跑能走完五步、干跑不动真实文件
    $unCmd = Join-Path $top.FullName 'AURA-Uninstall.cmd'
    $unPs1 = Join-Path $top.FullName 'deploy\Uninstall-AURA.ps1'
    Check '解压后卸载入口在位' ((Test-Path -LiteralPath $unCmd) -and (Test-Path -LiteralPath $unPs1))
    if (Test-Path -LiteralPath $unPs1) {
        $unOut = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $unPs1 -DryRun -Yes -KeepProject -KeepApks -KeepTunnel 2>&1 | Out-String
        $unCode = $LASTEXITCODE
        Check '卸载干跑退出码为 0' ($unCode -eq 0) ("exit=" + $unCode)
        $steps = ([regex]::Matches($unOut, '\[\d/5\]')).Count
        Check '卸载干跑列出五步' ($steps -ge 5) ("步骤=" + $steps)
        Check '卸载干跑没动项目目录' (Test-Path -LiteralPath (Join-Path $top.FullName 'AURA-Install.cmd')) ''
    }
}
finally {
    $env:APPDATA = $saved
    $env:LX04_CONFIG = $savedCfg
}

# 5) 汇总
Write-Host ''
$failed = @($results | Where-Object { $_.结果 -eq 'FAIL' }).Count
Write-Host ("结果：" + ($results.Count - $failed) + " 通过 / " + $failed + " 失败") -ForegroundColor $(if ($failed -eq 0) { 'Green' } else { 'Red' })

if (-not $Keep -and $failed -eq 0) { Remove-Item -LiteralPath $TestRoot -Recurse -Force -ErrorAction SilentlyContinue }
else { Write-Host ("测试目录保留：" + $TestRoot) -ForegroundColor Gray }

if ($failed -gt 0) { exit 1 }