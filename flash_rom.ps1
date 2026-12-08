# ==============================================================================
# Nezha ROM Kitchen - Safe Fastboot Flashing & Painless Upgrade (PowerShell)
# Launched via flash_rom.bat (pure ASCII wrapper).
# NEVER locks Bootloader (zero lock commands anywhere in this script).
# ==============================================================================
$ErrorActionPreference = "Stop"
[Console]::InputEncoding  = [System.Text.UTF8Encoding]::new($false)
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$Host.UI.RawUI.WindowTitle = "小米 17 Ultra (nezha) 方案 B 安全線刷工具（絕不鎖 BL）"

$BaseDir = $PSScriptRoot
$ImagesDir = Join-Path $BaseDir "images"
$ExpectedProduct = "nezha"

function Pause-Exit([int]$Code) {
    Write-Host ""
    Read-Host "請按 Enter 鍵結束視窗" | Out-Null
    exit $Code
}

Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host "  小米 17 Ultra (nezha / SM8850) 方案 B 官改 ROM 安全線刷工具" -ForegroundColor Cyan
Write-Host "  【安全保證】全程絕不回鎖 Bootloader（永不鎖 BL，杜絕回鎖死機風險）" -ForegroundColor Green
Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host ""

# 尋找 fastboot.exe
$FbExe = $null
$fbCmd = Get-Command fastboot.exe -ErrorAction SilentlyContinue
if ($fbCmd) {
    $FbExe = $fbCmd.Source
} elseif (Test-Path (Join-Path $BaseDir "tools\platform-tools\fastboot.exe")) {
    $FbExe = Join-Path $BaseDir "tools\platform-tools\fastboot.exe"
} elseif (Test-Path (Join-Path $BaseDir "fastboot.exe")) {
    $FbExe = Join-Path $BaseDir "fastboot.exe"
} else {
    Write-Host "[錯誤] 找不到 fastboot.exe！" -ForegroundColor Red
    Write-Host "       請安裝 Android Platform Tools 並加入 PATH，或將 fastboot.exe 放至本目錄。" -ForegroundColor Yellow
    Pause-Exit 1
}

function Invoke-Fb([string[]]$FbArgs, [switch]$AllowFail) {
    & $FbExe @FbArgs
    if ($LASTEXITCODE -ne 0 -and -not $AllowFail) {
        Write-Host ""
        Write-Host "[錯誤] Fastboot 執行失敗：fastboot $($FbArgs -join ' ')" -ForegroundColor Red
        Write-Host "       請勿拔除傳輸線或重啟，檢查上方錯誤訊息後重試。" -ForegroundColor Yellow
        Pause-Exit 1
    }
}

function Get-FbVar([string]$VarName) {
    $raw = (& $FbExe getvar $VarName 2>&1) -join "`n"
    if ($raw -match "(?im)^\s*$([regex]::Escape($VarName))\s*:\s*(\S+)") {
        return $Matches[1].Trim()
    }
    return ""
}

Write-Host "[檢查] 正在確認 Fastboot 裝置連線、機型代號、Bootloader 與防回滾狀態..."
$actualProduct = Get-FbVar "product"
if ($actualProduct -ne $ExpectedProduct) {
    Write-Host ""
    Write-Host "[安全中止] 裝置代號不符！預期 '$ExpectedProduct'（小米 17 Ultra），實際偵測：'$actualProduct'" -ForegroundColor Red
    Write-Host "           請確認手機已進入 Fastboot 模式並正確連接 USB，拒絕跨機型刷入！" -ForegroundColor Yellow
    Pause-Exit 1
}
Write-Host "[通過] 機型驗證正確：$actualProduct" -ForegroundColor Green

$unlocked = Get-FbVar "unlocked"
if ($unlocked -ine "yes") {
    Write-Host ""
    Write-Host "[安全中止] Bootloader 尚未解鎖 (unlocked=$unlocked)，禁止刷入官改 ROM！" -ForegroundColor Red
    Pause-Exit 1
}
Write-Host "[通過] Bootloader 已解鎖（刷機全程將保持解鎖，絕不回鎖）。" -ForegroundColor Green

# 小米防回滾 (ARB) 檢查
$antiFile = Join-Path $BaseDir "anti_ver.txt"
if (Test-Path $antiFile) {
    $romAntiStr = ((Get-Content $antiFile -Raw) -replace '[^0-9]', '')
    $devAntiStr = ((Get-FbVar "anti") -replace '[^0-9]', '')
    if ($romAntiStr -and $devAntiStr) {
        $romAnti = [int]$romAntiStr
        $devAnti = [int]$devAntiStr
        Write-Host "[檢查] 小米防回滾 ARB：裝置=$devAnti，本刷機包=$romAnti"
        if ($devAnti -gt $romAnti) {
            Write-Host ""
            Write-Host "[安全中止] 目標刷機包版本過舊（裝置 ARB $devAnti > 刷機包 $romAnti）！" -ForegroundColor Red
            Write-Host "           禁止降級以防觸發防回滾變磚或資料解密失敗。" -ForegroundColor Yellow
            Pause-Exit 1
        }
        Write-Host "[通過] ARB 防回滾檢查通過。" -ForegroundColor Green
    }
}

Write-Host ""
Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host "請選擇本次安裝模式（全部模式皆「絕不鎖 BL」）："
Write-Host ""
Write-Host "  [1] 保留資料無痛升級（不三清 · 預設）" -ForegroundColor Green
Write-Host "      -> 同步底層韌體 + KernelSU + super，保留全部 App、資料與 KSU 模組"
Write-Host ""
Write-Host "  [2] 三清全新安裝（清除全部資料 · 建議首次從官方系統轉官改時使用）" -ForegroundColor Yellow
Write-Host "      -> 刷完後執行三清（userdata / metadata / cache），需輸入 YES 確認"
Write-Host ""
Write-Host "  [3] 緊急救磚：僅刷回原版 init_boot_stock.img（2 秒完成 · 不三清）" -ForegroundColor Cyan
Write-Host "      -> 不重刷 super，遇到模組衝突卡開機時快速移除 KernelSU 救機"
Write-Host ""
Write-Host "  [4] 刷入完整官改 ROM（不含 KernelSU Root · 不三清）"
Write-Host "      -> 使用原版 init_boot_stock.img 刷入完整官改系統"
Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host ""

$modeSel = Read-Host "請輸入選項 [1/2/3/4] (直接按 Enter 預設選 1 - 不三清升級)"
if ([string]::IsNullOrWhiteSpace($modeSel)) { $modeSel = "1" }

# 模式 3：2 秒快速救磚
if ($modeSel -eq "3") {
    $stockBoot = Join-Path $ImagesDir "init_boot_stock.img"
    if (-not (Test-Path $stockBoot)) {
        Write-Host "[錯誤] 找不到原版備份映像檔：$stockBoot" -ForegroundColor Red
        Pause-Exit 1
    }
    Write-Host ""
    Write-Host "[救磚] 正在刷回原版 init_boot_stock.img 至 a/b 雙槽（不清資料、不鎖 BL）..." -ForegroundColor Cyan
    Invoke-Fb @("flash", "init_boot_a", $stockBoot)
    Invoke-Fb @("flash", "init_boot_b", $stockBoot)
    Write-Host "[完成] 已恢復原版無 Root 開機映像，正在重啟手機..." -ForegroundColor Green
    Invoke-Fb @("reboot")
    Pause-Exit 0
}

$doWipe = $false
$initImg = Join-Path $ImagesDir "init_boot.img"

if ($modeSel -eq "1") {
    $doWipe = $false
} elseif ($modeSel -eq "2") {
    Write-Host ""
    Write-Host "[警告] 您選擇了「三清全新安裝」，將永久清除所有照片、應用程式與內部儲存！" -ForegroundColor Yellow
    Write-Host "       （請放心：只清除使用者資料，絕不會回鎖 Bootloader）" -ForegroundColor Green
    $confirm = Read-Host "請輸入大寫 YES 確認執行三清並刷機，其他任意鍵取消"
    if ($confirm -cne "YES") {
        Write-Host "已取消刷機，未對手機進行任何變更。"
        Pause-Exit 0
    }
    $doWipe = $true
} elseif ($modeSel -eq "4") {
    $initImg = Join-Path $ImagesDir "init_boot_stock.img"
} else {
    Write-Host "[錯誤] 無效選項：$modeSel" -ForegroundColor Red
    Pause-Exit 1
}

$superImg = Join-Path $ImagesDir "super.img"
if (-not (Test-Path $superImg)) {
    Write-Host "[錯誤] 找不到 $superImg！請於建置完成的 out\nezha_xxx\ 資料夾內執行。" -ForegroundColor Red
    Pause-Exit 1
}
if (-not (Test-Path $initImg)) {
    Write-Host "[錯誤] 找不到映像檔：$initImg" -ForegroundColor Red
    Pause-Exit 1
}

# 取消任何殘留的 Virtual A/B 官方 OTA 快照
$snapStatus = Get-FbVar "snapshot-update-status"
if ($snapStatus -and $snapStatus -ine "none") {
    Write-Host "[處理] 偵測到殘留 Virtual A/B 快照 ($snapStatus)，正在取消以確保順利刷入..." -ForegroundColor Yellow
    Invoke-Fb @("snapshot-update", "cancel") -AllowFail
}

Write-Host ""
Write-Host "[步驟 1/4] 停用 AVB 驗證並刷入 vbmeta（a/b 雙槽）..." -ForegroundColor Cyan
foreach ($vb in @("vbmeta", "vbmeta_system", "vbmeta_vendor")) {
    $vbPath = Join-Path $ImagesDir "$vb.img"
    if (Test-Path $vbPath) {
        Invoke-Fb @("--disable-verity", "--disable-verification", "flash", "${vb}_a", $vbPath)
        Invoke-Fb @("--disable-verity", "--disable-verification", "flash", "${vb}_b", $vbPath)
    }
}

Write-Host ""
Write-Host "[步驟 2/4] 刷入 init_boot 至 a/b 雙槽..." -ForegroundColor Cyan
Invoke-Fb @("flash", "init_boot_a", $initImg)
Invoke-Fb @("flash", "init_boot_b", $initImg)

Write-Host ""
Write-Host "[步驟 3/4] 同步刷入同版本底層韌體（Wi-Fi / 相機 / 指紋 / 基頻一致，絕不碰資料分區）..." -ForegroundColor Cyan
$fwParts = @(
    "boot", "vendor_boot", "dtbo", "recovery", "pvmfw",
    "modem", "dsp", "bluetooth", "abl", "aop", "aop_config", "cpucp",
    "devcfg", "featenabler", "hyp", "imagefv", "keymaster", "keymint",
    "qupfw", "shrm", "tz", "uefi", "uefisecapp", "xbl", "xbl_config", "xbl_ramdump"
)
foreach ($part in $fwParts) {
    $pImg = Join-Path $ImagesDir "$part.img"
    if (Test-Path $pImg) {
        Write-Host "  - 刷入 $part (a/b)"
        Invoke-Fb @("flash", "${part}_a", $pImg)
        Invoke-Fb @("flash", "${part}_b", $pImg)
    }
}

Write-Host ""
Write-Host "[步驟 4/4] 刷入動態分區 super.img（檔案較大，請勿拔除傳輸線）..." -ForegroundColor Cyan
Invoke-Fb @("flash", "super", $superImg)
Write-Host "[槽位] 切換作用中槽位至 a（對應 super.img 槽位）..." -ForegroundColor Cyan
Invoke-Fb @("set_active", "a") -AllowFail

if ($doWipe) {
    Write-Host ""
    Write-Host "[三清] 正在清除 userdata / metadata / cache（絕不回鎖 BL）..." -ForegroundColor Yellow
    Invoke-Fb @("erase", "metadata") -AllowFail
    Invoke-Fb @("erase", "cache") -AllowFail
    & $FbExe -w
    if ($LASTEXITCODE -ne 0) {
        Invoke-Fb @("erase", "userdata")
    }
}

Write-Host ""
Write-Host "========================================================================" -ForegroundColor Green
Write-Host "[完成] 小米 17 Ultra (nezha) 官改 ROM 線刷完成！（Bootloader 維持解鎖）" -ForegroundColor Green
if (-not $doWipe) {
    Write-Host "       本次為「保留資料升級」：全部 App、控制台設定與 KSU 模組皆已保留！"
} else {
    Write-Host "       本次已完成「三清全新安裝」：首次開機約需 2-3 分鐘，請耐心等候。"
}
Write-Host "       正在重啟手機..."
Write-Host "========================================================================" -ForegroundColor Green
Invoke-Fb @("reboot")
Pause-Exit 0
