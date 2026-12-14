$ErrorActionPreference = 'Stop'
$script:LX04Root = $PSScriptRoot
$script:LX04Serial = if ($env:LX04_SERIAL) { $env:LX04_SERIAL } else { '' }
$script:LX04Mac = if ($env:LX04_MAC) { $env:LX04_MAC } else { '' }
$localConfig = Join-Path $PSScriptRoot 'LX04.Local.ps1'
if (Test-Path -LiteralPath $localConfig) { . $localConfig }
$script:LX04Scrcpy = Join-Path $PSScriptRoot 'tools\scrcpy\scrcpy-win64-v5.0.1\scrcpy.exe'
if (-not $script:LX04Adb) {
    $adbCands = @(
        (Join-Path $PSScriptRoot 'tools\scrcpy\scrcpy-win64-v5.0.1\adb.exe'),
        (Join-Path $PSScriptRoot 'tools\adb.exe'),
        (Join-Path $PSScriptRoot 'toolchain\android-sdk\platform-tools\adb.exe'),
        (Join-Path $PSScriptRoot '..\android-sdk\platform-tools\adb.exe'),
        'C:\Android\adb.exe'
    )
    $script:LX04Adb = $adbCands | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
    if (-not $script:LX04Adb) {
        $adbCmd = Get-Command adb.exe -ErrorAction SilentlyContinue
        if ($adbCmd) { $script:LX04Adb = $adbCmd.Source } else { throw '未找到 adb：请把 platform-tools 放进项目 toolchain，或设置 ANDROID_HOME / PATH。' }
    }
}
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
