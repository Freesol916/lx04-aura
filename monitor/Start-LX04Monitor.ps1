$ErrorActionPreference = 'Stop'
$py = (Get-Command pythonw.exe -ErrorAction SilentlyContinue).Source; if (-not $py) { $py = (Get-Command python.exe -ErrorAction Stop).Source }
$proj = 'C:\lx04\diy\monitor'
$runtime = Join-Path $proj 'runtime'
New-Item -ItemType Directory -Force -Path $runtime | Out-Null

$running = Get-CimInstance Win32_Process -Filter "Name='pythonw.exe'" |
    Where-Object { $_.CommandLine -and $_.CommandLine -like "*$proj\bridge.py*" }
if ($running) { exit 0 }

Start-Process -FilePath $py `
    -ArgumentList (Join-Path $proj 'bridge.py'), '--config', (Join-Path $proj 'config.json') `
    -WorkingDirectory $proj -WindowStyle Hidden `
    -RedirectStandardOutput (Join-Path $runtime 'bridge.out.log') `
    -RedirectStandardError (Join-Path $runtime 'bridge.err.log')
Add-Content -Path (Join-Path $runtime 'watchdog.log') -Value ("{0} started monitor bridge" -f (Get-Date -Format 's'))

