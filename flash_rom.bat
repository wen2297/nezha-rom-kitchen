@echo off
chcp 65001 >nul 2>&1
setlocal EnableDelayedExpansion
title 小米 17 Ultra (nezha) 方案 B 安全線刷工具（絕不鎖 BL）

set "BASE_DIR=%~dp0"
if "%BASE_DIR:~-1%"=="\" set "BASE_DIR=%BASE_DIR:~0,-1%"
set "IMAGES_DIR=%BASE_DIR%\images"
set "EXPECTED_PRODUCT=nezha"

echo ========================================================================
echo   小米 17 Ultra (nezha / SM8850) 方案 B 官改 ROM 安全線刷工具
echo   【安全保證】全程絕不回鎖 Bootloader（永不鎖 BL，杜絕回鎖死機風險）
echo ========================================================================
echo.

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
echo [通過] Bootloader 已解鎖（刷機全程將保持解鎖，絕不回鎖）。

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

echo.
echo ========================================================================
echo 請選擇本次安裝模式（全部模式皆「絕不鎖 BL」）：
echo.
echo   [1] 保留資料無痛升級（不三清 · 預設）
echo       -> 同步底層韌體 + KernelSU + super，保留全部 App、資料與 KSU 模組
echo.
echo   [2] 三清全新安裝（清除全部資料 · 建議首次跨系統轉官改時使用）
echo       -> 刷完後執行三清（userdata / metadata / cache），需輸入 YES 確認
echo.
echo   [3] 緊急救磚：僅刷回原版 init_boot_stock.img（2 秒完成 · 不三清）
echo       -> 不重刷 super，遇到模組衝突卡開機時快速移除 KernelSU 救機
echo.
echo   [4] 刷入完整官改 ROM（不含 KernelSU Root · 不三清）
echo       -> 使用原版 init_boot_stock.img 刷入完整官改系統
echo ========================================================================
echo.
set /p "MODE_SEL=請輸入選項 [1/2/3/4] (直接按 Enter 預設選 1 - 不三清升級): "
if "%MODE_SEL%"=="" set "MODE_SEL=1"

:: 模式 3：2 秒快速救磚（只刷原版 init_boot_stock.img）
if "%MODE_SEL%"=="3" (
    if not exist "%IMAGES_DIR%\init_boot_stock.img" (
        echo [錯誤] 找不到原版備份映像檔：%IMAGES_DIR%\init_boot_stock.img
        pause
        exit /b 1
    )
    echo.
    echo [救磚] 正在刷回原版 init_boot_stock.img 至 a/b 雙槽（不清資料、不鎖 BL）...
    "%FB%" flash init_boot_a "%IMAGES_DIR%\init_boot_stock.img" || goto :fail
    "%FB%" flash init_boot_b "%IMAGES_DIR%\init_boot_stock.img" || goto :fail
    echo.
    echo [完成] 已恢復原版無 Root 開機映像，正在重啟手機...
    "%FB%" reboot
    pause
    exit /b 0
)

if not exist "%IMAGES_DIR%\super.img" (
    echo [錯誤] 找不到 %IMAGES_DIR%\super.img ！
    echo        請於已建置完成的 out\nezha_xxx\ 資料夾內執行本腳本。
    pause
    exit /b 1
)

set "INIT_IMG=%IMAGES_DIR%\init_boot.img"
set "DO_WIPE=0"

if "%MODE_SEL%"=="2" (
    echo.
    echo [警告] 您選擇了「三清全新安裝」，將永久清除所有照片、應用程式與內部儲存！
    echo        （請放心：只清除使用者資料，絕不會回鎖 Bootloader）
    set /p "CONFIRM_YES=請輸入大寫 YES 確認執行三清並刷機，其他任意鍵取消: "
    if not "!CONFIRM_YES!"=="YES" (
        echo 已取消刷機，未對手機進行任何變更。
        pause
        exit /b 0
    )
    set "DO_WIPE=1"
) else if "%MODE_SEL%"=="4" (
    set "INIT_IMG=%IMAGES_DIR%\init_boot_stock.img"
) else if not "%MODE_SEL%"=="1" (
    echo [錯誤] 無效選項：%MODE_SEL%
    pause
    exit /b 1
)

if not exist "%INIT_IMG%" (
    echo [錯誤] 找不到映像檔：%INIT_IMG%
    pause
    exit /b 1
)

:: 取消任何殘留的 Virtual A/B 官方 OTA 快照，避免無痛升級 super 失敗
set "SNAP_STATUS="
for /f "tokens=2 delims=: " %%A in ('"%FB%" getvar snapshot-update-status 2^>^&1 ^| findstr /I "snapshot-update-status:"') do set "SNAP_STATUS=%%A"
set "SNAP_STATUS=%SNAP_STATUS: =%"
if not "%SNAP_STATUS%"=="" if /I not "%SNAP_STATUS%"=="none" (
    echo [處理] 偵測到殘留 Virtual A/B 快照 (%SNAP_STATUS%)，正在取消以確保順利刷入...
    "%FB%" snapshot-update cancel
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
    echo [三清] 正在清除 userdata / metadata / cache（不鎖 BL）...
    "%FB%" erase metadata >nul 2>&1
    "%FB%" erase cache >nul 2>&1
    "%FB%" -w || "%FB%" erase userdata || goto :fail
)

echo.
echo ========================================================================
echo [完成] 小米 17 Ultra (nezha) 官改 ROM 線刷完成！（Bootloader 維持解鎖）
if "%DO_WIPE%"=="0" (
    echo        本次為「保留資料升級」：全部 App、控制台設定與 KSU 模組皆已保留！
) else (
    echo        本次已完成「三清全新安裝」：首次開機約需 2-3 分鐘，請耐心等候。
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
