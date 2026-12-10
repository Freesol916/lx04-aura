param([switch]$Quiet)
$ErrorActionPreference = 'Continue'
$root = $PSScriptRoot
$results = @()

function Run-Suite([string]$Name, [scriptblock]$Block) {
    Write-Output "=== [$Name] ==="
    & $Block
    $ok = ($LASTEXITCODE -eq 0)
    $script:results += [pscustomobject]@{ Suite = $Name; Passed = $ok }
    if (-not $ok) { Write-Output "FAILED: $Name (exit=$LASTEXITCODE)" }
}

Push-Location $root
try {
    Run-Suite 'pet/bridge Python tests' {
        & python -m unittest discover -s (Join-Path $root 'pet\bridge') -v
    }
    Run-Suite 'voice Python tests' {
        & python -m unittest discover -s (Join-Path $root 'voice') -v
    }
    Run-Suite 'wallpaper Python tests' {
        & python -m unittest discover -s (Join-Path $root 'wallpaper') -p test_wallpaper.py -v
    }
    Run-Suite 'pet Android Java tests' {
        $tmpDir = Join-Path $env:TEMP ('lx04-java-tests-' + $PID)
        if (Test-Path -LiteralPath $tmpDir) { Remove-Item -Recurse -Force $tmpDir }
        New-Item -ItemType Directory -Force -Path $tmpDir | Out-Null
        try {
            & javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -d $tmpDir `
                (Join-Path $root 'pet\android\src\io\lx04\codexpet\MotionController.java') `
                (Join-Path $root 'pet\android\src\io\lx04\codexpet\QuotaModel.java') `
                (Join-Path $root 'pet\android\src\io\lx04\codexpet\MuseMotion.java') `
                (Join-Path $root 'pet\tests\MotionControllerTest.java') `
                (Join-Path $root 'pet\tests\QuotaModelTest.java') `
                (Join-Path $root 'pet\tests\MuseMotionTest.java')
            if ($LASTEXITCODE -ne 0) { return }
            & java -cp $tmpDir io.lx04.codexpet.MotionControllerTest
            if ($LASTEXITCODE -ne 0) { return }
            & java -cp $tmpDir io.lx04.codexpet.QuotaModelTest
            if ($LASTEXITCODE -ne 0) { return }
            & java -cp $tmpDir io.lx04.codexpet.MuseMotionTest
        } finally {
            if (Test-Path -LiteralPath $tmpDir) { Remove-Item -Recurse -Force $tmpDir }
        }
    }
    Run-Suite 'monitor Python tests' {
        & python -m unittest discover -s (Join-Path $root 'monitor') -p test_monitor.py -v
    }
    Run-Suite 'music Python tests' {
        & python -m unittest discover -s (Join-Path $root 'music') -p test_music.py -v
    }
    Run-Suite 'monitor/music/focus Android Java tests' {
        $tmpDir2 = Join-Path $env:TEMP ('lx04-apps-java-tests-' + $PID)
        if (Test-Path $tmpDir2) { Remove-Item -Recurse -Force $tmpDir2 }
        New-Item -ItemType Directory -Force -Path $tmpDir2 | Out-Null
        try {
            & javac -encoding UTF-8 -source 8 -target 8 -d $tmpDir2 `
                (Join-Path $root 'monitor\android\src\io\lx04\pcmonitor\MonitorState.java') `
                (Join-Path $root 'monitor\tests\MonitorStateTest.java') `
                (Join-Path $root 'music\android\src\io\lx04\musicdeck\MusicState.java') `
                (Join-Path $root 'music\android\src\io\lx04\musicdeck\MusicModels.java') `
                (Join-Path $root 'music\android\src\io\lx04\musicdeck\RecordWallLayout.java') `
                (Join-Path $root 'music\tests\MusicStateTest.java') `
                (Join-Path $root 'music\tests\RecordWallAndQQTest.java') `
                (Join-Path $root 'focus\android\src\io\lx04\focusclock\FocusTimer.java') `
                (Join-Path $root 'focus\tests\FocusTimerTest.java')
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
            & java -cp $tmpDir2 MonitorStateTest
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
            & java -cp $tmpDir2 MusicStateTest
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
            & java -cp $tmpDir2 RecordWallAndQQTest
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
            & java -cp $tmpDir2 FocusTimerTest
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        } finally {
            Remove-Item -Recurse -Force $tmpDir2 -ErrorAction SilentlyContinue
        }
    }
    Run-Suite 'deck Python tests' {
        & python -m unittest discover -s (Join-Path $root 'deck') -p test_deck.py -v
    }
    Run-Suite 'board Python tests' {
        & python -m unittest discover -s (Join-Path $root 'board') -p test_board.py -v
    }
    Run-Suite 'deck/board Android Java tests' {
        $tmpDir3 = Join-Path $env:TEMP ('lx04-deckboard-java-tests-' + $PID)
        if (Test-Path $tmpDir3) { Remove-Item -Recurse -Force $tmpDir3 }
        New-Item -ItemType Directory -Force -Path $tmpDir3 | Out-Null
        try {
            & javac -encoding UTF-8 -source 8 -target 8 -d $tmpDir3 `
                (Join-Path $root 'deck\android\src\io\lx04\streamdeck\DeckState.java') `
                (Join-Path $root 'deck\tests\DeckStateTest.java') `
                (Join-Path $root 'board\android\src\io\lx04\deskboard\BoardState.java') `
                (Join-Path $root 'board\tests\BoardStateTest.java')
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
            & java -cp $tmpDir3 DeckStateTest
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
            & java -cp $tmpDir3 BoardStateTest
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        } finally {
            Remove-Item -Recurse -Force $tmpDir3 -ErrorAction SilentlyContinue
        }
    }
} finally {
    Pop-Location
}

Write-Output ''
Write-Output '=== Test Summary ==='
$results | Format-Table -AutoSize
$failed = @($results | Where-Object { -not $_.Passed })
if ($failed.Count -gt 0) {
    exit 1
}
Write-Output 'ALL SUITES PASSED.'
exit 0
