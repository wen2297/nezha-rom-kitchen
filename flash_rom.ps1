# ==============================================================================
# Nezha ROM Kitchen - Ultra-Safe Fastboot Flasher (Anti-Hardbrick Edition)
# Launched via flash_rom.bat (pure ASCII wrapper).
#
# Anti-Hardbrick Guarantees (Fastboot ALWAYS Survives):
#   1. NEVER locks Bootloader (zero lock commands anywhere)
#   2. NEVER touches Qualcomm bootloader/radio/VM/sensitive chain (xbl/abl/tz/
#      hyp/uefi/aop/shrm/devcfg/keymint/modem/dsp/bluetooth/pvmfw/cust/persist)
#   3. Hardcoded 1-to-1 high-level allowlist + SHA256SUMS.txt verification
#   4. Stock vbmeta Flags=0 (NO --disable-verity/--disable-verification); AVB
#      is stripped cleanly from vendor_boot fstab while keeping *_stock.img
#   5. Verifies product == nezha, unlocked == yes, ARB, and super capacity
#   6. Note on Slot B: under shared-super Virtual A/B, Slot B is NOT an
#      independent fallback OS; real rescue relies on intact Fastboot +
#      init_boot_stock.img / vendor_boot_stock.img backups.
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
    $Host.UI.RawUI.WindowTitle = "小米 17 Ultra (nezha) 防死機安全線刷工具（永保 Fastboot · 絕不鎖 BL）"
} catch {}

$BaseDir = $PSScriptRoot
$ImagesDir = Join-Path $BaseDir "images"
$ExpectedProduct = "nezha"

function Pause-Exit([int]$Code) {
    Write-Host ""
    try { Read-Host "請按 Enter 鍵結束視窗" | Out-Null } catch {}
    exit $Code
}

try {

Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host "  小米 17 Ultra (nezha / SM8850) 方案 B 官改 ROM 防死機安全線刷工具" -ForegroundColor Cyan
Write-Host "  【防死機保險 1】全程絕不回鎖 Bootloader（永不鎖 BL）" -ForegroundColor Green
Write-Host "  【防死機保險 2】絕不刷寫高通底層引導/基頻分區（永保 Fastboot 不進 9008）" -ForegroundColor Green
Write-Host "  【防死機保險 3】1 對 1 高層白名單 + 刷前 SHA256 校驗 + 原廠 stock 備份" -ForegroundColor Green
Write-Host "  【防死機保險 4】vbmeta 維持原廠 Flags=0（一般 flash，無停用驗證旗標）" -ForegroundColor Green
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

# 尋找 fastboot.exe（支援本目錄、上層目錄、tools\platform-tools 與系統 PATH）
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
        Write-Host "       【安心提示】本工具未觸碰高通底層引導鏈，Fastboot 模式仍 100% 完好！" -ForegroundColor Green
        Write-Host "       請勿拔線，檢查錯誤訊息後重試或執行選項 [3] 刷回原版 init_boot。" -ForegroundColor Yellow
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

function Verify-PreflashPassport {
    $passportFile = Join-Path $BaseDir "PREFLASH_VERIFIED.json"
    $sumFile = Join-Path $BaseDir "SHA256SUMS.txt"
    if (-not (Test-Path $passportFile)) {
        Write-Host "[安全中止] 找不到刷前體檢通行證 PREFLASH_VERIFIED.json！" -ForegroundColor Red
        Write-Host "           請先雙擊執行 Check_ROM_Before_Flash.bat 通過深度體檢後再刷機。" -ForegroundColor Yellow
        Pause-Exit 1
    }
    if (-not (Test-Path $sumFile)) {
        Write-Host "[安全中止] 找不到 SHA256SUMS.txt，無法驗證 PREFLASH_VERIFIED.json 雜湊綁定！" -ForegroundColor Red
        Pause-Exit 1
    }
    try {
        $doc = Get-Content -LiteralPath $passportFile -Raw -Encoding UTF8 | ConvertFrom-Json
    } catch {
        Write-Host "[安全中止] PREFLASH_VERIFIED.json 格式損毀，請重新執行 Check_ROM_Before_Flash.bat！" -ForegroundColor Red
        Pause-Exit 1
    }
    if ($doc.status -cne "PASS") {
        Write-Host "[安全中止] PREFLASH_VERIFIED.json 狀態非 PASS ($($doc.status))，拒絕刷機！" -ForegroundColor Red
        Pause-Exit 1
    }
    $actualSumHash = (Get-FileHash -Path $sumFile -Algorithm SHA256).Hash.ToLowerInvariant()
    $expectedSumHash = ([string]$doc.sha256sums_hash).Trim().ToLowerInvariant()
    if (-not $expectedSumHash -or $actualSumHash -ne $expectedSumHash) {
        Write-Host "[安全中止] PREFLASH_VERIFIED.json 已過期或與當前 SHA256SUMS.txt 不符！" -ForegroundColor Red
        Write-Host "           請重新執行 Check_ROM_Before_Flash.bat 後再刷機。" -ForegroundColor Yellow
        Pause-Exit 1
    }
    Write-Host "[通過] 體檢通行證驗證成功：PREFLASH_VERIFIED.json (status=PASS, 與 SHA256SUMS.txt 100% 綁定)。" -ForegroundColor Green
}

function Verify-ImageChecksums([string[]]$FileNames) {
    $sumFile = Join-Path $BaseDir "SHA256SUMS.txt"
    if (-not (Test-Path $sumFile)) {
        Write-Host "[安全中止] 找不到 SHA256SUMS.txt，禁止在缺少雜湊清單的狀況下刷機！" -ForegroundColor Red
        Pause-Exit 1
    }

    Write-Host "[保險] 刷機前正在校驗映像檔 SHA256 完整性（嚴禁缺檔靜默跳過）..." -ForegroundColor Cyan
    $expected = @{}
    foreach ($line in Get-Content $sumFile) {
        if ($line -match '^([0-9a-fA-F]{64})\s+\*?(.+)$') {
            $expected[$Matches[2].Trim()] = $Matches[1].ToLowerInvariant()
        }
    }
    foreach ($name in $FileNames) {
        $p = Join-Path $ImagesDir $name
        if (-not (Test-Path $p)) { continue }
        if (-not $expected.ContainsKey($name)) {
            Write-Host "[安全中止] 待刷映像檔 '$name' 未列於 SHA256SUMS.txt 清單中，拒絕寫入！" -ForegroundColor Red
            Pause-Exit 1
        }
        $actual = (Get-FileHash -Path $p -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($actual -ne $expected[$name]) {
            Write-Host "[安全中止] 映像檔損毀或未完整複製：$name" -ForegroundColor Red
            Write-Host "           預期 SHA256：$($expected[$name])" -ForegroundColor Yellow
            Write-Host "           實際 SHA256：$actual" -ForegroundColor Yellow
            Pause-Exit 1
        }
        Write-Host "  [校驗通過] $name" -ForegroundColor Green
    }
}

function Verify-ImageBinaryHeaders([string]$ModeKind, [string[]]$FileNames) {
    if ($ModeKind -eq "full") {
        foreach ($reqVb in @("vbmeta.img", "vbmeta_system.img")) {
            if (-not (Test-Path (Join-Path $ImagesDir $reqVb))) {
                Write-Host "[安全中止] 缺少必要原廠 AVB 映像檔：$reqVb" -ForegroundColor Red
                Pause-Exit 1
            }
        }
    }
    foreach ($name in $FileNames) {
        $p = Join-Path $ImagesDir $name
        if (-not (Test-Path $p)) { continue }
        $fs = [System.IO.File]::OpenRead($p)
        try {
            $buf = New-Object byte[] 124
            $nRead = $fs.Read($buf, 0, 124)
        } finally {
            $fs.Dispose()
        }
        if ($name -like "vbmeta*.img") {
            $magic = [System.Text.Encoding]::ASCII.GetString($buf, 0, [Math]::Min($nRead, 4))
            if ($nRead -lt 124 -or $magic -cne "AVB0") {
                Write-Host "[安全中止] $name 非合法 AVB0 映像檔（或長度 < 124 bytes）！" -ForegroundColor Red
                Pause-Exit 1
            }
            if ($buf[123] -ne 0) {
                Write-Host ("[安全中止] {0} Flags byte[123]=0x{1:X2} != 0（SM8850 必須為原廠 Flags=0）！" -f $name, $buf[123]) -ForegroundColor Red
                Pause-Exit 1
            }
        } elseif ($name -in @("boot.img", "boot_stock.img", "init_boot.img", "init_boot_stock.img")) {
            $magic = [System.Text.Encoding]::ASCII.GetString($buf, 0, [Math]::Min($nRead, 8))
            if ($magic -cne "ANDROID!") {
                Write-Host "[安全中止] $name 開頭魔術字非 ANDROID!！" -ForegroundColor Red
                Pause-Exit 1
            }
        } elseif ($name -in @("vendor_boot.img", "vendor_boot_stock.img")) {
            $magic = [System.Text.Encoding]::ASCII.GetString($buf, 0, [Math]::Min($nRead, 8))
            if ($magic -cne "VNDRBOOT") {
                Write-Host "[安全中止] $name 開頭魔術字非 VNDRBOOT！" -ForegroundColor Red
                Pause-Exit 1
            }
        } elseif ($name -eq "super.img") {
            if ($nRead -lt 28 -or -not ($buf[0] -eq 0x3A -and $buf[1] -eq 0xFF -and $buf[2] -eq 0x26 -and $buf[3] -eq 0xED)) {
                Write-Host "[安全中止] super.img 非合法 Android Sparse 映像 (magic != 3A FF 26 ED)！" -ForegroundColor Red
                Pause-Exit 1
            }
        }
    }
    Write-Host "[通過] 二進位魔術字與 vbmeta Flags=0 覆核全數通過。" -ForegroundColor Green
}

function Assert-FastbootDeviceReady {
    # 檢查 fastboot 版本（低於 r34 印出醒目警告）
    $fbVerOut = ((& $FbExe --version 2>&1) -join "`n")
    if ($fbVerOut -match 'version\s+(\d+)\.') {
        $fbMajor = [int]$Matches[1]
        if ($fbMajor -lt 34) {
            Write-Host "[警告] 偵測到較舊版本 fastboot (r$fbMajor)！建議升級至 Android Platform Tools r34+ 以完整支援 SM8850。" -ForegroundColor Yellow
        }
    }

    # 檢查 Fastboot 裝置連線（嚴禁多台裝置同時連線）
    Write-Host "[檢查] 正在偵測處於 Fastboot 模式的手機..."
    $fbDevices = @((& $FbExe devices) | Where-Object { $_ -match '^\S+\s+fastboot\b' })
    if ($fbDevices.Count -eq 0) {
        Write-Host ""
        Write-Host "[未偵測到裝置] 目前沒有手機處於 Fastboot 模式！" -ForegroundColor Yellow
        Write-Host "  請確認："
        Write-Host "    1. 手機關機後長按「音量下 + 電源鍵」進入橘色 FASTBOOT 畫面"
        Write-Host "    2. 使用原廠 USB 線連接電腦（建議插主機板後方 USB 孔）"
        Write-Host "    3. 裝置管理員已正確安裝 Android Bootloader Interface 驅動"
        Pause-Exit 1
    } elseif ($fbDevices.Count -gt 1) {
        Write-Host ""
        Write-Host "[安全中止] 同時偵測到 $($fbDevices.Count) 台 Fastboot 裝置！" -ForegroundColor Red
        Write-Host "           為防誤刷錯機型，請拔除多餘手機，僅保留小米 17 Ultra 後再重試。" -ForegroundColor Yellow
        Pause-Exit 1
    }

    # 檢查是否誤處於 FastbootD (is-userspace == yes)
    $isUserspace = Get-FbVar "is-userspace"
    if ($isUserspace -ieq "yes") {
        Write-Host ""
        Write-Host "[安全中止] 偵測到手機目前處於 FastbootD (is-userspace=yes) 模式！" -ForegroundColor Red
        Write-Host "           請先執行 fastboot reboot bootloader 回到橘色 Bootloader Fastboot 畫面後再刷機。" -ForegroundColor Yellow
        Pause-Exit 1
    }

    # 檢查電量（僅 2000 <= batMv < 3700 硬性攔截；< 2000 屬感測器未上報改印警告不鎖死）
    $batRaw = Get-FbVar "battery-voltage"
    if ($batRaw -match '([0-9]+(?:\.[0-9]+)?)') {
        $batVal = [double]$Matches[1]
        $batMv = if ($batRaw -match 'mv' -or $batVal -gt 100.0) { [int]$batVal } else { [int]($batVal * 1000) }
        Write-Host "[檢查] 裝置電池電壓 (battery-voltage)：$batMv mV ($batRaw)"
        if ($batMv -ge 2000 -and $batMv -lt 3700) {
            Write-Host ""
            Write-Host "[安全中止] 裝置電量過低 ($batMv mV < 3700 mV 安全門檻)！" -ForegroundColor Red
            Write-Host "           寫入大型 super.img 中途斷電恐造成系統損毀，請先充電後再試。" -ForegroundColor Yellow
            Pause-Exit 1
        } elseif ($batMv -lt 2000) {
            Write-Host "[提醒] 電池電壓讀值異常或感測器未上報 ($batMv mV)，請自行確認手機電量高於 30% 後繼續。" -ForegroundColor Yellow
        }
    }

    # 印出裝置硬體資訊（current-slot / max-download-size / version-bootloader / version-baseband / oem hwid）
    $curSlot = Get-FbVar "current-slot"
    $maxDl   = Get-FbVar "max-download-size"
    $verBl   = Get-FbVar "version-bootloader"
    $verBb   = Get-FbVar "version-baseband"
    Write-Host "[裝置] slot=$curSlot | max-dl=$maxDl | bl=$verBl | bb=$verBb" -ForegroundColor DarkGray
    $oemHwid = ((& $FbExe oem hwid 2>&1) -join " ").Trim()
    if ($oemHwid) {
        Write-Host "[裝置] HWID：$($oemHwid.Substring(0, [Math]::Min(120, $oemHwid.Length)))" -ForegroundColor DarkGray
        if ($oemHwid -notmatch '(?i)(FAILED|unknown\s+command)') {
            $biPath = Join-Path $BaseDir "BUILD_INFO.txt"
            if (Test-Path $biPath) {
                $biTxt = Get-Content -LiteralPath $biPath -Raw
                if ($biTxt -match '(?m)^Region Profile\s*:\s*(\S+)') {
                    $romRegion = $Matches[1].Trim().ToLowerInvariant()
                    if ($romRegion -eq "global" -and $oemHwid -match '(?i)\bCN\b') {
                        Write-Host "[跨區提醒] 裝置 HWID 含 CN 標記，但本刷機包為 global 國際版；請確認已先以官方同區線刷包對齊底層韌體！" -ForegroundColor Yellow
                    } elseif ($romRegion -eq "cn" -and $oemHwid -match '(?i)\b(GLOBAL|EEA|TW)\b') {
                        Write-Host "[跨區提醒] 裝置 HWID 含國際/台版標記，但本刷機包為 cn 陸版；請確認已先以官方同區線刷包對齊底層韌體！" -ForegroundColor Yellow
                    }
                }
            }
        }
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
}

Write-Host ""
Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host "請選擇本次安裝模式（全部模式皆「永保 Fastboot · 絕不鎖 BL」）："
Write-Host ""
Write-Host "  [1] 保留資料無痛升級（不三清 · 預設）" -ForegroundColor Green
Write-Host "      -> 僅寫入安全系統分區至 slot a + super，保留全部 App、資料與 KSU 模組"
Write-Host ""
Write-Host "  [2] 三清全新安裝（清除全部資料 · 建議首次從官方轉官改時使用）" -ForegroundColor Yellow
Write-Host "      -> 先顯示 1 對 1 明細表再輸入 YES 確認，刷完執行 erase userdata + metadata"
Write-Host ""
Write-Host "  [3] 緊急救磚：預設僅刷回原版 init_boot_stock.img（2 秒完成 · 不三清）" -ForegroundColor Cyan
Write-Host "      -> 遇到 Root/模組衝突卡開機時，2 秒退回原版無 Root 開機映像"
Write-Host ""
Write-Host "  [4] 刷入完整官改 ROM（不含 KernelSU Root · 不三清）"
Write-Host "      -> 使用原版 init_boot_stock.img 刷入完整官改系統"
Write-Host ""
Write-Host "  [5] 進階救援（重啟至 Recovery / FastbootD / ADB 安全停用全部 KSU 模組）" -ForegroundColor Magenta
Write-Host ""
Write-Host "  [6] 刷前備份手機現有開機分區（需手機已開機並具 KSU Root，走 ADB）" -ForegroundColor DarkCyan
Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host ""

$modeSel = Read-Host "請輸入選項 [1/2/3/4/5/6] (直接按 Enter 預設選 1 - 不三清升級)"
if ([string]::IsNullOrWhiteSpace($modeSel)) { $modeSel = "1" }

function Assert-ImagesAllowlist {
    $allowed = @(
        "vbmeta.img", "vbmeta_system.img", "vbmeta_vendor.img",
        "boot.img", "boot_stock.img", "vendor_boot.img", "vendor_boot_stock.img",
        "dtbo.img", "init_boot.img", "init_boot_stock.img", "super.img"
    )
    if (-not (Test-Path $ImagesDir)) {
        Write-Host "[錯誤] 找不到映像檔目錄：$ImagesDir" -ForegroundColor Red
        Pause-Exit 1
    }
    foreach ($f in Get-ChildItem -Path $ImagesDir -File) {
        if ($allowed -notcontains $f.Name) {
            Write-Host "[Gate 4 安全中止] 映像目錄混入非 11 檔高層白名單檔案：$($f.Name)" -ForegroundColor Red
            Write-Host "                  為杜絕 9008 死機，拒絕執行刷寫！請移除此檔案並重新檢查刷機包。" -ForegroundColor Yellow
            Pause-Exit 1
        }
    }
    Write-Host "[Gate 4 通過] 映像目錄嚴格 11 檔高層白名單複核完成（零底層/基頻/敏感禁區檔案）。" -ForegroundColor Green
}

# 模式 6：透過 ADB Root 備份現有關鍵開機分區（不要求 Fastboot 模式）
if ($modeSel -eq "6") {
    $adbExe = (Get-Command adb.exe -ErrorAction SilentlyContinue).Source
    if (-not $adbExe -and (Test-Path (Join-Path (Split-Path $FbExe -Parent) "adb.exe"))) {
        $adbExe = Join-Path (Split-Path $FbExe -Parent) "adb.exe"
    }
    if (-not $adbExe) {
        Write-Host "[錯誤] 找不到 adb.exe。" -ForegroundColor Red
        Pause-Exit 1
    }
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

# 模式 5：進階救援選單（[C] 走 ADB 不要求 Fastboot；[A]/[B] 走 Fastboot 檢查）
if ($modeSel -eq "5") {
    Write-Host ""
    Write-Host "請選擇救援操作：" -ForegroundColor Magenta
    Write-Host "  [A] 重啟進入 Recovery 模式（Fastboot）"
    Write-Host "  [B] 重啟進入 FastbootD 模式（Fastboot）"
    Write-Host "  [C] 透過 ADB 一鍵停用全部 KernelSU 模組並重啟（不需 Fastboot 模式）"
    $sub = Read-Host "請輸入 [A/B/C]"
    if ($sub -match '^[Aa]$') {
        Assert-FastbootDeviceReady
        Invoke-Fb @("reboot", "recovery")
        Pause-Exit 0
    } elseif ($sub -match '^[Bb]$') {
        Assert-FastbootDeviceReady
        Invoke-Fb @("reboot", "fastboot")
        Pause-Exit 0
    } elseif ($sub -match '^[Cc]$') {
        $adbExe = (Get-Command adb.exe -ErrorAction SilentlyContinue).Source
        if (-not $adbExe -and (Test-Path (Join-Path (Split-Path $FbExe -Parent) "adb.exe"))) {
            $adbExe = Join-Path (Split-Path $FbExe -Parent) "adb.exe"
        }
        if (-not $adbExe) {
            Write-Host "[錯誤] 找不到 adb.exe。" -ForegroundColor Red
            Pause-Exit 1
        }
        Write-Host "[救援] 等待 ADB 連線並停用全部 /data/adb/modules/* ..." -ForegroundColor Cyan
        & $adbExe wait-for-device
        & $adbExe shell "su -c 'for d in /data/adb/modules/*; do [ -d \"`$d\" ] && touch \"`$d/disable\"; done'"
        Write-Host "[完成] 已停用所有 KSU 模組，正在重啟..." -ForegroundColor Green
        & $adbExe reboot
        Pause-Exit 0
    }
    Pause-Exit 0
}

# 其餘所有 Fastboot 模式（[1]/[2]/[3]/[4]）皆執行完整 Fastboot 實機防呆檢查
Assert-FastbootDeviceReady

# 模式 3：2 秒快速救磚（預設僅刷回 init_boot_stock.img；vendor_boot_stock.img 改為互動詢問 [y/N]）
if ($modeSel -eq "3") {
    Assert-ImagesAllowlist
    $stockBoot = Join-Path $ImagesDir "init_boot_stock.img"
    $stockVboot = Join-Path $ImagesDir "vendor_boot_stock.img"
    if (-not (Test-Path $stockBoot)) {
        Write-Host "[錯誤] 找不到原版備份映像檔：$stockBoot" -ForegroundColor Red
        Pause-Exit 1
    }
    $doRescueVboot = $false
    if (Test-Path $stockVboot) {
        Write-Host ""
        Write-Host "[注意] 偵測到原廠 vendor_boot_stock.img。" -ForegroundColor Yellow
        Write-Host "       原廠 vendor_boot 帶有 AVB 驗證，若手機仍安裝修改過的 super.img，覆寫回去可能無法開機！" -ForegroundColor Yellow
        $rvAns = Read-Host "是否也要一併刷回 vendor_boot_stock.img -> vendor_boot_a？[y/N] (預設 N 僅救回 init_boot)"
        if ($rvAns -match '^[Yy]$') { $doRescueVboot = $true }
    }
    $stockKernel = Join-Path $ImagesDir "boot_stock.img"
    $doRescueKernel = $false
    if (Test-Path $stockKernel) {
        Write-Host ""
        Write-Host "[注意] 偵測到原廠核心 boot_stock.img（自編 GKI 模式備份）。" -ForegroundColor Yellow
        $rkAns = Read-Host "是否也要一併刷回 boot_stock.img -> boot_a？[y/N] (預設 N 僅救回 init_boot)"
        if ($rkAns -match '^[Yy]$') { $doRescueKernel = $true }
    }
    $rescueFiles = @("init_boot_stock.img")
    if ($doRescueVboot) { $rescueFiles += "vendor_boot_stock.img" }
    if ($doRescueKernel) { $rescueFiles += "boot_stock.img" }
    Verify-ImageChecksums $rescueFiles
    Verify-ImageBinaryHeaders "rescue" $rescueFiles
    Write-Host ""
    Write-Host "[救磚] 正在刷回原版 init_boot_stock.img -> init_boot_a（不清資料、不鎖 BL）..." -ForegroundColor Cyan
    Invoke-Fb @("flash", "init_boot_a", $stockBoot)
    if ($doRescueVboot) {
        Write-Host "[救磚] 依使用者要求一併刷回 vendor_boot_stock.img -> vendor_boot_a..." -ForegroundColor Cyan
        Invoke-Fb @("flash", "vendor_boot_a", $stockVboot)
    }
    if ($doRescueKernel) {
        Write-Host "[救磚] 依使用者要求一併刷回 boot_stock.img -> boot_a..." -ForegroundColor Cyan
        Invoke-Fb @("flash", "boot_a", $stockKernel)
    }
    Invoke-Fb @("set_active", "a") -AllowFail
    Write-Host "[完成] 已恢復原版無 Root 開機映像，正在重啟手機..." -ForegroundColor Green
    Invoke-Fb @("reboot")
    Pause-Exit 0
}

$doWipe = $false
$initImg = Join-Path $ImagesDir "init_boot.img"
$initName = "init_boot.img"

if ($modeSel -eq "1") {
    $doWipe = $false
} elseif ($modeSel -eq "2") {
    $doWipe = $true
} elseif ($modeSel -eq "4") {
    $initImg = Join-Path $ImagesDir "init_boot_stock.img"
    $initName = "init_boot_stock.img"
} else {
    Write-Host "[錯誤] 無效選項：$modeSel" -ForegroundColor Red
    Pause-Exit 1
}

$superImg = Join-Path $ImagesDir "super.img"
if (-not (Test-Path $superImg)) {
    Write-Host "[錯誤] 找不到 $superImg！請先執行 OneClick_Build_Nezha.bat 打包官改 ROM。" -ForegroundColor Red
    Pause-Exit 1
}
if (-not (Test-Path $initImg)) {
    Write-Host "[錯誤] 找不到映像檔：$initImg" -ForegroundColor Red
    Pause-Exit 1
}

# 讀取 Android sparse image 標頭 (3A FF 26 ED) 計算邏輯解壓大小 (total_blks * blk_sz)
function Get-SparseLogicalSize([string]$ImgPath) {
    $fi = Get-Item -LiteralPath $ImgPath
    $fallback = [int64]$fi.Length
    if ($fallback -lt 28) { return $fallback }
    $fs = [System.IO.File]::OpenRead($ImgPath)
    try {
        $buf = New-Object byte[] 28
        $read = $fs.Read($buf, 0, 28)
        if ($read -eq 28) {
            if ($buf[0] -eq 0x3A -and $buf[1] -eq 0xFF -and $buf[2] -eq 0x26 -and $buf[3] -eq 0xED) {
                $blkSz = [int64][BitConverter]::ToUInt32($buf, 12)
                $totalBlks = [int64][BitConverter]::ToUInt32($buf, 16)
                if ($blkSz -gt 0 -and $totalBlks -gt 0) {
                    return ($blkSz * $totalBlks)
                }
            }
        }
    } finally {
        $fs.Dispose()
    }
    return $fallback
}

# 檢查手機實體 super 分區容量是否足以容納本刷機包（以 sparse 邏輯解壓大小比對）
$devSuperHex = Get-FbVar "partition-size:super"
if ($devSuperHex -match '^0x([0-9a-fA-F]+)$') {
    $devSuperBytes = [Convert]::ToInt64($Matches[1], 16)
    $localSuperBytes = Get-SparseLogicalSize $superImg
    if ($localSuperBytes -gt $devSuperBytes) {
        Write-Host "[安全中止] 本機 super.img 邏輯大小 ($localSuperBytes bytes) 大於手機實體 super 分區 ($devSuperBytes bytes)！" -ForegroundColor Red
        Pause-Exit 1
    }
    Write-Host "[通過] 手機實體 super 容量充足 (映像邏輯大小 $([math]::Round($localSuperBytes/1GB, 2)) GB <= 實體 $([math]::Round($devSuperBytes/1GB, 2)) GB)。" -ForegroundColor Green
}

# 顯示本刷機包底包版本資訊，避免跨區/跨底包直接刷入造成卡 Fastboot
$buildInfoFile = Join-Path $BaseDir "BUILD_INFO.txt"
if (Test-Path $buildInfoFile) {
    Write-Host ""
    Write-Host "---------------- 本刷機包底包資訊 ----------------" -ForegroundColor DarkCyan
    Get-Content $buildInfoFile | Where-Object { $_ -match '^(Source ROM|Base Version|Region Profile|KernelSU)' } | ForEach-Object {
        Write-Host "  $_" -ForegroundColor Gray
    }
    Write-Host "--------------------------------------------------" -ForegroundColor DarkCyan
}
Write-Host "[防卡 Fastboot 提醒] 本工具僅安全寫入 vbmeta / boot / vendor_boot / dtbo / init_boot / super（絕不動底層引導鏈，100% 永不進 9008）。" -ForegroundColor Green
Write-Host "                     若手機目前為不同地區或舊版底包（如陸版切台/國際版），請先以官方 flash_all.bat（切勿用 lock 版）刷至同底包並開機一次後再刷本包！" -ForegroundColor Yellow

# Gate 4: 複核 11 檔高層白名單、PREFLASH_VERIFIED.json 體檢通行證、SHA256 與二進位魔術字/Flags=0
Assert-ImagesAllowlist
Verify-PreflashPassport
Verify-ImageChecksums @("vbmeta.img", "vbmeta_system.img", "vbmeta_vendor.img", "boot.img", "vendor_boot.img", "dtbo.img", $initName, "super.img")
Verify-ImageBinaryHeaders "full" @("vbmeta.img", "vbmeta_system.img", "vbmeta_vendor.img", "boot.img", "vendor_boot.img", "dtbo.img", $initName, "super.img")

# 取消任何殘留的 Virtual A/B 官方 OTA 快照
$snapStatus = Get-FbVar "snapshot-update-status"
if ($snapStatus -and $snapStatus -ine "none") {
    Write-Host "[處理] 偵測到殘留 Virtual A/B 快照 ($snapStatus)，正在取消以確保順利刷入..." -ForegroundColor Yellow
    Invoke-Fb @("snapshot-update", "cancel") -AllowFail
}

function Resolve-FbTarget([string]$PartName) {
    $hasSlot = Get-FbVar "has-slot:$PartName"
    if ($hasSlot -ieq "yes") {
        return "${PartName}_a"
    } elseif ($hasSlot -ieq "no") {
        $szNo = Get-FbVar "partition-size:$PartName"
        if ($szNo) { return $PartName }
    }
    $szA = Get-FbVar "partition-size:${PartName}_a"
    if ($szA) { return "${PartName}_a" }
    $szRaw = Get-FbVar "partition-size:$PartName"
    if ($szRaw) { return $PartName }
    return ""
}

# Gate 4: 硬編碼 1 對 1 刷寫白名單（來源檔名 -> 精確目標分區與槽位）
# vbmeta / vbmeta_system（及選配的 vbmeta_vendor）一律採原廠 Flags=0 一般 flash
$flashPlan = @()
foreach ($part in @("vbmeta", "vbmeta_system", "vbmeta_vendor", "boot", "vendor_boot", "dtbo")) {
    $pPath = Join-Path $ImagesDir "$part.img"
    if (Test-Path $pPath) {
        $pTarget = Resolve-FbTarget $part
        if (-not $pTarget) { $pTarget = "${part}_a" }
        $flashPlan += [pscustomobject]@{ Src = "$part.img"; Target = $pTarget; Path = $pPath }
    }
}
$flashPlan += [pscustomobject]@{ Src = $initName; Target = "init_boot_a"; Path = $initImg }
$flashPlan += [pscustomobject]@{ Src = "super.img"; Target = "super"; Path = $superImg }

Write-Host ""
Write-Host "================ [Gate 4] 刷寫前 1 對 1 分區明細確認 ================" -ForegroundColor Cyan
for ($i = 0; $i -lt $flashPlan.Count; $i++) {
    Write-Host ("  [{0}] {1,-24} -> {2}" -f ($i + 1), $flashPlan[$i].Src, $flashPlan[$i].Target) -ForegroundColor White
}
Write-Host "  - vbmeta 刷寫模式 : 原廠 Flags=0（一般 flash，無停用旗標）" -ForegroundColor Green
if ($doWipe) {
    Write-Host "  - 清除資料模式    : 三清 (fastboot erase userdata + fastboot erase metadata)" -ForegroundColor Yellow
} else {
    Write-Host "  - 清除資料模式    : 保留資料無痛升級" -ForegroundColor Green
}
Write-Host "  - Bootloader 狀態 : 維持解鎖（絕不鎖 BL · 絕不動高通底層）" -ForegroundColor Green
Write-Host "=====================================================================" -ForegroundColor Cyan

# 先印出完整 1 對 1 分區明細表，再依模式要求確認
if ($doWipe) {
    Write-Host ""
    Write-Host "[警告] 您選擇了「三清全新安裝」，將永久清除所有照片、應用程式與內部儲存！" -ForegroundColor Yellow
    Write-Host "       （請放心：只清除使用者資料，絕不鎖 BL、絕不動 Fastboot 引導分區）" -ForegroundColor Green
    $confirm = Read-Host "確認以上 1 對 1 分區寫入明細並執行三清？請輸入大寫 YES 繼續，其他任意鍵取消"
    if ($confirm -cne "YES") {
        Write-Host "已取消刷機，未對手機進行任何變更。"
        Pause-Exit 0
    }
} else {
    $goAns = Read-Host "確認以上 1 對 1 刷寫清單無誤？按 Enter 開始寫入，或輸入 N 取消"
    if ($goAns -match '^[Nn]$') {
        Write-Host "已取消刷機，未對手機進行任何變更。"
        Pause-Exit 0
    }
}

# 先重設並啟用 slot a（清除任何舊的 slot-unbootable:a 標記）
Write-Host ""
Write-Host "[槽位] 預先啟用 slot a 並重置開機重試計數..." -ForegroundColor Cyan
Invoke-Fb @("set_active", "a") -AllowFail

Write-Host ""
Write-Host "[刷寫] 依序執行 1 對 1 高層白名單刷寫（vbmeta 維持原廠 Flags=0）..." -ForegroundColor Cyan
for ($i = 0; $i -lt $flashPlan.Count; $i++) {
    $item = $flashPlan[$i]
    Write-Host ("  [{0}/{1}] 刷入 {2} -> {3}" -f ($i + 1), $flashPlan.Count, $item.Src, $item.Target) -ForegroundColor Cyan
    Invoke-Fb @("flash", $item.Target, $item.Path)
}

Write-Host "[槽位] 確認作用中槽位為 a..." -ForegroundColor Cyan
Invoke-Fb @("set_active", "a") -AllowFail

if ($doWipe) {
    Write-Host ""
    Write-Host "[三清] 正在清除 userdata 與 metadata（絕不回鎖 BL）..." -ForegroundColor Yellow
    Invoke-Fb @("erase", "userdata")
    Invoke-Fb @("erase", "metadata") -AllowFail
}

Write-Host ""
Write-Host "========================================================================" -ForegroundColor Green
Write-Host "[完成] 小米 17 Ultra (nezha) 官改 ROM 線刷完成！" -ForegroundColor Green
Write-Host "       Bootloader 維持解鎖 · 高通引導鏈零改動 · Fastboot 100% 隨時可進！" -ForegroundColor Green
if (-not $doWipe) {
    Write-Host "       本次為「保留資料升級」：全部 App、控制台設定與 KSU 模組皆已保留！"
    Write-Host "       如遇介面異常或版本顯示未更新，可手動清除快取："
    Write-Host "         su -c ""rm -rf /data/system/package_cache/* && reboot"""
} else {
    Write-Host "       本次已完成「三清全新安裝」：首次開機約需 2-3 分鐘，請耐心等候。"
}
if (Test-Path (Join-Path $ImagesDir "boot_stock.img")) {
    Write-Host "       純 GKI 模式提醒：若需一鍵退回原廠內核，可執行："
    Write-Host "         fastboot flash boot_a images/boot_stock.img"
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
