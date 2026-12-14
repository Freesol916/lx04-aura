<#
.SYNOPSIS
    AURA · 小爱触屏音箱 LX04 桌面副屏中枢 —— 一键部署。

.DESCRIPTION
    解压到任意目录（含空格、中文都行）后运行本脚本，安装位置就是脚本所在目录，
    不会往 C 盘写任何项目文件（除 %APPDATA% 下一份 1 KB 的路径配置）。

      音箱端：ADB 安装 8 个原生 APK，并把序列号写进 LX04.Local.ps1
      PC 端 ：校验 Python / adb / .NET 运行时，生成配置模板，写控制中心路径配置，
              创建桌面快捷方式，可选开机自启，拉起桥接与控制中心。

.PARAMETER Serial
    LX04 的 ADB 序列号；省略时自动取当前唯一在线设备。

.PARAMETER Adb
    自定义 adb.exe 路径；省略时按 ANDROID_HOME / PATH / 项目内常见位置查找。

.PARAMETER SkipApps
    只做 PC 端部署，不动音箱。

.PARAMETER SkipPc
    只把 APK 推到音箱，不碰 PC 端。

.PARAMETER NoShortcut
    不创建桌面快捷方式。

.PARAMETER Autostart
    注册开机自启（登录时静默拉起桥接）。

.PARAMETER NoBridge
    不拉起 Python 桥接（只装不跑）。

.PARAMETER NoHub
    不自动打开控制中心。

.PARAMETER DryRun
    干跑：只打印将要做的事，不安装、不写盘、不启动任何进程。用于部署包自检。

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File .\deploy\Install-AURA.ps1
.EXAMPLE
    powershell -ExecutionPolicy Bypass -File .\deploy\Install-AURA.ps1 -DryRun -SkipApps
#>
[CmdletBinding()]
param(
    [string]$Serial,
    [string]$Adb,
    [switch]$SkipApps,
    [switch]$SkipPc,
    [switch]$NoShortcut,
    [switch]$Autostart,
    [switch]$NoBridge,
    [switch]$NoHub,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'

# ---------------------------------------------------------------- 路径
$payload = Join-Path $PSScriptRoot 'payload'
$root = $PSScriptRoot
if (-not (Test-Path -LiteralPath $payload)) { $payload = Join-Path $root 'deploy\payload' }
if (-not (Test-Path -LiteralPath $payload)) { throw "部署包不完整：找不到 payload 目录（$PSScriptRoot）" }
# 项目根 = payload 的上两级（<根>\deploy\payload）
$root = (Resolve-Path (Join-Path $payload '..\..')).Path
$root = [IO.Path]::GetFullPath($root).TrimEnd('\')

$plan = New-Object System.Collections.Generic.List[string]
$fails = New-Object System.Collections.Generic.List[string]
$warns = New-Object System.Collections.Generic.List[string]

function Write-Step([string]$t) { Write-Host ''; Write-Host "== $t" -ForegroundColor Cyan }
function Write-Ok([string]$t) { Write-Host "   [OK] $t" -ForegroundColor Green }
function Write-Warn2([string]$t) { Write-Host "   [!]  $t" -ForegroundColor Yellow; $warns.Add($t) }
function Write-Bad([string]$t) { Write-Host "   [X]  $t" -ForegroundColor Red; $fails.Add($t) }
function Write-Plan([string]$t) { Write-Host "   [..] $t" -ForegroundColor DarkGray; $plan.Add($t) }

# 干跑时统一走这里：写盘/建快捷方式/起进程都用它包一层
function Invoke-Action([string]$desc, [scriptblock]$block) {
    if ($DryRun) { Write-Plan $desc; return }
    & $block
}

Write-Host ''
Write-Host '  AURA  ·  LX04 桌面副屏中枢  ·  一键部署' -ForegroundColor White
Write-Host '  ------------------------------------------------------------' -ForegroundColor DarkGray
Write-Host ("  安装位置：" + $root) -ForegroundColor Gray
if ($DryRun) { Write-Host '  模式：干跑（只检查、不落盘、不启动）' -ForegroundColor Yellow }

# ---------------------------------------------------------------- 预检
Write-Step '[0/5] 环境预检'

$psv = $PSVersionTable.PSVersion
Write-Ok ("PowerShell " + $psv)

function Find-Adb {
    param([string]$Explicit)
    if ($Explicit) { if (Test-Path -LiteralPath $Explicit) { return (Resolve-Path -LiteralPath $Explicit).Path } else { throw "指定的 adb 不存在：$Explicit" } }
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

$adbExe = $null
try { $adbExe = Find-Adb -Explicit $Adb } catch { Write-Bad $_.Exception.Message }
if ($adbExe) { Write-Ok "adb：$adbExe" } elseif (-not $Adb) { Write-Bad '未找到 adb：装 Android platform-tools 并加入 PATH，或用 -Adb <路径> 指定' }

$pythonExe = $null; $pythonw = $null
try { $pythonw = (Get-Command pythonw.exe -ErrorAction SilentlyContinue).Source } catch { }
try { $pythonExe = (Get-Command python.exe -ErrorAction SilentlyContinue).Source } catch { }
if ($pythonExe -or $pythonw) { Write-Ok ("Python：" + ($pythonw, $pythonExe | Where-Object { $_ } | Select-Object -First 1)) }
else { Write-Bad '未找到 Python：需要 Python 3.10+ 并勾选 Add to PATH' }

# 控制中心要 .NET 8 桌面运行时（单文件但不是自包含；9/10 也能跑）
$dotnetOk = $false
try {
    $runtimes = & dotnet --list-runtimes 2>$null
    if ($runtimes -match 'Microsoft\.WindowsDesktop\.App ([89]|1[0-9])\.') { $dotnetOk = $true }
} catch { }
if (-not $dotnetOk) {
    $wd = 'HKLM:\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*'
    try {
        if (Get-ItemProperty $wd -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -match 'Windows Desktop Runtime ([89]|1[0-9])' }) { $dotnetOk = $true }
    } catch { }
}
if ($dotnetOk) { Write-Ok '.NET 8 桌面运行时：已安装' }
else { Write-Warn2 '未检测到 .NET 8 桌面运行时：桥接照常跑，但控制中心打不开（装一下：https://dotnet.microsoft.com/download/dotnet/8.0）' }

# 部署包完整性：有清单就逐文件比对
$manifest = Join-Path $payload 'manifest.sha256'
if (Test-Path -LiteralPath $manifest) {
    $bad = 0; $n = 0
    foreach ($line in Get-Content -LiteralPath $manifest) {
        if (-not $line.Trim()) { continue }
        $parts = $line -split '\s+\*?', 2
        if ($parts.Count -lt 2) { continue }
        $rel = $parts[1].Trim(); $want = $parts[0].Trim().ToLowerInvariant()
        $file = Join-Path $payload $rel
        $n++
        if (-not (Test-Path -LiteralPath $file)) { Write-Bad "缺文件：$rel"; $bad++; continue }
        $got = (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($got -ne $want) { Write-Warn2 "校验值不一致（可能被杀软改过）：$rel"; $bad++ }
    }
    if ($bad -eq 0) { Write-Ok "部署包完整：$n 个文件校验通过" } else { Write-Warn2 "部署包有 $bad 个文件异常，继续安装但可能运行不稳" }
} else {
    Write-Warn2 '没有 manifest.sha256，跳过完整性校验（源码目录直接安装时属正常）'
}

if ($DryRun -and $fails.Count -gt 0) {
    Write-Host ''
    Write-Host '  干跑结束：上面的 [X] 是必须先解决的硬依赖。' -ForegroundColor Yellow
    exit 1
}
if ($fails.Count -gt 0 -and -not $SkipPc) {
    Write-Host ''
    throw ("预检未通过：" + ($fails -join '；'))
}

# ---------------------------------------------------------------- 设备
$serial = $Serial
if (-not $SkipApps -or -not $SkipPc) {
    if (-not $serial -and $adbExe) {
        $devices = & $adbExe devices | Select-Object -Skip 1 | Where-Object { $_ -match '\sdevice$' }
        $list = @($devices | ForEach-Object { ($_ -split "`t")[0] })
        if ($list.Count -eq 1) { $serial = $list[0] }
        elseif ($list.Count -gt 1) {
            Write-Host '   检测到多台设备：' -ForegroundColor Yellow
            for ($i = 0; $i -lt $list.Count; $i++) { Write-Host ("     [{0}] {1}" -f ($i + 1), $list[$i]) }
            if (-not $DryRun) { $pick = Read-Host '   请输入序号'; $serial = $list[[int]$pick - 1] }
        }
    }
    if ($serial) { Write-Ok "设备：$serial" }
    else { Write-Warn2 '未检测到在线设备：音箱端步骤会跳过，USB 连好并开 USB 调试后可重跑' }
}

$adbArgs = @()
if ($serial) { $adbArgs = @('-s', $serial) }

# ---------------------------------------------------------------- [1/5] 音箱端
if (-not $SkipApps) {
    Write-Step '[1/5] 安装音箱端应用'
    if (-not $adbExe -or -not $serial) {
        Write-Warn2 '跳过：缺 adb 或设备'
    } else {
        $apkDir = Join-Path $payload 'apk'
        $apks = @(Get-ChildItem -LiteralPath $apkDir -Filter *.apk | Sort-Object Name)
        Write-Ok ("待安装 APK：" + $apks.Count + " 个（" + [math]::Round((($apks | Measure-Object Length -Sum).Sum / 1MB), 1) + " MB）")
        $okCount = 0
        foreach ($apk in $apks) {
            if ($DryRun) { Write-Plan ("adb install -r " + $apk.Name); continue }
            $r = & $adbExe @adbArgs install -r $apk.FullName 2>&1
            if ($r -match 'Success') { Write-Ok $apk.Name; $okCount++ }
            else { Write-Warn2 ("{0} 安装失败：{1}" -f $apk.Name, ($r -join ' ')) }
        }
        if (-not $DryRun) {
            $mac = ''
            try { $mac = ((& $adbExe @adbArgs shell "cat /sys/class/net/wlan0/address" 2>$null | Select-Object -First 1) -replace '\s', '') } catch { }
            $local = Join-Path $root 'LX04.Local.ps1'
            $content = @("`$script:LX04Serial = '$serial'", "`$script:LX04Mac = '$mac'")
            if (Test-Path -LiteralPath $local) {
                $old = Get-Content -LiteralPath $local -Raw
                if ($old -notmatch [regex]::Escape("'$serial'")) {
                    $content | Set-Content -LiteralPath $local -Encoding UTF8
                    Write-Ok "已更新 LX04.Local.ps1（$serial）"
                } else { Write-Ok 'LX04.Local.ps1 已是最新' }
            } else {
                $content | Set-Content -LiteralPath $local -Encoding UTF8
                Write-Ok "已写入 LX04.Local.ps1（序列号 / Wi-Fi MAC）"
            }
            Write-Ok ("安装结果：" + $okCount + "/" + $apks.Count + " 成功")
        }
    }
} else {
    Write-Step '[1/5] 跳过音箱端'
}

# ---------------------------------------------------------------- [2/5] PC 环境
if (-not $SkipPc) {
    Write-Step '[2/5] 准备 PC 端运行环境'

    # 配置模板 → 真配置（只在缺失时复制，不覆盖用户改过的）
    $pairs = @(
        @{ ex = 'monitor\config.example.json'; dst = 'monitor\config.json' },
        @{ ex = 'pet\bridge\config.example.json'; dst = 'pet\bridge\config.json' },
        @{ ex = 'ssh\config.example'; dst = 'ssh\config' }
    )
    foreach ($p in $pairs) {
        $ex = Join-Path $root $p.ex; $dst = Join-Path $root $p.dst
        if ((Test-Path -LiteralPath $ex) -and -not (Test-Path -LiteralPath $dst)) {
            Invoke-Action ("生成 " + $p.dst) { Copy-Item -LiteralPath $ex -Destination $dst -Force }
            if (-not $DryRun) { Write-Ok ("生成 " + $p.dst) }
        }
    }

    # 控制中心的路径配置：换盘/换机器/自定义目录全靠这一份
    $cfgDir = Join-Path $env:APPDATA 'LX04Center'
    $cfgFile = Join-Path $cfgDir 'config.json'
    $cfg = @{}
    if (Test-Path -LiteralPath $cfgFile) {
        try { (Get-Content -LiteralPath $cfgFile -Raw | ConvertFrom-Json).PSObject.Properties | ForEach-Object { $cfg[$_.Name] = $_.Value } } catch { }
    }
    $changed = $false
    if ($cfg['diyDir'] -ne $root) { $cfg['diyDir'] = $root; $changed = $true }
    if ($adbExe -and $cfg['adbExe'] -ne $adbExe) { $cfg['adbExe'] = $adbExe; $changed = $true }
    if ($serial -and $cfg['serial'] -ne $serial) { $cfg['serial'] = $serial; $changed = $true }
    if ($changed) {
        Invoke-Action ("写入控制中心配置 " + $cfgFile + "（diyDir=" + $root + "）") {
            if (-not (Test-Path -LiteralPath $cfgDir)) { New-Item -ItemType Directory -Force -Path $cfgDir | Out-Null }
            $cfg | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $cfgFile -Encoding UTF8
        }
        if (-not $DryRun) { Write-Ok ("控制中心已指向：" + $root) }
    } else {
        Write-Ok '控制中心路径配置已是最新'
    }
} else {
    Write-Step '[2/5] 跳过 PC 端'
}

# ---------------------------------------------------------------- [3/5] 桥接
if (-not $SkipPc -and -not $NoBridge) {
    Write-Step '[3/5] 拉起 PC 端桥接'
    $starter = Join-Path $root 'Start-LX04All.ps1'
    if (-not (Test-Path -LiteralPath $starter)) {
        Write-Warn2 '缺少 Start-LX04All.ps1，跳过'
    } elseif ($DryRun) {
        Write-Plan ("powershell -File `"" + $starter + "`"")
    } else {
        & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $starter
        if ($LASTEXITCODE -ne 0) { Write-Warn2 "桥接启动返回 $LASTEXITCODE，可在控制中心「后台组件」页查看并重启单个组件" }
        else { Write-Ok '桥接已拉起' }
    }
} else {
    Write-Step '[3/5] 跳过桥接启动'
}

# ---------------------------------------------------------------- [4/5] 快捷方式
if (-not $NoShortcut) {
    Write-Step '[4/5] 创建桌面快捷方式'
    $hubExe = Join-Path $payload 'hub\LX04Center.exe'
    $hubIco = Join-Path $payload 'hub\LX04Center.ico'
    $hubDir = Split-Path $hubExe -Parent
    $links = @(
        @{ name = 'AURA 控制中心.lnk'; target = $hubExe; args = ''; wd = $hubDir },
        @{ name = 'AURA 一键启动.lnk'; target = 'powershell.exe'; args = "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$(Join-Path $root 'Start-LX04All.ps1')`""; wd = $root },
        @{ name = 'AURA 一键停止.lnk'; target = 'powershell.exe'; args = "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$(Join-Path $root 'Stop-LX04All.ps1')`""; wd = $root }
    )
    $desktop = [Environment]::GetFolderPath('Desktop')
    foreach ($l in $links) {
        if (-not (Test-Path -LiteralPath $l.target)) { Write-Warn2 ("跳过（目标不存在）：" + $l.name); continue }
        $ln = $l
        Invoke-Action ("创建快捷方式 " + $ln.name) {
            $shell = New-Object -ComObject WScript.Shell
            $sc = $shell.CreateShortcut((Join-Path $desktop $ln.name))
            $sc.TargetPath = $ln.target
            $sc.Arguments = $ln.args
            $sc.WorkingDirectory = $ln.wd
            if (Test-Path -LiteralPath $hubIco) { $sc.IconLocation = $hubIco }
            $sc.Save()
        }
        if (-not $DryRun) { Write-Ok $ln.name }
    }

    if ($Autostart) {
        $startup = [Environment]::GetFolderPath('Startup')
        $lnk = Join-Path $startup 'AURA 自启.lnk'
        Invoke-Action '注册开机自启' {
            $shell = New-Object -ComObject WScript.Shell
            $sc = $shell.CreateShortcut($lnk)
            $sc.TargetPath = 'powershell.exe'
            $sc.Arguments = "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$(Join-Path $root 'Start-LX04All.ps1')`""
            $sc.WorkingDirectory = $root
            $sc.Save()
        }
        if (-not $DryRun) { Write-Ok '已加入开机自启' }
    }
} else {
    Write-Step '[4/5] 跳过快捷方式'
}

# ---------------------------------------------------------------- [5/5] 控制中心
if (-not $SkipPc -and -not $NoHub) {
    Write-Step '[5/5] 打开控制中心'
    $hubExe = Join-Path $payload 'hub\LX04Center.exe'
    if (-not (Test-Path -LiteralPath $hubExe)) { Write-Warn2 ('找不到 ' + $hubExe) }
    elseif ($DryRun) { Write-Plan ('启动 ' + $hubExe) }
    else {
        $running = Get-Process -Name 'LX04Center' -ErrorAction SilentlyContinue
        if ($running) { Write-Ok '控制中心已在运行' }
        else { Start-Process -FilePath $hubExe -WorkingDirectory (Split-Path $hubExe -Parent); Write-Ok '已启动' }
    }
} else {
    Write-Step '[5/5] 跳过控制中心启动'
}

# ---------------------------------------------------------------- 摘要
Write-Host ''
if ($DryRun) {
    Write-Host '  干跑完成，共 ' -NoNewline -ForegroundColor Yellow
    Write-Host ($plan.Count) -NoNewline -ForegroundColor White
    Write-Host ' 步待执行（上面 [..] 行）；真正安装去掉 -DryRun 即可。' -ForegroundColor Yellow
} else {
    Write-Host '  部署完成。' -ForegroundColor Green
    Write-Host '  音箱：语音说「小爱同学 → 大肥鱼，打开音乐副屏」进歌词舞台。' -ForegroundColor Gray
    Write-Host '  PC  ：桌面「AURA 控制中心」看链路、重连、开关各模块。' -ForegroundColor Gray
}
if ($warns.Count -gt 0) {
    Write-Host ''
    Write-Host '  需要注意：' -ForegroundColor Yellow
    foreach ($w in $warns) { Write-Host ('   - ' + $w) -ForegroundColor Yellow }
}
Write-Host ''
Write-Host '  想卸载：双击同目录的 AURA-Uninstall.cmd（会逐项询问是否保留项目目录与已装 APK）。' -ForegroundColor DarkGray
if ($fails.Count -gt 0) {
    Write-Host ''
    Write-Host '  硬依赖缺失，请先解决：' -ForegroundColor Red
    foreach ($f in $fails) { Write-Host ('   - ' + $f) -ForegroundColor Red }
    exit 1
}