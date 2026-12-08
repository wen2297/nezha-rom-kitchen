@echo off
chcp 65001 >nul 2>&1
setlocal EnableDelayedExpansion
title 小米 17 Ultra (nezha) 方案 B 一鍵官改 ROM 工具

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

:: ----------------------------------------------------------------------------
:: 1. 偵測輸入的官方 ROM 檔案（拖曳參數優先，其次掃描 input\ 資料夾）
:: ----------------------------------------------------------------------------
set "ROM_WIN=%~1"

if "%ROM_WIN%"=="" (
    set "FOUND_COUNT=0"
    for %%F in ("%INPUT_DIR%\*.tgz" "%INPUT_DIR%\*.tar.gz" "%INPUT_DIR%\*.zip") do (
        if exist "%%~fF" (
            set /a FOUND_COUNT+=1
            set "CAND_!FOUND_COUNT!=%%~fF"
        )
    )
    if !FOUND_COUNT! EQU 1 (
        set "ROM_WIN=!CAND_1!"
        echo [偵測] 已於 input\ 自動找到官方底包：
        echo        !ROM_WIN!
        echo.
    ) else if !FOUND_COUNT! GTR 1 (
        echo [偵測] 在 input\ 找到多個檔案，請選擇要優化的官方底包：
        echo.
        for /L %%I in (1,1,!FOUND_COUNT!) do (
            echo   [%%I] !CAND_%%I!
        )
        echo.
        set /p "PICK=請輸入編號 (預設 1): "
        if "!PICK!"=="" set "PICK=1"
        set "ROM_WIN=!CAND_%PICK%!"
    ) else (
        echo [提示] 尚未偵測到 ROM 檔案！
        echo        請直接將官方 .tgz 或 .zip 檔案拖曳到此視窗中，再按 Enter：
        set /p "ROM_WIN=> "
    )
)

:: 去除引號
set "ROM_WIN=%ROM_WIN:"=%"

if "%ROM_WIN%"=="" (
    echo.
    echo [錯誤] 未指定任何官方 ROM 檔案！請放入 input\ 資料夾或拖曳檔案後重試。
    pause
    exit /b 1
)

if not exist "%ROM_WIN%" (
    echo.
    echo [錯誤] 找不到檔案：%ROM_WIN%
    pause
    exit /b 1
)

echo [輸入底包] %ROM_WIN%
echo.

:: ----------------------------------------------------------------------------
:: 2. 檢查 WSL2 環境（EROFS 與 super.img 重打包需於 Linux 檔案系統執行）
:: ----------------------------------------------------------------------------
where wsl >nul 2>&1
if errorlevel 1 (
    echo [錯誤] 未偵測到 WSL（Windows Subsystem for Linux）！
    echo        EROFS 分區解包/重打包與 Android 權限保留需要 WSL Ubuntu 環境。
    echo.
    echo        請以「系統管理員身分」開啟終端機執行：
    echo          wsl --install -d Ubuntu
    echo        重開機並設定好 Ubuntu 帳號後，再重新執行本一鍵腳本即可。
    pause
    exit /b 1
)

wsl -e true >nul 2>&1
if errorlevel 1 (
    echo [提示] 偵測到 WSL 尚未安裝預設 Linux 發行版（Ubuntu）。
    set /p "DO_WSL=是否現在自動執行 wsl --install -d Ubuntu？[Y/n]: "
    if /I "!DO_WSL!"=="" set "DO_WSL=Y"
    if /I "!DO_WSL!"=="Y" (
        wsl --install -d Ubuntu
        echo.
        echo 安裝完成（若提示重開機請先重開機），初始化 Ubuntu 後再次雙擊本腳本即可！
    )
    pause
    exit /b 1
)

:: ----------------------------------------------------------------------------
:: 3. 快速選項（全部直接按 Enter 即套用方案 B 推薦設定）
:: ----------------------------------------------------------------------------
echo 請選擇精簡規則（直接按 Enter 自動偵測）：
echo   [1] 自動偵測陸版 / 國際版（預設）
echo   [2] 強制套用陸版精簡清單 (debloat_cn.list)
echo   [3] 強制套用國際版精簡清單 (debloat_global.list)
set /p "REG_CHOICE=請選擇 [1/2/3] (預設 1): "
set "REGION_ARG=auto"
if "%REG_CHOICE%"=="2" set "REGION_ARG=cn"
if "%REG_CHOICE%"=="3" set "REGION_ARG=global"

echo.
set /p "KSU_CHOICE=是否內建 KernelSU LKM (預設 Y，會自動保留原版 init_boot_stock.img)？[Y/n]: "
set "EXTRA_FLAGS="
if /I "%KSU_CHOICE%"=="N" set "EXTRA_FLAGS=--skip-ksu"

echo.
echo ========================================================================
echo   開始進入 WSL 執行全自動官改流程...
echo   - 精簡模式   : %REGION_ARG%
echo   - 核心與框架 : 無鎖 NezhaHooks + 清除舊版 oat/vdex 快取
echo   - 預置控制端 : 特權 NezhaControl.apk + privapp 權限白名單
echo   - 工作暫存區 : WSL 高速原生 ext4 (/tmp/nezha_work_*)
echo ========================================================================
echo.

:: 將 Windows 路徑轉換為 WSL 路徑（支援含空白與中文字元的路徑）
for /f "usebackq delims=" %%P in (`wsl wslpath -u "%REPO_WIN%"`) do set "REPO_WSL=%%P"
for /f "usebackq delims=" %%P in (`wsl wslpath -u "%ROM_WIN%"`) do set "ROM_WSL=%%P"

if "%REPO_WSL%"=="" (
    echo [錯誤] 無法轉換倉庫路徑至 WSL。
    pause
    exit /b 1
)
if "%ROM_WSL%"=="" (
    echo [錯誤] 無法轉換底包路徑至 WSL。
    pause
    exit /b 1
)

for /f "usebackq delims=" %%T in (`wsl date +%%Y%%m%%d_%%H%%M%%S`) do set "BUILD_TS=%%T"
set "OUT_WSL=%REPO_WSL%/out/nezha_%BUILD_TS%"
set "OUT_WIN=%REPO_WIN%\out\nezha_%BUILD_TS%"
set "WORK_WSL=/tmp/nezha_work_%BUILD_TS%"

:: 確保腳本為 LF 換行並具備執行權限，缺少工具時自動安裝（含 lpmake / lpunpack / extract.erofs）
wsl bash -lc "set -e; cd '%REPO_WSL%'; chmod +x build_rom.sh flash_rom.sh scripts/*.sh scripts/hooks/*.sh scripts/ksu_boot/*.sh app/build_apk.sh 2>/dev/null || true; if [ ! -s tools/baksmali.jar ] || [ ! -s tools/smali.jar ] || [ ! -x tools/ksud ] || [ ! -x tools/payload-dumper-go ] || [ ! -x tools/lpmake ] || [ ! -x tools/lpunpack ]; then echo '[WSL] 首次執行：自動下載 baksmali / smali / ksud / payload-dumper-go / extract.erofs / lpmake / lpunpack...'; AUTO_INSTALL=1 ./scripts/setup_tools.sh; fi; NEED_APT=0; for cmd in simg2img java python3 unzip zip; do command -v \$cmd >/dev/null 2>&1 || NEED_APT=1; done; if [ ! -x tools/mkfs.erofs ] && ! command -v mkfs.erofs >/dev/null 2>&1; then NEED_APT=1; fi; if [ \$NEED_APT -eq 1 ]; then echo '[WSL] 偵測到缺少系統封裝套件，將透過 sudo apt-get 安裝（可能需要輸入 Ubuntu 密碼）...'; ./scripts/setup_tools.sh --install-apt; fi; ./build_rom.sh --input '%ROM_WSL%' --region '%REGION_ARG%' --work-dir '%WORK_WSL%' --output '%OUT_WSL%' %EXTRA_FLAGS%"

if errorlevel 1 (
    echo.
    echo ========================================================================
    echo [失敗] 建置過程發生錯誤，請查看上方日誌訊息。
    echo        若是缺少 lpmake / lpunpack，請確認已放入 tools\ 目錄或 WSL PATH。
    echo ========================================================================
    pause
    exit /b 1
)

echo.
echo ========================================================================
echo [完成] 小米 17 Ultra (nezha) 方案 B 官改 ROM 已建置完成！
echo.
echo   輸出資料夾：%OUT_WIN%
echo   下一步：
echo     1. 手機進入 Fastboot 模式（關機後長按 音量下 + 電源鍵）
echo     2. 雙擊輸出資料夾內的 flash_rom.bat 開始安全線刷
echo     3. 開機後執行 install_ksu_modules.bat 安裝 Zygisk 與 Integrity-Box
echo ========================================================================
echo.

if exist "%OUT_WIN%" (
    start "" explorer.exe "%OUT_WIN%"
)
pause
exit /b 0
