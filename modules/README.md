# KernelSU 開機後模組放置目錄 (`modules/`)

本專案基於授權與安全性考量，**不預先打包**第三方閉源模組檔案。請自行從官方專案下載最新正式版 `.zip` 模組並放置於此目錄下：

1. **Zygisk 實作模組（二擇一，最優先安裝）**：
   - `ZygiskNext-*.zip`（例如 `ZygiskNext-1.2.x-release.zip`）
   - 或 `ReZygisk-*.zip`（開源實作）
2. **Play Integrity / 隱藏與金鑰盒模組（其次安裝）**：
   - `Integrity-Box-*.zip`（或您偏好的 `TrickyStore-*.zip` / `PlayIntegrityFix-*.zip`）

完成刷機並首次開機進入桌面後，於電腦端執行：

```bash
./scripts/install_ksu_modules.sh
```

腳本將自動透過 ADB + KernelSU (`ksud`) 依正確相依順序安裝：
1. 先安裝 ZygiskNext / ReZygisk
2. 再安裝 Integrity-Box（以及其他可選模組）

> **注意**：`config/build_tweaks.prop` 刻意未寫入任何衝突的 GMS / Fingerprint 偽裝屬性，確保模組能夠完整接管 Play Integrity 驗證流程。
