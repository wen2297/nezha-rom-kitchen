@echo off
chcp 65001 >nul
setlocal
title Nezha ROM Kitchen - Safe Flash (Never Lock BL)

set "BASE_DIR=%~dp0"
if "%BASE_DIR:~-1%"=="\" set "BASE_DIR=%BASE_DIR:~0,-1%"
set "IMAGES_DIR=%BASE_DIR%\images"
set "EXPECTED_PRODUCT=nezha"

echo ========================================================================
echo   小米 17 Ultra (nezha / SM8850) 方案 B 官改 ROM 安全線刷工具
echo   【安全保證】全程絕不回鎖 Bootloader（永不鎖 BL，杜絕回鎖死機風險）
echo ========================================================================
echo.

set "FB=fastboot"
where fastboot >nul 2>&1
if not errorlevel 1 goto :fb_ok
if exist "%BASE_DIR%\tools\platform-tools\fastboot.exe" set "FB=%BASE_DIR%\tools\platform-tools\fastboot.exe"
if exist "%BASE_DIR%\tools\platform-tools\fastboot.exe" goto :fb_ok
echo [錯誤] 找不到 fastboot.exe！
echo        請安裝 Android Platform Tools 並加入 PATH，或將 fastboot.exe 放至本目錄。
pause
exit /b 1

:fb_ok
echo [檢查] 正在確認 Fastboot 裝置連線、機型代號、Bootloader 與防回滾狀態...
set "ACTUAL_PRODUCT="
for /f "tokens=2 delims=: " %%A in ('"%FB%" getvar product 2^>^&1 ^| findstr /I "product:"') do set "ACTUAL_PRODUCT=%%A"
set "ACTUAL_PRODUCT=%ACTUAL_PRODUCT: =%"

if /I not "%ACTUAL_PRODUCT%"=="%EXPECTED_PRODUCT%" goto :bad_product
echo [通過] 機型驗證正確：%ACTUAL_PRODUCT%

set "UNLOCKED="
for /f "tokens=2 delims=: " %%A in ('"%FB%" getvar unlocked 2^>^&1 ^| findstr /I "unlocked:"') do set "UNLOCKED=%%A"
set "UNLOCKED=%UNLOCKED: =%"

if /I not "%UNLOCKED%"=="yes" goto :bl_locked
echo [通過] Bootloader 已解鎖（刷機全程將保持解鎖，絕不回鎖）。

:: 小米防回滾 (ARB) 安全檢查
if not exist "%BASE_DIR%\anti_ver.txt" goto :arb_done
set "ROM_ANTI="
set /p ROM_ANTI=<"%BASE_DIR%\anti_ver.txt"
set "DEV_ANTI="
for /f "tokens=2 delims=: " %%A in ('"%FB%" getvar anti 2^>^&1 ^| findstr /I "anti:"') do set "DEV_ANTI=%%A"
set "DEV_ANTI=%DEV_ANTI: =%"
if "%ROM_ANTI%"=="" goto :arb_done
if "%DEV_ANTI%"=="" goto :arb_done
echo [檢查] 小米防回滾 ARB：裝置=%DEV_ANTI%，本刷機包=%ROM_ANTI%
if %DEV_ANTI% GTR %ROM_ANTI% goto :arb_blocked
echo [通過] ARB 防回滾檢查通過。

:arb_done
echo.
echo ========================================================================
echo 請選擇本次安裝模式（全部模式皆「絕不鎖 BL」）：
echo.
echo   [1] 保留資料無痛升級（不三清 · 預設）
echo       - 同步底層韌體 + KernelSU + super，保留全部 App、資料與 KSU 模組
echo.
echo   [2] 三清全新安裝（清除全部資料 · 建議首次從官方系統轉官改時使用）
echo       - 刷完後執行三清（userdata / metadata / cache），需輸入 YES 確認
echo.
echo   [3] 緊急救磚：僅刷回原版 init_boot_stock.img（2 秒完成 · 不三清）
echo       - 不重刷 super，遇到模組衝突卡開機時快速移除 KernelSU 救機
echo.
echo   [4] 刷入完整官改 ROM（不含 KernelSU Root · 不三清）
echo       - 使用原版 init_boot_stock.img 刷入完整官改系統
echo ========================================================================
echo.
set "MODE_SEL=1"
set /p "MODE_SEL=請輸入選項 [1/2/3/4] (直接按 Enter 預設選 1 - 不三清升級): "

if "%MODE_SEL%"=="3" goto :mode_rescue
if "%MODE_SEL%"=="1" goto :mode_update
if "%MODE_SEL%"=="2" goto :mode_clean
if "%MODE_SEL%"=="4" goto :mode_stock_full
echo [錯誤] 無效選項：%MODE_SEL%
pause
exit /b 1

:mode_rescue
if not exist "%IMAGES_DIR%\init_boot_stock.img" goto :no_stock_boot
echo.
echo [救磚] 正在刷回原版 init_boot_stock.img 至 a/b 雙槽（不清資料、不鎖 BL）...
"%FB%" flash init_boot_a "%IMAGES_DIR%\init_boot_stock.img"
if errorlevel 1 goto :fail
"%FB%" flash init_boot_b "%IMAGES_DIR%\init_boot_stock.img"
if errorlevel 1 goto :fail
echo.
echo [完成] 已恢復原版無 Root 開機映像，正在重啟手機...
"%FB%" reboot
pause
exit /b 0

:mode_update
set "INIT_IMG=%IMAGES_DIR%\init_boot.img"
set "DO_WIPE=0"
goto :check_images

:mode_stock_full
set "INIT_IMG=%IMAGES_DIR%\init_boot_stock.img"
set "DO_WIPE=0"
goto :check_images

:mode_clean
set "INIT_IMG=%IMAGES_DIR%\init_boot.img"
set "DO_WIPE=1"
echo.
echo [警告] 您選擇了「三清全新安裝」，將永久清除所有照片、應用程式與內部儲存！
echo        （請放心：只清除使用者資料，絕不會回鎖 Bootloader）
set "CONFIRM_YES="
set /p "CONFIRM_YES=請輸入大寫 YES 確認執行三清並刷機，其他任意鍵取消: "
if not "%CONFIRM_YES%"=="YES" goto :user_cancel
goto :check_images

:check_images
if not exist "%IMAGES_DIR%\super.img" goto :no_super
if not exist "%INIT_IMG%" goto :no_init_img

:: 取消任何殘留的 Virtual A/B 官方 OTA 快照
set "SNAP_STATUS="
for /f "tokens=2 delims=: " %%A in ('"%FB%" getvar snapshot-update-status 2^>^&1 ^| findstr /I "snapshot-update-status:"') do set "SNAP_STATUS=%%A"
set "SNAP_STATUS=%SNAP_STATUS: =%"
if "%SNAP_STATUS%"=="" goto :flash_start
if /I "%SNAP_STATUS%"=="none" goto :flash_start
echo [處理] 偵測到殘留 Virtual A/B 快照 (%SNAP_STATUS%)，正在取消以確保順利刷入...
"%FB%" snapshot-update cancel

:flash_start
echo.
echo [步驟 1/4] 停用 AVB 驗證並刷入 vbmeta（a/b 雙槽）...
for %%V in (vbmeta vbmeta_system vbmeta_vendor) do call :flash_vbmeta %%V
if errorlevel 1 goto :fail

echo.
echo [步驟 2/4] 刷入 init_boot 至 a/b 雙槽...
"%FB%" flash init_boot_a "%INIT_IMG%"
if errorlevel 1 goto :fail
"%FB%" flash init_boot_b "%INIT_IMG%"
if errorlevel 1 goto :fail

echo.
echo [步驟 3/4] 同步刷入同版本底層韌體（Wi-Fi / 相機 / 指紋 / 基頻一致，絕不碰資料分區）...
for %%P in (boot vendor_boot dtbo recovery pvmfw modem dsp bluetooth abl aop aop_config cpucp devcfg featenabler hyp imagefv keymaster keymint qupfw shrm tz uefi uefisecapp xbl xbl_config xbl_ramdump) do call :flash_fw %%P
if errorlevel 1 goto :fail

echo.
echo [步驟 4/4] 刷入動態分區 super.img（檔案較大，請勿拔除傳輸線）...
"%FB%" flash super "%IMAGES_DIR%\super.img"
if errorlevel 1 goto :fail

if "%DO_WIPE%"=="0" goto :flash_done
echo.
echo [三清] 正在清除 userdata / metadata / cache（絕不回鎖 BL）...
"%FB%" erase metadata >nul 2>&1
"%FB%" erase cache >nul 2>&1
"%FB%" -w
if errorlevel 1 "%FB%" erase userdata
if errorlevel 1 goto :fail

:flash_done
echo.
echo ========================================================================
echo [完成] 小米 17 Ultra (nezha) 官改 ROM 線刷完成！（Bootloader 維持解鎖）
if "%DO_WIPE%"=="0" echo        本次為「保留資料升級」：全部 App、控制台設定與 KSU 模組皆已保留！
if "%DO_WIPE%"=="1" echo        本次已完成「三清全新安裝」：首次開機約需 2-3 分鐘，請耐心等候。
echo        正在重啟手機...
echo ========================================================================
"%FB%" reboot
pause
exit /b 0

:flash_vbmeta
if not exist "%IMAGES_DIR%\%1.img" exit /b 0
"%FB%" --disable-verity --disable-verification flash %1_a "%IMAGES_DIR%\%1.img"
if errorlevel 1 exit /b 1
"%FB%" --disable-verity --disable-verification flash %1_b "%IMAGES_DIR%\%1.img"
exit /b %errorlevel%

:flash_fw
if not exist "%IMAGES_DIR%\%1.img" exit /b 0
echo   - 刷入 %1 (a/b)
"%FB%" flash %1_a "%IMAGES_DIR%\%1.img"
if errorlevel 1 exit /b 1
"%FB%" flash %1_b "%IMAGES_DIR%\%1.img"
exit /b %errorlevel%

:bad_product
echo.
echo [安全中止] 裝置代號不符！預期 nezha（小米 17 Ultra），實際偵測：%ACTUAL_PRODUCT%
echo            請確認手機已進入 Fastboot 模式並正確連接 USB，拒絕跨機型刷入！
pause
exit /b 1

:bl_locked
echo.
echo [安全中止] Bootloader 尚未解鎖 (unlocked=%UNLOCKED%)，禁止刷入官改 ROM！
pause
exit /b 1

:arb_blocked
echo.
echo [安全中止] 目標刷機包版本過舊（裝置 ARB %DEV_ANTI% 大於 刷機包 %ROM_ANTI%）！
echo            禁止降級以防觸發防回滾變磚或資料解密失敗。
pause
exit /b 1

:user_cancel
echo 已取消刷機，未對手機進行任何變更。
pause
exit /b 0

:no_stock_boot
echo [錯誤] 找不到原版備份映像檔：%IMAGES_DIR%\init_boot_stock.img
pause
exit /b 1

:no_super
echo [錯誤] 找不到 %IMAGES_DIR%\super.img ！請於已建置完成的 out\nezha_xxx\ 資料夾內執行。
pause
exit /b 1

:no_init_img
echo [錯誤] 找不到映像檔：%INIT_IMG%
pause
exit /b 1

:fail
echo.
echo [錯誤] Fastboot 刷寫失敗，請勿重啟並檢查上方錯誤訊息後重試。
pause
exit /b 1
