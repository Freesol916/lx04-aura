<#
.SYNOPSIS
    一条命令发版：编译 → 同步三份 exe → 自检 → 提交打 tag → 打包 → 部署自检 → 上传 Release。

.DESCRIPTION
    以前是手敲五六条命令，漏一步就出事：v3.5 那次控制中心源码改了、exe 忘了同步到
    deploy\payload，包发出去了才发现装出来还是旧界面。这个脚本把顺序固定下来，
    每一步失败就停，绝不带着半成品往下走。

    顺序（任何一步 FAIL 立即退出，非 0 返回码）：
      1. 预检：VERSION、git 工作区、dotnet8、gh 登录
      2. 编译：publish -t:Rebuild（-t:Rebuild 是必须的，增量编译不会重算程序集版本）
      3. 同步：build-out → 运行目录 → deploy\payload\hub，三份逐字节比对 SHA256
      4. 自检：--layout 三档缩放无溢出、--hb 心跳可读、--update-selftest
      5. 提交：README 徽章对齐 VERSION → git add/commit → 打 tag → push
      6. 打包：tools\Pack-Release.ps1 → 校验 zip 里的 exe 与 VERSION
      7. 部署自检：tools\Test-Deploy.ps1（13 项）
      8. 发布：gh release create/upload --clobber，再核对远端资产大小

.PARAMETER Version
    指定版本号；省略时读仓库根 VERSION。与 VERSION 不一致会直接报错，避免包名和程序版本对不上。

.PARAMETER Bump
    先把 VERSION 的最末位 +1（3.7 → 3.8），再按新版本发。

.PARAMETER Notes
    发布说明文件；省略时让 gh 自动生成。

.PARAMETER Message
    提交说明；省略时用「release: v<版本>」。

.PARAMETER BuildOut
    编译输出目录，默认 <项目父目录>\build-out。

.PARAMETER AllowLocked
    运行中的控制中心 exe 被占用时跳过同步而不是报错（不建议：跳过就等于这次发的是旧 exe）。

.PARAMETER NoGit
    不提交、不打 tag、不 push（只编译打包，本地验证用）。

.PARAMETER SkipUpload
    不创建/更新 Release（包留在本地）。

.PARAMETER DryRun
    只打印将要执行的命令，不实际执行。

.EXAMPLE
    pwsh -NoProfile -File .\tools\Release.ps1 -Bump -Notes ..\relnotes-v3.8.md
#>
[CmdletBinding()]
param(
    [string]$Version,
    [switch]$Bump,
    [string]$Notes,
    [string]$Message,
    [string]$BuildOut,
    [switch]$AllowLocked,
    [switch]$NoGit,
    [switch]$SkipUpload,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$projParent = Split-Path $root -Parent
$dotnet = 'E:\dotnet8\dotnet.exe'
if (-not $BuildOut) { $BuildOut = Join-Path $projParent 'build-out' }

$script:failed = $false
function Step([string]$name) {
    Write-Host ''
    Write-Host ("=== " + $name) -ForegroundColor Cyan
}
function Ok([string]$msg) { Write-Host ("  [PASS] " + $msg) -ForegroundColor Green }
function Warn([string]$msg) { Write-Host ("  [!] " + $msg) -ForegroundColor Yellow }
function Fail([string]$msg) {
    Write-Host ("  [FAIL] " + $msg) -ForegroundColor Red
    $script:failed = $true
    throw $msg
}
function Invoke-Cmd([string]$exe, [string[]]$argv, [string]$what) {
    $preview = $exe + ' ' + ($argv -join ' ')
    if ($DryRun) { Write-Host ("  DRY " + $preview) -ForegroundColor DarkGray; return '' }
    $out = & $exe @argv 2>&1
    if ($LASTEXITCODE -ne 0) { Fail ("$what 失败（exit=$LASTEXITCODE）：`n" + ($out | Out-String)) }
    return ($out | Out-String)
}
function Sha([string]$path) { (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash }

# ---------------- 1. 预检 ----------------
Step '1/8 预检'
if (-not $Version) {
    $verFile = Join-Path $root 'VERSION'
    if (-not (Test-Path -LiteralPath $verFile)) { Fail '仓库根缺少 VERSION 文件' }
    $Version = (Get-Content -LiteralPath $verFile -Raw).Trim()
}
if ($Bump) {
    $parts = $Version.Split('.')
    $parts[-1] = ([int]$parts[-1] + 1).ToString()
    $Version = $parts -join '.'
    if (-not $DryRun) { [IO.File]::WriteAllText((Join-Path $root 'VERSION'), $Version, [Text.UTF8Encoding]::new($false)) }
    Write-Host ("  版本号 +1 → " + $Version) -ForegroundColor Green
}
$Version = $Version.Trim().TrimStart('v', 'V')
$onDisk = (Get-Content -LiteralPath (Join-Path $root 'VERSION') -Raw).Trim()
if ($onDisk -ne $Version) { Fail ("-Version $Version 与 VERSION 文件（$onDisk）不一致；改一个就够了") }
$tag = "v$Version"
Ok ("版本 " + $Version + "，tag " + $tag)

if (-not (Test-Path -LiteralPath $dotnet)) { Fail ("找不到 .NET 8 SDK：" + $dotnet) }
Ok ('dotnet ' + (& $dotnet --version))

$dirty = & git -C $root status --porcelain
if ($dirty -and -not $NoGit) { Warn ("工作区有 " + (@($dirty).Count) + " 项改动，会一起提交") }
if (-not $NoGit) {
    $existingTag = & git -C $root tag -l $tag
    if ($existingTag) { Fail ("tag " + $tag + " 已存在；发新版本用 -Bump，或先删掉旧 tag") }
    $ghAuth = & gh auth status 2>&1 | Out-String
    if ($LASTEXITCODE -ne 0) { Fail ("gh 未登录：`n" + $ghAuth) }
    Ok 'gh 已登录'
}

# ---------------- 2. 编译 ----------------
Step '2/8 编译（Rebuild）'
$hubDir = Join-Path $root 'hub\LX04Center'
if (Test-Path -LiteralPath $BuildOut) { Remove-Item -LiteralPath $BuildOut -Recurse -Force }
$publishArgs = @('publish', '-c', 'Release', '-r', 'win-x64', '--self-contained', 'false',
    '/p:PublishSingleFile=true', '-t:Rebuild', '-o', $BuildOut, '-v', 'q', '--nologo')
Push-Location $hubDir
try { Invoke-Cmd $dotnet $publishArgs 'publish' | Out-Null } finally { Pop-Location }
$built = Join-Path $BuildOut 'LX04Center.exe'
if (-not $DryRun) {
    if (-not (Test-Path -LiteralPath $built)) { Fail ('没有产物：' + $built) }
    Ok ("产物 " + (Get-Item -LiteralPath $built).Length + " B  " + (Sha $built).Substring(0, 12))
}

# 版本真的进了 exe 吗：跑一次 --hb 看首行 version=
$hbOut = Join-Path $env:TEMP ('aura-hb-' + $Version + '.txt')
if (-not $DryRun) {
    Remove-Item -LiteralPath $hbOut -Force -ErrorAction SilentlyContinue
    Start-Process -FilePath $built -ArgumentList @('--hb', "`"$hbOut`"") -Wait
    $first = (Get-Content -LiteralPath $hbOut -ErrorAction SilentlyContinue | Select-Object -First 1)
    if ($first -ne ("version=" + $Version + ".0")) { Fail ("exe 里的版本不对：$first（应为 version=$Version.0）→ 改完 VERSION 必须 Rebuild") }
    Ok ("exe 版本自证：" + $first)
}

# ---------------- 3. 同步三份 exe ----------------
Step '3/8 同步 exe 到三处'
$copies = @(
    (Join-Path $projParent 'LX04Center\LX04Center.exe'),
    (Join-Path $root 'deploy\payload\hub\LX04Center.exe')
)
foreach ($dst in $copies) {
    if ($DryRun) { Write-Host ("  DRY copy → " + $dst) -ForegroundColor DarkGray; continue }
    $dir = Split-Path $dst -Parent
    if (-not (Test-Path -LiteralPath $dir)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
    try { Copy-Item -LiteralPath $built -Destination $dst -Force }
    catch {
        if ($AllowLocked) { Warn ("被占用，跳过：" + $dst); continue }
        Fail ("写不进 " + $dst + "（多半是控制中心还开着）→ 先退出控制中心再发版")
    }
    Ok ("已同步 " + $dst)
}
if (-not $DryRun) {
    $hashes = @($built) + $copies | ForEach-Object { Sha $_ }
    if (($hashes | Select-Object -Unique).Count -ne 1) { Fail '三份 exe 的 SHA256 不一致（同步没生效）' }
    Ok ('三份 exe 同源：' + $hashes[0].Substring(0, 12))
}

# ---------------- 4. 程序自检 ----------------
Step '4/8 程序自检'
if (-not $DryRun) {
    foreach ($scale in @('1', '1.5')) {
        $f = Join-Path $env:TEMP ("aura-layout-$scale.txt")
        Remove-Item -LiteralPath $f -Force -ErrorAction SilentlyContinue
        Start-Process -FilePath $built -ArgumentList @('--layout', "`"$f`"", $scale) -Wait
        $bad = Select-String -LiteralPath $f -Pattern '底部留白=-' -ErrorAction SilentlyContinue
        if ($bad) { Fail ("缩放 " + $scale + " 下有页面溢出：" + (($bad | ForEach-Object { $_.Line.Trim() }) -join ' | ')) }
        $pages = (Select-String -LiteralPath $f -Pattern '^--- page ' -ErrorAction SilentlyContinue).Count
        Ok ("版式 " + $scale + "x：" + $pages + " 页无溢出")
    }
    $f = Join-Path $env:TEMP 'aura-update-selftest.txt'
    Remove-Item -LiteralPath $f -Force -ErrorAction SilentlyContinue
    Start-Process -FilePath $built -ArgumentList @('--update-selftest', "`"$f`"") -Wait
    $sel = Get-Content -LiteralPath $f -Raw -ErrorAction SilentlyContinue
    if ($sel -notmatch 'PASS') { Fail '--update-selftest 没有 PASS' }
    Ok '忽略此版本自检 PASS'
}

# ---------------- 5. 提交 + tag + push ----------------
if (-not $NoGit) {
    Step '5/8 提交并打 tag'
    # 清单必须在 commit 之前刷新：它记录的是 payload 里每个文件的 SHA256，
    # 而 payload 里的 exe 刚被第 3 步覆盖过。放到打包时再写，工作区就会永远脏一个 commit。
    Invoke-Cmd 'pwsh' @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', (Join-Path $PSScriptRoot 'Pack-Release.ps1'), '-ManifestOnly') '刷新 manifest' | Out-Null
    # README 徽章提前对齐，避免 Pack 改完变脏工作区
    $readme = Join-Path $root 'README.md'
    if (Test-Path -LiteralPath $readme) {
        $text = [IO.File]::ReadAllText($readme)
        $new = [regex]::Replace($text, 'version-v[0-9]+(\.[0-9]+)*', 'version-v' + $Version)
        if ($new -ne $text -and -not $DryRun) { [IO.File]::WriteAllText($readme, $new, [Text.UTF8Encoding]::new($false)) }
    }
    Invoke-Cmd 'git' @('-C', $root, 'add', '-A') 'git add' | Out-Null
    $msg = if ($Message) { $Message } else { "release: v$Version" }
    $st = & git -C $root status --porcelain
    if ($st) { Invoke-Cmd 'git' @('-C', $root, 'commit', '-m', $msg) 'git commit' | Out-Null; Ok ("已提交：" + $msg) }
    else { Warn '没有待提交改动' }
    Invoke-Cmd 'git' @('-C', $root, 'tag', '-a', $tag, '-m', "AURA $tag") 'git tag' | Out-Null
    Ok ("已打 tag " + $tag)
    if ($DryRun) { Write-Host '  DRY git push --follow-tags' -ForegroundColor DarkGray }
    else {
        for ($i = 1; $i -le 4; $i++) {
            $push = & git -C $root push --follow-tags 2>&1 | Out-String
            if ($LASTEXITCODE -eq 0) { Ok '已 push（含 tag）'; break }
            if ($i -eq 4) { Fail ("push 失败（重试 4 次）：`n" + $push) }
            Warn ("push 第 " + $i + " 次失败，2 秒后重试")
            Start-Sleep -Seconds 2
        }
    }
}
else { Step '5/8 跳过 git（-NoGit）' }

# ---------------- 6. 打包并校验 zip ----------------
Step '6/8 打包'
$packArgs = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', (Join-Path $PSScriptRoot 'Pack-Release.ps1'), '-OutDir', $projParent)
if ($DryRun) { Write-Host ("  DRY pwsh " + ($packArgs -join ' ')) -ForegroundColor DarkGray }
else { Invoke-Cmd 'pwsh' $packArgs '打包' | Out-Null }
$zip = Join-Path $projParent ("AURA-LX04-v$Version.zip")
if (-not $DryRun) {
    if (-not (Test-Path -LiteralPath $zip)) { Fail ('没生成 zip：' + $zip) }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $za = [IO.Compression.ZipFile]::OpenRead($zip)
    try {
        $prefix = "AURA-LX04-v$Version/"
        $entry = $za.Entries | Where-Object { $_.FullName -eq ($prefix + 'deploy/payload/hub/LX04Center.exe') }
        if (-not $entry) { Fail 'zip 里没有 deploy/payload/hub/LX04Center.exe' }
        $s = $entry.Open(); $sha = [Security.Cryptography.SHA256]::Create()
        $zipHash = -join ($sha.ComputeHash($s) | ForEach-Object { $_.ToString('x2') }); $s.Dispose()
        if ($zipHash.ToUpperInvariant() -ne (Sha $built)) { Fail 'zip 里的 exe 与刚编译的不是同一个文件' }
        $verEntry = $za.Entries | Where-Object { $_.FullName -eq ($prefix + 'VERSION') }
        if (-not $verEntry) { Fail 'zip 里没有 VERSION' }
        $r = New-Object IO.StreamReader($verEntry.Open())
        $zipVer = $r.ReadToEnd().Trim(); $r.Dispose()
        if ($zipVer -ne $Version) { Fail ("zip 内 VERSION=$zipVer，应为 $Version") }
        Ok ("zip 内 exe 同源 · VERSION=" + $zipVer + " · " + $za.Entries.Count + " 个条目")
    }
    finally { $za.Dispose() }
    Ok ((Get-Item -LiteralPath $zip).Length.ToString() + " B  " + (Sha $zip).Substring(0, 12))
}

# ---------------- 7. 部署自检 ----------------
Step '7/8 部署自检（13 项）'
if ($DryRun) { Write-Host '  DRY Test-Deploy.ps1' -ForegroundColor DarkGray }
else {
    Invoke-Cmd 'pwsh' @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', (Join-Path $PSScriptRoot 'Test-Deploy.ps1'), '-Zip', $zip) '部署自检' | Out-Null
    Ok '部署自检全部通过'
}

# ---------------- 8. 发布 ----------------
Step '8/8 发布 Release'
if ($SkipUpload) { Warn '按 -SkipUpload 跳过上传' }
elseif ($DryRun) { Write-Host ("  DRY gh release create " + $tag + ' ' + $zip) -ForegroundColor DarkGray }
else {
    $exists = & gh release view $tag --json tagName 2>$null | Out-String
    $notesArgs = @()
    if ($Notes) {
        if (-not (Test-Path -LiteralPath $Notes)) { Fail ('发布说明文件不存在：' + $Notes) }
        $notesArgs = @('--notes-file', $Notes)
    }
    if ($LASTEXITCODE -eq 0 -and $exists -match $tag) {
        Invoke-Cmd 'gh' (@('release', 'upload', $tag, $zip, '--clobber') + @()) 'gh release upload' | Out-Null
        if ($notesArgs.Count -gt 0) { Invoke-Cmd 'gh' (@('release', 'edit', $tag) + $notesArgs) 'gh release edit' | Out-Null }
        Warn ("Release " + $tag + " 已存在，资产已覆盖")
    }
    else {
        if ($notesArgs.Count -eq 0) { $notesArgs = @('--generate-notes') }
        Invoke-Cmd 'gh' (@('release', 'create', $tag, $zip, '--title', "AURA $tag", '--latest') + $notesArgs) 'gh release create' | Out-Null
        Ok ("已创建 Release " + $tag)
    }
    # 远端资产核对：名字与字节数都要对上
    $json = & gh release view $tag --json assets | Out-String
    if ($LASTEXITCODE -ne 0) { Fail '读不到 Release 资产列表' }
    $assets = ($json | ConvertFrom-Json).assets
    $a = $assets | Where-Object { $_.name -eq ("AURA-LX04-v$Version.zip") }
    if (-not $a) { Fail ("远端没有资产 AURA-LX04-v$Version.zip") }
    $localSize = (Get-Item -LiteralPath $zip).Length
    if ([int64]$a.size -ne [int64]$localSize) { Fail ("远端 " + $a.size + " B ≠ 本地 " + $localSize + " B") }
    Ok ("远端资产 " + $a.name + " " + $a.size + " B")
    Write-Host ("  下载页 " + $a.url) -ForegroundColor Gray
}

Write-Host ''
if ($script:failed) { Write-Host '发版失败' -ForegroundColor Red; exit 1 }
Write-Host ("发版完成：v" + $Version) -ForegroundColor Green
if (-not $DryRun) { Write-Host ("包：" + $zip) -ForegroundColor Gray }