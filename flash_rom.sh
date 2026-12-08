#!/usr/bin/env bash
# ==============================================================================
# Nezha ROM Kitchen - Safe Fastboot Flashing & Painless Dirty-Upgrade Script
#
# Target Device : Xiaomi 17 Ultra (codename: nezha, SM8850)
# Safety Gates  :
#   1. NEVER locks Bootloader (strictly zero lock commands; prevents relock brick)
#   2. Verifies connected fastboot product == "nezha" (prevents wrong-device brick)
#   3. Verifies Bootloader is UNLOCKED ("unlocked: yes")
#   4. Verifies Xiaomi Anti-Rollback (ARB): refuses downgrade if device anti > ROM anti
#   5. Interactive choice at flash time: Keep Data (no wipe) vs Triple Wipe (三清)
#      vs 2-Second Stock Boot Rescue (init_boot_stock.img)
#   6. Cancels any pending Virtual A/B OTA snapshot before flashing super.img
#   7. Syncs matching firmware partitions while NEVER touching persist/efs/modemst
#   8. Disables AVB verification (--disable-verity --disable-verification) on vbmeta*
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
IMAGES_DIR="${SCRIPT_DIR}/images"
EXPECTED_PRODUCT="nezha"

FLASH_MODE="auto"     # auto (interactive menu if tty, else update) | update | clean | rescue
USE_STOCK_BOOT=0
FLASH_FIRMWARE=1      # Default ON for painless cross-version dirty upgrades
DRY_RUN=0
SKIP_REBOOT=0
FASTBOOT_SERIAL=()

log_info() { printf '\033[1;34m[flash]\033[0m %s\n' "$*"; }
log_ok()   { printf '\033[1;32m[ OK  ]\033[0m %s\n' "$*"; }
log_warn() { printf '\033[1;33m[WARN ]\033[0m %s\n' "$*"; }
log_err()  { printf '\033[1;31m[ERROR]\033[0m %s\n' "$*" >&2; }

usage() {
    cat << 'EOF'
Usage: ./flash_rom.sh [options]

【安全保證】本腳本全程絕不回鎖 Bootloader（永遠保持 BL 解鎖，避免回鎖死機）。

Options:
  --images-dir <dir>         映像檔目錄 (預設: ./images)
  --mode <update|clean|ask>  update = 保留資料無痛升級（不三清）
                             clean  = 三清全新安裝（清除 userdata/metadata/cache，需輸入 YES）
                             ask    = 互動式現場選擇要不要三清（互動終端預設）
  --rescue-boot              緊急救磚：僅刷回原版 init_boot_stock.img（2 秒完成，不重刷 super）
  --stock-boot               刷入完整官改 ROM 但改用原版 init_boot_stock.img（不含 KernelSU）
  --no-firmware              跳過同步底層韌體（預設開啟以確保跨版本免三清穩定性）
  --flash-firmware           同步刷入底層韌體（預設開啟）
  -s, --serial <id>          指定 fastboot 裝置序號
  --no-reboot                刷完後不自動重啟
  --dry-run                  僅顯示即將執行的 fastboot 指令，不實際寫入裝置
  -h, --help                 顯示說明
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --images-dir)     IMAGES_DIR="$2"; shift 2 ;;
        --mode)           FLASH_MODE="$2"; shift 2 ;;
        --rescue-boot)    FLASH_MODE="rescue"; shift ;;
        --stock-boot)     USE_STOCK_BOOT=1; shift ;;
        --flash-firmware) FLASH_FIRMWARE=1; shift ;;
        --no-firmware)    FLASH_FIRMWARE=0; shift ;;
        -s|--serial)      FASTBOOT_SERIAL=(-s "$2"); shift 2 ;;
        --no-reboot)      SKIP_REBOOT=1; shift ;;
        --dry-run)        DRY_RUN=1; shift ;;
        -h|--help)        usage; exit 0 ;;
        *)                log_err "Unknown option: $1"; usage; exit 1 ;;
    esac
done

case "${FLASH_MODE}" in
    auto|ask|update|clean|wipe|rescue) ;;
    *) log_err "Invalid --mode '${FLASH_MODE}'. Expected update, clean, ask, or rescue."; exit 1 ;;
esac
[[ "${FLASH_MODE}" == "wipe" ]] && FLASH_MODE="clean"

if [[ ! -d "${IMAGES_DIR}" ]]; then
    log_err "找不到映像檔目錄: ${IMAGES_DIR}"
    exit 1
fi

fb() {
    if [[ "${DRY_RUN}" -eq 1 ]]; then
        printf '[DRY-RUN] fastboot %s\n' "$*"
        return 0
    fi
    fastboot "${FASTBOOT_SERIAL[@]}" "$@"
}

fb_getvar() {
    local var="$1"
    fastboot "${FASTBOOT_SERIAL[@]}" getvar "${var}" 2>&1 \
        | awk -F': ' -v k="${var}" 'tolower($1) ~ tolower(k) {print $2; exit}' \
        | tr -d '\r\n '
}

log_info "=============================================================="
log_info " 小米 17 Ultra (nezha) 方案 B 安全線刷工具"
log_info " 【安全保證】全程絕不回鎖 Bootloader（永不鎖 BL，防止死機）"
log_info "=============================================================="

# ==============================================================================
# Step 1: Pre-Flight Safety Checks (Device, Bootloader, ARB)
# ==============================================================================
if [[ "${DRY_RUN}" -eq 0 ]]; then
    if ! command -v fastboot >/dev/null 2>&1; then
        log_err "找不到 fastboot 指令！請先安裝 Android Platform Tools。"
        exit 1
    fi

    log_info "正在檢查 Fastboot 裝置連線..."
    if [[ -z "$(fastboot "${FASTBOOT_SERIAL[@]}" devices | awk '$2=="fastboot"{print $1}')" ]]; then
        log_err "未偵測到處於 Fastboot 模式的裝置！請將手機關機後長按「音量下 + 電源鍵」進入 Fastboot。"
        exit 1
    fi

    # 1. Device codename check (MUST be nezha)
    ACTUAL_PRODUCT="$(fb_getvar product)"
    log_info "偵測到裝置代號 (product): ${ACTUAL_PRODUCT:-<unknown>}"
    if [[ "${ACTUAL_PRODUCT}" != "${EXPECTED_PRODUCT}" ]]; then
        log_err "安全中止！裝置代號不符：預期 '${EXPECTED_PRODUCT}'（小米 17 Ultra），實際為 '${ACTUAL_PRODUCT:-unknown}'。"
        log_err "拒絕刷入以防止跨機型變磚！"
        exit 1
    fi
    log_ok "機型驗證通過: ${ACTUAL_PRODUCT}"

    # 2. Bootloader unlock check (MUST be yes)
    UNLOCKED_STATE="$(fb_getvar unlocked)"
    log_info "Bootloader 解鎖狀態 (unlocked): ${UNLOCKED_STATE:-<unknown>}"
    if [[ "${UNLOCKED_STATE}" != "yes" ]]; then
        log_err "安全中止！Bootloader 尚未解鎖 (unlocked=${UNLOCKED_STATE:-no})，禁止刷入官改 ROM。"
        exit 1
    fi
    log_ok "Bootloader 解鎖狀態驗證通過（刷機全程將保持解鎖，絕不回鎖）。"

    # 3. Xiaomi Anti-Rollback (ARB) protection check
    ANTI_FILE="${SCRIPT_DIR}/anti_ver.txt"
    [[ ! -f "${ANTI_FILE}" && -f "${IMAGES_DIR}/../anti_ver.txt" ]] && ANTI_FILE="${IMAGES_DIR}/../anti_ver.txt"
    if [[ -f "${ANTI_FILE}" ]]; then
        ROM_ANTI="$(tr -dc '0-9' < "${ANTI_FILE}")"
        DEV_ANTI="$(fb_getvar anti | tr -dc '0-9')"
        if [[ -n "${ROM_ANTI}" && -n "${DEV_ANTI}" ]]; then
            log_info "防回滾版本檢查 (ARB): 裝置=${DEV_ANTI}, 本刷機包=${ROM_ANTI}"
            if (( DEV_ANTI > ROM_ANTI )); then
                log_err "安全中止！偵測到跨版本降級（裝置 ARB=${DEV_ANTI} > 目標包 ARB=${ROM_ANTI}）！"
                log_err "強制降級將觸發小米防回滾變磚或資料解密失敗，已中止刷機。"
                exit 1
            fi
            log_ok "ARB 防回滾驗證通過。"
        fi
    fi

    CURRENT_SLOT="$(fb_getvar current-slot)"
    [[ -z "${CURRENT_SLOT}" ]] && CURRENT_SLOT="a"
    log_info "目前作用中槽位 (current-slot): ${CURRENT_SLOT}"
else
    log_warn "DRY-RUN 模式：跳過實機 getvar 查詢（實機執行時會強制檢查 product=nezha、unlocked=yes、ARB 防回滾與 Virtual A/B 快照狀態）。"
    CURRENT_SLOT="a"
fi

# ==============================================================================
# Step 2: Interactive Mode Selection (Keep Data vs Triple Wipe vs Rescue)
# ==============================================================================
if [[ "${FLASH_MODE}" == "auto" ]]; then
    if [[ "${DRY_RUN}" -eq 0 && -t 0 ]]; then
        FLASH_MODE="ask"
    else
        FLASH_MODE="update"
    fi
fi

if [[ "${FLASH_MODE}" == "ask" ]]; then
    echo ""
    echo "請選擇本次安裝模式（全部模式皆「絕不鎖 BL」）："
    echo "  [1] 保留資料無痛升級（不三清 · 預設）"
    echo "  [2] 三清全新安裝（清除全部資料 · 建議首次從官方轉官改時使用）"
    echo "  [3] 緊急救磚：僅刷回原版 init_boot_stock.img（2 秒完成 · 不三清）"
    echo "  [4] 刷入完整官改 ROM（不含 KernelSU Root · 不三清）"
    echo ""
    read -r -p "請輸入選項 [1/2/3/4] (直接按 Enter 預設選 1 - 不三清升級): " sel
    sel="${sel:-1}"
    case "${sel}" in
        1) FLASH_MODE="update" ;;
        2) FLASH_MODE="clean" ;;
        3) FLASH_MODE="rescue" ;;
        4) FLASH_MODE="update"; USE_STOCK_BOOT=1 ;;
        *) log_err "無效選項: ${sel}"; exit 1 ;;
    esac
fi

# Fast 2-second rescue mode: restore stock init_boot only
if [[ "${FLASH_MODE}" == "rescue" ]]; then
    STOCK_BOOT_IMG="${IMAGES_DIR}/init_boot_stock.img"
    if [[ ! -f "${STOCK_BOOT_IMG}" ]]; then
        log_err "找不到原版備份映像檔: ${STOCK_BOOT_IMG}"
        exit 1
    fi
    log_info "[緊急救磚] 刷回原版 init_boot_stock.img 至 a/b 雙槽（不清資料、不鎖 BL）..."
    fb flash init_boot_a "${STOCK_BOOT_IMG}"
    fb flash init_boot_b "${STOCK_BOOT_IMG}"
    log_ok "已恢復原版無 Root 開機映像！"
    if [[ "${SKIP_REBOOT}" -eq 0 ]]; then
        fb reboot
    fi
    exit 0
fi

# Verify required images exist
SUPER_IMG="${IMAGES_DIR}/super.img"
if [[ "${USE_STOCK_BOOT}" -eq 1 ]]; then
    INIT_BOOT_IMG="${IMAGES_DIR}/init_boot_stock.img"
else
    INIT_BOOT_IMG="${IMAGES_DIR}/init_boot.img"
fi

if [[ ! -f "${SUPER_IMG}" ]]; then
    log_err "缺少必要映像檔: ${SUPER_IMG}"
    exit 1
fi
if [[ ! -f "${INIT_BOOT_IMG}" ]]; then
    log_err "缺少必要映像檔: ${INIT_BOOT_IMG}"
    exit 1
fi

# Confirm triple wipe explicitly before doing anything destructive
if [[ "${FLASH_MODE}" == "clean" ]]; then
    echo ""
    log_warn "=============================================================="
    log_warn " 警告：您選擇了「三清全新安裝」（清除全部照片、App 與內部儲存）！"
    log_warn " （請放心：只清除使用者資料，絕不會回鎖 Bootloader）"
    log_warn "=============================================================="
    if [[ "${DRY_RUN}" -eq 0 ]]; then
        read -r -p "請輸入大寫 YES 確認執行三清並繼續刷機: " confirm
        if [[ "${confirm}" != "YES" ]]; then
            log_info "使用者取消刷機，未對手機進行任何變更。"
            exit 0
        fi
    fi
fi

# Cancel any pending Virtual A/B OTA snapshot so super.img flashes cleanly
if [[ "${DRY_RUN}" -eq 0 ]]; then
    SNAP_STATUS="$(fb_getvar snapshot-update-status)"
    if [[ -n "${SNAP_STATUS}" && "${SNAP_STATUS}" != "none" ]]; then
        log_warn "偵測到未完成的 Virtual A/B 快照狀態 (${SNAP_STATUS})，正在自動取消以確保順利刷入..."
        fb snapshot-update cancel || true
    fi
fi

# ==============================================================================
# Step 3: Disable AVB (vbmeta / vbmeta_system / vbmeta_vendor)
# ==============================================================================
flash_vbmeta_ab() {
    local part="$1"
    local img="${IMAGES_DIR}/${part}.img"
    if [[ -f "${img}" ]]; then
        log_info "停用 AVB 驗證並刷入 ${part} (a/b 雙槽)..."
        fb --disable-verity --disable-verification flash "${part}_a" "${img}"
        fb --disable-verity --disable-verification flash "${part}_b" "${img}"
    fi
}

flash_vbmeta_ab "vbmeta"
flash_vbmeta_ab "vbmeta_system"
flash_vbmeta_ab "vbmeta_vendor"

# ==============================================================================
# Step 4: Flash init_boot (KernelSU LKM or Stock Backup) & Matching Firmware
# ==============================================================================
log_info "刷入 init_boot ($(basename "${INIT_BOOT_IMG}")) 至 a/b 雙槽..."
fb flash init_boot_a "${INIT_BOOT_IMG}"
fb flash init_boot_b "${INIT_BOOT_IMG}"

if [[ "${FLASH_FIRMWARE}" -eq 1 ]]; then
    log_info "同步刷入同版本底層韌體（確保跨版本無痛升級 Wi-Fi / 相機 / 指紋 / 基頻一致，絕不清除資料）..."
    # Safe firmware allowlist: NEVER includes userdata, metadata, persist, modemst1/2, fsg, efs, cust
    FW_AB_PARTS=(
        boot vendor_boot dtbo recovery pvmfw
        modem dsp bluetooth abl aop aop_config cpucp devcfg featenabler
        hyp imagefv keymaster keymint qupfw shrm tz uefi uefisecapp
        xbl xbl_config xbl_ramdump
    )
    for part in "${FW_AB_PARTS[@]}"; do
        img="${IMAGES_DIR}/${part}.img"
        if [[ -f "${img}" ]]; then
            log_info "  刷入 ${part} (a/b 雙槽)..."
            fb flash "${part}_a" "${img}"
            fb flash "${part}_b" "${img}"
        fi
    done
elif [[ -f "${IMAGES_DIR}/boot.img" ]]; then
    log_info "同步刷入同版本 boot.img 至目前槽位 (${CURRENT_SLOT})..."
    fb flash "boot_${CURRENT_SLOT}" "${IMAGES_DIR}/boot.img"
fi

# ==============================================================================
# Step 5: Flash Dynamic super.img & Activate Slot A
# ==============================================================================
log_info "刷入動態分區 super.img（檔案較大，請勿拔除 USB 線）..."
fb flash super "${SUPER_IMG}"
log_info "切換作用中槽位至 a（對應 super.img 槽位）..."
fb set_active a || true

# ==============================================================================
# Step 6: Optional Triple Wipe (clean mode only) & Reboot (NEVER LOCK BL)
# ==============================================================================
if [[ "${FLASH_MODE}" == "clean" ]]; then
    log_info "執行三清（清除 userdata / metadata / cache，絕不回鎖 BL）..."
    fb erase metadata || true
    fb erase cache || true
    fb -w || fb erase userdata
fi

log_ok "=============================================================="
log_ok " 小米 17 Ultra (nezha) 官改 ROM 線刷完成！（Bootloader 維持解鎖）"
if [[ "${FLASH_MODE}" == "update" ]]; then
    log_ok " 本次為「保留資料升級」：全部 App、控制台設定與 KSU 模組皆已保留！"
else
    log_ok " 本次已完成「三清全新安裝」：首次開機約需 2-3 分鐘，請耐心等候。"
fi
if [[ "${USE_STOCK_BOOT}" -eq 0 ]]; then
    log_ok " 若為首次刷入，開機後請執行 ./install_ksu_modules.sh 安裝"
    log_ok " ZygiskNext/ReZygisk、Integrity-Box 與升級快取自動清理腳本。"
else
    log_ok " 已刷入原版 init_boot_stock.img（無 KernelSU）。"
fi
log_ok "=============================================================="

if [[ "${SKIP_REBOOT}" -eq 0 ]]; then
    log_info "正在重啟系統..."
    fb reboot
else
    log_info "已設定 --no-reboot，請手動重啟裝置。"
fi
