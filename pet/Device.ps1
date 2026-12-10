function Invoke-PetDeviceCommand {
    param(
        [ValidateSet('ssh', 'usb')][string]$Transport,
        [Parameter(Mandatory = $true)][string]$Command
    )
    if ($Transport -eq 'ssh') {
        & ssh -F $script:LX04SshConfig -T -o BatchMode=yes -o ConnectionAttempts=1 -o ConnectTimeout=5 lx04 $Command
        if ($LASTEXITCODE -ne 0) { throw 'Cannot reach LX04 over Wi-Fi SSH. Check its power, Wi-Fi and SSH service.' }
    } else {
        Invoke-LX04Adb shell $Command
    }
}
