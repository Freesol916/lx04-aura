$ErrorActionPreference = 'Continue'
$targets = @(
    'pet\bridge\bridge.py',
    'deck\bridge.py',
    'monitor\bridge.py',
    'music\bridge.py',
    'board\bridge.py',
    'voice\bridge.py'
)

$procs = Get-CimInstance Win32_Process -Filter "Name like 'python%'" -ErrorAction SilentlyContinue
$stopped = 0
foreach ($p in $procs) {
    $cmd = $p.CommandLine
    if (-not $cmd) { continue }
    foreach ($t in $targets) {
        if ($cmd.IndexOf($t, [StringComparison]::OrdinalIgnoreCase) -ge 0) {
            Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue
            Write-Host ("已停止 {0} (PID {1})" -f $t, $p.ProcessId)
            $stopped++
            break
        }
    }
}
if ($stopped -eq 0) {
    Write-Host '当前没有运行中的 LX04 桥接进程。'
}
