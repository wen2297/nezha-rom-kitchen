# GEMINI.md — Nezha ROM Kitchen Shared AI Context (Antigravity x Gemini)

> **本檔案為 `nezha-rom-kitchen` 專案的跨 AI 共用記憶與最高安全規範。**
> **Gemini CLI (`gemini`)、Gemini Code Assist、Google AI Studio 與 Antigravity 皆會自動讀取本檔，確保雙 AI 對硬體規格、防死機鐵律與架構 100% 同步。**

---

## 1. 目標機型與硬體規格 (Device & Hardware Constants)
- **機型**：小米 17 Ultra（台灣版 / 國際版 / 陸版通用框架）
- **代號 (`ro.product.device`)**：`nezha`
- **晶片平台**：Qualcomm Snapdragon 8 Elite Gen 2 (`SM8850`)
- **系統與核心**：Xiaomi HyperOS 3 / 4（Android 16 / 17），GKI 2.0 預設 KMI `android16-6.12`
- **實體 `super` 分區容量**：`0x390000000` = **`15,300,820,992` bytes (14.25 GiB)**（實機 `fastboot getvar partition-size:super` 驗證）
- **GitHub 遠端倉庫**：`https://github.com/wen2297/nezha-rom-kitchen` (`main` 分支)

---

## 2. 最高防死機與防卡開機六大鐵律 (NON-NEGOTIABLE SAFETY RULES)

任何 AI（Gemini 或 Antigravity）修改本專案時，**絕對禁止違反以下任一條規則**（皆由 `tests/test_patch_framework.py` 與 `scripts/verify_rom_package.py` 自動強制攔截）：

1. **【鐵律 1：永不鎖 Bootloader】**
   - 嚴禁在任何 `.sh`、`.ps1`、`.bat` 出現 `oem lock`、`flashing lock`、`flashing lock_critical`。
2. **【鐵律 2：永不觸碰高通底層引導鏈（杜絕 9008 黑磚）與 SM8850 AVB 規範】**
   - `build_rom.sh` 產出的 `out/nezha_*/images/` 與 `flash_rom.{sh,ps1}` **只允許處理純系統層與高層核心分區（1 對 1 硬編碼白名單）**：
     `vbmeta`、`vbmeta_system`、`vbmeta_vendor`（選配，HyperOS 4 底包無此檔時自動略過）、`boot`、`vendor_boot`（含 `vendor_boot_stock.img` 備份）、`dtbo`、`init_boot`（含 `init_boot_stock.img` 備份）、`super`（核心與引導子分區僅寫入 `slot a`，與 `init_boot_a` 及 `super` 對齊同底包）。
   - **SM8850 AVB 與 `vbmeta Flags=0` 規範（EU / DEADZONE / RYU 實機驗證）**：
     - `flash_rom.{sh,ps1}` 刷寫 `vbmeta`、`vbmeta_system`（及存在時的 `vbmeta_vendor`）時**嚴禁**加上 `--disable-verity` 或 `--disable-verification`，一律以一般 `fastboot flash` 刷入原廠 `Flags=0` 映像。
     - 改由 `scripts/patch_vendor_boot.sh` 解包 `vendor_boot.img` 的第一階段 ramdisk，精準移除 `fstab.*` 中的 `avb` / `avb=...` 掛載旗標（完整保留 `slotselect`、`logical`、`first_stage_mount`、加密選項等），同時保留原廠 `vendor_boot_stock.img` 供 2 秒救磚還原。
   - **絕對禁止**在 `out/images/` 放入或在刷機腳本刷寫：`xbl*`（尤其嚴禁將 `xbl_sc.elf` 當作 `xbl`！）、`abl`、`uefi*`、`tz*`、`hyp*`、`tme_*`、`aop*`、`shrm`、`devcfg`、`keymaster`/`keymint`、`cpucp*`、`soccp*`、`pvmfw`、`vm-bootsys`、`qtvm_dtbo`、`modem*`、`dsp`、`bluetooth`、`cust`、`userdata`、`persist`、`gpt_*`。
   - **底包與救磚說明**：建議優先使用官方完整線刷包 `.tgz`（或已解壓資料夾）。若需跨地區（如陸版 ↔ 台版/國際版）或跨大版本對齊底層韌體，必須先以小米官方 `.tgz` 內的 `flash_all.bat`（非 lock 版）對齊底層並開機一次後，再刷本工具產出的官改包。另外在共享 `super` 的 Virtual A/B 架構下，Slot B 並非獨立備援系統，真正救磚依賴完好的 Fastboot 與 `init_boot_stock.img` / `vendor_boot_stock.img` 備份。
3. **【鐵律 3：`smali 3.0.10` 必須鎖定 `-a 34`（DEX v040，112-byte Header）】**
   - `smali 3.0.10` 在 `-a 35` 會輸出 `dex\n041\x00` 魔術字卻只寫入 `112 bytes` 標頭（Android 16/17 ART `DexFileVerifier` 要求 v041 必須為 `120 bytes`，否則開機直接拒絕載入 `framework.jar` 並退回 Fastboot）。
   - 因此 `patch_framework.py` 組譯時必須維持 `effective_smali_api = min(api_level, 34)` 並執行 `verify_dex_header()`，且清除 HyperOS 4 `boot-framework.vdex*`、`oat/*/services.*` 與 `*.fsv_meta`。
4. **【鐵律 4：EROFS 獨立分區無前綴 SELinux 與 Capabilities 原生保留】**
   - `extract.erofs` 解出的 `extracted/config/<part>_file_contexts` 為無前綴路徑（每顆分區第一行皆為 `/ u:object_r:...`），**嚴禁跨分區混併**（否則 `mi_ext` 的 `system_file` 會覆蓋 `system` 根目錄的 `u:object_r:rootfs:s0` 導致 First-Stage `init` 秒退回 Fastboot）。
   - 嚴格要求環境具備 `extract.erofs`（取消靜默降級至 `fsck.erofs`），透過 `selinux_merge.py prepare-erofs-repack` 獨立保留各分區的 SELinux context、UID/GID、`capabilities=0x...` 與 Filesystem UUID，並以 `fsck.erofs` 驗證。
5. **【鐵律 5：GMS / Play Integrity 零衝突】**
   - `config/build_tweaks.prop` 嚴禁寫入 `ro.build.fingerprint`、`ro.product.fingerprint`、`ro.boot.verifiedbootstate`、`ro.build.tags`、`ro.debuggable` 等偽裝屬性，交由開機後依序安裝的 `ZygiskNext/ReZygisk` → `Integrity-Box` 處理。
6. **【鐵律 6：Windows 腳本編碼規範與修改後必跑實測】**
   - 所有 `.bat` 必須維持 **100% 純 ASCII + CRLF**（避免 `cmd.exe` `chcp 65001` 多位元組跳行亂碼 Bug），中文與互動邏輯一律放在 **UTF-8 with BOM + CRLF** 的 `.ps1` 中。
   - 所有 `.sh` 必須維持 **LF** 換行。
   - **每次修改完代碼後，AI 必須先自行執行以下完整測試全綠才可提交**：
     ```bash
     bash -n build_rom.sh flash_rom.sh scripts/patch_vendor_boot.sh
     pytest tests/test_patch_framework.py -v
     python3 scripts/verify_rom_package.py --help
     ```

---

## 3. 專案架構與檔案地圖 (Architecture Map)

| 路徑 | 職責說明 |
| :--- | :--- |
| `OneClick_Build_Nezha.bat` / `scripts/OneClick_Build_Nezha.ps1` | Windows 一鍵建置入口（優先建議使用官方 `.tgz` 或已解壓資料夾，亦支援 `.zip`、`payload.bin`） |
| `scripts/wsl_oneclick.sh` | WSL 1/2 驅動器（支援 C 槽空間不足時的 F 槽 + `/tmp` 混合雙碟暫存） |
| `build_rom.sh` | 核心建置流水線（第 1 關解包入口檢查 → 第 2 關精簡保護攔截 → 框架修補 → 注入 `NezhaControl` → KSU 修補 → `vendor_boot` fstab 去 AVB → EROFS + `super.img` 重打包 → `verify-images` 安全閘門；支援 `--no-framework-patch`、`--no-debloat`、`--fast-build`、`--reuse-extracted`） |
| `scripts/patch_vendor_boot.sh` | SM8850 `vendor_boot.img` 第一階段 ramdisk `fstab.*` 精準移除 `avb`/`avb=...`（保留 `vendor_boot_stock.img` 與 `VNDRBOOT` 校驗） |
| `Check_ROM_Before_Flash.bat` / `scripts/verify_rom_package.py` | **第 3 關刷前深度體檢工具**：未插手機前完整拆包驗證 `super.img`、`fsck.erofs`、SELinux `rootfs`、DEX 標頭、`NezhaHooks`、Hook 命中報告、`vendor_boot` 差異、零 `--disable-*`、SHA256 與零底層檔案 |
| `flash_rom.bat` / `flash_rom.ps1` / `flash_rom.sh` | **第 4 關防死機安全線刷工具**（驗 `nezha` / `unlocked=yes` / ARB / `super` 邏輯容量 / SHA256 / 1 對 1 白名單明細確認；`vbmeta*` 原廠 `Flags=0` 刷入；三清含 `erase userdata` + `erase metadata`；模式 `[3]` 同時救磚還原 `init_boot_stock.img` 與 `vendor_boot_stock.img`） |
| `scripts/patch_framework.py` + `scripts/hooks/NezhaHooks.java` | 無鎖零 Binder 讀取 `persist.sys.nezha.*`，修補 `services.jar` 與 `framework.jar` 並注入 `nezha_hooks.dex`，輸出完整 Hook 命中/跳過明細報告 |
| `scripts/selinux_merge.py` | EROFS `fs_config` / `file_contexts` 無損回寫（`removeprefix("./")`）、`strip-fstab-avb`、核心不可刪白名單、純 Python `unsparse`、`lpdump` 解析與 `verify-images` 檢查 |
| `scripts/patch_ksu.sh` | KernelSU LKM 自動偵測 KMI（含 GZIP 核心解壓掃描，預設 `android16-6.12`）修補 `init_boot.img` 並保留 `init_boot_stock.img` |
| `install_ksu_modules.bat` / `scripts/install_ksu_modules.sh` | 開機後依序安裝 `1. ZygiskNext/ReZygisk` → `2. Integrity-Box` → `3. nezha_upgrade_cleaner.sh` |
| `app/` → `extras/apks/NezhaControl.apk` | 預編譯簽章 4 分頁一般系統 App 控制中心（預裝於 `system_ext/app/NezhaControl/`，零 `privapp` 白名單風險，全特權操作走 KernelSU Root） |
| `Sync_With_Gemini.bat` / `scripts/export_gemini_context.py` | 一鍵匯出 `out/GEMINI_PROJECT_SYNC.md` 同步快照，供 Gemini 網頁版 / AI Studio / Gemini CLI 無縫接手 |

---

## 4. `NezhaHooks` ↔ `NezhaControl` 系統屬性協定 (`persist.sys.nezha.*`)

- `persist.sys.nezha.allow_downgrade` (`0`/`1`)：允許 APK 降級安裝 (`checkDowngrade`)
- `persist.sys.nezha.disable_sig_verify` (`0`/`1`)：停用 APK 簽名雜湊驗證 (`verifySignatures` / `ApkSignatureVerifier`)
- `persist.sys.nezha.allow_sig_mismatch` (`0`/`1`)：允許不同簽名覆蓋安裝 (`compareSignatures*` / `SigningDetails`)
- `persist.sys.nezha.screenshot_mode` (`0`=關閉, `1`=全域解除, `2`=白名單, `3`=黑名單) + `persist.sys.nezha.ss_list_cnt` / `ss_list_0..N`：解除 `WindowState.isSecureLocked()` (`FLAG_SECURE`)
- `persist.sys.nezha.freeform_unlimited` (`0`/`1`)：解除 HyperOS 小窗同開數量上限 (2 → 8)
- `persist.sys.nezha.force_high_blur` (`0`/`1`)：強制開啟高階即時跨視窗毛玻璃模糊 (`CrossWindowBlurListeners`)
- `persist.sys.nezha.charge_limit` (`0` / `80` / `85` / `90`)：旁路供電與充電上限保護
