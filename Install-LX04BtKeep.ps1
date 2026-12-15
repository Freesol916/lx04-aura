# 部署 / 管理 LX04 蓝牙常开 Magisk 模块（bt/lx04_bt_keep）
#   默认      推送模块文件并启动巡检
#   -Status   只看状态：巡检进程、最近状态、日志尾
#   -Stop     停巡检（建 /data/local/tmp/lx04_bt_keep.off）
#   -Remove   连模块和 BtKeeper.apk 一起清掉
param(
    [switch]$Status,
    [switch]$Stop,
    [switch]$Remove
)

. "$PSScriptRoot\LX04.Common.ps1"
$ErrorActionPreference = 'Continue'

$ModDir  = '/data/adb/modules/lx04_bt_keep'
$SrcDir  = Join-Path $PSScriptRoot 'bt\lx04_bt_keep'
$StatusF = '/data/local/tmp/lx04_bt_keep.status'
$LogF    = '/data/local/tmp/lx04_bt_keep.log'
$OffF    = '/data/local/tmp/lx04_bt_keep.off'
$PidF    = '/data/local/tmp/lx04_bt_keep.pid'
$Pkg     = 'com.doubao.btkeeper'

function Assert-Device {
    $devices = & $script:LX04Adb devices 2>&1
    if (-not ($devices -match 'device\s*$')) {
        throw "没找到在线设备。先用 USB 连上音箱并跑 .\Connect-LX04.ps1。当前输出：`n$devices"
    }
}

function Show-BtState {
    Write-Output '--- 蓝牙适配器 ---'
    Invoke-LX04Adb shell "dumpsys bluetooth_manager 2>/dev/null | head -4; settings get global bluetooth_on"
    Write-Output '--- 巡检进程 ---'
    $check = 'p=$(cat {0} 2>/dev/null); if [ -n "$p" ] && [ -d /proc/$p ]; then echo "running pid=$p"; else echo "not running"; fi' -f $PidF
    Invoke-LX04Adb shell $check
    Write-Output '--- 状态文件 ---'
    Invoke-LX04Adb shell "cat $StatusF 2>/dev/null || echo '(还没有状态文件)'"
    Write-Output '--- 日志尾 ---'
    Invoke-LX04Adb shell "tail -8 $LogF 2>/dev/null || echo '(还没有日志)'"
}

# 用设备端的 stop.sh 停巡检：pkill -f 会匹配到 adb shell 自己，直接 exit 137
function Stop-BtLoop {
    Invoke-LX04Adb shell "cp $ModDir/stop.sh /data/local/tmp/bt_keep_stop.sh 2>/dev/null || true" | Out-Null
    Invoke-LX04Adb shell "sh /data/local/tmp/bt_keep_stop.sh"
}

Assert-Device

if ($Status) {
    Show-BtState
    return
}

if ($Stop) {
    Invoke-LX04Adb shell "touch $OffF"
    Start-Sleep -Seconds 3
    Stop-BtLoop
    Invoke-LX04Adb shell "cat $StatusF 2>/dev/null"
    return
}

if ($Remove) {
    Invoke-LX04Adb shell "touch $OffF" | Out-Null
    Start-Sleep -Seconds 2
    Stop-BtLoop
    Invoke-LX04Adb shell "rm -rf $ModDir; rm -f $StatusF $LogF $OffF $PidF; pm uninstall $Pkg >/dev/null 2>&1; echo 已卸载"
    Write-Output '模块与 BtKeeper.apk 已清除（下次重启不再生效）。'
    return
}

if (-not (Test-Path -LiteralPath $SrcDir)) { throw "找不到模块源目录：$SrcDir" }

Write-Output '=== [1/4] 推送模块文件 ==='
Invoke-LX04Adb shell "mkdir -p $ModDir"
foreach ($f in @('module.prop', 'service.sh', 'notify.sh', 'stop.sh', 'BtKeeper.apk')) {
    $local = Join-Path $SrcDir $f
    if (-not (Test-Path -LiteralPath $local)) { throw "缺文件：$local" }
    & $script:LX04Adb @(if ($script:LX04Serial) { @('-s', $script:LX04Serial) } else { @() }) push $local "$ModDir/$f" | Out-Null
    Write-Output "  $f"
}
Invoke-LX04Adb shell "chmod 755 $ModDir/service.sh $ModDir/notify.sh $ModDir/stop.sh; cp $ModDir/stop.sh /data/local/tmp/bt_keep_stop.sh; ls -l $ModDir"

Write-Output '=== [2/4] 确保 BtKeeper.apk 已装且未被禁用 ==='
Invoke-LX04Adb shell "pm path $Pkg >/dev/null 2>&1 || pm install -r $ModDir/BtKeeper.apk; pm enable $Pkg >/dev/null 2>&1; cmd deviceidle whitelist +$Pkg >/dev/null 2>&1; pm path $Pkg"

Write-Output '=== [3/4] 重启巡检（单实例）==='
Stop-BtLoop
Invoke-LX04Adb shell "rm -f $OffF $PidF"
Invoke-LX04Adb shell "nohup sh $ModDir/service.sh >/dev/null 2>&1 </dev/null &"
Start-Sleep -Seconds 8

Write-Output '=== [4/4] 自检 ==='
Show-BtState