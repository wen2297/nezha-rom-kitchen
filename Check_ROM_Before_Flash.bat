@echo off
setlocal
if not exist "%~dp0Check_ROM_Before_Flash.ps1" (
    echo [ERROR] Check_ROM_Before_Flash.ps1 not found next to Check_ROM_Before_Flash.bat!
    pause
    exit /b 1
)
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0Check_ROM_Before_Flash.ps1" "%~1"
set "RC=%errorlevel%"
if not "%RC%"=="0" pause
exit /b %RC%
