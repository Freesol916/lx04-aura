param(
    [ValidateSet('clock', 'pomodoro')]
    [string]$Mode = 'clock'
)

$ErrorActionPreference = 'Continue'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$sshConfig = Join-Path $root 'ssh\config'

Write-Host ("正在音箱打开纯离线专注屏 (mode={0})..." -f $Mode)
& ssh -F $sshConfig lx04 ("am start -W -n io.lx04.focusclock/.MainActivity --es mode {0}" -f $Mode)
if ($LASTEXITCODE -ne 0) {
    Write-Warning '拉起失败，请确认音箱 SSH 服务已开启 (Start-LX04Ssh.ps1)'
}
