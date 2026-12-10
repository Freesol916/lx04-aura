$ErrorActionPreference = 'Continue'

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$bridgeScript = Join-Path $root 'monitor\bridge.py'
$configPath = Join-Path $root 'monitor\config.json'
$pidFile = Join-Path $root 'monitor\runtime\bridge.pid'
$connFile = Join-Path $root 'monitor\runtime\connection.json'
$sshConfig = Join-Path $root 'ssh\config'

$existing = Get-CimInstance Win32_Process -Filter "Name like 'python%'" -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -and $_.CommandLine -like '*monitor\bridge.py*' } |
    Select-Object -First 1

if ($existing) {
    Write-Host ("硬件监控桥接已在运行 (PID {0})" -f $existing.ProcessId)
} else {
    $pythonExe = (Get-Command pythonw.exe -ErrorAction SilentlyContinue).Source
    if (-not $pythonExe) {
        $pythonExe = (Get-Command python.exe -ErrorAction SilentlyContinue).Source
    }
    if (-not $pythonExe) {
        throw '未找到 pythonw.exe 或 python.exe'
    }
    $proc = Start-Process -FilePath $pythonExe -ArgumentList @($bridgeScript, '--config', $configPath) -WorkingDirectory $root -WindowStyle Hidden -PassThru
    Write-Host ("已启动硬件监控桥接 (PID {0})..." -f $proc.Id)
    for ($i = 0; $i -lt 15; $i++) {
        Start-Sleep -Milliseconds 300
        if (Test-Path $connFile) {
            break
        }
    }
}

Write-Host '正在音箱前台打开 PC 硬件监控屏...'
& ssh -F $sshConfig lx04 'am start -W -n io.lx04.pcmonitor/.MainActivity'
if ($LASTEXITCODE -ne 0) {
    Write-Warning '唤醒音箱界面返回非零状态，请确认已开启音箱 SSH 服务 (Start-LX04Ssh.ps1)'
}
