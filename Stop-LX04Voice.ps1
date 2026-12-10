$ErrorActionPreference = 'Stop'
$bridgePath = Join-Path $PSScriptRoot 'voice\bridge.py'
$runtime = Join-Path $PSScriptRoot 'voice\runtime'
$pidPath = Join-Path $runtime 'bridge.pid'
if (Test-Path -LiteralPath $pidPath) {
    $voiceProcessId = [int]([IO.File]::ReadAllText($pidPath).Trim())
    $candidate = Get-CimInstance Win32_Process -Filter "ProcessId=$voiceProcessId" -ErrorAction SilentlyContinue
    if ($candidate -and $candidate.CommandLine -and $candidate.CommandLine.Contains($bridgePath)) {
        [IO.File]::WriteAllText((Join-Path $runtime 'stop.request'), 'stop')
        for ($attempt = 0; $attempt -lt 30; $attempt++) {
            if (-not (Get-Process -Id $candidate.ProcessId -ErrorAction SilentlyContinue)) { break }
            Start-Sleep -Milliseconds 200
        }
        if (Get-Process -Id $candidate.ProcessId -ErrorAction SilentlyContinue) { Stop-Process -Id $candidate.ProcessId }
    }
    $connectionPath = Join-Path $runtime 'connection.json'
    if (Test-Path -LiteralPath $connectionPath) {
        $connection = [IO.File]::ReadAllText($connectionPath) | ConvertFrom-Json
        $connection.connected = $false
        $connection.updated_ms = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
        [IO.File]::WriteAllText($connectionPath, ($connection | ConvertTo-Json -Depth 4), [Text.UTF8Encoding]::new($false))
    }
    Remove-Item -LiteralPath $pidPath
}
Write-Output 'Voice bridge stopped.'
