param([int]$Port = 18704)
$ErrorActionPreference = 'Stop'
$url = "http://127.0.0.1:$Port/"
$health = Invoke-RestMethod -Uri ($url + 'api/health') -TimeoutSec 3
if ($health.app -ne 'lx04-wallpaper') { throw 'This port is not the LX04 wallpaper manager.' }
Invoke-RestMethod -Uri ($url + 'api/shutdown') -Method Post -Headers @{ Origin = $url.TrimEnd('/') } -ContentType 'application/json' -Body '{}' | Out-Null
$stopped = $false
for ($attempt = 0; $attempt -lt 40; $attempt++) {
    Start-Sleep -Milliseconds 150
    try { Invoke-RestMethod -Uri ($url + 'api/health') -TimeoutSec 1 | Out-Null } catch { $stopped = $true; break }
}
if (-not $stopped) { throw 'The manager is still stopping. Wait a moment before restarting.' }
Write-Output '电脑管理页已停止，音箱上的本地播放不受影响。'
