. "$PSScriptRoot\LX04.Common.ps1"
$ErrorActionPreference = 'Continue'

function Read-JsonFile([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path)) { return $null }
    try { return ([IO.File]::ReadAllText($Path, [Text.Encoding]::UTF8) | ConvertFrom-Json) } catch { return $null }
}

function Test-BridgeProcess([string]$PidFile, [string]$ScriptNeedle) {
    if (-not (Test-Path -LiteralPath $PidFile)) { return $null }
    try {
        $raw = [IO.File]::ReadAllText($PidFile, [Text.Encoding]::UTF8).Trim()
        if (-not $raw) { return $null }
        if ($raw.StartsWith('{')) {
            $obj = $raw | ConvertFrom-Json
            $procId = [int]$obj.pid
        } else {
            $procId = [int]$raw
        }
        $proc = Get-CimInstance Win32_Process -Filter "ProcessId=$procId" -ErrorAction SilentlyContinue
        if ($proc -and $proc.CommandLine -and $proc.CommandLine.IndexOf($ScriptNeedle, [StringComparison]::OrdinalIgnoreCase) -ge 0) { return $proc }
    } catch { }
    return $null
}

Write-Output '=== [1] SSH 与 LX04 设备状态 ==='
$sshCfgText = if (Test-Path -LiteralPath $script:LX04SshConfig) { [IO.File]::ReadAllText($script:LX04SshConfig) } else { '' }
$hostMatch = [regex]::Match($sshCfgText, '(?m)^\s*HostName\s+(\S+)')
$sshHost = if ($hostMatch.Success) { $hostMatch.Groups[1].Value } else { '(未配置)' }
Write-Output "SSH 地址: $sshHost`:2222"

$sw = [Diagnostics.Stopwatch]::StartNew()
$probeCmd = 'echo MODEL=$(getprop ro.product.model); df -h /data | tail -n 1; dumpsys activity activities | grep mResumedActivity | head -n 1; for p in io.lx04.codexpet io.lx04.voicegate io.lx04.wallpaper io.lx04.pcmonitor io.lx04.musicdeck io.lx04.focusclock io.lx04.streamdeck io.lx04.deskboard; do v=$(dumpsys package $p | grep versionCode= | head -n 1); echo PKG:$p=$v; done'
$remoteOut = & ssh -F $script:LX04SshConfig -T -o BatchMode=yes -o ConnectTimeout=3 -o LogLevel=ERROR lx04 $probeCmd 2>$null
$sw.Stop()
if ($LASTEXITCODE -eq 0 -and $remoteOut) {
    Write-Output "SSH 连通: 正常 ($($sw.ElapsedMilliseconds) ms)"
    foreach ($line in $remoteOut) {
        if ($line -match '^MODEL=(.+)$') { Write-Output "设备型号: $($Matches[1].Trim())" }
        elseif ($line -match '^/dev/') { Write-Output "存储 /data: $($line.Trim())" }
        elseif ($line -match 'mResumedActivity') { Write-Output "当前前台: $($line.Trim())" }
        elseif ($line -match '^PKG:([^=]+)=(.*)$') {
            $pkg = $Matches[1].Trim()
            $ver = $Matches[2].Trim()
            if (-not $ver) { $ver = 'missing' }
            Write-Output "应用版本: $pkg -> $ver"
        }
    }
} else {
    Write-Output 'SSH 连通: 不可达（音箱离线、未连同一局域网或需执行 Start-LX04Ssh.ps1）'
}

Write-Output ''
Write-Output '=== [2] 宠物状态桥与实时双额度 ==='
$petProc = Test-BridgeProcess (Join-Path $PSScriptRoot 'pet\bridge\runtime\bridge.pid') (Join-Path $PSScriptRoot 'pet\bridge\bridge.py')
$conn = Read-JsonFile (Join-Path $PSScriptRoot 'pet\bridge\runtime\connection.json')
$cur = Read-JsonFile (Join-Path $PSScriptRoot 'pet\bridge\runtime\current.json')
$nowMs = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
$petAlive = [bool]$petProc -or ($conn -and ($nowMs - [int64]$conn.checked_ms) -lt 10000)
Write-Output ("运行状态: " + $(if ($petAlive) { "在线 (PID $($conn.pid), v$($conn.bridge_version), $($conn.transport), connected=$($conn.connected))" } else { '未运行' }))
if ($cur) {
    $plat = if ($cur.platform) { $cur.platform.ToUpper() } else { 'CODEX' }
    Write-Output ("当前会话: [$plat] $($cur.title) [$($cur.state)] (AGY $($cur.agy_active) / CDX $($cur.codex_active) · 共 $($cur.total_count))")
    $q = $cur.quota
    if ($q) {
        $cx = $q.codex
        $ag = $q.antigravity
        if ($cx) { Write-Output ("Codex 额度: 5H=$($cx.five_hour)% | 7D=$($cx.weekly)% (来源: $($cx.source))") }
        if ($ag) { Write-Output ("Antigravity 额度: Gemini 5H=$($ag.gemini.five_hour)% / 7D=$($ag.gemini.weekly)% | Claude/GPT 5H=$($ag.claude_gpt.five_hour)% / 7D=$($ag.claude_gpt.weekly)% (来源: $($ag.source))") }
    }
}

Write-Output ''
Write-Output '=== [3] 大肥鱼语音控制桥 ==='
$voiceProc = Test-BridgeProcess (Join-Path $PSScriptRoot 'voice\runtime\bridge.pid') (Join-Path $PSScriptRoot 'voice\bridge.py')
$voiceConn = Read-JsonFile (Join-Path $PSScriptRoot 'voice\runtime\connection.json')
if ($voiceProc) {
    Write-Output "运行状态: 在线 (PID $($voiceProc.ProcessId), connected=$($voiceConn.connected), gate=$($voiceConn.audio_gate_ready), 指令计数=$($voiceConn.command_count))"
} else {
    Write-Output '运行状态: 未运行'
}

Write-Output ''
Write-Output '=== [4] 壁纸管理本地服务 ==='
try {
    $health = Invoke-RestMethod -Uri 'http://127.0.0.1:18704/api/health' -TimeoutSec 1
    if ($health.app -eq 'lx04-wallpaper') {
        Write-Output '服务状态: 运行中 (http://127.0.0.1:18704/)'
    } else {
        Write-Output '服务状态: 端口 18704 被其他程序占用'
    }
} catch {
    Write-Output '服务状态: 未运行（音箱本地壁纸可离线独立播放）'
}

Write-Output ''
Write-Output '=== [5] 硬件监控与黑胶音乐副屏桥接 ==='
$monProc = Test-BridgeProcess (Join-Path $PSScriptRoot 'monitor\runtime\bridge.pid') (Join-Path $PSScriptRoot 'monitor\bridge.py')
$monConn = Read-JsonFile (Join-Path $PSScriptRoot 'monitor\runtime\connection.json')
if ($monProc) {
    Write-Output "硬件监控桥: 在线 (PID $($monProc.ProcessId), connected=$($monConn.connected), lx04Temp=$($monConn.lx04_temp_c))"
} else {
    Write-Output '硬件监控桥: 未运行'
}

$musProc = Test-BridgeProcess (Join-Path $PSScriptRoot 'music\runtime\bridge.pid') (Join-Path $PSScriptRoot 'music\bridge.py')
$musConn = Read-JsonFile (Join-Path $PSScriptRoot 'music\runtime\connection.json')
if ($musProc) {
    Write-Output "音乐副屏桥: 在线 (PID $($musProc.ProcessId), connected=$($musConn.connected), status=$($musConn.status))"
} else {
    Write-Output '音乐副屏桥: 未运行'
}

Write-Output ''
Write-Output '=== [6] 快捷控台与天气日程桥接 ==='
$deckProc = Test-BridgeProcess (Join-Path $PSScriptRoot 'deck\runtime\bridge.pid') (Join-Path $PSScriptRoot 'deck\bridge.py')
$deckConn = Read-JsonFile (Join-Path $PSScriptRoot 'deck\runtime\connection.json')
if ($deckProc) {
    Write-Output "快捷控台桥: 在线 (PID $($deckProc.ProcessId), connected=$($deckConn.connected), lastAck=$($deckConn.last_acked_seq))"
} else {
    Write-Output '快捷控台桥: 未运行'
}

$boardProc = Test-BridgeProcess (Join-Path $PSScriptRoot 'board\runtime\bridge.pid') (Join-Path $PSScriptRoot 'board\bridge.py')
$boardConn = Read-JsonFile (Join-Path $PSScriptRoot 'board\runtime\connection.json')
if ($boardProc) {
    Write-Output "天气日程桥: 在线 (PID $($boardProc.ProcessId), connected=$($boardConn.connected), city=$($boardConn.city), temp=$($boardConn.temp_c))"
} else {
    Write-Output '天气日程桥: 未运行'
}
