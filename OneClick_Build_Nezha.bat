@echo off
setlocal
if not exist "%~dp0scripts\OneClick_Build_Nezha.ps1" (
    echo [ERROR] scripts\OneClick_Build_Nezha.ps1 not found!
    pause
    exit /b 1
)
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\OneClick_Build_Nezha.ps1" "%~1"
set "RC=%errorlevel%"
if not "%RC%"=="0" pause
exit /b %RC%
