# ==============================================================================
# Nezha ROM Kitchen - One-Click Gemini Collaboration Sync (Windows PowerShell)
# Launched via Sync_With_Gemini.bat (pure ASCII wrapper).
# ==============================================================================
$ErrorActionPreference = "Continue"
try {
    [Console]::InputEncoding  = [System.Text.UTF8Encoding]::new($false)
    [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
} catch {}
try {
    $Host.UI.RawUI.WindowTitle = "Nezha ROM Kitchen — Gemini x Antigravity 雙 AI 聯動同步工具"
} catch {}

function Pause-Exit([int]$Code) {
    Write-Host ""
    try { Read-Host "請按 Enter 鍵結束視窗" | Out-Null } catch {}
    exit $Code
}

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$OutDir = Join-Path $RepoRoot "out"
if (-not (Test-Path $OutDir)) {
    New-Item -ItemType Directory -Path $OutDir -Force | Out-Null
}
$SyncFile = Join-Path $OutDir "GEMINI_PROJECT_SYNC.md"

Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host "  Nezha ROM Kitchen — Gemini x Antigravity 雙 AI 專案聯動同步工具" -ForegroundColor Cyan
Write-Host "========================================================================" -ForegroundColor Cyan
Write-Host ""

$ranOk = $false
$pyCmd = Get-Command python -ErrorAction SilentlyContinue
if ($pyCmd) {
    Push-Location $RepoRoot
    try {
        & $pyCmd.Source ./scripts/export_gemini_context.py --output $SyncFile
        if ($LASTEXITCODE -eq 0 -and (Test-Path $SyncFile)) { $ranOk = $true }
    } catch {} finally {
        Pop-Location
    }
}

if (-not $ranOk) {
    $wslCmd = Get-Command wsl.exe -ErrorAction SilentlyContinue
    if ($wslCmd) {
        Push-Location $RepoRoot
        try {
            & wsl.exe -- python3 ./scripts/export_gemini_context.py --output out/GEMINI_PROJECT_SYNC.md
            if ($LASTEXITCODE -eq 0 -and (Test-Path $SyncFile)) { $ranOk = $true }
        } finally {
            Pop-Location
        }
    }
}

if (-not $ranOk) {
    Write-Host "[錯誤] 無法執行 export_gemini_context.py（請確認已安裝 Python 或 WSL Ubuntu）。" -ForegroundColor Red
    Pause-Exit 1
}

try {
    Get-Content -Path $SyncFile -Raw -Encoding UTF8 | Set-Clipboard
    Write-Host "[剪貼簿] 已自動將完整專案同步快照複製到 Windows 剪貼簿！" -ForegroundColor Green
} catch {
    Write-Host "[提示] 快照檔案已產生（可手動拖曳上傳至 Gemini）。" -ForegroundColor Yellow
}

Write-Host ""
Write-Host "========================================================================" -ForegroundColor Green
Write-Host "  三種與 Gemini 無縫共用本專案的方式：" -ForegroundColor Green
Write-Host ""
Write-Host "  方式 1【Gemini CLI 本地端直連（最推薦）】：" -ForegroundColor Cyan
Write-Host "    在本資料夾開終端機輸入 `gemini`，它會自動讀取根目錄 GEMINI.md 全部記憶與鐵律！"
Write-Host ""
Write-Host "  方式 2【Gemini 網頁版 / Google AI Studio】：" -ForegroundColor Cyan
Write-Host "    打開 gemini.google.com，直接按 Ctrl+V 貼上（已複製到剪貼簿），"
Write-Host "    或將剛產生的檔案拖曳進對話框："
Write-Host "    -> $SyncFile"
Write-Host ""
Write-Host "  方式 3【GitHub 雲端雙向同步】：" -ForegroundColor Cyan
Write-Host "    雙方共用 https://github.com/wen2297/nezha-rom-kitchen (內建 GEMINI.md)"
Write-Host "    在 Google AI Studio / Gemini Code Assist 直接匯入此 GitHub 倉庫即可同步！"
Write-Host "========================================================================" -ForegroundColor Green

Start-Process explorer.exe -ArgumentList "/select,`"$SyncFile`""
Pause-Exit 0
