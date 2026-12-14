@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"
echo.
echo   AURA  ·  LX04 桌面副屏中枢  ·  卸载
echo   ------------------------------------------------
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0deploy\Uninstall-AURA.ps1" %*
echo.
pause