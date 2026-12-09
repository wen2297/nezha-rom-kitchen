@echo off
setlocal
if not exist "%~dp0install_ksu_modules.ps1" (
    echo [ERROR] install_ksu_modules.ps1 not found next to install_ksu_modules.bat!
    pause
    exit /b 1
)
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0install_ksu_modules.ps1"
set "RC=%errorlevel%"
if not "%RC%"=="0" pause
exit /b %RC%
