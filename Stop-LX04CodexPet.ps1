param([switch]$ReturnToXiaoai)
. "$PSScriptRoot\LX04.Common.ps1"
. "$PSScriptRoot\pet\Device.ps1"
$bridgePath = Join-Path $PSScriptRoot 'pet\bridge\bridge.py'
$pidPath = Join-Path $PSScriptRoot 'pet\bridge\runtime\bridge.pid'
if (Test-Path -LiteralPath $pidPath) {
    $bridgeProcessId = [int]([IO.File]::ReadAllText($pidPath).Trim())
    $candidate = Get-CimInstance Win32_Process -Filter "ProcessId=$bridgeProcessId" -ErrorAction SilentlyContinue
    if ($candidate -and $candidate.CommandLine -and $candidate.CommandLine.Contains($bridgePath)) {
        Stop-Process -Id $bridgeProcessId
        Write-Output 'Codex pet bridge stopped.'
    }
}
if ($ReturnToXiaoai) {
    $config = [IO.File]::ReadAllText((Join-Path $PSScriptRoot 'pet\bridge\config.json')) | ConvertFrom-Json
    $transport = if ($config.PSObject.Properties['transport']) { $config.transport } else { 'usb' }
    Invoke-PetDeviceCommand -Transport $transport -Command 'am force-stop io.lx04.codexpet; input keyevent KEYCODE_HOME'
}
