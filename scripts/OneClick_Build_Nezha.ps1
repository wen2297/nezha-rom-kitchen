# ==============================================================================
# Nezha ROM Kitchen - Windows One-Click Build Driver (PowerShell)
# Launched via OneClick_Build_Nezha.bat (pure ASCII wrapper) to avoid cmd.exe
# UTF-8 chcp 65001 byte-seek bugs and negative ERRORLEVEL (-1) pitfalls.
# ==============================================================================
param(
    [string]$RomPath = ""
)

$ErrorActionPreference = "Continue"
try {
    [Console]::InputEncoding  = [System.Text.UTF8Encoding]::new($false)
    [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
} catch {}
try {
    $Host.UI.RawUI.WindowTitle = "小米 17 Ultra (nezha) 方案 B 一鍵官改 ROM 工具"
} catch {}

$RepoWin = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$InputDir = Join-Path $RepoWin "input"
if (-not (Test-Path $InputDir)) {
    New-Item -ItemType Directory -Path $InputDir -Force | Out-Null
}

function Pause-Exit([int]$Code) {
    Write-Host ""
    Read-Host "請按 Enter 鍵結束視窗" | Out-Null
    exit $Code
}

Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host "  小米 17 Ultra (nezha / SM8850) 方案 B 官改 ROM 一鍵自動優化工具" -ForegroundColor Cyan
Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host ""
Write-Host "  使用方式："
Write-Host "    方式 A：直接將官方 .tgz 線刷包或 .zip 卡刷包拖曳到 OneClick_Build_Nezha.bat 上"
Write-Host "    方式 B：將官方 ROM 放入 input\ 資料夾後，雙擊 OneClick_Build_Nezha.bat"
Write-Host ""

# ------------------------------------------------------------------------------
# 1. 偵測官方 ROM 底包
# ------------------------------------------------------------------------------
$RomWin = $RomPath.Trim().Trim('"')

if ([string]::IsNullOrWhiteSpace($RomWin)) {
    # 支援直接把 images\ 或 super.img 倒進 input\，也支援任意名稱的子資料夾
    if ((Test-Path (Join-Path $InputDir "images\super.img")) -or (Test-Path (Join-Path $InputDir "super.img"))) {
        $RomWin = $InputDir
        Write-Host "[偵測] 已於 input\ 直接找到解壓後的官方 ROM（不限資料夾名稱，免重解壓！）：" -ForegroundColor Green
        Write-Host "       $RomWin"
        Write-Host ""
    }
}

if ([string]::IsNullOrWhiteSpace($RomWin)) {
    $fileCands = @(
        Get-ChildItem -Path $InputDir -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match '\.(tgz|tar\.gz|zip|bin)$' }
    )
    $dirCands = @(
        Get-ChildItem -Path $InputDir -Directory -ErrorAction SilentlyContinue |
        Where-Object {
            (Test-Path (Join-Path $_.FullName "images\super.img")) -or
            (Test-Path (Join-Path $_.FullName "super.img")) -or
            (@(Get-ChildItem -Path $_.FullName -Directory -ErrorAction SilentlyContinue |
               Where-Object { Test-Path (Join-Path $_.FullName "images\super.img") }).Count -gt 0)
        }
    )
    $candidates = @($dirCands + $fileCands | Sort-Object LastWriteTime -Descending)

    if ($candidates.Count -eq 1) {
        $RomWin = $candidates[0].FullName
        Write-Host "[偵測] 已於 input\ 自動找到官方底包（支援已解壓資料夾，免重解壓！）：" -ForegroundColor Green
        Write-Host "       $RomWin"
        Write-Host ""
    } elseif ($candidates.Count -gt 1) {
        Write-Host "[偵測] 在 input\ 找到多個底包檔案/資料夾，請輸入編號選擇：" -ForegroundColor Yellow
        for ($i = 0; $i -lt $candidates.Count; $i++) {
            $tag = if ($candidates[$i].PSIsContainer) { "[已解壓資料夾·免解壓]" } else { "[壓縮包]" }
            Write-Host ("  [{0}] {1} {2}" -f ($i + 1), $tag, $candidates[$i].Name)
        }
        Write-Host ""
        $pick = Read-Host "請輸入編號 (直接按 Enter 預設 1)"
        if ([string]::IsNullOrWhiteSpace($pick)) { $pick = "1" }
        $idx = 0
        if (-not [int]::TryParse($pick, [ref]$idx) -or $idx -lt 1 -or $idx -gt $candidates.Count) {
            Write-Host "[錯誤] 無效編號：$pick" -ForegroundColor Red
            Pause-Exit 1
        }
        $RomWin = $candidates[$idx - 1].FullName
    } else {
        Write-Host "[提示] 尚未在 input\ 偵測到官方 ROM 檔案或已解壓資料夾！" -ForegroundColor Yellow
        $RomWin = (Read-Host "請直接將已解壓資料夾或 .tgz / .zip 拖曳到此視窗中，再按 Enter").Trim().Trim('"')
    }
}

if ([string]::IsNullOrWhiteSpace($RomWin) -or -not (Test-Path -LiteralPath $RomWin)) {
    Write-Host ""
    Write-Host "[錯誤] 找不到官方底包檔案或資料夾：$RomWin" -ForegroundColor Red
    Write-Host "       請將已解壓的官方線刷資料夾（含 images\super.img）或 .tgz / .zip 放入 input\ 後重試。" -ForegroundColor Yellow
    Pause-Exit 1
}

Write-Host "[輸入底包] $RomWin" -ForegroundColor Green
Write-Host ""

# ------------------------------------------------------------------------------
# 2. 嚴格檢查 WSL2 與已安裝的 Linux 發行版（正確捕捉 exit code -1）
# ------------------------------------------------------------------------------
$wslCmd = Get-Command wsl.exe -ErrorAction SilentlyContinue
if (-not $wslCmd) {
    Write-Host "[錯誤] 未偵測到 WSL（Windows Subsystem for Linux）！" -ForegroundColor Red
    Write-Host "       請以系統管理員身分開啟終端機執行：wsl --install -d Ubuntu" -ForegroundColor Yellow
    Pause-Exit 1
}

# 檢查是否已安裝任何 WSL Linux 發行版
$hasDistro = $false
try {
    $null = & wsl.exe -e true 2>&1
    if ($LASTEXITCODE -eq 0) {
        $hasDistro = $true
    }
} catch {
    $hasDistro = $false
}

if (-not $hasDistro) {
    Write-Host "========================================================================" -ForegroundColor Yellow
    Write-Host "[提示] 您的 Windows 已啟用 WSL，但尚未安裝 Ubuntu（Linux 子系統）！" -ForegroundColor Yellow
    Write-Host "       EROFS 分區解包、SELinux 權限保留與 super.img 重打包必須在 Ubuntu 中進行。"
    Write-Host "========================================================================" -ForegroundColor Yellow
    Write-Host ""
    $ans = Read-Host "是否現在自動以系統管理員身分安裝 Ubuntu？[Y/n]"
    if ([string]::IsNullOrWhiteSpace($ans) -or $ans -match '^[Yy]$') {
        Write-Host ""
        Write-Host "請選擇 Ubuntu WSL 虛擬硬碟 (ext4.vhdx) 安裝位置（避免佔滿 C 槽）：" -ForegroundColor Cyan
        Write-Host "  [1] D 槽 (D:\WSL\Ubuntu)"
        Write-Host "  [2] F 槽 (F:\WSL\Ubuntu)"
        Write-Host "  [3] 自訂路徑"
        Write-Host "  [4] 預設 C 槽"
        $locChoice = Read-Host "請選擇 [1/2/3/4] (預設 1)"
        if ([string]::IsNullOrWhiteSpace($locChoice)) { $locChoice = "1" }

        $WslInstallLoc = ""
        switch ($locChoice.Trim()) {
            "1" { $WslInstallLoc = "D:\WSL\Ubuntu" }
            "2" { $WslInstallLoc = "F:\WSL\Ubuntu" }
            "3" {
                $WslInstallLoc = (Read-Host "請輸入完整安裝路徑（例如 E:\WSL\Ubuntu）").Trim().Trim('"')
                if ([string]::IsNullOrWhiteSpace($WslInstallLoc)) {
                    Write-Host "[錯誤] 自訂路徑不可為空！" -ForegroundColor Red
                    Pause-Exit 1
                }
            }
            "4" { $WslInstallLoc = "" }
            default {
                Write-Host "[錯誤] 無效選項：$locChoice" -ForegroundColor Red
                Pause-Exit 1
            }
        }

        if (-not [string]::IsNullOrWhiteSpace($WslInstallLoc)) {
            try {
                if (-not (Test-Path -LiteralPath $WslInstallLoc)) {
                    New-Item -ItemType Directory -Path $WslInstallLoc -Force | Out-Null
                }
            } catch {
                Write-Host "[警告] 無法預先建立目錄 $WslInstallLoc，將交由 wsl.exe 建立。" -ForegroundColor Yellow
            }
            Write-Host "[執行] 正在安裝 Ubuntu 至 $WslInstallLoc（請於跳出的 UAC 視窗點選「是」）..." -ForegroundColor Cyan
            Write-Host "       指令：wsl --install -d Ubuntu --location `"$WslInstallLoc`"" -ForegroundColor Gray
            Start-Process -FilePath "wsl.exe" -ArgumentList "--install", "-d", "Ubuntu", "--location", $WslInstallLoc -Verb RunAs -Wait
        } else {
            Write-Host "[執行] 正在啟動 Ubuntu 安裝視窗（預設 C 槽，請於跳出的 UAC 視窗點選「是」）..." -ForegroundColor Cyan
            Start-Process -FilePath "wsl.exe" -ArgumentList "--install", "-d", "Ubuntu" -Verb RunAs -Wait
        }

        Write-Host ""
        Write-Host "[下一步]" -ForegroundColor Green
        Write-Host "  1. 若系統提示重開機，請先重新啟動電腦。"
        Write-Host "  2. 開啟「Ubuntu」完成首次帳號與密碼設定（任意小寫英文帳號與密碼即可）。"
        Write-Host "  3. 完成後再次將官方底包拖曳到 OneClick_Build_Nezha.bat 即可開始一鍵官改！"
    } else {
        Write-Host "您可以隨時在終端機手動執行：wsl --install -d Ubuntu --location D:\WSL\Ubuntu"
    }
    Pause-Exit 1
}

# ------------------------------------------------------------------------------
# 3. 快速選項（一路按 Enter 即套用方案 B 預設推薦）
# ------------------------------------------------------------------------------
Write-Host "請選擇精簡規則（直接按 Enter 自動偵測）："
Write-Host "  [1] 自動偵測中國版 / 國際版 / 台灣版（TWXM）（預設）"
Write-Host "  [2] 強制套用中國版精簡清單 (debloat_cn.list)"
Write-Host "  [3] 強制套用國際版精簡清單 (debloat_global.list)"
Write-Host "  [4] 強制套用台灣版（TWXM）精簡清單 (debloat_tw.list + keep_tw.list)"
$regChoice = Read-Host "請選擇 [1/2/3/4] (預設 1)"
$RegionArg = "auto"
if ($regChoice -eq "2") { $RegionArg = "cn" }
elseif ($regChoice -eq "3") { $RegionArg = "global" }
elseif ($regChoice -eq "4") { $RegionArg = "tw" }

Write-Host ""
$ksuChoice = Read-Host "是否內建 KernelSU LKM (預設 Y，會保留原版 init_boot_stock.img)？[Y/n]"
$KsuMode = "yes"
if ($ksuChoice -match '^[Nn]$') { $KsuMode = "no" }

Write-Host ""
Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host "  開始進入 WSL2 Ubuntu 執行全自動官改流程..." -ForegroundColor Cyan
Write-Host "  - 精簡模式   : $RegionArg"
Write-Host "  - KernelSU   : $KsuMode"
Write-Host "  - 工作暫存區 : WSL 高速原生 ext4 (/tmp/nezha_work_*)"
Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host ""

# 清除上次輸出紀錄，避免誤判成功
$LastOutFile = Join-Path $RepoWin "out\.last_output_win.txt"
if (Test-Path $LastOutFile) {
    Remove-Item -Path $LastOutFile -Force -ErrorAction SilentlyContinue
}

# 將 Windows 反斜線轉成 POSIX 正斜線（若位於倉庫內則傳相對路徑），徹底避免 WSL 吃掉反斜線
$RomForWsl = $RomWin -replace '\\', '/'
$RepoPrefix = ($RepoWin.TrimEnd('\') -replace '\\', '/') + '/'
if ($RomForWsl.StartsWith($RepoPrefix, [System.StringComparison]::OrdinalIgnoreCase)) {
    $RomForWsl = $RomForWsl.Substring($RepoPrefix.Length)
}

Push-Location $RepoWin
try {
    & wsl.exe -- bash ./scripts/wsl_oneclick.sh $RomForWsl $RegionArg $KsuMode
    $exitCode = $LASTEXITCODE
} finally {
    Pop-Location
}

if ($exitCode -ne 0) {
    Write-Host ""
    Write-Host "========================================================================" -ForegroundColor Red
    Write-Host "[失敗] 建置過程發生錯誤（退出碼：$exitCode），請查看上方日誌訊息。" -ForegroundColor Red
    Write-Host "========================================================================" -ForegroundColor Red
    Pause-Exit 1
}

$OutWin = ""
if (Test-Path $LastOutFile) {
    $OutWin = (Get-Content -Path $LastOutFile -Raw -Encoding UTF8).Trim()
}

if ([string]::IsNullOrWhiteSpace($OutWin) -or -not (Test-Path (Join-Path $OutWin "images\super.img"))) {
    Write-Host ""
    Write-Host "========================================================================" -ForegroundColor Red
    Write-Host "[失敗] 未在輸出目錄偵測到產出的 super.img，建置未完成。" -ForegroundColor Red
    Write-Host "========================================================================" -ForegroundColor Red
    Pause-Exit 1
}

Write-Host ""
Write-Host "========================================================================" -ForegroundColor Green
Write-Host "[完成] 小米 17 Ultra (nezha) 方案 B 官改 ROM 已建置完成！" -ForegroundColor Green
Write-Host "  輸出資料夾：$OutWin"
Write-Host ""
Write-Host "  下一步："
Write-Host "    1. 雙擊輸出資料夾內的 Check_ROM_Before_Flash.bat 通過深度體檢並簽發 PREFLASH_VERIFIED.json"
Write-Host "    2. 手機進入 Fastboot 模式後雙擊 flash_rom.bat 安全線刷（可自由選擇保留資料或三清，絕不鎖 BL）"
Write-Host "    3. 首次開機穩定進入桌面後，再雙擊 install_ksu_modules.bat 安裝 Zygisk 與三綠模組"
Write-Host "========================================================================" -ForegroundColor Green

Start-Process explorer.exe -ArgumentList "`"$OutWin`""
Pause-Exit 0
