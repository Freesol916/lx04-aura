$ErrorActionPreference = 'Continue'

$procs = Get-CimInstance Win32_Process -Filter "Name like 'python%'" -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -and $_.CommandLine -like '*board\bridge.py*' }

if (-not $procs) {
    Write-Host '天气日程桥接未运行。'
    exit 0
}

foreach ($p in $procs) {
    try {
        Stop-Process -Id $p.ProcessId -Force -ErrorAction Stop
        Write-Host ("已停止天气日程桥接 (PID {0})" -f $p.ProcessId)
    } catch {
        Write-Warning ("停止进程 {0} 失败: {1}" -f $p.ProcessId, $_.Exception.Message)
    }
}
