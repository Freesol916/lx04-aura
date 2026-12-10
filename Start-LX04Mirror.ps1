. "$PSScriptRoot\LX04.Common.ps1"
& $script:LX04Scrcpy --serial $script:LX04Serial --no-audio --max-fps=15 --video-bit-rate=1M --window-title='LX04 screen mirror'
exit $LASTEXITCODE
