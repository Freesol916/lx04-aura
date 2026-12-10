@echo off
chcp 65001 >nul
echo ======================================================
echo   小爱音箱 LX04 全家桶 · 桌面端静默一键启动
echo ======================================================
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0Start-LX04All.ps1" -Restart -OpenHub
if errorlevel 1 (
    echo 启动遇到异常，请确认音箱在线并已开启无线调试或 SSH。
    pause
    exit /b 1
)
echo.
echo 全套桥接已切换至当前真实桌面隐身常驻运行（控台/监控/QQ音乐/日程/桌宠）。
pause
