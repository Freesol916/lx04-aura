param([Parameter(Mandatory=$true)][string]$TargetPath)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$expected = [IO.Path]::GetFullPath($TargetPath)
$windows = @(Get-Process | Where-Object {
    try { $_.MainWindowHandle -ne 0 -and $_.Path -eq $expected } catch { $false }
})
if (-not $windows.Count) {
    @{ok=$false; reason='no_window'} | ConvertTo-Json -Compress
    exit 0
}
$requested = $false
foreach ($window in $windows) { if ($window.CloseMainWindow()) { $requested = $true } }
@{ok=$requested; reason='close_requested'} | ConvertTo-Json -Compress
