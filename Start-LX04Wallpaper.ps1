param([int]$Port = 18704, [switch]$NoBrowser)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\LX04.Common.ps1"
if ($script:LX04Serial -and -not $env:LX04_SERIAL) { $env:LX04_SERIAL = $script:LX04Serial }
$server = Join-Path $PSScriptRoot 'wallpaper\server.py'
$python = Get-Command python.exe -ErrorAction Stop
$url = "http://127.0.0.1:$Port/"
try {
    $health = Invoke-RestMethod -Uri ($url + 'api/health') -TimeoutSec 2
    if ($health.app -eq 'lx04-wallpaper') {
        if (-not $NoBrowser) { Start-Process $url }
        Write-Output $url
        return
    }
    throw 'The selected port is already in use by another service.'
} catch {
    if ($_.Exception.Message -like '*already in use*') { throw }
}
$logDir = Join-Path $PSScriptRoot 'wallpaper\data'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
# Quote the script path because the workspace may contain spaces.
$process = Start-Process -FilePath $python.Source -ArgumentList ('"' + $server + '" --port ' + $Port) -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $logDir 'server.log') -RedirectStandardError (Join-Path $logDir 'server-error.log')
$available = $false
for ($attempt = 0; $attempt -lt 30; $attempt++) {
    Start-Sleep -Milliseconds 300
    if ($process.HasExited) { break }
    try {
        $health = Invoke-RestMethod -Uri ($url + 'api/health') -TimeoutSec 1
        if ($health.app -eq 'lx04-wallpaper') { $available = $true; break }
    } catch { }
}
if (-not $available) { throw "Wallpaper manager did not start. See $logDir\server-error.log" }
if (-not $NoBrowser) { Start-Process $url }
Write-Output $url
