#!/usr/bin/env bash
# ==============================================================================
# Nezha ROM Kitchen - Safe Fastboot Flashing Script
#
# Target Device : Xiaomi 17 Ultra (codename: nezha, SM8850)
# Safety Gates  :
#   1. Verifies connected fastboot product == "nezha" (prevents wrong-device brick)
#   2. Verifies Bootloader is UNLOCKED ("unlocked: yes")
#   3. Disables AVB verification (--disable-verity --disable-verification) on vbmeta*
#   4. Never wipes userdata unless user explicitly passes --mode clean AND types YES
#   5. Supports --stock-boot to restore init_boot_stock.img in emergencies
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
IMAGES_DIR="${SCRIPT_DIR}/images"
EXPECTED_PRODUCT="nezha"

FLASH_MODE="update"   # update (keep data) | clean (format userdata)
USE_STOCK_BOOT=0
FLASH_FIRMWARE=0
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

Options:
  --images-dir <dir>    Directory containing ROM images (default: ./images)
  --mode <update|clean> update = 保留資料升級 (預設); clean = 雙清重置 (需手動輸入 YES)
  --stock-boot          改刷原版 init_boot_stock.img（不帶 KernelSU，緊急救磚用）
  --flash-firmware      同步刷入底層韌體（boot / vendor_boot / dtbo / modem 等）
  -s, --serial <id>     指定 fastboot 裝置序號
  --no-reboot           刷完後不自動重啟
  --dry-run             僅顯示即將執行的 fastboot 指令，不實際寫入裝置
  -h, --help            顯示說明
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --images-dir)     IMAGES_DIR="$2"; shift 2 ;;
        --mode)           FLASH_MODE="$2"; shift 2 ;;
        --stock-boot)     USE_STOCK_BOOT=1; shift ;;
        --flash-firmware) FLASH_FIRMWARE=1; shift ;;
        -s|--serial)      FASTBOOT_SERIAL=(-s "$2"); shift 2 ;;
        --no-reboot)      SKIP_REBOOT=1; shift ;;
        --dry-run)        DRY_RUN=1; shift ;;
        -h|--help)        usage; exit 0 ;;
        *)                log_err "Unknown option: $1"; usage; exit 1 ;;
    esac
done

case "${FLASH_MODE}" in
    update|clean) ;;
    *) log_err "Invalid --mode '${FLASH_MODE}'. Expected 'update' or 'clean'."; exit 1 ;;
esac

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

# ==============================================================================
# Step 1: Pre-Flight Safety Checks (Device Codename & Bootloader Lock)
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
    log_ok "Bootloader 解鎖狀態驗證通過。"

    CURRENT_SLOT="$(fb_getvar current-slot)"
    [[ -z "${CURRENT_SLOT}" ]] && CURRENT_SLOT="a"
    log_info "目前作用中槽位 (current-slot): ${CURRENT_SLOT}"
else
    log_warn "DRY-RUN 模式：跳過實機 getvar 查詢（實機執行時會強制檢查 product=nezha 與 unlocked=yes）。"
    CURRENT_SLOT="a"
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

# Confirm clean wipe explicitly before doing anything destructive
if [[ "${FLASH_MODE}" == "clean" ]]; then
    echo ""
    log_warn "=============================================================="
    log_warn " 警告：您選擇了 --mode clean（清除全部使用者資料與內部儲存）！"
    log_warn "=============================================================="
    if [[ "${DRY_RUN}" -eq 0 ]]; then
        read -r -p "請輸入大寫 YES 確認清除資料並繼續刷機: " confirm
        if [[ "${confirm}" != "YES" ]]; then
            log_info "使用者取消刷機。"
            exit 0
        fi
    fi
fi

# ==============================================================================
# Step 2: Disable AVB (vbmeta / vbmeta_system / vbmeta_vendor)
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
# Step 3: Flash init_boot (KernelSU LKM or Stock Backup) & Optional Firmware
# ==============================================================================
log_info "刷入 init_boot ($(basename "${INIT_BOOT_IMG}")) 至 a/b 雙槽..."
fb flash init_boot_a "${INIT_BOOT_IMG}"
fb flash init_boot_b "${INIT_BOOT_IMG}"

if [[ "${FLASH_FIRMWARE}" -eq 1 ]]; then
    log_info "刷入底層核心與韌體分區..."
    FW_AB_PARTS=(
        boot vendor_boot dtbo recovery init_boot
        modem dsp bluetooth abl aop aop_config cpucp devcfg featenabler
        hyp imagefv keymaster qupfw shrm tz uefi uefisecapp xbl xbl_config xbl_ramdump
    )
    for part in "${FW_AB_PARTS[@]}"; do
        [[ "${part}" == "init_boot" ]] && continue
        img="${IMAGES_DIR}/${part}.img"
        if [[ -f "${img}" ]]; then
            log_info "  刷入 ${part}_ab..."
            fb flash "${part}_ab" "${img}"
        fi
    done
elif [[ -f "${IMAGES_DIR}/boot.img" ]]; then
    log_info "同步刷入同版本 boot.img 至目前槽位 (${CURRENT_SLOT})..."
    fb flash "boot_${CURRENT_SLOT}" "${IMAGES_DIR}/boot.img"
fi

# ==============================================================================
# Step 4: Flash Dynamic super.img
# ==============================================================================
log_info "刷入動態分區 super.img（檔案較大，請勿拔除 USB 線）..."
fb flash super "${SUPER_IMG}"

# ==============================================================================
# Step 5: Optional Data Wipe (clean mode only) & Reboot
# ==============================================================================
if [[ "${FLASH_MODE}" == "clean" ]]; then
    log_info "執行雙清（清除 userdata 與 metadata）..."
    fb erase metadata || true
    fb erase userdata
    fb format userdata || true
fi

log_ok "=============================================================="
log_ok " 小米 17 Ultra (nezha) 官改 ROM 線刷完成！"
if [[ "${USE_STOCK_BOOT}" -eq 0 ]]; then
    log_ok " 開機進入桌面後，請執行 ./install_ksu_modules.sh 安裝"
    log_ok " ZygiskNext/ReZygisk 與 Integrity-Box 模組。"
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
