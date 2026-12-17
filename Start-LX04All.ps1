param(
    [switch]$Restart,
    [switch]$OpenHub
)

$ErrorActionPreference = 'Continue'
. "$PSScriptRoot\LX04.Common.ps1"

$sshCfg = Join-Path $PSScriptRoot 'ssh\config'
Write-Host '=== [1/3] 校验音箱 SSH 连通性 ==='
function Test-LX04SshReady {
    & ssh -F $sshCfg -T -o BatchMode=yes -o ConnectTimeout=4 -o LogLevel=QUIET lx04 'grep -qi ":08AE [0-9A-F:]* 0A " /proc/net/tcp /proc/net/tcp6 2>/dev/null'
    return ($LASTEXITCODE -eq 0)
}
$sshReady = Test-LX04SshReady
if (-not $sshReady) {
    # 登录后 adb forward 是空的：先补 USB 隧道（127.0.0.1:2222 -> 设备 2222），别一上来就改 ssh\config 的 HostName
    Write-Host 'SSH 未就绪，先补建 USB 隧道...'
    & (Join-Path $PSScriptRoot 'Ensure-LX04SshForward.ps1') -Quiet
    $sshReady = Test-LX04SshReady
}
if (-not $sshReady) {
    Write-Host 'SSH 尚未监听或需要刷新，正在自动恢复 Dropbear 服务...'
    & (Join-Path $PSScriptRoot 'Start-LX04Ssh.ps1') -Transport auto
    $sshReady = Test-LX04SshReady
}
if ($sshReady) {
    Write-Host '音箱 SSH 服务在线 (0.0.0.0:2222)。'
} else {
    Write-Host '⚠ SSH 仍不可用：pet / monitor / deck / board 这些走 SSH 的桥接会启动失败，请检查 USB 线或 Dropbear。'
}

$pythonExe = (Get-Command pythonw.exe -ErrorAction SilentlyContinue).Source
if (-not $pythonExe) {
    $pythonExe = (Get-Command python.exe -ErrorAction SilentlyContinue).Source
}
if (-not $pythonExe) {
    throw '未找到 pythonw.exe 或 python.exe'
}

function Start-HiddenBridge([string]$Title, [string]$ScriptRel, [string]$ConfigRel, [string]$ConnRel) {
    $scriptPath = Join-Path $PSScriptRoot $ScriptRel
    $configPath = Join-Path $PSScriptRoot $ConfigRel
    $connPath = Join-Path $PSScriptRoot $ConnRel
    $existing = Get-CimInstance Win32_Process -Filter "Name like 'python%'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -and $_.CommandLine.IndexOf($ScriptRel, [StringComparison]::OrdinalIgnoreCase) -ge 0 }

    $needRestart = $Restart.IsPresent
    if (-not $needRestart -and $existing -and (Test-Path -LiteralPath $connPath)) {
        try {
            $c = [IO.File]::ReadAllText($connPath, [Text.Encoding]::UTF8) | ConvertFrom-Json
            if ($c.desktop_isolated -eq $true) { $needRestart = $true }
        } catch { }
    }

    if ($existing -and $needRestart) {
        foreach ($p in $existing) {
            Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue
        }
        Start-Sleep -Milliseconds 350
        $existing = $null
    }

    if ($existing) {
        $pidFirst = ($existing | Select-Object -First 1).ProcessId
        Write-Host ("  [运行中] {0} (PID {1})" -f $Title, $pidFirst)
    } else {
        $proc = Start-Process -FilePath $pythonExe -ArgumentList @($scriptPath, '--config', $configPath) -WorkingDirectory $PSScriptRoot -WindowStyle Hidden -PassThru
        Write-Host ("  [已启动] {0} (PID {1})" -f $Title, $proc.Id)
    }
}

Write-Host ''
Write-Host '=== [2/3] 在当前桌面静默拉起全套桥接 ==='
Start-HiddenBridge 'AI 桌宠与双额度桥' 'pet\bridge\bridge.py' 'pet\bridge\config.json' 'pet\bridge\runtime\connection.json'
Start-HiddenBridge '快捷控台桥' 'deck\bridge.py' 'deck\config.json' 'deck\runtime\connection.json'
Start-HiddenBridge 'PC 硬件监控桥' 'monitor\bridge.py' 'monitor\config.json' 'monitor\runtime\connection.json'
Start-HiddenBridge 'QQ 音乐副屏桥' 'music\bridge.py' 'music\config.json' 'music\runtime\connection.json'
Start-HiddenBridge '天气日程待办桥' 'board\bridge.py' 'board\config.json' 'board\runtime\connection.json'

if ($OpenHub.IsPresent) {
    & ssh -F $sshCfg -T -o ConnectTimeout=4 lx04 'am start -W -n io.lx04.streamdeck/.MainActivity --es page dock' | Out-Null
}

Write-Host ''
Write-Host '=== [3/3] 等待握手并检查全景状态 ==='
Start-Sleep -Seconds 3
& (Join-Path $PSScriptRoot 'Get-LX04Status.ps1')
