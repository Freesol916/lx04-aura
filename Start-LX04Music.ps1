$ErrorActionPreference = 'Continue'

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$bridgeScript = Join-Path $root 'music\bridge.py'
$configPath = Join-Path $root 'music\config.json'
$connFile = Join-Path $root 'music\runtime\connection.json'
$lockFile = Join-Path $root 'music\runtime\bridge.lock'
$logFile = Join-Path $root 'music\runtime\bridge.log'
$errFile = Join-Path $root 'music\runtime\bridge.err.log'
$sshConfig = Join-Path $root 'ssh\config'

# ---- 0. 清理历史遗留的 SSH 会话（音箱只有 1GB 内存，会话槽位极其有限）----
$stale = Get-CimInstance Win32_Process -Filter "Name='ssh.exe'" -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -and $_.CommandLine -like "*$sshConfig*" }
$bridgeAlive = Get-CimInstance Win32_Process -Filter "Name like 'python%'" -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -and $_.CommandLine -like '*music\bridge.py*' }
if (-not $bridgeAlive -and $stale) {
    foreach ($s in $stale) {
        Stop-Process -Id $s.ProcessId -Force -ErrorAction SilentlyContinue
    }
    Write-Host ("清理残留 SSH 会话 {0} 条" -f @($stale).Count)
    Start-Sleep -Milliseconds 800
}

$transport = 'adb'
try { $transport = (Get-Content $configPath -Raw | ConvertFrom-Json).transport } catch {}
if (-not $transport) { $transport = 'adb' }

$ensure = Join-Path $root 'Ensure-LX04SshForward.ps1'
if ($transport -eq 'ssh' -and (Test-Path -LiteralPath $ensure)) {
    Write-Host '检查音箱 SSH 隧道（音乐副屏的数据通道）...'
    $probe = Start-Process -FilePath 'powershell.exe' `
        -ArgumentList @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $ensure, '-Quiet') `
        -WorkingDirectory $root -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput 'NUL' -RedirectStandardError 'NUL'
    if (Wait-Process -Id $probe.Id -Timeout 25 -ErrorAction SilentlyContinue) {
        if ($probe.ExitCode -ne 0) {
            Write-Warning ("SSH 隧道不可用（退出码 {0}），桥接大概率会 Broken pipe" -f $probe.ExitCode)
        }
    } else {
        Write-Warning 'SSH 隧道检查超时（25s），跳过；桥接会自己重试'
        Stop-Process -Id $probe.Id -Force -ErrorAction SilentlyContinue
    }
}

$existing = Get-CimInstance Win32_Process -Filter "Name like 'python%'" -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -and $_.CommandLine -like '*music\bridge.py*' } |
    Select-Object -First 1

if ($existing) {
    Write-Host ("音乐副屏桥接已在运行 (PID {0})" -f $existing.ProcessId)
} else {
    Remove-Item -LiteralPath $lockFile -Force -ErrorAction SilentlyContinue
    $pythonExe = (Get-Command pythonw.exe -ErrorAction SilentlyContinue).Source
    if (-not $pythonExe) {
        $pythonExe = (Get-Command python.exe -ErrorAction SilentlyContinue).Source
    }
    if (-not $pythonExe) {
        throw '未找到 pythonw.exe 或 python.exe'
    }
    $proc = Start-Process -FilePath $pythonExe -ArgumentList @($bridgeScript, '--config', $configPath) `
        -WorkingDirectory $root -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput $logFile -RedirectStandardError $errFile
    Write-Host ("已启动音乐副屏桥接 (PID {0})..." -f $proc.Id)
    for ($i = 0; $i -lt 20; $i++) {
        Start-Sleep -Milliseconds 300
        if (Test-Path $connFile) { break }
    }
}

# ---- 唤醒音箱界面：走 adb，避免再占一条 SSH 会话 ----
Write-Host '正在音箱前台打开黑胶音乐副屏...'
$adb = $null
$adbCandidates = @(
    (Join-Path $root 'tools\adb.exe'),
    (Join-Path $root 'deploy\payload\tools\adb.exe')
)
foreach ($c in $adbCandidates) {
    if (Test-Path -LiteralPath $c) { $adb = $c; break }
}
if (-not $adb) {
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { $adb = $cmd.Source }
}

if ($adb) {
    # 不用 -W：设备忙时 -W 会一直等 Activity 首帧，把启动脚本卡住；异步发出即可
    $serial = $null
    try { $serial = (Get-Content $configPath -Raw | ConvertFrom-Json).adb_serial } catch {}
    $adbArgs = @()
    if ($serial) { $adbArgs += @('-s', $serial) }
    $adbArgs += @('shell', 'am start -n io.lx04.musicdeck/.MainActivity')
    # 输出指向 NUL：避免子进程继承调用方管道，让脚本（或被别的程序调用时）一直挂着
    Start-Process -FilePath $adb -ArgumentList $adbArgs -WindowStyle Hidden `
        -RedirectStandardOutput 'NUL' -RedirectStandardError 'NUL' | Out-Null
} else {
    & ssh -F $sshConfig lx04 'am start -n io.lx04.musicdeck/.MainActivity'
    if ($LASTEXITCODE -ne 0) {
        Write-Warning '唤醒音箱界面返回非零状态，请确认已开启音箱 SSH 服务 (Start-LX04Ssh.ps1)'
    }
}
