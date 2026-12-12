# ==============================================================================
# Nezha ROM Kitchen - Pre-Flash Deep ROM Package Inspector (Windows PowerShell)
# Launched via Check_ROM_Before_Flash.bat (pure ASCII wrapper).
# ==============================================================================
param(
    [string]$TargetDir = ""
)

$ErrorActionPreference = "Continue"
try {
    [Console]::InputEncoding  = [System.Text.UTF8Encoding]::new($false)
    [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
} catch {}
try {
    $Host.UI.RawUI.WindowTitle = "小米 17 Ultra (nezha) 刷前深度體檢工具（未插手機即可驗證整包安全性）"
} catch {}

function Pause-Exit([int]$Code) {
    Write-Host ""
    try { Read-Host "請按 Enter 鍵結束視窗" | Out-Null } catch {}
    exit $Code
}

$BaseDir = $PSScriptRoot
$RepoRoot = $BaseDir
if (-not (Test-Path (Join-Path $RepoRoot "scripts\verify_rom_package.py"))) {
    $parent1 = Split-Path $BaseDir -Parent
    $parent2 = if ($parent1) { Split-Path $parent1 -Parent } else { "" }
    if ($parent2 -and (Test-Path (Join-Path $parent2 "scripts\verify_rom_package.py"))) {
        $RepoRoot = $parent2
    }
}

$RelDir = $TargetDir.Trim().Trim('"')
if ([string]::IsNullOrWhiteSpace($RelDir)) {
    if (Test-Path (Join-Path $BaseDir "images\super.img")) {
        $RelDir = $BaseDir
    } else {
        $outRoot = Join-Path $RepoRoot "out"
        if (Test-Path $outRoot) {
            $builds = @(
                Get-ChildItem -Path $outRoot -Directory -ErrorAction SilentlyContinue |
                Where-Object { Test-Path (Join-Path $_.FullName "images\super.img") } |
                Sort-Object LastWriteTime -Descending
            )
            if ($builds.Count -eq 1) {
                $RelDir = $builds[0].FullName
            } elseif ($builds.Count -gt 1) {
                Write-Host "在 out\ 找到多個已建置的官改 ROM，請選擇要體檢的版本：" -ForegroundColor Cyan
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
                $RelDir = $builds[$idx - 1].FullName
            }
        }
    }
}

if ([string]::IsNullOrWhiteSpace($RelDir) -or -not (Test-Path (Join-Path $RelDir "images\super.img"))) {
    Write-Host "[錯誤] 找不到可檢查的 out\nezha_*\images\super.img！請先執行 OneClick_Build_Nezha.bat 建置官改包。" -ForegroundColor Red
    Pause-Exit 1
}

$wslCmd = Get-Command wsl.exe -ErrorAction SilentlyContinue
if (-not $wslCmd) {
    Write-Host "[錯誤] 找不到 WSL (wsl.exe)，無法執行 EROFS / lpunpack / DEX 深度拆包體檢。" -ForegroundColor Red
    Pause-Exit 1
}

$RelPosix = $RelDir -replace '\\', '/'
$RepoPrefix = ($RepoRoot.TrimEnd('\') -replace '\\', '/') + '/'
if ($RelPosix.StartsWith($RepoPrefix, [System.StringComparison]::OrdinalIgnoreCase)) {
    $RelPosix = $RelPosix.Substring($RepoPrefix.Length)
} elseif ($RelPosix -match '^([A-Za-z]):/(.*)$') {
    $RelPosix = "/mnt/$($Matches[1].ToLower())/$($Matches[2])"
}

Push-Location $RepoRoot
try {
    & wsl.exe -- python3 ./scripts/verify_rom_package.py --release-dir $RelPosix
    $rc = $LASTEXITCODE
} finally {
    Pop-Location
}

if ($rc -ne 0) {
    Write-Host ""
    Write-Host "[攔截] 刷前深度體檢未通過（退出碼：$rc），請勿刷入此包！" -ForegroundColor Red
    Pause-Exit 1
}

$repFile = Join-Path $RelDir "PREFLASH_CHECK_REPORT.txt"
if (Test-Path $repFile) {
    Write-Host "[報告] 已輸出完整體檢報告：$repFile" -ForegroundColor Green
}
Pause-Exit 0
