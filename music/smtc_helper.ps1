param(
    [ValidateSet('status', 'toggle', 'next', 'prev', 'vol_down', 'vol_up')]
    [string]$Action = 'status',
    [switch]$IncludeCover,
    [switch]$Serve,
    [string]$PreferApp = 'qqmusic'
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)

Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;

public static class Lx04MediaKeys {
    [DllImport("user32.dll", SetLastError = true)]
    private static extern void keybd_event(byte bVk, byte bScan, uint dwFlags, UIntPtr dwExtraInfo);

    private const uint KEYEVENTF_KEYUP = 0x0002;
    public const byte VK_VOLUME_DOWN = 0xAE;
    public const byte VK_VOLUME_UP = 0xAF;
    public const byte VK_MEDIA_NEXT_TRACK = 0xB0;
    public const byte VK_MEDIA_PREV_TRACK = 0xB1;
    public const byte VK_MEDIA_PLAY_PAUSE = 0xB3;

    public static void Tap(byte vk, int repeat) {
        for (int i = 0; i < repeat; i++) {
            keybd_event(vk, 0, 0, UIntPtr.Zero);
            keybd_event(vk, 0, KEYEVENTF_KEYUP, UIntPtr.Zero);
        }
    }
}
"@ -ErrorAction SilentlyContinue

# ---------- WinRT 类型只解析一次（常驻模式下不再重复付启动成本） ----------
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$managerType = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType=WindowsRuntime]
$mediaPropsType = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties, Windows.Media.Control, ContentType=WindowsRuntime]
$streamType = [Windows.Storage.Streams.IRandomAccessStreamWithContentType, Windows.Storage.Streams, ContentType=WindowsRuntime]
$dataReaderType = [Windows.Storage.Streams.DataReader, Windows.Storage.Streams, ContentType=WindowsRuntime]

$asTaskOp = [System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.IsGenericMethod -and $_.GetParameters().Count -eq 1 -and
    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
} | Select-Object -First 1

function Await-WinRt($Operation, [Type]$ResultType) {
    $task = $asTaskOp.MakeGenericMethod($ResultType).Invoke($null, @($Operation))
    if (-not $task.Wait(4000)) { throw 'WinRT operation timed out.' }
    return $task.Result
}

$script:cachedManager = $null

function Get-Manager {
    if ($null -eq $script:cachedManager) {
        $script:cachedManager = Await-WinRt ($managerType::RequestAsync()) $managerType
    }
    return $script:cachedManager
}

function Empty-Snapshot([bool]$executed, [string]$reason) {
    return @{
        ok = $true
        action_executed = $executed
        action_reason = $reason
        status = 'Idle'
        title = ''
        artist = ''
        album = ''
        app_id = ''
        position_s = 0.0
        duration_s = 0.0
        cover_b64 = ''
    }
}

function Get-Snapshot([string]$act, [bool]$withCover, [string]$preferApp) {
    $actionExecuted = $false
    $actionReason = 'none'

    if ($act -eq 'vol_down') {
        [Lx04MediaKeys]::Tap([Lx04MediaKeys]::VK_VOLUME_DOWN, 2)
        $actionExecuted = $true
        $actionReason = 'keybd_vol_down'
    } elseif ($act -eq 'vol_up') {
        [Lx04MediaKeys]::Tap([Lx04MediaKeys]::VK_VOLUME_UP, 2)
        $actionExecuted = $true
        $actionReason = 'keybd_vol_up'
    }

    $manager = Get-Manager
    $sessions = $manager.GetSessions()
    $session = $null
    if ($preferApp -and $null -ne $sessions -and $sessions.Count -gt 0) {
        $needle = $preferApp.ToLowerInvariant()
        foreach ($cand in $sessions) {
            $aid = if ($cand.SourceAppUserModelId) { $cand.SourceAppUserModelId.ToLowerInvariant() } else { '' }
            if ($aid.Contains($needle)) {
                $session = $cand
                $pb = $cand.GetPlaybackInfo()
                if ($pb -and $pb.PlaybackStatus.ToString() -eq 'Playing') { break }
            }
        }
    }
    if ($null -eq $session) { $session = $manager.GetCurrentSession() }

    if ($act -in @('toggle', 'next', 'prev')) {
        if ($null -ne $session) {
            $op = switch ($act) {
                'toggle' { $session.TryTogglePlayPauseAsync() }
                'next' { $session.TrySkipNextAsync() }
                'prev' { $session.TrySkipPreviousAsync() }
            }
            $accepted = Await-WinRt $op ([bool])
            $actionExecuted = [bool]$accepted
            $actionReason = if ($accepted) { 'smtc_accepted' } else { 'smtc_rejected' }
        }
        if (-not $actionExecuted) {
            $vk = switch ($act) {
                'toggle' { [Lx04MediaKeys]::VK_MEDIA_PLAY_PAUSE }
                'next' { [Lx04MediaKeys]::VK_MEDIA_NEXT_TRACK }
                'prev' { [Lx04MediaKeys]::VK_MEDIA_PREV_TRACK }
            }
            [Lx04MediaKeys]::Tap($vk, 1)
            $actionExecuted = $true
            $actionReason = 'keybd_fallback'
        }
        Start-Sleep -Milliseconds 180
        $session = $manager.GetCurrentSession()
    }

    if ($null -eq $session) { return Empty-Snapshot $actionExecuted $actionReason }

    $pbInfo = $session.GetPlaybackInfo()
    $rawStatus = if ($pbInfo) { $pbInfo.PlaybackStatus.ToString() } else { 'Stopped' }
    $normStatus = switch ($rawStatus) {
        'Playing' { 'Playing' }
        'Paused' { 'Paused' }
        default { 'Idle' }
    }

    $props = Await-WinRt ($session.TryGetMediaPropertiesAsync()) $mediaPropsType
    $title = if ($props -and $props.Title) { [string]$props.Title } else { '' }
    $artist = if ($props -and $props.Artist) { [string]$props.Artist } else { '' }
    $album = if ($props -and $props.AlbumTitle) { [string]$props.AlbumTitle } else { '' }
    $appId = if ($session.SourceAppUserModelId) { [string]$session.SourceAppUserModelId } else { '' }

    $posSec = 0.0
    $durSec = 0.0
    $tl = $session.GetTimelineProperties()
    if ($null -ne $tl) {
        $startSec = $tl.StartTime.TotalSeconds
        $endSec = $tl.EndTime.TotalSeconds
        $durSec = [Math]::Max(0.0, $endSec - $startSec)
        $posSec = [Math]::Max(0.0, $tl.Position.TotalSeconds - $startSec)
        if ($normStatus -eq 'Playing' -and $tl.LastUpdatedTime.Year -gt 2000) {
            $drift = ([DateTimeOffset]::UtcNow - $tl.LastUpdatedTime).TotalSeconds
            if ($drift -gt 0 -and $drift -lt 7200) { $posSec += $drift }
        }
        if ($durSec -gt 0 -and $posSec -gt $durSec) { $posSec = $durSec }
    }

    $coverB64 = ''
    if ($withCover -and $props -and $null -ne $props.Thumbnail) {
        try {
            $stream = Await-WinRt ($props.Thumbnail.OpenReadAsync()) $streamType
            if ($null -ne $stream -and $stream.Size -gt 0 -and $stream.Size -lt 8388608) {
                $len = [uint32]$stream.Size
                $inputStream = $stream.GetInputStreamAt(0)
                $reader = $dataReaderType::new($inputStream)
                $loaded = Await-WinRt ($reader.LoadAsync($len)) ([uint32])
                if ($loaded -gt 0) {
                    $bytes = New-Object byte[] $loaded
                    $reader.ReadBytes($bytes)
                    $coverB64 = [Convert]::ToBase64String($bytes)
                }
                $reader.Dispose()
                $inputStream.Dispose()
            }
            if ($stream) { $stream.Dispose() }
        } catch {
            $coverB64 = ''
        }
    }

    return @{
        ok = $true
        action_executed = $actionExecuted
        action_reason = $actionReason
        status = $normStatus
        title = $title
        artist = $artist
        album = $album
        app_id = $appId
        position_s = [Math]::Round($posSec, 1)
        duration_s = [Math]::Round($durSec, 1)
        cover_b64 = $coverB64
    }
}

function Write-Snapshot($snap) {
    [Console]::Out.WriteLine('LX04-JSON ' + ($snap | ConvertTo-Json -Compress))
    [Console]::Out.Flush()
}

function Write-ErrorSnapshot([string]$reason) {
    $snap = Empty-Snapshot $false $reason
    $snap.ok = $false
    Write-Snapshot $snap
}

# ---------- 常驻服务模式：一行一条命令，一行一条 JSON，供 bridge.py 长连接复用 ----------
if ($Serve) {
    [Console]::Out.WriteLine('LX04-READY')
    [Console]::Out.Flush()
    while ($true) {
        $line = $null
        try { $line = [Console]::In.ReadLine() } catch { break }
        if ($null -eq $line) { break }
        $line = $line.Trim()
        if ($line -eq '') { continue }
        if ($line -eq 'exit') { break }
        $parts = $line.Split(' ')
        $act = $parts[0]
        if ($act -notin @('status', 'toggle', 'next', 'prev', 'vol_down', 'vol_up')) {
            Write-ErrorSnapshot "unsupported_action:$act"
            continue
        }
        $withCover = $parts -contains 'cover'
        try {
            if ($act -eq 'status' -and $withCover) {
                Write-Snapshot (Get-Snapshot $act $true $PreferApp)
            } else {
                Write-Snapshot (Get-Snapshot $act $withCover $PreferApp)
            }
        } catch {
            # 会话丢了就重建 manager 再试一次，再失败才报错，常驻进程不退出
            $script:cachedManager = $null
            try {
                Write-Snapshot (Get-Snapshot $act $withCover $PreferApp)
            } catch {
                Write-ErrorSnapshot $_.Exception.Message
            }
        }
    }
    exit 0
}

# ---------- 单次模式（兼容旧调用） ----------
try {
    Write-Snapshot (Get-Snapshot $Action ([bool]$IncludeCover) $PreferApp)
} catch {
    Write-ErrorSnapshot $_.Exception.Message
    exit 1
}
