<#
.SYNOPSIS
    打包 AURA 一键部署包：生成 payload 校验清单 → 按 git 跟踪文件打 zip → 打印摘要。

.DESCRIPTION
    只打仓库里被 git 跟踪的文件（外加刚生成的 manifest），因此不会混入 __pycache__、
    .runtime、截图临时文件。zip 内部统一一层前缀 AURA-LX04-v<版本>\，
    用户解压到任意目录（含空格、中文）都能直接跑 deploy\Install-AURA.ps1。

    版本号唯一来源是仓库根的 VERSION 文件；README 里的版本徽章会顺手改成同一个值，
    不再需要手动同步第二处。

.PARAMETER Version
    覆盖 VERSION 文件里的版本号（一般不用传）。

.PARAMETER OutDir
    输出目录，默认项目主目录。

.EXAMPLE
    pwsh -NoProfile -File .\tools\Pack-Release.ps1
#>
[CmdletBinding()]
param(
    [string]$Version,
    [string]$OutDir,
    # 只重算 deploy\payload\manifest.sha256 就退出：发版脚本要在 commit 之前先把清单刷新，
    # 否则「先提交、后打包」会让清单永远落后一个 commit，工作区永远脏
    [switch]$ManifestOnly
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$payload = Join-Path $root 'deploy\payload'
if (-not (Test-Path -LiteralPath $payload)) { throw "找不到 $payload" }
if (-not $OutDir) { $OutDir = Split-Path $root -Parent }
if (-not $Version) {
    $verFile = Join-Path $root 'VERSION'
    if (-not (Test-Path -LiteralPath $verFile)) { throw '仓库根缺少 VERSION 文件（版本号唯一来源）' }
    $Version = (Get-Content -LiteralPath $verFile -Raw).Trim()
}
$Version = $Version.TrimStart('v', 'V')

# 0) payload 校验清单（APK + 控制中心），安装器会逐条比对
function Write-PayloadManifest {
    $lines = @()
    Get-ChildItem -LiteralPath $payload -Recurse -File |
        Where-Object { $_.Name -ne 'manifest.sha256' } |
        Sort-Object FullName |
        ForEach-Object {
            $rel = $_.FullName.Substring($payload.Length + 1).Replace('\', '/')
            $hash = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
            $lines += ($hash + ' *' + $rel)
        }
    $manifest = Join-Path $payload 'manifest.sha256'
    [IO.File]::WriteAllLines($manifest, $lines, [Text.UTF8Encoding]::new($false))
    return $lines.Count
}

$manifestCount = Write-PayloadManifest
Write-Host ("清单：" + $manifestCount + " 个文件 → deploy\payload\manifest.sha256") -ForegroundColor Green
if ($ManifestOnly) { Write-Host '只更新清单，已退出（-ManifestOnly）' -ForegroundColor Gray; return }

# 0.5) README 版本徽章跟着 VERSION 走
try {
    $readme = Join-Path $root 'README.md'
    if (Test-Path -LiteralPath $readme) {
        $text = [IO.File]::ReadAllText($readme)
        $new = [regex]::Replace($text, 'version-v[0-9]+(\.[0-9]+)*', 'version-v' + $Version)
        if ($new -ne $text) {
            [IO.File]::WriteAllText($readme, $new, [Text.UTF8Encoding]::new($false))
            Write-Host ("README 徽章 → v" + $Version) -ForegroundColor Green
        }
    }
} catch { Write-Host ('[!] README 徽章没更新：' + $_.Exception.Message) -ForegroundColor Yellow }

# 1) payload 校验清单已在 0) 里写过，这里不再重复

# 2) 取 git 跟踪清单，排除不该进包的东西
# core.quotePath=false：否则中文文件名会被转义成 \345\274\200 这种八进制串，按路径找不到文件
$tracked = & git -c core.quotePath=false -C $root ls-files
if ($LASTEXITCODE -ne 0) { throw 'git ls-files 失败：请在仓库内运行' }
$exclude = @('(^|/)__pycache__/', '\.pyc$', '^\.runtime/', '^\.git')
$keep = @($tracked | Where-Object {
        $p = $_
        -not ($exclude | Where-Object { $p -match $_ })
    })
# 未跟踪但必须进包的：刚生成的清单、首次生成的本地配置模板不需要
$relManifest = 'deploy/payload/manifest.sha256'
if ($keep -notcontains $relManifest) { $keep += $relManifest }

Write-Host ("文件：" + $keep.Count + " 个") -ForegroundColor Green

# 3) 舞台打包
$prefix = "AURA-LX04-v$Version"
$stage = Join-Path $env:TEMP ("aura-pack-" + [guid]::NewGuid().ToString('N').Substring(0, 8))
$stageRoot = Join-Path $stage $prefix
New-Item -ItemType Directory -Force -Path $stageRoot | Out-Null

$missing = @()
foreach ($rel in $keep) {
    $src = Join-Path $root ($rel -replace '/', '\')
    if (-not (Test-Path -LiteralPath $src)) { $missing += $rel; continue }
    $dst = Join-Path $stageRoot ($rel -replace '/', '\')
    $dir = Split-Path $dst -Parent
    if (-not (Test-Path -LiteralPath $dir)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
    Copy-Item -LiteralPath $src -Destination $dst -Force
}
if ($missing.Count -gt 0) { Write-Host ("[!] 清单里有 " + $missing.Count + " 个文件在磁盘上不存在，已跳过（先 git status 看看）") -ForegroundColor Yellow }

$zipName = "AURA-LX04-v$Version.zip"
$zipPath = Join-Path $OutDir $zipName
if (Test-Path -LiteralPath $zipPath) { Remove-Item -LiteralPath $zipPath -Force }
Add-Type -AssemblyName System.IO.Compression.FileSystem
# 以舞台目录为根打包：条目自带 AURA-LX04-v<x>/ 前缀，不会多出一层临时目录名
[IO.Compression.ZipFile]::CreateFromDirectory($stage, $zipPath, [IO.Compression.CompressionLevel]::Optimal, $false)
Remove-Item -LiteralPath $stage -Recurse -Force

$size = [math]::Round((Get-Item -LiteralPath $zipPath).Length / 1MB, 1)
$hash = (Get-FileHash -LiteralPath $zipPath -Algorithm SHA256).Hash.ToLowerInvariant()
Write-Host ''
Write-Host ("打包完成：" + $zipPath) -ForegroundColor Cyan
Write-Host ("大小 " + $size + " MB   SHA256 " + $hash.Substring(0, 16) + "…") -ForegroundColor Gray
Write-Host ("解压后运行：" + $prefix + "\AURA-Install.cmd") -ForegroundColor Gray