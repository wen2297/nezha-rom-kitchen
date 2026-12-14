# Nezha ROM Kitchen — 小米 17 Ultra (`nezha`) 方案 B 官改 ROM 自動建置工具包

針對 **Xiaomi 17 Ultra（代號 `nezha`，SoC `SM8850`，HyperOS 3/4，GKI `android16-6.12`）** 打造的「方案 B」自動化官改 ROM 廚房與特權控制套件。

---

## 核心特色

1. **雙格式官方 ROM 支援 (`build_rom.sh` / `flash_rom.sh`)**
   - 支援官方線刷包 `.tgz`（`images/super.img`）與卡刷包 `.zip`（`payload.bin`）。
   - 依據 `config/debloat_cn.list` / `config/debloat_global.list` 自動偵測陸版或國際版，透過 `aapt2` 精準解析套件名稱進行安全精簡。
   - 重打包 EROFS 分區與 Virtual A/B 動態分區 `super.img`。
   - 自動產出含 **停用 AVB（`vbmeta*`）**、**機型代號 `nezha` 強制驗證**、**Bootloader 解鎖狀態檢查** 與 **保留原版 `init_boot_stock.img` 救磚選項** 的安全線刷腳本。

2. **無鎖零 Binder 框架補丁 (`scripts/patch_framework.py` + `scripts/hooks/NezhaHooks.java`)**
   - `NezhaHooks.java` 預編譯為 `scripts/hooks/nezha_hooks.dex`，透過 `android.os.SystemProperties` 直接無鎖讀取共享記憶體屬性 `persist.sys.nezha.*`，零 Binder IPC、零鎖競爭、免重啟即時生效。
   - **`services.jar` 修補**：
     - `WindowState.isSecureLocked()`：依 `persist.sys.nezha.screenshot_mode`（關閉/全域/白名單/黑名單）與分段套件清單解除 `FLAG_SECURE`。
     - `checkDowngrade`、`verifySignatures`、`compareSignatures*`：獨立 3 開關核心破解。
   - **`framework.jar` 修補**：
     - `ApkSignatureVerifier`（降低最低簽章版本與跳過完整雜湊驗證）。
     - `SigningDetails`（`checkCapability`、`checkCapabilityRecover`、`hasAncestorOrSelf`、`signaturesMatchExactly`）。
   - 自動清除舊版 ART 預編譯快取（`oat/*/services.{odex,vdex,art}`、`*/boot-framework.{oat,vdex,art}`），防止開機卡 LOGO 或載入舊版快取。
   - 隨附完整單元測試 `tests/test_patch_framework.py`。

3. **KernelSU (LKM) 整合與開機後模組安裝 (`scripts/patch_ksu.sh` / `scripts/install_ksu_modules.sh`)**
   - 自動偵測核心 KMI（預設 `android16-6.12`），以 LKM 模式修補 `init_boot.img` 並永久保留原版 `init_boot_stock.img`。
   - `config/build_tweaks.prop` **刻意不寫入任何衝突的 GMS / Fingerprint / Bootloader 偽裝屬性**，確保開機後安裝的 Play Integrity 模組乾淨接管。
   - `scripts/install_ksu_modules.sh` 嚴格依相依順序安裝使用者自備的 `ZygiskNext` / `ReZygisk` → `Integrity-Box`。

4. **專屬特權控制 App (`NezhaControl.apk`)**
   - 原始碼位於 `app/`，已預先編譯並簽章至 `extras/apks/NezhaControl.apk`，搭配 `extras/permissions/privapp-permissions-nezha.xml` 預置為系統特權應用。
   - 完整功能：
     - **核心破解**：降級安裝 / 停用簽名驗證 / 不同簽名覆蓋 3 項獨立開關 ＋ **一鍵全部關閉**。
     - **允許任何視窗截圖**：關閉 / 全域 / 白名單 / 黑名單 4 模式 ＋ 專屬 **App 清單管理頁面**（支援搜尋與系統 App 篩選）。
     - **顯示與流暢度**：全域鎖定 120Hz（關閉即恢復 LTPO 1-120Hz）、即時更新率 Hz / FPS 浮動疊層、強制全 App 分割畫面與自由小窗、動畫速度切換（`0x` / `0.5x` / `0.75x` / `1.0x`）。
     - **HyperOS 增強**：解除幽靈進程 32 個上限、關閉系統廣告推薦與回傳、狀態列時鐘顯示秒數、停用 Captive Portal 去除 Wi-Fi 驚嘆號。
     - **系統管理與進階工具**：系統精簡停用/還原管理頁、KernelSU 模組狀態檢視與快速開啟 KSU 管理器、進階電源選單（重啟 / Fastboot / Recovery / 重啟 SystemUI）。

---

## 目錄結構

```text
nezha-rom-kitchen/
├── build_rom.sh                          # 方案 B 官改 ROM 自動建置主腳本
├── flash_rom.sh                          # 含 nezha 機型與 BL 檢查的安全線刷腳本
├── config/
│   ├── debloat_cn.list                   # 陸版安全精簡套件清單
│   ├── debloat_global.list               # 國際版安全精簡套件清單
│   └── build_tweaks.prop                 # 安全系統微調（無衝突 GMS 偽裝屬性）
├── scripts/
│   ├── setup_tools.sh                    # AUTO_INSTALL=1 自動下載必要工具鏈
│   ├── patch_framework.py                # services.jar / framework.jar 補丁與 ART 快取清理
│   ├── patch_ksu.sh                      # KernelSU LKM 修補 init_boot.img（保留 stock 備份）
│   ├── install_ksu_modules.sh            # 開機後依序安裝 ZygiskNext/ReZygisk + Integrity-Box
│   └── hooks/
│       ├── NezhaHooks.java               # 無鎖零 Binder Hook 原始碼
│       ├── build_hooks.sh                # 編譯為 nezha_hooks.dex
│       └── nezha_hooks.dex               # 預編譯 DEX（僅含 com.nezha.hooks.NezhaHooks）
├── app/
│   ├── build_apk.sh                      # 離線編譯簽章 NezhaControl.apk
│   ├── AndroidManifest.xml
│   ├── res/
│   └── src/com/nezha/control/            # 哪吒控制台完整原始碼
├── extras/
│   ├── apks/NezhaControl.apk             # 預先編譯並簽章之特權控制 App
│   └── permissions/privapp-permissions-nezha.xml
├── modules/
│   └── README.md                         # 放置自備 ZygiskNext/ReZygisk 與 Integrity-Box
└── tests/
    └── test_patch_framework.py           # 框架補丁與設定安全單元測試
```

---

## 快速開始

### Windows 一鍵懶人版（含刷前深度體檢 + 零 9008 防死機）

1. 下載本倉庫並解壓縮（或 `git clone`）。
2. **建議優先使用官方完整線刷包 `.tgz`（或已解壓的官方線刷資料夾，含 `images\super.img`）**，放入 `input\` 資料夾後雙擊 **`OneClick_Build_Nezha.bat`**（亦相容 `.zip` 卡刷包與 `payload.bin`）。
3. 建置完成後，**先不用插手機**，直接雙擊 **`Check_ROM_Before_Flash.bat`**（第 3 關刷前深度體檢）：
   - 自動在電腦端拆開 `super.img`，驗證 `fsck.erofs`、`system_a` 根目錄 SELinux `u:object_r:rootfs:s0`、`framework.jar`/`services.jar` DEX v040 標頭與 `NezhaHooks` 命中明細、`vendor_boot.img` / `vendor_boot_stock.img` (`VNDRBOOT` + SHA256 差異)、全映像 `SHA256SUMS.txt`，並確認 **0 顆底層引導/基頻檔、0 條鎖 BL 指令、0 條 `--disable-verity/--disable-verification`**，產出 `PREFLASH_CHECK_REPORT.txt` 全綠燈報告。
4. **安全線刷黃金順序（第 4 關）**：
   - 若手機目前為不同地區或舊版底包（例如陸版切台版/國際版），請先執行小米官方線刷包內的 `flash_all.bat`（**切勿點 `flash_all_lock.bat`**）將原廠 SM8850 底層韌體對齊並開機一次。
   - 手機進入 Fastboot 後雙擊 **`flash_rom.bat`**：採硬編碼 **1 對 1 高層白名單**，以原廠 `Flags=0` 刷入 `vbmeta` / `vbmeta_system`（`vbmeta_vendor` 選配），並對齊寫入 `boot_a`、`vendor_boot_a`（已去除 fstab AVB）、`dtbo_a`、`init_boot_a` 與 `super`（**永不觸碰 `xbl`/`abl`/`tz`/`hyp`/`modem`/`cust`/`persist` 等底層與禁區，100% 永不進 9008、永不鎖 BL**）。
   - **救磚說明**：在共享 `super` 的 Virtual A/B 架構下，Slot B 並非獨立備援系統；若需救磚，可隨時進入完好的 Fastboot 選擇模式 `[3]` 刷回 `init_boot_stock.img` 與 `vendor_boot_stock.img`（不清資料、不鎖 BL）。
5. 首次開機後雙擊 **`install_ksu_modules.bat`** 依序安裝 `ZygiskNext/ReZygisk` → `Integrity-Box` → `nezha_upgrade_cleaner.sh` 無痛升級守護腳本。

### 與 Gemini 雙 AI 聯動共用本專案 (`GEMINI.md` / `Sync_With_Gemini.bat`)

- **Gemini CLI / Gemini Code Assist**：根目錄已內建標準 [`GEMINI.md`](./GEMINI.md)，在專案目錄執行 `gemini` 即自動載入完整硬體規格與六大防死機鐵律。
- **Gemini 網頁版 / Google AI Studio**：雙擊 **`Sync_With_Gemini.bat`**（或執行 `python3 scripts/export_gemini_context.py`），會一鍵產出 `out/GEMINI_PROJECT_SYNC.md`（整合即時 Git 紀錄、最新刷前體檢報告與 `GEMINI.md` 全文）並自動複製到剪貼簿，直接到 Gemini 按 `Ctrl+V` 或拖曳該檔案即可無縫接手協作。

---

### Linux / WSL 指令列方式

### 1. 安裝工具鏈

```bash
# 自動下載 baksmali.jar、smali.jar、ksud 與 payload-dumper-go 到 tools/
AUTO_INSTALL=1 ./scripts/setup_tools.sh

# 若為全新的 Ubuntu/Debian 環境，可同步安裝系統套件（erofs-utils、aapt2、fastboot 等）
AUTO_INSTALL=1 ./scripts/setup_tools.sh --install-apt
```

### 2. 建置方案 B 官改 ROM

```bash
# 使用官方線刷包 (.tgz)
./build_rom.sh --input nezha_images_OS3.x.tgz --region auto

# 或使用官方卡刷包 (.zip，內含 payload.bin)
./build_rom.sh --input miui_NEZHA_OS3.x.zip --region cn
```

建置完成後，所有輸出映像檔與腳本將位於 `out/nezha_<timestamp>/`。

### 3. 安全線刷（Fastboot）

將手機進入 Fastboot 模式後執行：

```bash
cd out/nezha_<timestamp>

# 保留資料升級（預設）
./flash_rom.sh

# 首次刷入如需雙清（會要求手動輸入大寫 YES 二次確認）
./flash_rom.sh --mode clean

# 若需緊急恢復無 KernelSU 的原版 init_boot
./flash_rom.sh --stock-boot
```

### 4. 開機後安裝 KernelSU 模組

將您自行下載的 `ZygiskNext-*.zip`（或 `ReZygisk-*.zip`）與 `Integrity-Box-*.zip` 放入 `modules/`，開機授權 Shell Root 後執行：

```bash
./scripts/install_ksu_modules.sh
```

---

## 開發者重新編譯與測試

```bash
# 重新編譯無鎖框架 Hook DEX
./scripts/hooks/build_hooks.sh

# 重新編譯並簽章特權控制 App -> extras/apks/NezhaControl.apk
./app/build_apk.sh

# 執行單元測試
pytest tests/test_patch_framework.py -v
```
