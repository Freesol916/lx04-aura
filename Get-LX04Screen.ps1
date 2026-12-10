param(
    [string]$OutputPath = (Join-Path $PSScriptRoot 'artifacts\lx04-screen.png'),
    [ValidateSet('usb', 'ssh')][string]$Transport = 'usb'
)
. "$PSScriptRoot\LX04.Common.ps1"
# Use a binary stream: Windows PowerShell's text redirection corrupts PNG data.
$resolvedOutput = [IO.Path]::GetFullPath($OutputPath)
[IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($resolvedOutput)) | Out-Null
$startInfo = [Diagnostics.ProcessStartInfo]::new()
if ($Transport -eq 'ssh') {
    $startInfo.FileName = (Get-Command ssh -ErrorAction Stop).Source
    $startInfo.Arguments = '-F "' + $script:LX04SshConfig + '" -T -o BatchMode=yes -o ConnectTimeout=5 lx04 "screencap -p"'
} else {
    $startInfo.FileName = $script:LX04Adb
    $startInfo.Arguments = '-s ' + $script:LX04Serial + ' exec-out screencap -p'
}
$startInfo.UseShellExecute = $false
$startInfo.CreateNoWindow = $true
$startInfo.RedirectStandardOutput = $true
$startInfo.RedirectStandardError = $true
$process = [Diagnostics.Process]::Start($startInfo)
$errorTask = $process.StandardError.ReadToEndAsync()
$outputStream = [IO.File]::Create($resolvedOutput)
try {
    $process.StandardOutput.BaseStream.CopyTo($outputStream)
} finally {
    $outputStream.Dispose()
}
$process.WaitForExit()
if ($process.ExitCode -ne 0) { throw $errorTask.GetAwaiter().GetResult() }
$process.Dispose()
$bytes = [IO.File]::ReadAllBytes($resolvedOutput)
if ($bytes.Length -lt 8 -or $bytes[0] -ne 137 -or $bytes[1] -ne 80 -or $bytes[2] -ne 78 -or $bytes[3] -ne 71) {
    throw 'The device did not return a PNG screenshot.'
}
Write-Output $resolvedOutput
