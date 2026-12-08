@echo off
setlocal
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0flash_rom.ps1"
exit /b %errorlevel%
