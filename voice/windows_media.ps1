param([ValidateSet('status', 'pause', 'play', 'next', 'previous')][string]$Action = 'status')
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
try {
    Add-Type -AssemblyName System.Runtime.WindowsRuntime
    $managerType = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType=WindowsRuntime]
    $asTask = [System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
        $_.Name -eq 'AsTask' -and $_.IsGenericMethod -and $_.GetParameters().Count -eq 1 -and
        $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
    } | Select-Object -First 1
    function Await-WinRt($Operation, [Type]$ResultType) {
        $task = $asTask.MakeGenericMethod($ResultType).Invoke($null, @($Operation))
        if (-not $task.Wait(5000)) { throw 'Media operation timed out.' }
        return $task.Result
    }
    $manager = Await-WinRt ($managerType::RequestAsync()) $managerType
    $session = $manager.GetCurrentSession()
    if ($null -eq $session) {
        @{ok=$false; reason='no_media_session'} | ConvertTo-Json -Compress
        exit 0
    }
    if ($Action -eq 'status') {
        @{ok=$true; playback=$session.GetPlaybackInfo().PlaybackStatus.ToString()} | ConvertTo-Json -Compress
        exit 0
    }
    $operation = switch ($Action) {
        'pause' { $session.TryPauseAsync() }
        'play' { $session.TryPlayAsync() }
        'next' { $session.TrySkipNextAsync() }
        'previous' { $session.TrySkipPreviousAsync() }
    }
    $accepted = Await-WinRt $operation ([bool])
    @{ok=[bool]$accepted; reason=$(if ($accepted) {'accepted'} else {'unsupported'})} | ConvertTo-Json -Compress
} catch {
    @{ok=$false; reason='media_api_error'} | ConvertTo-Json -Compress
    exit 1
}
