# ==============================================================================
# Nezha ROM Kitchen - Post-Boot KernelSU Module Ordered Installer (PowerShell)
# Launched via install_ksu_modules.bat (pure ASCII wrapper).
# ==============================================================================
$ErrorActionPreference = "Continue"
try {
    [Console]::InputEncoding  = [System.Text.UTF8Encoding]::new($false)
    [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
} catch {}
try {
    $Host.UI.RawUI.WindowTitle = "小米 17 Ultra (nezha) KernelSU 模組依序安裝工具"
} catch {}

$BaseDir = $PSScriptRoot
$ModDir = $null
foreach ($cand in @(
    (Join-Path $BaseDir "modules"),
    (Join-Path (Split-Path $BaseDir -Parent) "modules"),
    (Join-Path (Split-Path (Split-Path $BaseDir -Parent) -Parent) "modules")
)) {
    if ($cand -and (Test-Path -LiteralPath $cand -PathType Container)) {
        $ModDir = $cand
        break
    }
}
if (-not $ModDir) { $ModDir = Join-Path $BaseDir "modules" }

function Pause-Exit([int]$Code) {
    Write-Host ""
    Read-Host "請按 Enter 鍵結束視窗" | Out-Null
    exit $Code
}

Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host "  小米 17 Ultra (nezha) 開機後 KernelSU 模組依序安裝工具" -ForegroundColor Cyan
Write-Host "  順序：1. ZygiskNext / ReZygisk -> 2. Integrity-Box -> 3. 升級清快取守護" -ForegroundColor Cyan
Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host ""

$AdbExe = $null
foreach ($cand in @(
    (Join-Path $BaseDir "adb.exe"),
    (Join-Path (Split-Path $BaseDir -Parent) "adb.exe"),
    (Join-Path (Split-Path (Split-Path $BaseDir -Parent) -Parent) "adb.exe"),
    (Join-Path $BaseDir "tools\platform-tools\adb.exe")
)) {
    if ($cand -and (Test-Path -LiteralPath $cand -PathType Leaf)) {
        $AdbExe = $cand
        break
    }
}
if (-not $AdbExe) {
    $adbCmd = Get-Command adb.exe -ErrorAction SilentlyContinue
    if ($adbCmd) { $AdbExe = $adbCmd.Source }
}
if (-not $AdbExe) {
    Write-Host "[錯誤] 找不到 adb.exe，請先安裝 Android Platform Tools 並加入 PATH。" -ForegroundColor Red
    Pause-Exit 1
}

function Find-ModuleZip([string[]]$Patterns) {
    if (-not (Test-Path $ModDir)) { return $null }
    foreach ($pat in $Patterns) {
        $hit = Get-ChildItem -Path $ModDir -File -Filter $pat -ErrorAction SilentlyContinue |
               Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if ($hit) { return $hit.FullName }
    }
    return $null
}

$zygiskZip = Find-ModuleZip @("*ZygiskNext*.zip", "*ReZygisk*.zip", "*zygisk*.zip")
$integrityZip = Find-ModuleZip @("*Integrity-Box*.zip", "*IntegrityBox*.zip", "*TrickyStore*.zip", "*TEESimulator*.zip")

if (-not $zygiskZip) {
    Write-Host "[錯誤] 在 $ModDir 找不到 ZygiskNext-*.zip 或 ReZygisk-*.zip！" -ForegroundColor Red
    Write-Host "       請先自行下載並放入 modules\ 資料夾後重試。" -ForegroundColor Yellow
    Pause-Exit 1
}
if (-not $integrityZip) {
    Write-Host "[錯誤] 在 $ModDir 找不到 Integrity-Box / TrickyStore / TEESimulator 壓縮檔！" -ForegroundColor Red
    Write-Host "       請先自行下載並放入 modules\ 資料夾後重試。" -ForegroundColor Yellow
    Pause-Exit 1
}

Write-Host "[模組 1] $zygiskZip" -ForegroundColor Green
Write-Host "[模組 2] $integrityZip" -ForegroundColor Green
Write-Host ""
Write-Host "[檢查] 等待手機 USB 偵錯連線..."
& $AdbExe wait-for-device

$dev = ((& $AdbExe shell getprop ro.product.device) -join "").Trim()
if ($dev -ine "nezha") {
    Write-Host "[錯誤] 裝置代號不符：預期 nezha，實際為 $dev。" -ForegroundColor Red
    Pause-Exit 1
}

$null = & $AdbExe shell "su -c '/data/adb/ksud -V'" 2>&1
if ($LASTEXITCODE -ne 0) {
    Write-Host "[錯誤] 無法透過 KernelSU 取得 Root 權限！" -ForegroundColor Red
    Write-Host "       請先在手機端開啟 KernelSU 管理器，授權 Shell (com.android.shell) Root 後重試。" -ForegroundColor Yellow
    Pause-Exit 1
}

Write-Host ""
Write-Host "【提醒】請先確認純淨系統可穩定正常開機進入桌面後，再安裝與啟用三綠模組！" -ForegroundColor Yellow
Write-Host "[衝突檢查] 掃描手機已安裝模組 (/data/adb/modules) 與待安裝壓縮檔..." -ForegroundColor Cyan

$scanSh = @'
for d in /data/adb/modules/*; do
  [ -d "$d" ] || continue
  [ -f "$d/disable" ] || [ -f "$d/remove" ] && continue
  id=$(grep -m1 '^id=' "$d/module.prop" 2>/dev/null | cut -d= -f2-)
  nm=$(grep -m1 '^name=' "$d/module.prop" 2>/dev/null | cut -d= -f2-)
  printf '%s|%s|%s\n' "$(basename "$d")" "$id" "$nm"
done
# end
'@
$devModLines = ($scanSh -replace "`r`n", "`n") | & $AdbExe shell "su -c sh" 2>$null
$allCheckItems = @()
if ($devModLines) { $allCheckItems += $devModLines }
$allCheckItems += (Split-Path $zygiskZip -Leaf)
$allCheckItems += (Split-Path $integrityZip -Leaf)
if (Test-Path $ModDir) {
    $dirZygisks = Get-ChildItem -Path $ModDir -File -Filter "*zygisk*.zip" -ErrorAction SilentlyContinue
    foreach ($f in $dirZygisks) { $allCheckItems += $f.Name }
}

$hasZN = $false; $hasRZ = $false; $hasNZ = $false; $hasShamiko = $false
foreach ($ln in $allCheckItems) {
    $low = ([string]$ln).ToLowerInvariant()
    if ($low -match 'rezygisk') { $hasRZ = $true }
    if ($low -match 'neozygisk') { $hasNZ = $true }
    if ($low -match 'zygisknext|zygisksu|zygisk next') { $hasZN = $true }
    if ($low -match 'shamiko') { $hasShamiko = $true }
}

$foundImpls = @()
if ($hasZN) { $foundImpls += "ZygiskNext" }
if ($hasRZ) { $foundImpls += "ReZygisk" }
if ($hasNZ) { $foundImpls += "NeoZygisk" }

if ($foundImpls.Count -gt 1) {
    Write-Host "[衝突攔截] 偵測到多套 Zygisk 實作同時存在：$($foundImpls -join ' + ')！" -ForegroundColor Red
    Write-Host "           同時啟用多套 Zygisk 極高機率卡開機動畫，請先移除重複模組後重試。" -ForegroundColor Red
    Pause-Exit 1
}
if ($hasRZ -and $hasShamiko) {
    Write-Host "[衝突攔截] 偵測到不相容組合：ReZygisk + Shamiko！" -ForegroundColor Red
    Write-Host "           請改用 ZygiskNext，或先移除 Shamiko 以防卡開機動畫。" -ForegroundColor Red
    Pause-Exit 1
}
Write-Host "[通過] 無重複 Zygisk 實作或 ReZygisk+Shamiko 衝突。" -ForegroundColor Green

function Install-KsuZip([string]$Label, [string]$LocalZip, [string]$RemoteName) {
    Write-Host ""
    Write-Host "[$Label] 推送並安裝：$(Split-Path $LocalZip -Leaf)" -ForegroundColor Cyan
    & $AdbExe push $LocalZip "/data/local/tmp/$RemoteName"
    if ($LASTEXITCODE -ne 0) { Pause-Exit 1 }
    & $AdbExe shell "su -c '/data/adb/ksud module install /data/local/tmp/$RemoteName'"
    $rc = $LASTEXITCODE
    & $AdbExe shell "rm -f /data/local/tmp/$RemoteName" | Out-Null
    if ($rc -ne 0) {
        Write-Host "[錯誤] $Label 安裝失敗！" -ForegroundColor Red
        Pause-Exit 1
    }
    Write-Host "[完成] $Label 安裝成功。" -ForegroundColor Green
}

Install-KsuZip "步驟 1/3 - Zygisk" $zygiskZip "nezha_zygisk.zip"
Install-KsuZip "步驟 2/3 - Integrity-Box" $integrityZip "nezha_integrity.zip"

$cleanerSh = $null
foreach ($cand in @(
    (Join-Path $BaseDir "ksu_boot\nezha_upgrade_cleaner.sh"),
    (Join-Path $BaseDir "scripts\ksu_boot\nezha_upgrade_cleaner.sh")
)) {
    if (Test-Path $cand) { $cleanerSh = $cand; break }
}

if ($cleanerSh) {
    Write-Host ""
    Write-Host "[步驟 3/3] 安裝無痛升級自動清快取守護腳本 (post-fs-data.d)..." -ForegroundColor Cyan
    & $AdbExe push $cleanerSh "/data/local/tmp/nezha_upgrade_cleaner.sh" | Out-Null
    & $AdbExe shell "su -c 'mkdir -p /data/adb/post-fs-data.d && cp -f /data/local/tmp/nezha_upgrade_cleaner.sh /data/adb/post-fs-data.d/nezha_upgrade_cleaner.sh && chmod 0755 /data/adb/post-fs-data.d/nezha_upgrade_cleaner.sh && getprop ro.build.version.incremental > /data/adb/nezha_last_build.ver && rm -f /data/local/tmp/nezha_upgrade_cleaner.sh'"
    Write-Host "[完成] 未來免三清升級新版本時將自動清除舊版系統快取！" -ForegroundColor Green
}

Write-Host ""
Write-Host "[清單] 目前已安裝的 KernelSU 模組：" -ForegroundColor Cyan
& $AdbExe shell "su -c '/data/adb/ksud module list'"
Write-Host ""

$ans = Read-Host "所有模組安裝完成，是否立即重啟手機以生效？[Y/n]"
if ([string]::IsNullOrWhiteSpace($ans) -or $ans -match '^[Yy]$') {
    & $AdbExe reboot
}
Pause-Exit 0
