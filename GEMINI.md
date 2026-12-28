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
   - `build_rom.sh` 產出的 `out/nezha_*/images/` 與 `flash_rom.{sh,ps1}` **只允許處理純系統層與高層核心分區（11 檔 1 對 1 硬編碼白名單）**：
     `vbmeta`、`vbmeta_system`、`vbmeta_vendor`（選配，HyperOS 4 底包無此檔時自動略過）、`boot`（含自編 GKI 模式備份 `boot_stock.img`）、`vendor_boot`（含 `vendor_boot_stock.img` 備份）、`dtbo`、`init_boot`（含 `init_boot_stock.img` 備份）、`super`（核心與引導子分區僅寫入 `slot a`，與 `init_boot_a` 及 `super` 對齊同底包）。
   - **SM8850 AVB 與 `vbmeta Flags=0` 規範（EU / DEADZONE / RYU 實機驗證）**：
     - `flash_rom.{sh,ps1}` 刷寫 `vbmeta`、`vbmeta_system`（及存在時的 `vbmeta_vendor`）時**嚴禁**加上 `--disable-verity` 或 `--disable-verification`，一律以一般 `fastboot flash` 刷入原廠 `Flags=0` 映像。
     - 改由 `scripts/patch_vendor_boot.sh` 解包 `vendor_boot.img` 的第一階段 ramdisk，精準移除 `fstab.*` 中的 `avb` / `avb=...` 掛載旗標（完整保留 `slotselect`、`logical`、`first_stage_mount`、加密選項等），同時保留原廠 `vendor_boot_stock.img` 供 2 秒救磚還原。
   - **絕對禁止**在 `out/images/` 放入或在刷機腳本刷寫：`xbl*`（尤其嚴禁將 `xbl_sc.elf` 當作 `xbl`！）、`abl`、`uefi*`、`tz*`、`hyp*`、`tme_*`、`aop*`、`shrm`、`devcfg`、`keymaster`/`keymint`、`cpucp*`、`soccp*`、`pvmfw`、`vm-bootsys`、`qtvm_dtbo`、`modem*`、`dsp`、`bluetooth`、`cust`、`userdata`、`persist`、`gpt_*`。
   - **底包與救磚說明**：建議優先使用官方完整線刷包 `.tgz`（或已解壓資料夾）。若需跨地區（如陸版 ↔ 台版/國際版）或跨大版本對齊底層韌體，必須先以小米官方 `.tgz` 內的 `flash_all.bat`（非 lock 版）對齊底層並開機一次後，再刷本工具產出的官改包。另外在共享 `super` 的 Virtual A/B 架構下，Slot B 並非獨立備援系統，真正救磚依賴完好的 Fastboot 與 `init_boot_stock.img` / `vendor_boot_stock.img` / `boot_stock.img` 備份。
3. **【鐵律 3：`smali 3.0.10` 必須鎖定 `-a 34`（DEX v040，112-byte Header）】**
   - `smali 3.0.10` 在 `-a 35` 會輸出 `dex\n041\x00` 魔術字卻只寫入 `112 bytes` 標頭（Android 16/17 ART `DexFileVerifier` 要求 v041 必須為 `120 bytes`，否則開機直接拒絕載入 `framework.jar` 並退回 Fastboot）。
   - 因此 `patch_framework.py` 組譯時必須維持 `effective_smali_api = min(api_level, 34)` 並執行 `verify_dex_header()`，且清除 HyperOS 4 `boot-framework.vdex*`、`oat/*/services.*`、`oat/*/miui-services.*` 與 `*.fsv_meta`。
4. **【鐵律 4：EROFS 獨立分區無前綴 SELinux 與 Capabilities 原生保留】**
   - `extract.erofs` 解出的 `extracted/config/<part>_file_contexts` 為無前綴路徑（每顆分區第一行皆為 `/ u:object_r:...`），**嚴禁跨分區混併**（否則 `mi_ext` 的 `system_file` 會覆蓋 `system` 根目錄的 `u:object_r:rootfs:s0` 導致 First-Stage `init` 秒退回 Fastboot）。
   - 嚴格要求環境具備 `extract.erofs`（取消靜默降級至 `fsck.erofs`），透過 `selinux_merge.py prepare-erofs-repack` 獨立保留各分區的 SELinux context、UID/GID、`capabilities=0x...` 與 Filesystem UUID，並以 `fsck.erofs` 驗證。
5. **【鐵律 5：GMS / Play Integrity 零衝突與純淨屬性】**
   - `config/build_tweaks.prop` 嚴禁寫入 `ro.build.fingerprint`、`ro.product.fingerprint`、`ro.boot.verifiedbootstate`、`ro.build.tags`、`ro.debuggable`、`debug.hwui.renderer=skiavk`、`angle_gl_driver_all_angle=1` 等偽裝或全域覆寫屬性。
   - **嚴禁**將任何第三方 App 加入 `deviceidle whitelist`（唯一例外：`nezha_hw_boot.sh` 僅在舊旗標 `/data/adb/nezha_tuner/line_doze_added` 存在時執行一次移除 LINE 白名單並刪檔）。
   - **MCA 充電黑名單禁區**：嚴禁讀寫 `shipmode_count_reset`、`ovpgate`、`fsw`、`cc_toggle`、`pps_ptf`。
6. **【鐵律 6：Windows 腳本編碼規範與修改後必跑實測】**
   - 所有 `.bat` 必須維持 **100% 純 ASCII + CRLF**（避免 `cmd.exe` `chcp 65001` 多位元組跳行亂碼 Bug），中文與互動邏輯一律放在 **UTF-8 with BOM + CRLF** 的 `.ps1` 中。
   - 所有 `.sh` 必須維持 **無 BOM + LF** 換行。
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
| `OneClick_Build_Nezha.bat` / `scripts/OneClick_Build_Nezha.ps1` | Windows 一鍵建置入口（支援自動偵測 / 中國版 `cn` / 國際版 `global` / **獨立台灣版 `tw`**） |
| `scripts/wsl_oneclick.sh` | WSL 1/2 驅動器（支援 C 槽空間不足時的 F 槽 + `/tmp` 混合雙碟暫存） |
| `build_rom.sh` | 核心建置流水線（支援 `--region tw`、`--custom-boot` 預設 **No-KSU GKI + LKM KernelSU**、`--custom-boot-has-ksu`、`--skip-custom-boot`、`--no-custom-bootanim`、獨立 `config/debloat_tw.list` + `config/keep_tw.list`） |
| `scripts/patch_vendor_boot.sh` | SM8850 `vendor_boot.img` 第一階段 ramdisk `fstab.*` 精準移除 `avb`/`avb=...`（保留 `vendor_boot_stock.img` 與 `VNDRBOOT` 校驗） |
| `Check_ROM_Before_Flash.bat` / `scripts/verify_rom_package.py` | **第 3 關刷前深度體檢工具**：驗證 `super.img` 各子分區與餘裕 (`<50 MiB WARN`)、No-KSU GKI + LKM (`init_boot != init_boot_stock`)、header version / KMI / IKCONFIG、`NezhaHooks`、`bootanimation.zip`（`ZIP_STORED` / `1200 2608 60`）、SHA256 與 11 檔白名單 |
| `flash_rom.bat` / `flash_rom.ps1` / `flash_rom.sh` | **第 4 關防死機安全線刷工具**（11 檔 1 對 1 白名單、`vbmeta*` 原廠 `Flags=0`、三清；模式 `[3]` 救磚支援 `init_boot_stock.img` 及選配還原 `vendor_boot_stock.img` / `boot_stock.img`） |
| `scripts/patch_framework.py` + `scripts/hooks/*.java` | 無鎖零 Binder 讀取 `persist.sys.nezha.*`，`nezha_hooks.dex` 僅注入 `framework.jar`（含 `NezhaHooks`、`NezhaPropsUtils`、`NezhaHideUtils`、`NezhaSceneHook` 含暫態覆蓋層與相機讓位、`NezhaUiHook`） |
| `tools/nezha_touchctl.c` / `tools/nezha_ringd.c` / `tools/gen_bootanimation.py` | 靜態 ARM64 原生工具（`/system_ext/bin/`，`0755`，`u:object_r:system_file:s0`）與「暗黑星環」`1200x2608@60fps` `ZIP_STORED` 開機動畫產生器 |
| `scripts/ksu_boot/*.sh` | 一次性開機腳本：`nezha_upgrade_cleaner.sh`（複合指紋清 `package_cache` 與舊開機動畫快取）、`nezha_zram_early.sh`（`post-fs-data`）、`nezha_hw_boot.sh`（BBRv3/CHT CGNAT/ADIOS/cgroup v2 凍結/uclamp & AOSP Smooth/舊投票交接/NTP/廢棄磁貼冪等清理）、`nezha_firewall_boot.sh`（`NEZHA_FW`）、`nezha_tw_tweaks_boot.sh`（內建於 `/system_ext/etc/nezha/ksu_boot/`，三清開機授權 Root 後自動同步至 `/data/adb/`） |
| `config/debloat_tw.list` / `config/keep_tw.list` | 獨立台灣版（TW / TWXM）去重精簡清單與原生保護白名單（**ROM v2.8.2** 硬保護 `continuity.sdkapp` 於 Gate 2，並保護 `ugd`/`hypercomm`/`vsimcore`/`mircs`/`entitlement.o2`） |
| `app/` → `extras/apks/NezhaControl.apk` | 預編譯簽章 **v2.8.0**（`versionCode=280`）OLED 曜石黑星環控制中心（4 分頁：`✦ 總覽` / `⚡ 顯示硬體` / `❖ 應用偽裝` / `⚙ 系統救援`，單次 `su` 極速快照刷新、內建開機腳本自部署、`<service>` 嚴格 `19`（含 16 顆 QS TileService、2 顆 FGS 與 `NezhaSceneService`）、暗黑星環 Adaptive Icon + `ic_stat_nezha` 透明白狀態列小圖示，預裝於 `system_ext/app/NezhaControl/`） |
| `Sync_With_Gemini.bat` / `scripts/export_gemini_context.py` | 一鍵匯出 `out/GEMINI_PROJECT_SYNC.md` 同步快照 |

---

## 4. `NezhaHooks` ↔ `NezhaControl v2.8.0`（ROM **v2.8.2**）系統屬性協定 (`persist.sys.nezha.*`)

- `persist.sys.nezha.safe_mode` (`0`/`1`)：全域安全熔斷（立即旁路所有框架 Hook）
- `persist.sys.nezha.allow_downgrade` / `disable_sig_verify` / `allow_sig_mismatch` (`0`/`1`)：核心破解開關
- `persist.sys.nezha.screenshot_mode` (`0`/`1`/`2`/`3`) + `ss_list_cnt` / `ss_list_0..N`：解除 `FLAG_SECURE`
- `persist.sys.nezha.hide_apps_enable` (`0`/`1`) + `hide_apps_ver`：原生應用隱藏與按呼叫方選擇性隱藏
- `persist.sys.nezha.scene_auto_enable` (`0`/`1`) + `scene_rules_ver`：事件驅動場景檔位（含暫態覆蓋層防誤降頻）
- `persist.sys.nezha.smart_scene` (`0`/`1`) / `smart_scene_thermal` (`0`/`1`) / `active_scene` (`normal`/`game`/`game_cool`/`game_protect`/`video`/`camera`)：護電池三維自適應智慧場景與相機保護
- `persist.sys.nezha.skip_countdown` (`0`/`1`, 預設 `1`)：縮短 `com.miui.securitycenter` 4–15s 警告倒數至 `100ms`
- `persist.sys.nezha.freeform_unlimited` (`0`/`1`) / `force_high_blur` (`0`/`1`) / `fast_auto_brightness` (`0`/`1`)：小窗上限、高階模糊與自動亮度快速調光
- `persist.sys.nezha.uclamp_smooth` (`0`/`1`, 預設 `1`) / `aosp_smooth` (`0`/`1`, 預設 `0`) / `unlock_fps_throttle` (`0`/`1`, 預設 `1`) / `relax_bg_kill` (`0`/`1`, 預設 `1`)：排程、類原生極致順滑、高刷解鎖與溫和保活
- `persist.sys.nezha.bypass_charge` / `charge_limit` (`0`/`80`/`85`/`90`)：旁路供電與充電上限
- `persist.sys.nezha.touch_rate` (`auto`/`300`/`eco`) / `touch_wet` (`0`/`1`) / `touch_edge` (`0..3`)：`nezha_touchctl` 觸控控制
- `persist.sys.nezha.ring_mode` (`off`/`volume`/`scroll`/`brightness`)：`nezha_ringd` 變焦環映射（關閉零常駐、相機自動讓位）
- `persist.sys.nezha.net_cc_mode` (`bbr3`/`cubic`) / `net_qdisc` (`cake`/`fq`) / `net_cgnat_enable` / `net_keepalive_time` (`240`/`300`/`480`) / `io_adios_enable` / `zram_algo` (`lz4`/`lzo-rle`/`zstd`/`stock`)：網路、I/O 與 ZRAM 調校
