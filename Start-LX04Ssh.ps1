param(
    [ValidateSet('auto', 'usb', 'wifi')][string]$Transport = 'auto',
    [string]$Address
)
. "$PSScriptRoot\LX04.Common.ps1"
$setupSerial = $script:LX04Serial
if ($Transport -eq 'auto') {
    $devices = & $script:LX04Adb devices
    if ($LASTEXITCODE -ne 0) { throw 'Could not list debugging connections.' }
    $usbPattern = '^' + [regex]::Escape($script:LX04Serial) + '\s+device(?:\s|$)'
    $Transport = if ($devices -match $usbPattern) { 'usb' } else { 'wifi' }
}
if ($Transport -eq 'wifi') {
    $explicitAddress = [bool]$Address
    if (-not $Address) {
        $hostMatch = [regex]::Match([IO.File]::ReadAllText($script:LX04SshConfig), '(?m)^\s*HostName\s+(\S+)')
        if ($hostMatch.Success) { $Address = $hostMatch.Groups[1].Value }
    }
    $parsedAddress = $null
    if (-not [Net.IPAddress]::TryParse($Address, [ref]$parsedAddress) -or
        $parsedAddress.AddressFamily -ne [Net.Sockets.AddressFamily]::InterNetwork) {
        throw 'Supply the speaker Wi-Fi IPv4 address with -Address.'
    }
    $setupSerial = $Address + ':5555'
    & $script:LX04Adb connect $setupSerial
    if ($LASTEXITCODE -ne 0 -and -not $explicitAddress) {
        Write-Output 'Trying LAN recovery for paired LX04...'
        & python (Join-Path $PSScriptRoot 'pet\bridge\bridge.py') --config (Join-Path $PSScriptRoot 'pet\bridge\config.json') --recover
        if ($LASTEXITCODE -eq 0) {
            $hostMatch = [regex]::Match([IO.File]::ReadAllText($script:LX04SshConfig), '(?m)^\s*HostName\s+(\S+)')
            if ($hostMatch.Success) {
                $Address = $hostMatch.Groups[1].Value
                $setupSerial = $Address + ':5555'
                & $script:LX04Adb connect $setupSerial
            }
        }
    }
    if ($LASTEXITCODE -ne 0) { throw 'Could not connect to the speaker network debugging port.' }
}
function Invoke-LX04SetupAdb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$SetupArguments)
    & $script:LX04Adb -s $setupSerial @SetupArguments
    if ($LASTEXITCODE -ne 0) { throw "SSH setup ADB failed with exit code $LASTEXITCODE." }
}
$model = (Invoke-LX04SetupAdb shell 'getprop ro.product.model' | Out-String).Trim()
$deviceSerial = (Invoke-LX04SetupAdb shell 'getprop ro.serialno' | Out-String).Trim()
if ($model -ne 'LX04' -or $deviceSerial -ne $script:LX04Serial) {
    throw 'The debugging endpoint is not the paired LX04. No device files were changed.'
}
if ($Transport -eq 'wifi') {
    $publicKey = Invoke-LX04SetupAdb shell '/data/local/lx04-ssh/dropbearkey -y -f /data/local/lx04-ssh/host_ed25519_key'
    $remoteKey = [regex]::Match(($publicKey -join "`n"), '(?m)^ssh-ed25519\s+(\S+)')
    $pinnedKey = [regex]::Match([IO.File]::ReadAllText((Join-Path $PSScriptRoot 'ssh\known_hosts')), '(?m)^lx04-speaker\s+ssh-ed25519\s+(\S+)')
    if (-not $remoteKey.Success -or -not $pinnedKey.Success -or $remoteKey.Groups[1].Value -ne $pinnedKey.Groups[1].Value) {
        throw 'The speaker host public key does not match the USB-pinned key. No device files were changed.'
    }
}
foreach ($name in @('session.sh', 'start.sh', 'stop.sh')) {
    Invoke-LX04SetupAdb push (Join-Path $PSScriptRoot "ssh\$name") "/data/local/lx04-ssh/$name"
}
Invoke-LX04SetupAdb shell 'chmod 700 /data/local/lx04-ssh/session.sh /data/local/lx04-ssh/start.sh /data/local/lx04-ssh/stop.sh; /system/bin/sh /data/local/lx04-ssh/stop.sh; sleep 1; /system/bin/sh /data/local/lx04-ssh/start.sh'
$ipText = & $script:LX04Adb -s $setupSerial shell 'ip -o -4 addr show wlan0'
if ($LASTEXITCODE -ne 0) { throw 'Could not read the speaker Wi-Fi address.' }
$match = [regex]::Match(($ipText -join "`n"), 'inet\s+(\d+\.\d+\.\d+\.\d+)/')
if (-not $match.Success) { throw 'The speaker does not have an IPv4 Wi-Fi address.' }
$configText = [IO.File]::ReadAllText($script:LX04SshConfig)
$wifiIp = $match.Groups[1].Value
# Over USB, prefer the adb-forward tunnel (127.0.0.1:2222): it works even when PC and speaker are on different subnets.
# Only fall back to writing the Wi-Fi IP into ssh\config when the tunnel cannot be verified.
$candidates = @($wifiIp)
if ($Transport -eq 'usb') {
    & (Join-Path $PSScriptRoot 'Ensure-LX04SshForward.ps1') -Quiet | Out-Null
    $candidates = @('127.0.0.1', $wifiIp)
}
$verified = $false
foreach ($hostAddr in $candidates) {
    $trial = [regex]::Replace($configText, '(?m)^\s*HostName\s+.*$', ('    HostName ' + $hostAddr))
    [IO.File]::WriteAllText($script:LX04SshConfig, $trial, [Text.UTF8Encoding]::new($false))
    & ssh -F $script:LX04SshConfig -T -o BatchMode=yes -o ConnectTimeout=5 lx04 'id; getprop ro.product.model'
    if ($LASTEXITCODE -eq 0) { $verified = $true; break }
}
if (-not $verified) { throw 'SSH login verification failed.' }
