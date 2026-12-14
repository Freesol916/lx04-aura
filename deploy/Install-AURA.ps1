<#
.SYNOPSIS
    AURA · 小爱触屏音箱 LX04 桌面副屏中枢 —— 一键部署。

.DESCRIPTION
    一次性完成「音箱端 + PC 端」两侧部署：

      音箱端：通过 ADB 安装 8 个原生 APK（音乐副屏 / 快捷控台 / 桌面伴侣 /
              硬件监控 / 专注时钟 / 天气日程 / 语音闸门 / 壁纸工坊），
              并按需写入设备序列号到 LX04.Local.ps1。
      PC 端 ：生成桌面快捷方式、注册开机自启（可选）、拉起全部 Python 桥接，
              最后打开统一控制中心 AURA Hub。

.PARAMETER Serial
    LX04 的 ADB 序列号；省略时自动取当前唯一在线的设备。

.PARAMETER SkipApps
    只做 PC 端部署，不动音箱。

.PARAMETER SkipPc
    只把 APK 推到音箱，不启动 PC 端桥接与控制中心。

.PARAMETER NoShortcut
    不创建桌面快捷方式。

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File .\Install-AURA.ps1
    powershell -ExecutionPolicy Bypass -File .\Install-AURA.ps1 -Serial <你的设备序列号>
#>
[CmdletBinding()]
param(
    [string]$Serial,
    [switch]$SkipApps,
    [switch]$SkipPc,
    [switch]$NoShortcut,
    [switch]$Autostart
)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
if (-not (Test-Path -LiteralPath (Join-Path $root '..\music\bridge.py'))) {
    $root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
}
$payload = Join-Path $PSScriptRoot 'payload'
if (-not (Test-Path -LiteralPath $payload)) { $payload = Join-Path $root 'deploy\payload' }

function Write-Step([string]$t) { Write-Host ''; Write-Host "== $t" -ForegroundColor Cyan }
function Write-Ok([string]$t) { Write-Host "   [OK] $t" -ForegroundColor Green }
function Write-Warn2([string]$t) { Write-Host "   [!]  $t" -ForegroundColor Yellow }

# ---------------------------------------------------------------- ADB
function Find-Adb {
    $cands = @()
    if ($env:ANDROID_HOME) { $cands += (Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe') }
    if ($env:ANDROID_SDK_ROOT) { $cands += (Join-Path $env:ANDROID_SDK_ROOT 'platform-tools\adb.exe') }
    $cands += (Join-Path $root 'tools\scrcpy\scrcpy-win64-v5.0.1\adb.exe')
    $cands += (Join-Path $root 'toolchain\android-sdk\platform-tools\adb.exe')
    $cands += 'C:\Android\adb.exe'
    foreach ($d in [IO.DriveInfo]::GetDrives()) {
        try { if ($d.IsReady -and $d.DriveType -eq 'Fixed') { $cands += (Join-Path $d.RootDirectory.FullName 'lx04\sdk\platform-tools\adb.exe') } } catch { }
    }
    foreach ($c in $cands) { if ($c -and (Test-Path -LiteralPath $c)) { return $c } }
    $cmd = Get-Command adb.exe -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    return $null
}

Write-Host ''
Write-Host '  AURA  ·  LX04 桌面副屏中枢  ·  一键部署' -ForegroundColor White
Write-Host '  ------------------------------------------------------------' -ForegroundColor DarkGray

$adb = Find-Adb
if (-not $adb) {
    throw '未找到 adb。请安装 Android platform-tools 并把 adb 加入 PATH，或设置 ANDROID_HOME。'
}
Write-Ok "adb: $adb"

if (-not $Serial) {
    $devices = & $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\sdevice$' }
    $list = @($devices | ForEach-Object { ($_ -split "`t")[0] })
    if ($list.Count -eq 1) {
        $Serial = $list[0]
    } elseif ($list.Count -gt 1) {
        Write-Host '   检测到多台设备：' -ForegroundColor Yellow
        for ($i = 0; $i -lt $list.Count; $i++) { Write-Host ("     [{0}] {1}" -f ($i + 1), $list[$i]) }
        $pick = Read-Host '   请输入序号'
        $Serial = $list[[int]$pick - 1]
    } else {
        Write-Warn2 '未检测到已连接设备，将跳过音箱端安装。USB 连好音箱并开启 USB 调试后重跑即可。'
    }
}
if ($Serial) { Write-Ok "设备: $Serial" }

$adbArgs = @()
if ($Serial) { $adbArgs = @('-s', $Serial) }

# ---------------------------------------------------------------- 音箱端
$installed = @()
if (-not $SkipApps -and $Serial) {
    Write-Step '[1/4] 安装音箱端应用'
    $apks = Get-ChildItem (Join-Path $payload 'apk') -Filter *.apk | Sort-Object Name
    foreach ($apk in $apks) {
        $r = & $adb @adbArgs install -r $apk.FullName 2>&1
        if ($r -match 'Success') {
            Write-Ok $apk.Name
            $installed += $apk.Name
        } else {
            Write-Warn2 ("{0} 安装失败: {1}" -f $apk.Name, ($r -join ' '))
        }
    }
    # 设备序列号固化，后续脚本不必再猜
    $local = Join-Path $root 'LX04.Local.ps1'
    if (-not (Test-Path -LiteralPath $local)) {
        $mac = (& $adb @adbArgs shell "cat /sys/class/net/wlan0/address" 2>$null | Select-Object -First 1)
        @(
            "`$script:LX04Serial = '$Serial'"
            "`$script:LX04Mac = '$($mac -replace '\s','')'"
        ) | Set-Content -LiteralPath $local -Encoding UTF8
        Write-Ok "已写入 LX04.Local.ps1（序列号 / Wi-Fi MAC）"
    }
} else {
    Write-Step '[1/4] 跳过音箱端安装'
}

# ---------------------------------------------------------------- PC 端桥接
if (-not $SkipPc) {
    Write-Step '[2/4] 准备 PC 端运行环境'
    $pyw = (Get-Command pythonw.exe -ErrorAction SilentlyContinue).Source
    $py = (Get-Command python.exe -ErrorAction SilentlyContinue).Source
    if (-not $pyw -and -not $py) { throw '未找到 Python。请先安装 Python 3.10+ 并勾选 Add to PATH。' }
    $pyExe = if ($pyw) { $pyw } else { $py }
    Write-Ok ("python: " + $pyExe)

    # 首次运行时把模板配置复制成真配置
    $pairs = @(
        @{ ex = 'monitor\config.example.json'; dst = 'monitor\config.json' },
        @{ ex = 'pet\bridge\config.example.json'; dst = 'pet\bridge\config.json' }
    )
    foreach ($p in $pairs) {
        $ex = Join-Path $root $p.ex; $dst = Join-Path $root $p.dst
        if ((Test-Path -LiteralPath $ex) -and -not (Test-Path -LiteralPath $dst)) {
            Copy-Item -LiteralPath $ex -Destination $dst
            Write-Ok "生成 $(Split-Path $dst -Leaf)"
        }
    }

    Write-Step '[3/4] 拉起 PC 端桥接'
    $starter = Join-Path $root 'Start-LX04All.ps1'
    if (Test-Path -LiteralPath $starter) {
        & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $starter
    } else {
        Write-Warn2 '缺少 Start-LX04All.ps1，跳过桥接启动'
    }
} else {
    Write-Step '[2/4] [3/4] 跳过 PC 端桥接'
}

# ---------------------------------------------------------------- 快捷方式
if (-not $NoShortcut) {
    Write-Step '[4/4] 创建桌面快捷方式'
    $hubExe = Join-Path $payload 'hub\LX04Center.exe'
    $desktop = [Environment]::GetFolderPath('Desktop')
    $shell = New-Object -ComObject WScript.Shell
    $links = @(
        @{ name = 'AURA 控制中心.lnk'; target = $hubExe; args = ''; icon = (Join-Path $payload 'hub\LX04Center.ico') },
        @{ name = 'AURA 一键启动.lnk'; target = 'powershell.exe'; args = "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$(Join-Path $root 'Start-LX04All.ps1')`""; icon = (Join-Path $payload 'hub\LX04Center.ico') },
        @{ name = 'AURA 一键停止.lnk'; target = 'powershell.exe'; args = "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$(Join-Path $root 'Stop-LX04All.ps1')`""; icon = (Join-Path $payload 'hub\LX04Center.ico') }
    )
    foreach ($l in $links) {
        if (-not (Test-Path -LiteralPath $l.target)) { continue }
        $sc = $shell.CreateShortcut((Join-Path $desktop $l.name))
        $sc.TargetPath = $l.target
        $sc.Arguments = $l.args
        $sc.WorkingDirectory = $root
        if (Test-Path -LiteralPath $l.icon) { $sc.IconLocation = $l.icon }
        $sc.Save()
        Write-Ok $l.name
    }

    if ($Autostart) {
        $startup = [Environment]::GetFolderPath('Startup')
        $sc = $shell.CreateShortcut((Join-Path $startup 'AURA 自启.lnk'))
        $sc.TargetPath = 'powershell.exe'
        $sc.Arguments = "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$(Join-Path $root 'Start-LX04All.ps1')`""
        $sc.WorkingDirectory = $root
        $sc.Save()
        Write-Ok '已加入开机自启'
    }
}

if (-not $SkipPc) {
    $hubExe = Join-Path $payload 'hub\LX04Center.exe'
    if (Test-Path -LiteralPath $hubExe) {
        Start-Process -FilePath $hubExe -WorkingDirectory (Split-Path $hubExe)
    }
}

Write-Host ''
Write-Host '  部署完成。' -ForegroundColor Green
Write-Host '  音箱端：语音说「小爱同学 → 大肥鱼，打开音乐副屏」即可进入。' -ForegroundColor Gray
Write-Host '  PC 端 ：桌面「AURA 控制中心」可看状态、重连链路、开关各模块。' -ForegroundColor Gray

