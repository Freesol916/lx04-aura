param()
. "$PSScriptRoot\LX04.Common.ps1"
$bridgePath = Join-Path $PSScriptRoot 'voice\bridge.py'
$runtime = Join-Path $PSScriptRoot 'voice\runtime'
New-Item -ItemType Directory -Force -Path $runtime | Out-Null
$connectionPath = Join-Path $runtime 'connection.json'
$existing = $null
if (Test-Path -LiteralPath (Join-Path $runtime 'bridge.pid')) {
    $voiceProcessId = [int]([IO.File]::ReadAllText((Join-Path $runtime 'bridge.pid')).Trim())
    $candidate = Get-CimInstance Win32_Process -Filter "ProcessId=$voiceProcessId" -ErrorAction SilentlyContinue
    if ($candidate -and $candidate.CommandLine -and $candidate.CommandLine.Contains($bridgePath)) { $existing = $candidate }
}
& ssh -F $script:LX04SshConfig -T -o BatchMode=yes -o ConnectTimeout=3 -o LogLevel=QUIET lx04 'true'
if ($LASTEXITCODE -ne 0) {
    & python (Join-Path $PSScriptRoot 'pet\bridge\bridge.py') --config (Join-Path $PSScriptRoot 'pet\bridge\config.json') --recover
    if ($LASTEXITCODE -ne 0) { throw 'Cannot connect to the paired LX04 on this LAN.' }
}
$gateInstalled = & ssh -F $script:LX04SshConfig -T -o BatchMode=yes lx04 'pm path io.lx04.voicegate'
if (-not ($gateInstalled -match 'package:')) {
    $gateApk = Join-Path $PSScriptRoot 'voice\build\lx04-voicegate.apk'
    if (-not (Test-Path -LiteralPath $gateApk)) { & "$PSScriptRoot\voice\Build-Gate.ps1" }
    & python (Join-Path $PSScriptRoot 'voice\install_gate.py')
    if ($LASTEXITCODE -ne 0) { throw 'Voice audio gate installation failed.' }
}
# Start the existing status adapter only when absent; preserve the current screen otherwise.
$petAlive = $false
$petPidFile = Join-Path $PSScriptRoot 'pet\bridge\runtime\bridge.pid'
if (Test-Path -LiteralPath $petPidFile) {
    $petProcessId = [int]([IO.File]::ReadAllText($petPidFile).Trim())
    $petProcess = Get-CimInstance Win32_Process -Filter "ProcessId=$petProcessId" -ErrorAction SilentlyContinue
    $petAlive = $petProcess -and $petProcess.CommandLine -and $petProcess.CommandLine.Contains((Join-Path $PSScriptRoot 'pet\bridge\bridge.py'))
}
if (-not $petAlive) { & "$PSScriptRoot\Start-LX04CodexPet.ps1" }
if (-not $existing) {
    $stopPath = Join-Path $runtime 'stop.request'
    if (Test-Path -LiteralPath $stopPath) { Remove-Item -LiteralPath $stopPath }
    $pythonPath = (Get-Command python -ErrorAction Stop).Source
    $pythonwPath = Join-Path ([IO.Path]::GetDirectoryName($pythonPath)) 'pythonw.exe'
    if (-not (Test-Path -LiteralPath $pythonwPath)) { $pythonwPath = $pythonPath }
    $process = Start-Process -FilePath $pythonwPath -ArgumentList ('"' + $bridgePath + '"') -WorkingDirectory $PSScriptRoot -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $runtime 'stdout.log') -RedirectStandardError (Join-Path $runtime 'error.log')
    $voiceProcessId = $process.Id
} else { $voiceProcessId = $existing.ProcessId }
$connected = $false
for ($attempt = 0; $attempt -lt 50; $attempt++) {
    if (Test-Path -LiteralPath $connectionPath) {
        try {
            $connection = [IO.File]::ReadAllText($connectionPath) | ConvertFrom-Json
            if ($connection.pid -eq $voiceProcessId -and $connection.connected -and $connection.audio_gate_ready -and
                ([DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() - $connection.updated_ms) -lt 4000) {
                $connected = $true
                break
            }
        } catch { }
    }
    Start-Sleep -Milliseconds 200
}
if (-not $connected) { throw 'Voice bridge did not connect. See voice/runtime/error.log.' }
Write-Output "Native Xiaoai voice bridge connected (PID $voiceProcessId)."
Write-Output 'Say: Xiaoai tongxue, then: da fei yu, da kai ji suan qi.'
