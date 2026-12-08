@echo off
chcp 65001 >nul
setlocal
title Nezha ROM Kitchen - OneClick Build

set "REPO_WIN=%~dp0"
if "%REPO_WIN:~-1%"=="\" set "REPO_WIN=%REPO_WIN:~0,-1%"
set "INPUT_DIR=%REPO_WIN%\input"
if not exist "%INPUT_DIR%" mkdir "%INPUT_DIR%"

echo ========================================================================
echo   小米 17 Ultra (nezha / SM8850) 方案 B 官改 ROM 一鍵自動優化工具
echo ========================================================================
echo.
echo   使用方式：
echo     方式 A：直接將官方 .tgz 線刷包或 .zip 卡刷包拖曳到本 .BAT 圖示上
echo     方式 B：將官方 ROM 放入 input\ 資料夾後，雙擊本 .BAT 即可自動偵測
echo.

set "ROM_WIN=%~1"
if not "%ROM_WIN%"=="" goto :got_rom

:: 掃描 input\ 資料夾內的 .tgz / .tar.gz / .zip（不使用長括號區塊避免 cmd UTF-8 偏移錯誤）
set "FOUND_COUNT=0"
for %%F in ("%INPUT_DIR%\*.tgz" "%INPUT_DIR%\*.tar.gz" "%INPUT_DIR%\*.zip") do call :add_cand "%%~fF"

if "%FOUND_COUNT%"=="1" goto :pick_single
if not "%FOUND_COUNT%"=="0" goto :pick_multi

echo [提示] 尚未在 input\ 偵測到官方 ROM 檔案！
echo        請直接把官方 .tgz 或 .zip 檔案拖曳到此視窗中，再按 Enter：
set /p "ROM_WIN=> "
goto :got_rom

:add_cand
if not exist "%~1" goto :eof
set /a FOUND_COUNT+=1
set "CAND_%FOUND_COUNT%=%~1"
goto :eof

:pick_single
set "ROM_WIN=%CAND_1%"
echo [偵測] 已於 input\ 自動找到官方底包：
echo        %ROM_WIN%
echo.
goto :got_rom

:pick_multi
echo [偵測] 在 input\ 找到多個檔案，請輸入編號選擇要優化的底包：
echo.
set "IDX=1"
:list_loop
call set "CUR_ITEM=%%CAND_%IDX%%%"
if "%CUR_ITEM%"=="" goto :list_done
echo   [%IDX%] %CUR_ITEM%
set /a IDX+=1
goto :list_loop
:list_done
echo.
set "PICK=1"
set /p "PICK=請輸入編號 (預設 1): "
call set "ROM_WIN=%%CAND_%PICK%%%"
goto :got_rom

:got_rom
:: 去除拖曳時可能附帶的雙引號
set "ROM_WIN=%ROM_WIN:"=%"

if "%ROM_WIN%"=="" goto :no_rom
if not exist "%ROM_WIN%" goto :missing_rom

echo [輸入底包] %ROM_WIN%
echo.

:: 檢查 WSL2 環境
where wsl >nul 2>&1
if errorlevel 1 goto :no_wsl

wsl -e true >nul 2>&1
if errorlevel 1 goto :no_distro

:: 互動選項（直接按 Enter 套用推薦預設）
echo 請選擇精簡規則（直接按 Enter 自動偵測）：
echo   [1] 自動偵測陸版 / 國際版（預設）
echo   [2] 強制套用陸版精簡清單 (debloat_cn.list)
echo   [3] 強制套用國際版精簡清單 (debloat_global.list)
set "REG_CHOICE=1"
set /p "REG_CHOICE=請選擇 [1/2/3] (預設 1): "
set "REGION_ARG=auto"
if "%REG_CHOICE%"=="2" set "REGION_ARG=cn"
if "%REG_CHOICE%"=="3" set "REGION_ARG=global"

echo.
set "KSU_CHOICE=Y"
set /p "KSU_CHOICE=是否內建 KernelSU LKM (預設 Y，保留原版 init_boot_stock.img)？[Y/n]: "
set "KSU_MODE=yes"
if /I "%KSU_CHOICE%"=="N" set "KSU_MODE=no"

echo.
echo ========================================================================
echo   開始進入 WSL2 執行全自動官改流程...
echo   - 精簡模式   : %REGION_ARG%
echo   - KernelSU   : %KSU_MODE%
echo   - 工作暫存區 : WSL 高速原生 ext4 (/tmp/nezha_work_*)
echo ========================================================================
echo.

:: 切換到倉庫目錄，WSL 會自動繼承目前工作目錄，完全避開 cmd 跳脫與中文路徑問題
cd /d "%REPO_WIN%"
wsl -- bash ./scripts/wsl_oneclick.sh "%ROM_WIN%" "%REGION_ARG%" "%KSU_MODE%"
if errorlevel 1 goto :build_failed

set "OUT_WIN="
if exist "%REPO_WIN%\out\.last_output_win.txt" set /p OUT_WIN=<"%REPO_WIN%\out\.last_output_win.txt"

echo.
echo ========================================================================
echo [完成] 小米 17 Ultra (nezha) 方案 B 官改 ROM 已建置完成！
if not "%OUT_WIN%"=="" echo   輸出資料夾：%OUT_WIN%
echo.
echo   下一步：
echo     1. 手機進入 Fastboot 模式（關機後長按 音量下 + 電源鍵）
echo     2. 雙擊輸出資料夾內的 flash_rom.bat（可自由選擇保留資料或三清，絕不鎖 BL）
echo     3. 首次開機後雙擊 install_ksu_modules.bat 安裝 Zygisk 與 Integrity-Box
echo ========================================================================
echo.

if not "%OUT_WIN%"=="" if exist "%OUT_WIN%" start "" explorer.exe "%OUT_WIN%"
pause
exit /b 0

:no_rom
echo.
echo [錯誤] 未指定任何官方 ROM 檔案！請放入 input\ 資料夾或拖曳檔案後重試。
pause
exit /b 1

:missing_rom
echo.
echo [錯誤] 找不到檔案：%ROM_WIN%
pause
exit /b 1

:no_wsl
echo.
echo [錯誤] 未偵測到 WSL（Windows Subsystem for Linux）！
echo        請以「系統管理員身分」開啟終端機執行：
echo          wsl --install -d Ubuntu
echo        重開機並設定好 Ubuntu 帳號後，再重新執行本腳本。
pause
exit /b 1

:no_distro
echo.
echo [提示] 偵測到 WSL 尚未安裝 Ubuntu。
set "DO_WSL=Y"
set /p "DO_WSL=是否現在自動執行 wsl --install -d Ubuntu？[Y/n]: "
if /I not "%DO_WSL%"=="Y" goto :cancel_wsl
wsl --install -d Ubuntu
echo.
echo 安裝完成（若提示重開機請先重開機），初始化 Ubuntu 後再次雙擊本腳本即可！
:cancel_wsl
pause
exit /b 1

:build_failed
echo.
echo ========================================================================
echo [失敗] 建置過程發生錯誤，請查看上方 [WSL] / [ERROR] 日誌訊息。
echo ========================================================================
pause
exit /b 1
