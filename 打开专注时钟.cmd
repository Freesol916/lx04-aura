@echo off
chcp 65001 >nul
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0Start-LX04Focus.ps1" -Mode clock
if %errorlevel% neq 0 (
    echo.
    pause
)
