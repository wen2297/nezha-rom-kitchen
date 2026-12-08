@echo off
chcp 65001 >nul 2>&1
setlocal EnableDelayedExpansion
title 小米 17 Ultra (nezha) 方案 B 安全線刷與無痛升級工具

set "BASE_DIR=%~dp0"
if "%BASE_DIR:~-1%"=="\" set "BASE_DIR=%BASE_DIR:~0,-1%"
set "IMAGES_DIR=%BASE_DIR%\images"
set "EXPECTED_PRODUCT=nezha"

echo ========================================================================
echo   小米 17 Ultra (nezha / SM8850) 方案 B 官改 ROM 無痛升級 / 線刷工具
echo ========================================================================
echo.

if not exist "%IMAGES_DIR%\super.img" (
    echo [錯誤] 找不到 %IMAGES_DIR%\super.img ！
    echo        請於已建置完成的 out\nezha_xxx\ 資料夾內執行本腳本。
    pause
    exit /b 1
)

:: 尋找 fastboot.exe
set "FB=fastboot"
where fastboot >nul 2>&1
if errorlevel 1 (
    if exist "%BASE_DIR%\tools\platform-tools\fastboot.exe" (
        set "FB=%BASE_DIR%\tools\platform-tools\fastboot.exe"
    ) else (
        echo [錯誤] 找不到 fastboot.exe！
        echo        請安裝 Android Platform Tools 並加入 PATH，或將 fastboot.exe 放至本目錄。
        pause
        exit /b 1
    )
)

echo [檢查] 正在確認 Fastboot 裝置連線、機型代號、Bootloader 與防回滾狀態...
set "ACTUAL_PRODUCT="
for /f "tokens=2 delims=: " %%A in ('"%FB%" getvar product 2^>^&1 ^| findstr /I "product:"') do set "ACTUAL_PRODUCT=%%A"
set "ACTUAL_PRODUCT=%ACTUAL_PRODUCT: =%"

if /I not "%ACTUAL_PRODUCT%"=="%EXPECTED_PRODUCT%" (
    echo.
    echo [安全中止] 裝置代號不符！
    echo            預期機型：%EXPECTED_PRODUCT%（小米 17 Ultra）
    echo            實際偵測：%ACTUAL_PRODUCT%
    echo            請確認手機已進入 Fastboot 模式並正確連接 USB，拒絕跨機型刷入！
    pause
    exit /b 1
)
echo [通過] 機型驗證正確：%ACTUAL_PRODUCT%

set "UNLOCKED="
for /f "tokens=2 delims=: " %%A in ('"%FB%" getvar unlocked 2^>^&1 ^| findstr /I "unlocked:"') do set "UNLOCKED=%%A"
set "UNLOCKED=%UNLOCKED: =%"

if /I not "%UNLOCKED%"=="yes" (
    echo.
    echo [安全中止] Bootloader 尚未解鎖 (unlocked=%UNLOCKED%)，禁止刷入官改 ROM！
    pause
    exit /b 1
)
echo [通過] Bootloader 已解鎖。

:: 小米防回滾 (ARB) 安全檢查
if exist "%BASE_DIR%\anti_ver.txt" (
    set /p ROM_ANTI=<"%BASE_DIR%\anti_ver.txt"
    set "DEV_ANTI="
    for /f "tokens=2 delims=: " %%A in ('"%FB%" getvar anti 2^>^&1 ^| findstr /I "anti:"') do set "DEV_ANTI=%%A"
    set "DEV_ANTI=!DEV_ANTI: =!"
    if not "!ROM_ANTI!"=="" if not "!DEV_ANTI!"=="" (
        echo [檢查] 小米防回滾 ARB：裝置=!DEV_ANTI!，本刷機包=!ROM_ANTI!
        if !DEV_ANTI! GTR !ROM_ANTI! (
            echo.
            echo [安全中止] 目標刷機包版本過舊（裝置 ARB !DEV_ANTI! ^> 刷機包 !ROM_ANTI!）！
            echo            禁止降級以防觸發防回滾變磚或資料解密失敗。
            pause
            exit /b 1
        )
        echo [通過] ARB 防回滾檢查通過。
    )
)

:: 取消任何殘留的 Virtual A/B 官方 OTA 快照，避免無痛升級 super 失敗
set "SNAP_STATUS="
for /f "tokens=2 delims=: " %%A in ('"%FB%" getvar snapshot-update-status 2^>^&1 ^| findstr /I "snapshot-update-status:"') do set "SNAP_STATUS=%%A"
set "SNAP_STATUS=%SNAP_STATUS: =%"
if not "%SNAP_STATUS%"=="" if /I not "%SNAP_STATUS%"=="none" (
    echo [處理] 偵測到殘留 Virtual A/B 快照 (%SNAP_STATUS%)，正在取消以確保無痛升級...
    "%FB%" snapshot-update cancel
)

echo.
echo 請選擇刷機模式：
echo   [1] 無痛保留資料升級（預設：同步底層韌體 + KernelSU init_boot + super，絕不清資料）
echo   [2] 雙清全新刷機（清除全部手機資料，需輸入大寫 YES 確認）
echo   [3] 緊急救磚模式（刷回原版 init_boot_stock.img，不含 KernelSU）
echo.
set /p "MODE_SEL=請輸入選項 [1/2/3] (預設 1): "
if "%MODE_SEL%"=="" set "MODE_SEL=1"

set "INIT_IMG=%IMAGES_DIR%\init_boot.img"
set "DO_WIPE=0"

if "%MODE_SEL%"=="2" (
    echo.
    echo [警告] 雙清模式將永久清除所有照片、應用程式與內部儲存！
    set /p "CONFIRM_YES=請輸入大寫 YES 確認繼續，其他任意鍵取消: "
    if not "!CONFIRM_YES!"=="YES" (
        echo 已取消刷機。
        pause
        exit /b 0
    )
    set "DO_WIPE=1"
) else if "%MODE_SEL%"=="3" (
    set "INIT_IMG=%IMAGES_DIR%\init_boot_stock.img"
)

if not exist "%INIT_IMG%" (
    echo [錯誤] 找不到映像檔：%INIT_IMG%
    pause
    exit /b 1
)

echo.
echo [步驟 1/4] 停用 AVB 驗證並刷入 vbmeta（a/b 雙槽）...
for %%V in (vbmeta vbmeta_system vbmeta_vendor) do (
    if exist "%IMAGES_DIR%\%%V.img" (
        "%FB%" --disable-verity --disable-verification flash %%V_a "%IMAGES_DIR%\%%V.img" || goto :fail
        "%FB%" --disable-verity --disable-verification flash %%V_b "%IMAGES_DIR%\%%V.img" || goto :fail
    )
)

echo.
echo [步驟 2/4] 刷入 init_boot（%INIT_IMG%）至 a/b 雙槽...
"%FB%" flash init_boot_a "%INIT_IMG%" || goto :fail
"%FB%" flash init_boot_b "%INIT_IMG%" || goto :fail

echo.
echo [步驟 3/4] 同步刷入同版本底層韌體（Wi-Fi / 相機 / 指紋 / 基頻一致，絕不碰資料分區）...
for %%P in (boot vendor_boot dtbo recovery pvmfw modem dsp bluetooth abl aop aop_config cpucp devcfg featenabler hyp imagefv keymaster keymint qupfw shrm tz uefi uefisecapp xbl xbl_config xbl_ramdump) do (
    if exist "%IMAGES_DIR%\%%P.img" (
        echo   - 刷入 %%P ^(a/b^)
        "%FB%" flash %%P_a "%IMAGES_DIR%\%%P.img" || goto :fail
        "%FB%" flash %%P_b "%IMAGES_DIR%\%%P.img" || goto :fail
    )
)

echo.
echo [步驟 4/4] 刷入動態分區 super.img（檔案較大，請勿拔除傳輸線）...
"%FB%" flash super "%IMAGES_DIR%\super.img" || goto :fail

if "%DO_WIPE%"=="1" (
    echo.
    echo [雙清] 正在清除 userdata 與 metadata...
    "%FB%" erase metadata
    "%FB%" erase userdata || goto :fail
)

echo.
echo ========================================================================
echo [完成] 小米 17 Ultra (nezha) 官改 ROM 線刷完成！
if "%DO_WIPE%"=="0" (
    echo        已保留全部使用者資料、控制台設定與 KernelSU 模組（免三清）！
)
echo        正在重啟手機...
echo ========================================================================
"%FB%" reboot
pause
exit /b 0

:fail
echo.
echo [錯誤] Fastboot 刷寫失敗，請勿重啟並檢查上方錯誤訊息後重試。
pause
exit /b 1
