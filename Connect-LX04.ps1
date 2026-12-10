param([string]$Command)
. "$PSScriptRoot\LX04.Common.ps1"
if ($Command) {
    & ssh -F $script:LX04SshConfig lx04 $Command
} else {
    & ssh -F $script:LX04SshConfig lx04
}
exit $LASTEXITCODE
