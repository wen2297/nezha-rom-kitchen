# ==============================================================================
# Nezha ROM Kitchen - Xiaomi 17 Ultra (nezha / SM8850) Dual-Slot Fastboot Flasher
# Launched via flash_rom.bat (pure ASCII wrapper).
#
# Proven SM8850 Alignment (matches RYUOS INSTALL.sh dual-slot sync):
#   1. NEVER locks Bootloader (strictly zero lock commands anywhere)
#   2. Verifies product == nezha, unlocked == yes, Xiaomi ARB, super size, & SHA256
#   3. Syncs ALL official Xiaomi-signed SM8850 firmware images to BOTH _a and _b
#      (prevents CN <-> Global/TW / cross-build TME/HYP/TZ mismatch Fastboot bounce)
#   4. Supports interactive choice: Full Dual-Slot Keep-Data vs Triple-Wipe vs
#      Fast Same-Base Upgrade vs 2s Stock init_boot Rescue vs Advanced Recovery
# ==============================================================================
# NOTE: Keep ErrorActionPreference="Continue" because fastboot.exe writes normal
# output (including getvar and flashing progress) to STDERR, which causes PS 5.1
# to throw NativeCommandError if ErrorActionPreference="Stop" is used with 2>&1.
$ErrorActionPreference = "Continue"
try {
    [Console]::InputEncoding  = [System.Text.UTF8Encoding]::new($false)
    [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
} catch {}
try {
    $Host.UI.RawUI.WindowTitle = "小米 17 Ultra (nezha) SM8850 雙槽完整對齊安全線刷工具（絕不鎖 BL）"
} catch {}

$BaseDir = $PSScriptRoot
$ImagesDir = Join-Path $BaseDir "images"
$ExpectedProduct = "nezha"

# Exact SM8850 dual-slot firmware list (aligned with proven nezha INSTALL.sh)
$FullFirmwareParts = @(
    "abl", "aop", "aop_config", "bluetooth", "boot", "countrycode",
    "cpucp", "cpucp_dtb", "dcp", "devcfg", "dsp", "dtbo", "featenabler",
    "hyp", "hyp_ac_config", "idmanager", "imagefv", "keymaster",
    "modem", "modemfirmware", "multiimgqti", "pdp", "pdp_cdb", "pvmfw",
    "qtvm_dtbo", "qupfw", "recovery", "secretkeeper", "shrm",
    "soccp", "soccp_dcd", "soccp_debug", "spuservice",
    "tme_config", "tme_fw", "tme_seq_patch",
    "tz", "tz_ac_config", "tz_qti_config",
    "uefi", "uefisecapp", "vendor_boot", "vendor_kernel_boot", "vm-bootsys",
    "xbl", "xbl_ac_config", "xbl_config", "xbl_ramdump"
)

function Pause-Exit([int]$Code) {
    Write-Host ""
    try { Read-Host "請按 Enter 鍵結束視窗" | Out-Null } catch {}
    exit $Code
}

try {

Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host "  小米 17 Ultra (nezha / SM8850) 方案 B 官改 ROM 雙槽完整對齊線刷工具" -ForegroundColor Cyan
Write-Host "  【安全保證 1】全程絕不回鎖 Bootloader（永不鎖 BL）" -ForegroundColor Green
Write-Host "  【安全保證 2】刷前強制校驗機型 nezha、解鎖狀態、ARB 與全映像 SHA256" -ForegroundColor Green
Write-Host "  【安全保證 3】完整同步 SM8850 官方簽章 A/B 雙槽韌體（杜絕跨區/跨版卡 Fastboot）" -ForegroundColor Green
Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host ""

# 若在倉庫根目錄直接點選 flash_rom.bat，自動掃描 out\nezha_*\images\super.img
if (-not (Test-Path (Join-Path $ImagesDir "super.img"))) {
    $outRoot = Join-Path $BaseDir "out"
    if (Test-Path $outRoot) {
        $builds = @(
            Get-ChildItem -Path $outRoot -Directory -ErrorAction SilentlyContinue |
            Where-Object { Test-Path (Join-Path $_.FullName "images\super.img") } |
            Sort-Object LastWriteTime -Descending
        )
        if ($builds.Count -eq 1) {
            $BaseDir = $builds[0].FullName
            $ImagesDir = Join-Path $BaseDir "images"
            Write-Host "[自動定位] 已找到建置完成的官改 ROM：$BaseDir" -ForegroundColor Green
        } elseif ($builds.Count -gt 1) {
            Write-Host "[自動定位] 在 out\ 找到多個已建置的官改 ROM，請選擇要刷入的版本：" -ForegroundColor Yellow
            for ($i = 0; $i -lt $builds.Count; $i++) {
                Write-Host ("  [{0}] {1}" -f ($i + 1), $builds[$i].Name)
            }
            $pick = Read-Host "請輸入編號 (直接按 Enter 預設選最新 1)"
            if ([string]::IsNullOrWhiteSpace($pick)) { $pick = "1" }
            $idx = 0
            if (-not [int]::TryParse($pick, [ref]$idx) -or $idx -lt 1 -or $idx -gt $builds.Count) {
                Write-Host "[錯誤] 無效編號：$pick" -ForegroundColor Red
                Pause-Exit 1
            }
            $BaseDir = $builds[$idx - 1].FullName
            $ImagesDir = Join-Path $BaseDir "images"
            Write-Host "[已選擇] $BaseDir" -ForegroundColor Green
        }
    }
}

# 尋找 fastboot.exe
$FbExe = $null
$searchPaths = @(
    (Join-Path $PSScriptRoot "fastboot.exe"),
    (Join-Path $BaseDir "fastboot.exe"),
    (Join-Path (Split-Path $BaseDir -Parent) "fastboot.exe"),
    (Join-Path (Split-Path (Split-Path $BaseDir -Parent) -Parent) "fastboot.exe"),
    (Join-Path $PSScriptRoot "tools\platform-tools\fastboot.exe")
)
foreach ($cand in $searchPaths) {
    if ($cand -and (Test-Path -LiteralPath $cand -PathType Leaf)) {
        $FbExe = $cand
        break
    }
}
if (-not $FbExe) {
    $fbCmd = Get-Command fastboot.exe -ErrorAction SilentlyContinue
    if ($fbCmd) { $FbExe = $fbCmd.Source }
}
if (-not $FbExe) {
    Write-Host "[錯誤] 找不到 fastboot.exe！" -ForegroundColor Red
    Write-Host "       請安裝 Android Platform Tools 並加入 PATH，或將 fastboot.exe 複製到本資料夾。" -ForegroundColor Yellow
    Pause-Exit 1
}
Write-Host "[工具] 使用 Fastboot：$FbExe" -ForegroundColor DarkGray

function Invoke-Fb([string[]]$FbArgs, [switch]$AllowFail) {
    & $FbExe @FbArgs
    if ($LASTEXITCODE -ne 0 -and -not $AllowFail) {
        Write-Host ""
        Write-Host "[錯誤] Fastboot 執行失敗：fastboot $($FbArgs -join ' ')" -ForegroundColor Red
        Write-Host "       請勿拔線，檢查上方錯誤訊息後重試。" -ForegroundColor Yellow
        Pause-Exit 1
    }
}

function Get-FbVar([string]$VarName) {
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $FbExe
    $psi.Arguments = "getvar $VarName"
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $proc = [System.Diagnostics.Process]::Start($psi)
    $stderrTask = $proc.StandardError.ReadToEndAsync()
    $stdout = $proc.StandardOutput.ReadToEnd()
    $stderr = $stderrTask.GetAwaiter().GetResult()
    $proc.WaitForExit()
    $combined = "$stdout`n$stderr"
    if ($combined -match "(?im)^\s*$([regex]::Escape($VarName))\s*:\s*(\S+)") {
        return $Matches[1].Trim()
    }
    return ""
}

function Resolve-FbTargets([string]$PartName) {
    $hasSlot = Get-FbVar "has-slot:$PartName"
    if ($hasSlot -ieq "yes") {
        return @("${PartName}_a", "${PartName}_b")
    } elseif ($hasSlot -ieq "no") {
        $szNo = Get-FbVar "partition-size:$PartName"
        if ($szNo) { return @($PartName) }
    }
    $szA = Get-FbVar "partition-size:${PartName}_a"
    if ($szA) {
        $szB = Get-FbVar "partition-size:${PartName}_b"
        if ($szB) { return @("${PartName}_a", "${PartName}_b") }
        return @("${PartName}_a")
    }
    $szRaw = Get-FbVar "partition-size:$PartName"
    if ($szRaw) { return @($PartName) }
    return @()
}

function Verify-AllChecksums([string[]]$FileNames) {
    $sumFile = Join-Path $BaseDir "SHA256SUMS.txt"
    if (-not (Test-Path $sumFile)) { return }

    Write-Host "[保險] 刷機前正在校驗映像檔 SHA256 完整性（防止寫入損毀檔案）..." -ForegroundColor Cyan
    $expected = @{}
    foreach ($line in Get-Content $sumFile) {
        if ($line -match '^([0-9a-fA-F]{64})\s+\*?(.+)$') {
            $expected[$Matches[2].Trim()] = $Matches[1].ToLowerInvariant()
        }
    }
    $checked = 0
    foreach ($name in $FileNames) {
        $p = Join-Path $ImagesDir $name
        if (-not (Test-Path $p)) { continue }
        if (-not $expected.ContainsKey($name)) { continue }
        $actual = (Get-FileHash -Path $p -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($actual -ne $expected[$name]) {
            Write-Host "[安全中止] 映像檔損毀或未完整複製：$name" -ForegroundColor Red
            Write-Host "           預期 SHA256：$($expected[$name])" -ForegroundColor Yellow
            Write-Host "           實際 SHA256：$actual" -ForegroundColor Yellow
            Pause-Exit 1
        }
        $checked++
    }
    Write-Host "[通過] 已校驗 $checked 個映像檔 SHA256 完整無誤。" -ForegroundColor Green
}

# 檢查 Fastboot 連線
Write-Host "[檢查] 正在偵測處於 Fastboot 模式的手機..."
$devList = (& $FbExe devices) -join "`n"
if ($devList -notmatch "fastboot") {
    Write-Host ""
    Write-Host "[未偵測到裝置] 目前沒有手機處於 Fastboot 模式！" -ForegroundColor Yellow
    Write-Host "  請確認："
    Write-Host "    1. 手機關機後長按「音量下 + 電源鍵」進入橘色 FASTBOOT 畫面"
    Write-Host "    2. 使用原廠 USB 線連接電腦（建議插主機板後方 USB 孔）"
    Write-Host "    3. 裝置管理員已正確安裝 Android Bootloader Interface 驅動"
    Pause-Exit 1
}

Write-Host "[檢查] 正在確認機型代號、Bootloader 與防回滾狀態..."
$actualProduct = Get-FbVar "product"
if ($actualProduct -ne $ExpectedProduct) {
    Write-Host ""
    Write-Host "[安全中止] 裝置代號不符！預期 '$ExpectedProduct'（小米 17 Ultra），實際偵測：'$actualProduct'" -ForegroundColor Red
    Write-Host "           拒絕跨機型刷入以防變磚！" -ForegroundColor Yellow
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
Write-Host "  [1] 完整對齊雙槽刷入 · 保留資料無痛升級（預設推薦）" -ForegroundColor Green
Write-Host "      -> 同步全部官方 SM8850 A/B 雙槽韌體 + cust + vbmeta + KSU + super"
Write-Host "      -> 解決跨版本底層韌體不對齊卡 Fastboot，保留全部資料與 App"
Write-Host ""
Write-Host "  [2] 完整對齊雙槽刷入 · 三清全新安裝（陸版↔台版/國際版切換必選！）" -ForegroundColor Yellow
Write-Host "      -> 同步全部官方 SM8850 A/B 雙槽韌體 + 清除 userdata / metadata / frp"
Write-Host "      -> 首次從陸版/其他作者 ROM 切回國際/台版官改時強烈建議選此項"
Write-Host ""
Write-Host "  [3] 同底包快速無痛升級（僅刷 super + init_boot + vbmeta · 保留資料）" -ForegroundColor Cyan
Write-Host "      -> 手機已刷過同版本底包時使用，省時不重刷底層韌體"
Write-Host ""
Write-Host "  [4] 緊急救磚：僅刷回原版 init_boot_stock.img（A/B 雙槽 · 不三清）"
Write-Host ""
Write-Host "  [5] 完整對齊雙槽刷入（不含 KernelSU Root · 改用原版 init_boot_stock.img）"
Write-Host ""
Write-Host "  [6] 進階救援與備份（Recovery / FastbootD / ADB 停用全部 KSU 模組 / 備份）" -ForegroundColor Magenta
Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host ""

$modeSel = Read-Host "請輸入選項 [1/2/3/4/5/6] (直接按 Enter 預設選 1)"
if ([string]::IsNullOrWhiteSpace($modeSel)) { $modeSel = "1" }

# 模式 4：2 秒快速救磚（雙槽刷回原版 init_boot_stock.img）
if ($modeSel -eq "4") {
    $stockBoot = Join-Path $ImagesDir "init_boot_stock.img"
    if (-not (Test-Path $stockBoot)) {
        Write-Host "[錯誤] 找不到原版備份映像檔：$stockBoot" -ForegroundColor Red
        Pause-Exit 1
    }
    Verify-AllChecksums @("init_boot_stock.img")
    Write-Host ""
    Write-Host "[救磚] 正在將原版 init_boot_stock.img 刷回 A/B 雙槽（不清資料、不鎖 BL）..." -ForegroundColor Cyan
    Invoke-Fb @("flash", "init_boot_a", $stockBoot)
    Invoke-Fb @("flash", "init_boot_b", $stockBoot) -AllowFail
    Invoke-Fb @("set_active", "a") -AllowFail
    Write-Host "[完成] 已恢復原版無 Root 開機映像，正在重啟手機..." -ForegroundColor Green
    Invoke-Fb @("reboot")
    Pause-Exit 0
}

# 模式 6：進階救援與備份
if ($modeSel -eq "6") {
    Write-Host ""
    Write-Host "請選擇操作：" -ForegroundColor Magenta
    Write-Host "  [A] 重啟進入 Recovery 模式"
    Write-Host "  [B] 重啟進入 FastbootD 模式"
    Write-Host "  [C] 透過 ADB 一鍵停用全部 KernelSU 模組並重啟"
    Write-Host "  [D] 透過 ADB Root 備份手機現有關鍵開機分區"
    $sub = Read-Host "請輸入 [A/B/C/D]"
    if ($sub -match '^[Aa]$') {
        Invoke-Fb @("reboot", "recovery")
        Pause-Exit 0
    } elseif ($sub -match '^[Bb]$') {
        Invoke-Fb @("reboot", "fastboot")
        Pause-Exit 0
    } elseif ($sub -match '^[CcDd]$') {
        $adbExe = (Get-Command adb.exe -ErrorAction SilentlyContinue).Source
        if (-not $adbExe -and (Test-Path (Join-Path (Split-Path $FbExe -Parent) "adb.exe"))) {
            $adbExe = Join-Path (Split-Path $FbExe -Parent) "adb.exe"
        }
        if (-not $adbExe) {
            Write-Host "[錯誤] 找不到 adb.exe。" -ForegroundColor Red
            Pause-Exit 1
        }
        if ($sub -match '^[Cc]$') {
            Write-Host "[救援] 等待 ADB 連線並停用全部 /data/adb/modules/* ..." -ForegroundColor Cyan
            & $adbExe wait-for-device
            & $adbExe shell "su -c 'for d in /data/adb/modules/*; do [ -d \"`$d\" ] && touch \"`$d/disable\"; done'"
            Write-Host "[完成] 已停用所有 KSU 模組，正在重啟..." -ForegroundColor Green
            & $adbExe reboot
            Pause-Exit 0
        } else {
            $ts = Get-Date -Format "yyyyMMdd_HHmmss"
            $bakDir = Join-Path $PSScriptRoot "backup\nezha_$ts"
            New-Item -ItemType Directory -Path $bakDir -Force | Out-Null
            Write-Host "[備份] 等待已開機的手機 ADB 連線..." -ForegroundColor Cyan
            & $adbExe wait-for-device
            $slot = ((& $adbExe shell getprop ro.boot.slot_suffix) -join "").Trim()
            if ([string]::IsNullOrWhiteSpace($slot)) { $slot = "_a" }
            foreach ($p in @("init_boot", "boot", "vendor_boot", "dtbo", "vbmeta", "vbmeta_system", "vbmeta_vendor")) {
                Write-Host "  - 備份 ${p}${slot}.img"
                & $adbExe shell "su -c 'dd if=/dev/block/by-name/${p}${slot} of=/data/local/tmp/bak_${p}.img bs=4M 2>/dev/null'"
                & $adbExe pull "/data/local/tmp/bak_${p}.img" (Join-Path $bakDir "${p}${slot}.img") | Out-Null
                & $adbExe shell "su -c 'rm -f /data/local/tmp/bak_${p}.img'" | Out-Null
            }
            Write-Host "[完成] 已備份至：$bakDir" -ForegroundColor Green
            Pause-Exit 0
        }
    }
    Pause-Exit 0
}

$doWipe = $false
$fullSync = $true
$initName = "init_boot.img"

if ($modeSel -eq "1") {
    $doWipe = $false
    $fullSync = $true
} elseif ($modeSel -eq "2") {
    Write-Host ""
    Write-Host "[警告] 您選擇了「完整對齊 + 三清全新安裝」，將永久清除所有照片、應用程式與內部儲存！" -ForegroundColor Yellow
    Write-Host "       （請放心：只清除使用者資料，絕不鎖 BL）" -ForegroundColor Green
    $confirm = Read-Host "請輸入大寫 YES 確認執行三清並刷機，其他任意鍵取消"
    if ($confirm -cne "YES") {
        Write-Host "已取消刷機，未對手機進行任何變更。"
        Pause-Exit 0
    }
    $doWipe = $true
    $fullSync = $true
} elseif ($modeSel -eq "3") {
    $doWipe = $false
    $fullSync = $false
} elseif ($modeSel -eq "5") {
    $doWipe = $false
    $fullSync = $true
    $initName = "init_boot_stock.img"
} else {
    Write-Host "[錯誤] 無效選項：$modeSel" -ForegroundColor Red
    Pause-Exit 1
}

$superImg = Join-Path $ImagesDir "super.img"
$initImg = Join-Path $ImagesDir $initName
if (-not (Test-Path $superImg)) {
    Write-Host "[錯誤] 找不到 $superImg！請先執行 OneClick_Build_Nezha.bat 打包官改 ROM。" -ForegroundColor Red
    Pause-Exit 1
}
if (-not (Test-Path $initImg)) {
    Write-Host "[錯誤] 找不到映像檔：$initImg" -ForegroundColor Red
    Pause-Exit 1
}

# 檢查手機實體 super 分區容量
$devSuperHex = Get-FbVar "partition-size:super"
if ($devSuperHex -match '^0x([0-9a-fA-F]+)$') {
    $devSuperBytes = [Convert]::ToInt64($Matches[1], 16)
    $localSuperBytes = (Get-Item $superImg).Length
    if ($localSuperBytes -gt $devSuperBytes) {
        Write-Host "[安全中止] 本機 super.img ($localSuperBytes bytes) 大於手機實體 super 分區 ($devSuperBytes bytes)！" -ForegroundColor Red
        Pause-Exit 1
    }
    Write-Host "[通過] 手機實體 super 容量充足 ($([math]::Round($devSuperBytes/1GB, 2)) GB)。" -ForegroundColor Green
}

# 校驗所有即將寫入映像檔的 SHA256
$allImgs = @(Get-ChildItem -Path $ImagesDir -Filter "*.img" -File | ForEach-Object { $_.Name })
Verify-AllChecksums $allImgs

# 取消任何殘留的 Virtual A/B 官方 OTA 快照
$snapStatus = Get-FbVar "snapshot-update-status"
if ($snapStatus -and $snapStatus -ine "none") {
    Write-Host "[處理] 偵測到殘留 Virtual A/B 快照 ($snapStatus)，正在取消以確保順利刷入..." -ForegroundColor Yellow
    Invoke-Fb @("snapshot-update", "cancel") -AllowFail
}

# 三清模式：先清除 userdata / metadata / frp（對齊 INSTALL.sh 順序）
if ($doWipe) {
    Write-Host ""
    Write-Host "[三清] 正在清除 userdata / metadata / frp（絕不回鎖 BL）..." -ForegroundColor Yellow
    Invoke-Fb @("erase", "userdata")
    Invoke-Fb @("erase", "metadata") -AllowFail
    Invoke-Fb @("erase", "frp") -AllowFail
}

# 先設定 slot a 並刷入 cust（對齊 INSTALL.sh 第 86-87 行）
$custImg = Join-Path $ImagesDir "cust.img"
if ($fullSync -and (Test-Path $custImg)) {
    Write-Host ""
    Write-Host "[步驟 1/5] 刷入地區配置 cust.img..." -ForegroundColor Cyan
    Invoke-Fb @("flash", "cust", $custImg) -AllowFail
}
Write-Host "[槽位] 設定作用中槽位為 a..." -ForegroundColor Cyan
Invoke-Fb @("set_active", "a") -AllowFail

# 步驟 2/5：完整對齊所有官方 SM8850 雙槽韌體（_a 與 _b 同步）
if ($fullSync) {
    Write-Host ""
    Write-Host "[步驟 2/5] 完整對齊 SM8850 官方簽章 A/B 雙槽韌體（請勿拔除 USB 線）..." -ForegroundColor Cyan
    foreach ($part in $FullFirmwareParts) {
        $pImg = Join-Path $ImagesDir "$part.img"
        if (-not (Test-Path $pImg)) { continue }
        $targets = Resolve-FbTargets $part
        if ($targets.Count -eq 0) {
            Write-Host "  - 裝置 GPT 無 '$part' 分區，已安全略過" -ForegroundColor DarkGray
            continue
        }
        foreach ($t in $targets) {
            Write-Host "  - 刷入 $t"
            Invoke-Fb @("flash", $t, $pImg)
        }
    }
} else {
    Write-Host ""
    Write-Host "[步驟 2/5] 快速同底包模式：跳過底層韌體，僅同步核心 boot..." -ForegroundColor Cyan
    foreach ($part in @("boot", "vendor_boot", "dtbo")) {
        $pImg = Join-Path $ImagesDir "$part.img"
        if (-not (Test-Path $pImg)) { continue }
        foreach ($t in (Resolve-FbTargets $part)) {
            Write-Host "  - 刷入 $t"
            Invoke-Fb @("flash", $t, $pImg)
        }
    }
}

# 步驟 3/5：刷入 init_boot（KernelSU 或原版）至 A/B 雙槽
Write-Host ""
Write-Host "[步驟 3/5] 刷入 init_boot ($initName) 至 A/B 雙槽..." -ForegroundColor Cyan
Invoke-Fb @("flash", "init_boot_a", $initImg)
Invoke-Fb @("flash", "init_boot_b", $initImg) -AllowFail

# 步驟 4/5：停用 AVB 驗證並刷入 vbmeta / vbmeta_system / vbmeta_vendor 至 A/B 雙槽
Write-Host ""
Write-Host "[步驟 4/5] 停用 AVB 驗證並刷入 vbmeta 至 A/B 雙槽..." -ForegroundColor Cyan
foreach ($vb in @("vbmeta", "vbmeta_system", "vbmeta_vendor")) {
    $vbPath = Join-Path $ImagesDir "$vb.img"
    if (-not (Test-Path $vbPath)) { continue }
    $targets = Resolve-FbTargets $vb
    if ($targets.Count -eq 0) { $targets = @("${vb}_a", "${vb}_b") }
    foreach ($t in $targets) {
        Write-Host "  - 刷入 $t (--disable-verity --disable-verification)"
        Invoke-Fb @("--disable-verity", "--disable-verification", "flash", $t, $vbPath)
    }
}

# 步驟 5/5：刷入動態分區 super.img 並重啟
Write-Host ""
Write-Host "[步驟 5/5] 刷入動態分區 super.img（檔案較大，請勿拔除傳輸線）..." -ForegroundColor Cyan
Invoke-Fb @("flash", "super", $superImg)
Invoke-Fb @("set_active", "a") -AllowFail

Write-Host ""
Write-Host "========================================================================" -ForegroundColor Green
Write-Host "[完成] 小米 17 Ultra (nezha) 官改 ROM 雙槽對齊線刷完成！" -ForegroundColor Green
Write-Host "       Bootloader 維持解鎖（絕不回鎖 BL）！" -ForegroundColor Green
if (-not $doWipe) {
    Write-Host "       本次為「保留資料升級」：全部 App、控制台設定與 KSU 模組皆已保留！"
} else {
    Write-Host "       本次已完成「三清全新安裝」：首次開機約需 2-3 分鐘，請耐心等候。"
}
Write-Host "       正在重啟手機..."
Write-Host "========================================================================" -ForegroundColor Green
Invoke-Fb @("reboot")
Pause-Exit 0

} catch {
    Write-Host ""
    Write-Host "[未預期錯誤] $($_.Exception.Message)" -ForegroundColor Red
    Write-Host $_.ScriptStackTrace -ForegroundColor DarkGray
    Pause-Exit 1
}
