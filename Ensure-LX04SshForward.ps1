# 确保「音箱 SSH 隧道」存在：USB adb forward 127.0.0.1:2222 -> 设备 2222 (Dropbear)
# 用途：音乐副屏 / 天气 / 硬件监控等所有走 ssh 的桥接，全都依赖这条隧道。
# 统一使用 DroidDeck 自带的 adb（服务端口 15037），避免另起 adb server 抢 USB 设备。
param(
    [int]$Port = 2222,
    [switch]$Quiet
)

$ErrorActionPreference = 'Continue'

$adb = $null
$adbCands = @(
    (Join-Path $PSScriptRoot 'tools\adb.exe'),
    (Join-Path $PSScriptRoot 'tools\scrcpy\scrcpy-win64-v5.0.1\adb.exe'),
    (Join-Path $PSScriptRoot 'toolchain\android-sdk\platform-tools\adb.exe'),
    (Join-Path $PSScriptRoot '..\android-sdk\platform-tools\adb.exe'),
    'C:\Android\adb.exe',
    (Join-Path $env:USERPROFILE 'AppData\Local\Android\Sdk\platform-tools\adb.exe')
)
foreach ($c in $adbCands) {
    if (Test-Path -LiteralPath $c) { $adb = $c; break }
}
if (-not $adb) { $cmd = Get-Command adb.exe -ErrorAction SilentlyContinue; if ($cmd) { $adb = $cmd.Source } }

$serial = $env:LX04_SERIAL
if (-not $serial -and (Test-Path -LiteralPath (Join-Path $PSScriptRoot 'LX04.Local.ps1'))) {
    . (Join-Path $PSScriptRoot 'LX04.Local.ps1')
    $serial = $script:LX04Serial
}
$adbPort = 15037
$sshConfig = Join-Path $PSScriptRoot 'ssh\config'

function Say($msg) { if (-not $Quiet) { Write-Host $msg } }

if (-not $adb) { Say "✘ 找不到 adb，请安装 platform-tools 或放到 tools\adb.exe"; exit 2 }
if (-not $serial) { Say "✘ 未配置设备序列号：请创建 LX04.Local.ps1 或设置 LX04_SERIAL"; exit 2 }

$devices = & $adb -P $adbPort devices 2>&1
if ($LASTEXITCODE -ne 0) { Say "✘ adb(15037) 服务不可用，先启动 DroidDeck"; exit 3 }
$pattern = '^\s*' + [regex]::Escape($serial) + '\s+device\s*$'
if (-not ($devices -match $pattern)) { Say "✘ 设备不在线：$serial（检查 USB / 是否被别的 adb 抢走）"; exit 4 }

$fwd = & $adb -P $adbPort -s $serial forward --list 2>&1
$mapped = $fwd -match ('tcp:' + $Port + '\s+tcp:2222')

# 已有隧道但指向别的端口（例如误映射到 8022 的 vddropbear）时，先清掉重建
$wrong = $fwd -match ('tcp:' + $Port + '\s+tcp:(?!2222\b)\d+')
if ($wrong) { & $adb -P $adbPort -s $serial forward --remove ("tcp:" + $Port) | Out-Null; $mapped = $false }

if (-not $mapped) {
    & $adb -P $adbPort -s $serial forward ("tcp:" + $Port) 'tcp:2222' | Out-Null
    Start-Sleep -Milliseconds 500
    Say ("已补建 SSH 隧道 tcp:{0} -> 设备 2222" -f $Port)
} else {
    Say ("SSH 隧道已存在 tcp:{0} -> 设备 2222" -f $Port)
}

$probe = & ssh -F $sshConfig -o BatchMode=yes -o ConnectTimeout=8 lx04 'echo __SSH_OK__' 2>&1
if (($probe -join "`n") -match '__SSH_OK__') {
    Say '✔ SSH 登录验证通过'
    exit 0
}

Say '✘ 隧道在但 SSH 登录失败，常见原因：'
Say '   · 设备端 Dropbear 没跑：Start-LX04Ssh.ps1 重新拉起'
Say '   · 主机指纹变了：核对 ssh\known_hosts 与设备 /data/local/lx04-ssh/host_ed25519_key'
exit 5
