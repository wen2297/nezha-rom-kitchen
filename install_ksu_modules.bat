@echo off
setlocal
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0install_ksu_modules.ps1"
exit /b %errorlevel%
