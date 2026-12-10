@echo off
chcp 65001 >nul
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0Start-LX04Deck.ps1" -Page dock
if %errorlevel% neq 0 (
    echo.
    pause
)
