$ErrorActionPreference = 'Continue'

$procs = Get-CimInstance Win32_Process -Filter "Name like 'python%'" -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -and $_.CommandLine -like '*music\bridge.py*' }

if (-not $procs) {
    Write-Host '音乐副屏桥接未运行。'
    exit 0
}

foreach ($p in $procs) {
    try {
        Stop-Process -Id $p.ProcessId -Force -ErrorAction Stop
        Write-Host ("已停止音乐副屏桥接 (PID {0})" -f $p.ProcessId)
    } catch {
        Write-Warning ("停止进程 {0} 失败: {1}" -f $p.ProcessId, $_.Exception.Message)
    }
}

# 强制结束进程不会走 finally，残留的 ssh 会话必须手动回收，否则会占满音箱的会话槽位
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$sshConfig = Join-Path $root 'ssh\config'
Start-Sleep -Milliseconds 600
$stale = Get-CimInstance Win32_Process -Filter "Name='ssh.exe'" -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -and $_.CommandLine -like "*$sshConfig*" }
foreach ($s in $stale) {
    Stop-Process -Id $s.ProcessId -Force -ErrorAction SilentlyContinue
}
if ($stale) {
    Write-Host ("已回收残留 SSH 会话 {0} 条" -f @($stale).Count)
}
Remove-Item -LiteralPath (Join-Path $root 'music\runtime\bridge.lock') -Force -ErrorAction SilentlyContinue
