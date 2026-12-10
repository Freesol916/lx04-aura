$ErrorActionPreference = 'Continue'

$procs = Get-CimInstance Win32_Process -Filter "Name like 'python%'" -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -and $_.CommandLine -like '*monitor\bridge.py*' }

if (-not $procs) {
    Write-Host '硬件监控桥接未运行。'
    exit 0
}

foreach ($p in $procs) {
    try {
        Stop-Process -Id $p.ProcessId -Force -ErrorAction Stop
        Write-Host ("已停止硬件监控桥接 (PID {0})" -f $p.ProcessId)
    } catch {
        Write-Warning ("停止进程 {0} 失败: {1}" -f $p.ProcessId, $_.Exception.Message)
    }
}
