@echo off
chcp 65001 >nul
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0Start-LX04Monitor.ps1"
if %errorlevel% neq 0 (
    echo.
    pause
)
