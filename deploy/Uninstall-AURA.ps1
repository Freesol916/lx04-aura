<#
.SYNOPSIS
    AURA 卸载：收回安装器铺下的快捷方式、开机自启、配置、日志、设备端 APK，可选删除项目目录。

.DESCRIPTION
    默认全部先问一遍；每个删除动作都做归属校验，只删「指向这份安装」的东西：
      · 快捷方式只在它的目标/参数里出现本目录路径时才删
      · 配置只在 diyDir 等于本目录时才删（避免把另一份安装的配置带走）
      · APK 只卸 io.lx04.* 那 8 个，不动系统应用、不动别的 lx04 应用

.PARAMETER Root
    要卸载的安装目录；默认是本脚本所在目录。

.PARAMETER KeepProject
    保留项目目录，只清外部痕迹。

.PARAMETER KeepApks
    不卸音箱上的 APK。

.PARAMETER KeepConfig
    保留 %APPDATA% 里的路径配置与控制中心日志。

.PARAMETER KeepShortcuts
    保留桌面快捷方式与开机自启。

.PARAMETER Yes
    全部用默认答案，不再逐项询问（默认：卸 APK、删配置与快捷方式、保留项目目录，并二次确认）。

.PARAMETER DryRun
    只打印将要做什么，不删任何东西。

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File .\deploy\Uninstall-AURA.ps1
.EXAMPLE
    powershell -ExecutionPolicy Bypass -File .\deploy\Uninstall-AURA.ps1 -KeepProject -KeepApks -Yes
#>
[CmdletBinding()]
param(
    [string]$Root,
    [switch]$KeepProject,
    [switch]$KeepApks,
    [switch]$KeepConfig,
    [switch]$KeepShortcuts,
    [switch]$KeepTunnel,
    [switch]$Yes,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'

function Write-Step([string]$t) { Write-Host ''; Write-Host "== $t" -ForegroundColor Cyan }
function Write-Ok([string]$t) { Write-Host "   [OK] $t" -ForegroundColor Green }
function Write-Skip([string]$t) { Write-Host "   [--] $t" -ForegroundColor DarkGray }
function Write-Warn2([string]$t) { Write-Host "   [!]  $t" -ForegroundColor Yellow }

function Confirm-Action([string]$question, [bool]$defaultYes) {
    if ($Yes) { return $defaultYes }
    $hint = if ($defaultYes) { '[Y/n]' } else { '[y/N]' }
    $a = Read-Host ("   " + $question + " " + $hint)
    if ([string]::IsNullOrWhiteSpace($a)) { return $defaultYes }
    return ($a -match '^(y|yes|是|好)')
}

if (-not $Root) {
    # 脚本住在 deploy\ 下，默认目标是它的上一层（项目根），不是 deploy 自己
    $Root = $PSScriptRoot
    if ((Split-Path $Root -Leaf) -eq 'deploy') { $Root = Split-Path $Root -Parent }
}
if (-not (Test-Path -LiteralPath $Root)) { throw "目录不存在：$Root" }
$Root = (Resolve-Path -LiteralPath $Root).Path.TrimEnd('\')

if (-not (Test-Path -LiteralPath (Join-Path $Root 'Start-LX04All.ps1')) -and
    -not (Test-Path -LiteralPath (Join-Path $Root 'AURA-Install.cmd'))) {
    throw "这个目录不像 AURA 安装目录（缺 Start-LX04All.ps1 / AURA-Install.cmd）：$Root"
}

Write-Host ''
Write-Host '  AURA  ·  卸载' -ForegroundColor White
Write-Host '  ------------------------------------------------------------' -ForegroundColor DarkGray
Write-Host ("  目标目录：" + $Root) -ForegroundColor Gray
if ($DryRun) { Write-Host '  模式：干跑（只打印，不删除）' -ForegroundColor Yellow }

# 先从安装目录读序列号 / adb 位置（卸载也要能定位设备）
$adbExe = $null
$serial = ''
foreach ($c in @((Join-Path $Root 'tools\scrcpy\scrcpy-win64-v5.0.1\adb.exe'), (Join-Path $Root 'C:\Android\adb.exe'), 'C:\Android\adb.exe')) {
    if ($c -and (Test-Path -LiteralPath $c)) { $adbExe = $c; break }
}
if (-not $adbExe) { $cmd = Get-Command adb.exe -ErrorAction SilentlyContinue; if ($cmd) { $adbExe = $cmd.Source } }
$local = Join-Path $Root 'LX04.Local.ps1'
if (Test-Path -LiteralPath $local) {
    $m = [regex]::Match([IO.File]::ReadAllText($local), "LX04Serial\s*=\s*'([^']+)'")
    if ($m.Success) { $serial = $m.Groups[1].Value }
}

# 逐项确认（命令行开关优先，否则问）
$doApks = -not $KeepApks
$doCfg = -not $KeepConfig
$doLnk = -not $KeepShortcuts
$doProj = -not $KeepProject

if (-not $Yes) {
    Write-Step '确认要做什么'
    if (-not $KeepApks) { $doApks = Confirm-Action ('卸载音箱上的 8 个 lx04 APK？' + $(if ($serial) { "（设备 $serial）" } else { '（未读到序列号，将自动找在线设备）' })) $true }
    if (-not $KeepConfig) { $doCfg = Confirm-Action '删除路径配置（%APPDATA%\LX04Center）与控制中心日志？' $true }
    if (-not $KeepShortcuts) { $doLnk = Confirm-Action '删除桌面快捷方式与开机自启？' $true }
    if (-not $KeepProject) { $doProj = Confirm-Action ('删除项目目录本身（' + $Root + '）？删了以后要重装才能用') $false }
    if ($doProj) {
        Write-Warn2 '项目目录会被整个删除，包括源码、APK 与数据（日程 todos.json 等）'
        if (-not (Confirm-Action '再确认一次：真的要删掉整个目录？' $false)) { $doProj = $false; Write-Skip '已改为保留项目目录' }
    }
}

# ---------------------------------------------------------------- 1. 停进程
Write-Step '[1/5] 停止运行中的进程'
$hubProcs = @(Get-Process -Name 'LX04Center' -ErrorAction SilentlyContinue)
$stoppedHub = 0
foreach ($p in $hubProcs) {
    $pp = $null
    try { $pp = $p.Path } catch { }
    if ($pp -and $pp.StartsWith($Root, [StringComparison]::OrdinalIgnoreCase)) {
        if ($DryRun) { Write-Host ("   [..] 关闭控制中心 PID " + $p.Id) -ForegroundColor DarkGray }
        else { try { $p.CloseMainWindow() | Out-Null; Start-Sleep -Milliseconds 400; if (-not $p.HasExited) { $p.Kill() }; $stoppedHub++ } catch { } }
    } else {
        Write-Skip ("控制中心 PID " + $p.Id + " 不在本目录，保持不动")
    }
}
if ($stoppedHub -gt 0) { Write-Ok "已关闭 $stoppedHub 个控制中心进程" }

$pyStopped = 0
foreach ($p in @(Get-CimInstance Win32_Process -Filter "Name like 'python%'" -ErrorAction SilentlyContinue)) {
    if ($p.CommandLine -and $p.CommandLine.IndexOf($Root, [StringComparison]::OrdinalIgnoreCase) -ge 0) {
        if ($DryRun) { Write-Host ("   [..] 结束桥接 PID " + $p.ProcessId) -ForegroundColor DarkGray }
        else { Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue; $pyStopped++ }
    }
}
if ($pyStopped -gt 0) { Write-Ok "已结束 $pyStopped 个桥接进程" } else { Write-Skip '没有属于本目录的桥接进程' }

# ---------------------------------------------------------------- 2. 收回隧道
Write-Step '[2/5] 收回 adb 隧道'
if ($KeepTunnel) { Write-Skip '按 -KeepTunnel 保留（设备还要连别的安装时有用）' }
elseif ($adbExe) {
    $adbArgs = @('-P', '15037')
    if ($serial) { $adbArgs += @('-s', $serial) }
    foreach ($svc in @('reverse --remove tcp:18191', 'reverse --remove tcp:18192', 'forward --remove tcp:2222')) {
        if ($DryRun) { Write-Host ("   [..] adb " + $svc) -ForegroundColor DarkGray; continue }
        $null = & $adbExe @adbArgs $svc.Split(' ') 2>&1
    }
    if (-not $DryRun) { Write-Ok '已移除 reverse 18191/18192 与 SSH forward 2222' }
} else { Write-Skip '没找到 adb，跳过隧道清理（不影响卸载）' }

# ---------------------------------------------------------------- 3. 快捷方式
if ($doLnk) {
    Write-Step '[3/5] 删除快捷方式与开机自启'
    $shell = New-Object -ComObject WScript.Shell
    $targets = @(
        @{ dir = [Environment]::GetFolderPath('Desktop'); name = 'AURA 控制中心.lnk' },
        @{ dir = [Environment]::GetFolderPath('Desktop'); name = 'AURA 一键启动.lnk' },
        @{ dir = [Environment]::GetFolderPath('Desktop'); name = 'AURA 一键停止.lnk' },
        @{ dir = [Environment]::GetFolderPath('Startup'); name = 'AURA 自启.lnk' }
    )
    foreach ($t in $targets) {
        $lnk = Join-Path $t.dir $t.name
        if (-not (Test-Path -LiteralPath $lnk)) { Write-Skip ("没有 " + $t.name); continue }
        $owned = $false
        try {
            $sc = $shell.CreateShortcut($lnk)
            $fingerprint = ($sc.TargetPath + ' ' + $sc.Arguments + ' ' + $sc.WorkingDirectory)
            $owned = $fingerprint.IndexOf($Root, [StringComparison]::OrdinalIgnoreCase) -ge 0
        } catch { $owned = $false }
        if (-not $owned) { Write-Warn2 ($t.name + " 不指向本目录，跳过（可能是另一份安装的）"); continue }
        if ($DryRun) { Write-Host ("   [..] 删除 " + $lnk) -ForegroundColor DarkGray }
        else { Remove-Item -LiteralPath $lnk -Force; Write-Ok ("已删除 " + $t.name) }
    }
} else { Write-Step '[3/5] 保留快捷方式' }

# ---------------------------------------------------------------- 4. 配置与日志
if ($doCfg) {
    Write-Step '[4/5] 删除路径配置与日志'
    $cfgFile = Join-Path $env:APPDATA 'LX04Center\config.json'
    $cfgOwned = $true   # 配置不指向本目录时，日志也一起留着，避免影响另一份安装
    if (Test-Path -LiteralPath $cfgFile) {
        $diy = ''
        try { $diy = (Get-Content -LiteralPath $cfgFile -Raw | ConvertFrom-Json).diyDir } catch { }
        if ($diy -and $diy.TrimEnd('\') -ne $Root) {
            Write-Warn2 ('配置指向 ' + $diy + '，不是本目录，保留不动')
            $cfgOwned = $false
        } elseif ($DryRun) { Write-Host ("   [..] 将删除 " + $cfgFile) -ForegroundColor DarkGray }
        else { Remove-Item -LiteralPath $cfgFile -Force; Write-Ok '已删除 config.json' }
    } else { Write-Skip '没有 config.json' }

    $logDir = Join-Path $env:LOCALAPPDATA 'LX04Center\logs'
    if (-not $cfgOwned) { Write-Skip '配置属于另一份安装，日志一并保留' }
    elseif (Test-Path -LiteralPath $logDir) {
        if ($DryRun) { Write-Host ("   [..] 将删除 " + $logDir) -ForegroundColor DarkGray }
        else { Remove-Item -LiteralPath $logDir -Recurse -Force; Write-Ok '已删除日志目录' }
    } else { Write-Skip '没有日志目录' }
} else { Write-Step '[4/5] 保留配置与日志' }

# ---------------------------------------------------------------- 5. 设备 APK
if ($doApks) {
    Write-Step '[5/5] 卸载音箱端 APK'
    $pkgs = @('io.lx04.streamdeck', 'io.lx04.musicdeck', 'io.lx04.pcmonitor', 'io.lx04.focusclock',
              'io.lx04.deskboard', 'io.lx04.codexpet', 'io.lx04.voicegate', 'io.lx04.wallpaper')
    if (-not $adbExe) { Write-Warn2 '没有 adb，跳过（可在设备上手动卸载）' }
    else {
        $adbArgs = @('-P', '15037')
        if ($serial) { $adbArgs += @('-s', $serial) }
        $devices = @(& $adbExe '-P' '15037' devices | Select-Object -Skip 1 | Where-Object { $_ -match '\sdevice$' } | ForEach-Object { ($_ -split "`t")[0] })
        if ($devices.Count -eq 0) { Write-Warn2 '没有在线设备，跳过 APK 卸载（USB 连上后单独跑本脚本即可）' }
        elseif ($devices.Count -gt 1 -and -not $serial) { Write-Warn2 ('检测到 ' + $devices.Count + ' 台设备，用 -Serial 指定后再跑，避免卸错机器') }
        else {
            if (-not $serial -and $devices.Count -eq 1) { $adbArgs += @('-s', $devices[0]) }
            foreach ($pkg in $pkgs) {
                if ($DryRun) { Write-Host ("   [..] adb uninstall " + $pkg) -ForegroundColor DarkGray; continue }
                $r = & $adbExe @adbArgs uninstall $pkg 2>&1
                if ($r -match 'Success') { Write-Ok ("已卸载 " + $pkg) }
                else { Write-Skip ($pkg + " 未安装或卸载失败：" + ($r -join ' ').Trim()) }
            }
        }
    }
} else { Write-Step '[5/5] 保留设备端 APK' }

# ---------------------------------------------------------------- 项目目录
if ($doProj) {
    Write-Step '删除项目目录'
    if ($Root.Length -lt 10 -or ($Root -split '\\').Count -lt 3) { throw "目录太短，拒绝删除：$Root" }
    if ($DryRun) {
        Write-Host ("   [..] 退出后删除 " + $Root) -ForegroundColor DarkGray
    } else {
        # 自己删自己不行：让一个分离的 cmd 等两秒再 rmdir
        $cmdLine = 'ping -n 3 127.0.0.1 >nul & rmdir /s /q "' + $Root + '"'
        Start-Process -FilePath 'cmd.exe' -ArgumentList @('/c', $cmdLine) -WindowStyle Hidden
        Write-Ok '已安排删除，窗口关闭后目录会消失'
    }
} else {
    Write-Step '项目目录保留'
    Write-Skip ('仍可使用：' + (Join-Path $Root 'AURA-Install.cmd') + ' 重新安装')
}

Write-Host ''
if ($DryRun) { Write-Host '  干跑结束，没有删除任何东西。' -ForegroundColor Yellow }
else { Write-Host '  卸载完成。' -ForegroundColor Green }
Write-Host ''