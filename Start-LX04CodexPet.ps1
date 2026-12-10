param([ValidateSet('ssh', 'usb')][string]$Transport = 'ssh')
. "$PSScriptRoot\LX04.Common.ps1"
. "$PSScriptRoot\pet\Device.ps1"
$bridgePath = Join-Path $PSScriptRoot 'pet\bridge\bridge.py'
$configPath = Join-Path $PSScriptRoot 'pet\bridge\config.json'
$runtime = Join-Path $PSScriptRoot 'pet\bridge\runtime'
New-Item -ItemType Directory -Force -Path $runtime | Out-Null
$config = [IO.File]::ReadAllText($configPath) | ConvertFrom-Json
$previousTransport = if ($config.PSObject.Properties['transport']) { $config.transport } else { 'usb' }
$config.adb = $script:LX04Adb.Replace('\','/')
$config.serial = $script:LX04Serial
$config | Add-Member -NotePropertyName transport -NotePropertyValue $Transport -Force
$config | Add-Member -NotePropertyName ssh -NotePropertyValue ([ordered]@{
    executable = (Get-Command ssh -ErrorAction Stop).Source
    config = $script:LX04SshConfig.Replace('\','/')
    host = 'lx04'
    persistent = $true
}) -Force
if (-not $config.PSObject.Properties['recovery']) {
    $config | Add-Member -NotePropertyName recovery -NotePropertyValue ([ordered]@{
        enabled = $true; mac = $script:LX04Mac; scan = $true
    })
}
[IO.File]::WriteAllText($configPath, ($config | ConvertTo-Json -Depth 8), [Text.UTF8Encoding]::new($false))
if ($Transport -eq 'ssh') {
    & ssh -F $script:LX04SshConfig -T -o BatchMode=yes -o ConnectTimeout=3 -o LogLevel=QUIET lx04 'true'
    if ($LASTEXITCODE -ne 0) {
        Write-Output 'Finding the paired speaker and restoring SSH over the local network...'
        & python $bridgePath --config $configPath --recover
        if ($LASTEXITCODE -ne 0) { throw 'Cannot find the paired LX04. Check speaker power and connect it to the same LAN.' }
    }
}
$installed = Invoke-PetDeviceCommand -Transport $Transport -Command 'dumpsys package io.lx04.codexpet | grep versionCode='
$versionMatch = [regex]::Match(($installed -join "`n"), 'versionCode=(\d+)')
if (-not $versionMatch.Success -or [int]$versionMatch.Groups[1].Value -lt 7) {
    $apk = Join-Path $PSScriptRoot 'pet\build\lx04-codex-pet.apk'
    if (-not (Test-Path -LiteralPath $apk)) { & "$PSScriptRoot\pet\Build-Pet.ps1" }
    if ($Transport -eq 'ssh') {
        Write-Output 'Updating the pet app over the local network...'
        & python (Join-Path $PSScriptRoot 'pet\install_apk.py') --config $configPath
        if ($LASTEXITCODE -ne 0) { throw 'Pet app update failed.' }
    } else { Invoke-LX04Adb install -r $apk }
}
$pidPath = Join-Path $runtime 'bridge.pid'
$connectionPath = Join-Path $runtime 'connection.json'
$existing = $null
if (Test-Path -LiteralPath $pidPath) {
    $bridgeProcessId = [int]([IO.File]::ReadAllText($pidPath).Trim())
    $candidate = Get-CimInstance Win32_Process -Filter "ProcessId=$bridgeProcessId" -ErrorAction SilentlyContinue
    if ($candidate -and $candidate.CommandLine -and $candidate.CommandLine.Contains($bridgePath)) { $existing = $candidate }
}
$runningTransport = $previousTransport
$runningVersion = 0
if ($existing -and (Test-Path -LiteralPath $connectionPath)) {
    try {
        $lastConnection = [IO.File]::ReadAllText($connectionPath) | ConvertFrom-Json
        if ($lastConnection.pid -eq $existing.ProcessId) {
            $runningTransport = $lastConnection.transport
            $runningVersion = $lastConnection.bridge_version
        }
    } catch { }
}
Invoke-PetDeviceCommand -Transport $Transport -Command 'am start -W -n io.lx04.codexpet/.MainActivity'
if ($existing -and ($runningTransport -ne $Transport -or $runningVersion -ne 3)) {
    Stop-Process -Id $existing.ProcessId
    $existing = $null
}
if (-not $existing) {
    $pythonPath = (Get-Command python -ErrorAction Stop).Source
    $pythonwPath = Join-Path ([IO.Path]::GetDirectoryName($pythonPath)) 'pythonw.exe'
    if (-not (Test-Path -LiteralPath $pythonwPath)) { $pythonwPath = $pythonPath }
    $arguments = @(('"' + $bridgePath + '"'), '--config', ('"' + $configPath + '"'))
    $process = Start-Process -FilePath $pythonwPath -ArgumentList $arguments -WorkingDirectory $PSScriptRoot -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $runtime 'bridge.log') -RedirectStandardError (Join-Path $runtime 'bridge-error.log')
    Write-Output "Codex pet bridge started over $Transport (PID $($process.Id))."
} else { Write-Output "Codex pet bridge is already running (PID $($existing.ProcessId))." }
$expectedProcessId = if ($existing) { $existing.ProcessId } else { $process.Id }
$connected = $false
for ($attempt = 0; $attempt -lt 60; $attempt++) {
    if (Test-Path -LiteralPath $connectionPath) {
        try {
            $connection = [IO.File]::ReadAllText($connectionPath) | ConvertFrom-Json
            if ($connection.pid -eq $expectedProcessId -and $connection.transport -eq $Transport -and $connection.connected -and
                ([DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() - $connection.sent_ms) -lt 12000) {
                $connected = $true
                break
            }
        } catch { }
    }
    Start-Sleep -Milliseconds 250
}
if (-not $connected) { throw 'The bridge has not confirmed a delivery. Check pet/bridge/runtime/bridge-error.log and bridge.log.' }
Write-Output "Live Codex state confirmed by the speaker over $Transport."
