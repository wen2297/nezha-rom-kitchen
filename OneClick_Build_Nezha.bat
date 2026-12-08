@echo off
setlocal
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\OneClick_Build_Nezha.ps1" "%~1"
exit /b %errorlevel%
