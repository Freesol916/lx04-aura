param(
    [ValidateSet('dock', 'macros')]
    [string]$Page = 'dock',
    [switch]$Restart
)

$ErrorActionPreference = 'Continue'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$bridgeScript = Join-Path $root 'deck\bridge.py'
$configPath = Join-Path $root 'deck\config.json'
$connFile = Join-Path $root 'deck\runtime\connection.json'
$sshConfig = Join-Path $root 'ssh\config'

$existingList = Get-CimInstance Win32_Process -Filter "Name like 'python%'" -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -and $_.CommandLine -like '*deck\bridge.py*' }

$shouldRestart = $Restart.IsPresent
if (-not $shouldRestart -and $existingList -and (Test-Path $connFile)) {
    try {
        $connObj = [IO.File]::ReadAllText($connFile, [Text.Encoding]::UTF8) | ConvertFrom-Json
        if ($connObj.desktop_isolated -eq $true) {
            $shouldRestart = $true
        }
    } catch { }
}

if ($existingList -and $shouldRestart) {
    foreach ($p in $existingList) {
        Write-Host ("正在结束旧快捷控台桥接 (PID {0})..." -f $p.ProcessId)
        Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue
    }
    Start-Sleep -Milliseconds 450
    $existingList = $null
}

$existing = $existingList | Select-Object -First 1
if ($existing) {
    Write-Host ("快捷控台桥接已在运行 (PID {0})" -f $existing.ProcessId)
} else {
    $pythonExe = (Get-Command pythonw.exe -ErrorAction SilentlyContinue).Source
    if (-not $pythonExe) {
        $pythonExe = (Get-Command python.exe -ErrorAction SilentlyContinue).Source
    }
    if (-not $pythonExe) {
        throw '未找到 pythonw.exe 或 python.exe'
    }
    $proc = Start-Process -FilePath $pythonExe -ArgumentList @($bridgeScript, '--config', $configPath) -WorkingDirectory $root -WindowStyle Hidden -PassThru
    Write-Host ("已启动快捷控台桥接 (PID {0})..." -f $proc.Id)
    for ($i = 0; $i -lt 15; $i++) {
        Start-Sleep -Milliseconds 300
        if (Test-Path $connFile) {
            break
        }
    }
}

Write-Host ("正在音箱前台打开快捷控台 (page={0})..." -f $Page)
& ssh -F $sshConfig lx04 ("am start -W -n io.lx04.streamdeck/.MainActivity --es page {0}" -f $Page)
if ($LASTEXITCODE -ne 0) {
    Write-Warning '唤醒音箱界面返回非零状态，请确认已开启音箱 SSH 服务 (Start-LX04Ssh.ps1)'
}
