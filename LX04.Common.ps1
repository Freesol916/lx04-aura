$ErrorActionPreference = 'Stop'
$script:LX04Root = $PSScriptRoot
$script:LX04Serial = if ($env:LX04_SERIAL) { $env:LX04_SERIAL } else { '' }
$script:LX04Mac = if ($env:LX04_MAC) { $env:LX04_MAC } else { '' }
$localConfig = Join-Path $PSScriptRoot 'LX04.Local.ps1'
if (Test-Path -LiteralPath $localConfig) { . $localConfig }
$script:LX04Adb = Join-Path $PSScriptRoot 'tools\scrcpy\scrcpy-win64-v5.0.1\adb.exe'
$script:LX04Scrcpy = Join-Path $PSScriptRoot 'tools\scrcpy\scrcpy-win64-v5.0.1\scrcpy.exe'
$script:LX04SshConfig = Join-Path $PSScriptRoot 'ssh\config'

function Invoke-LX04Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$AdbArguments)
    if ($script:LX04Serial) {
        & $script:LX04Adb -s $script:LX04Serial @AdbArguments
    } else {
        & $script:LX04Adb @AdbArguments
    }
    if ($LASTEXITCODE -ne 0) { throw "ADB failed with exit code $LASTEXITCODE." }
}
