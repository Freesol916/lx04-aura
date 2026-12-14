param()
$ErrorActionPreference = 'Continue'
$root = Split-Path -Parent $PSScriptRoot
$bridge = Join-Path $root 'deck\bridge.py'
$config = Join-Path $root 'deck\config.json'
$runtime = Join-Path $root 'deck\runtime'
$log = Join-Path $runtime 'watchdog.log'
if (-not (Test-Path $runtime)) { New-Item -ItemType Directory -Path $runtime -Force | Out-Null }

function Write-Log($msg) {
    $line = ('[{0}] {1}' -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'), $msg)
    Add-Content -LiteralPath $log -Value $line -Encoding UTF8
}

$running = Get-CimInstance Win32_Process -Filter "Name like 'python%'" -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -and ($_.CommandLine -like '*deck\bridge.py*') }

if ($running) { exit 0 }

$python = (Get-Command pythonw.exe -ErrorAction SilentlyContinue).Source
if (-not $python) { $python = (Get-Command python.exe -ErrorAction SilentlyContinue).Source }
if (-not $python) { Write-Log '找不到 python，跳过'; exit 1 }

Start-Process -FilePath $python -ArgumentList @($bridge, '--config', $config) -WorkingDirectory $root -WindowStyle Hidden | Out-Null
Write-Log '已重启快捷控台桥接'
exit 0
