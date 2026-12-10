@echo off
chcp 65001 >nul
echo 正在用户真实桌面静默重启 LX04 快捷控台桥接...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0Start-LX04Deck.ps1" -Restart -Page macros
if errorlevel 1 (
    echo 启动失败，请检查音箱网络与 SSH 服务。
    pause
    exit /b 1
)
echo 控台桥接已就绪（常驻后台运行，支持音量、媒体、截屏、桌面、终端与锁屏）。
timeout /t 2 >nul
