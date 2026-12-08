@echo off
chcp 65001 >nul
setlocal
title Nezha ROM Kitchen - KernelSU Modules Installer

set "BASE_DIR=%~dp0"
if "%BASE_DIR:~-1%"=="\" set "BASE_DIR=%BASE_DIR:~0,-1%"
set "MOD_DIR=%BASE_DIR%\modules"
if not exist "%MOD_DIR%" set "MOD_DIR=%BASE_DIR%\..\modules"

echo ========================================================================
echo   小米 17 Ultra (nezha) 開機後 KernelSU 模組依序安裝工具
echo   順序：1. ZygiskNext / ReZygisk  -^>  2. Integrity-Box  -^>  3. 升級清快取守護
echo ========================================================================
echo.

where adb >nul 2>&1
if errorlevel 1 goto :no_adb

set "ZYGISK_ZIP="
set "INTEGRITY_ZIP="

for %%F in ("%MOD_DIR%\*ZygiskNext*.zip" "%MOD_DIR%\*ReZygisk*.zip" "%MOD_DIR%\*zygisk*.zip") do if exist "%%~fF" set "ZYGISK_ZIP=%%~fF"
for %%F in ("%MOD_DIR%\*Integrity-Box*.zip" "%MOD_DIR%\*IntegrityBox*.zip" "%MOD_DIR%\*TrickyStore*.zip") do if exist "%%~fF" set "INTEGRITY_ZIP=%%~fF"

if "%ZYGISK_ZIP%"=="" goto :no_zygisk
if "%INTEGRITY_ZIP%"=="" goto :no_integrity

echo [模組 1] %ZYGISK_ZIP%
echo [模組 2] %INTEGRITY_ZIP%
echo.
echo [檢查] 等待手機 USB 偵錯連線...
adb wait-for-device

set "DEV="
for /f "usebackq delims=" %%D in (`adb shell getprop ro.product.device`) do set "DEV=%%D"
set "DEV=%DEV: =%"
if /I not "%DEV%"=="nezha" goto :bad_dev

adb shell "su -c '/data/adb/ksud -V'" >nul 2>&1
if errorlevel 1 goto :no_root

echo.
echo [步驟 1/3] 安裝 Zygisk 模組...
adb push "%ZYGISK_ZIP%" /data/local/tmp/nezha_zygisk.zip
if errorlevel 1 goto :fail
adb shell "su -c '/data/adb/ksud module install /data/local/tmp/nezha_zygisk.zip'"
if errorlevel 1 goto :fail
adb shell "rm -f /data/local/tmp/nezha_zygisk.zip"

echo.
echo [步驟 2/3] 安裝 Integrity-Box 模組...
adb push "%INTEGRITY_ZIP%" /data/local/tmp/nezha_integrity.zip
if errorlevel 1 goto :fail
adb shell "su -c '/data/adb/ksud module install /data/local/tmp/nezha_integrity.zip'"
if errorlevel 1 goto :fail
adb shell "rm -f /data/local/tmp/nezha_integrity.zip"

set "CLEANER_SH="
if exist "%BASE_DIR%\ksu_boot\nezha_upgrade_cleaner.sh" set "CLEANER_SH=%BASE_DIR%\ksu_boot\nezha_upgrade_cleaner.sh"
if "%CLEANER_SH%"=="" if exist "%BASE_DIR%\scripts\ksu_boot\nezha_upgrade_cleaner.sh" set "CLEANER_SH=%BASE_DIR%\scripts\ksu_boot\nezha_upgrade_cleaner.sh"
if "%CLEANER_SH%"=="" goto :show_list

echo.
echo [步驟 3/3] 安裝無痛升級自動清快取腳本 (post-fs-data.d)...
adb push "%CLEANER_SH%" /data/local/tmp/nezha_upgrade_cleaner.sh >nul
adb shell "su -c 'mkdir -p /data/adb/post-fs-data.d && cp -f /data/local/tmp/nezha_upgrade_cleaner.sh /data/adb/post-fs-data.d/nezha_upgrade_cleaner.sh && chmod 0755 /data/adb/post-fs-data.d/nezha_upgrade_cleaner.sh && getprop ro.build.version.incremental > /data/adb/nezha_last_build.ver && rm -f /data/local/tmp/nezha_upgrade_cleaner.sh'"
echo [完成] 未來免三清升級新版本時將自動清除舊版系統快取！

:show_list
echo.
echo [清單] 目前已安裝的 KernelSU 模組：
adb shell "su -c '/data/adb/ksud module list'"
echo.

set "DO_REB=Y"
set /p "DO_REB=所有模組安裝完成，是否立即重啟手機以生效？[Y/n]: "
if /I "%DO_REB%"=="Y" adb reboot
pause
exit /b 0

:no_adb
echo [錯誤] 找不到 adb.exe，請先安裝 Android Platform Tools 並加入 PATH。
pause
exit /b 1

:no_zygisk
echo [錯誤] 在 %MOD_DIR% 找不到 ZygiskNext-*.zip 或 ReZygisk-*.zip！
echo        請先自行下載並放入 modules\ 資料夾後重試。
pause
exit /b 1

:no_integrity
echo [錯誤] 在 %MOD_DIR% 找不到 Integrity-Box-*.zip！
echo        請先自行下載並放入 modules\ 資料夾後重試。
pause
exit /b 1

:bad_dev
echo [錯誤] 裝置代號不符：預期 nezha，實際為 %DEV%。
pause
exit /b 1

:no_root
echo [錯誤] 無法透過 KernelSU 取得 Root 權限！
echo        請先在手機端開啟 KernelSU 管理器，授權 Shell (com.android.shell) Root 後重試。
pause
exit /b 1

:fail
adb shell "rm -f /data/local/tmp/nezha_zygisk.zip /data/local/tmp/nezha_integrity.zip" >nul 2>&1
echo [錯誤] 模組安裝失敗，請確認上方錯誤訊息。
pause
exit /b 1
