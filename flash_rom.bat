@echo off
setlocal
if not exist "%~dp0flash_rom.ps1" (
    echo [ERROR] flash_rom.ps1 not found next to flash_rom.bat!
    pause
    exit /b 1
)
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0flash_rom.ps1"
set "RC=%errorlevel%"
if not "%RC%"=="0" pause
exit /b %RC%
