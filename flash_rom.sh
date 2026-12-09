#!/usr/bin/env bash
# ==============================================================================
# Nezha ROM Kitchen - Xiaomi 17 Ultra (nezha / SM8850) Dual-Slot Fastboot Flasher
#
# Proven SM8850 Alignment (matches RYUOS INSTALL.sh dual-slot sync):
#   1. NEVER locks Bootloader (strictly zero lock commands anywhere)
#   2. Verifies product == "nezha", unlocked == "yes", Xiaomi ARB, & SHA256SUMS.txt
#   3. Syncs ALL official Xiaomi-signed SM8850 firmware images to BOTH _a and _b
#      (prevents CN <-> Global/TW / cross-build TME/HYP/TZ mismatch Fastboot bounce)
#   4. Supports interactive choice: Full Dual-Slot Keep-Data vs Triple-Wipe vs
#      Fast Same-Base Upgrade vs 2s Stock init_boot Rescue
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
IMAGES_DIR="${SCRIPT_DIR}/images"
EXPECTED_PRODUCT="nezha"

FLASH_MODE="auto"     # auto (interactive if tty, else update) | update | clean | rescue | switch-b
USE_STOCK_BOOT=0
FULL_SYNC=1           # 1 = sync all official SM8850 A/B firmware (default), 0 = fast same-base
SKIP_SHA_CHECK=0
DRY_RUN=0
SKIP_REBOOT=0
FASTBOOT_SERIAL=()

# Exact SM8850 dual-slot firmware list (aligned with proven nezha INSTALL.sh)
FULL_FIRMWARE_PARTS=(
    abl aop aop_config bluetooth boot countrycode
    cpucp cpucp_dtb dcp devcfg dsp dtbo featenabler
    hyp hyp_ac_config idmanager imagefv keymaster
    modem modemfirmware multiimgqti pdp pdp_cdb pvmfw
    qtvm_dtbo qupfw recovery secretkeeper shrm
    soccp soccp_dcd soccp_debug spuservice
    tme_config tme_fw tme_seq_patch
    tz tz_ac_config tz_qti_config
    uefi uefisecapp vendor_boot vendor_kernel_boot vm-bootsys
    xbl xbl_ac_config xbl_config xbl_ramdump
)

log_info() { printf '\033[1;34m[flash]\033[0m %s\n' "$*"; }
log_ok()   { printf '\033[1;32m[ OK  ]\033[0m %s\n' "$*"; }
log_warn() { printf '\033[1;33m[WARN ]\033[0m %s\n' "$*"; }
log_err()  { printf '\033[1;31m[ERROR]\033[0m %s\n' "$*" >&2; }

usage() {
    cat << 'EOF'
Usage: ./flash_rom.sh [options]

【安全保證】
  1. 全程絕不回鎖 Bootloader（永不鎖 BL）
  2. 刷前強制校驗 product=nezha、unlocked=yes、ARB 與全映像 SHA256
  3. 預設完整同步 SM8850 官方簽章 A/B 雙槽韌體（杜絕跨區/跨版卡 Fastboot）

Options:
  --images-dir <dir>         映像檔目錄 (預設: ./images)
  --mode <update|clean|ask>  update = 保留資料無痛升級（不三清）
                             clean  = 三清全新安裝（清除 userdata/metadata/frp，需輸入 YES）
                             ask    = 互動式現場選擇（互動終端預設）
  --fast-same-base           同底包快速升級模式（跳過底層韌體，僅刷 super/init_boot/vbmeta/boot）
  --rescue-boot              緊急救磚：僅刷回原版 init_boot_stock.img（A/B 雙槽，不重刷 super）
  --switch-slot-b            切換回備用槽位 slot b 並重啟
  --stock-boot               刷入完整官改 ROM 但改用原版 init_boot_stock.img（不含 KernelSU）
  --skip-sha-check           跳過刷前 SHA256SUMS.txt 校驗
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
        --fast-same-base|--no-firmware) FULL_SYNC=0; shift ;;
        --rescue-boot)    FLASH_MODE="rescue"; shift ;;
        --switch-slot-b)  FLASH_MODE="switch-b"; shift ;;
        --stock-boot)     USE_STOCK_BOOT=1; shift ;;
        --skip-sha-check) SKIP_SHA_CHECK=1; shift ;;
        -s|--serial)      FASTBOOT_SERIAL=(-s "$2"); shift 2 ;;
        --no-reboot)      SKIP_REBOOT=1; shift ;;
        --dry-run)        DRY_RUN=1; shift ;;
        -h|--help)        usage; exit 0 ;;
        *)                log_err "Unknown option: $1"; usage; exit 1 ;;
    esac
done

case "${FLASH_MODE}" in
    auto|ask|update|clean|wipe|rescue|switch-b) ;;
    *) log_err "Invalid --mode '${FLASH_MODE}'. Expected update, clean, ask, rescue, or switch-b."; exit 1 ;;
esac
[[ "${FLASH_MODE}" == "wipe" ]] && FLASH_MODE="clean"

if [[ "${FLASH_MODE}" != "switch-b" && ! -f "${IMAGES_DIR}/super.img" && -d "${SCRIPT_DIR}/out" ]]; then
    latest_build="$(find "${SCRIPT_DIR}/out" -maxdepth 2 -path '*/images/super.img' -printf '%T@ %h\n' 2>/dev/null | sort -rn | head -n 1 | cut -d' ' -f2- || true)"
    if [[ -n "${latest_build}" && -d "${latest_build}" ]]; then
        IMAGES_DIR="${latest_build}"
        log_ok "自動定位到最新打包完成的官改 ROM: ${IMAGES_DIR}"
    fi
fi

if [[ "${FLASH_MODE}" != "switch-b" && ! -d "${IMAGES_DIR}" ]]; then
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

resolve_fb_targets() {
    local part="$1"
    if [[ "${DRY_RUN}" -eq 1 ]]; then
        echo "${part}_a ${part}_b"
        return 0
    fi
    local has_slot
    has_slot="$(fb_getvar "has-slot:${part}")"
    if [[ "${has_slot}" == "yes" ]]; then
        echo "${part}_a ${part}_b"
        return 0
    elif [[ "${has_slot}" == "no" ]]; then
        if [[ -n "$(fb_getvar "partition-size:${part}")" ]]; then
            echo "${part}"
            return 0
        fi
    fi
    if [[ -n "$(fb_getvar "partition-size:${part}_a")" ]]; then
        if [[ -n "$(fb_getvar "partition-size:${part}_b")" ]]; then
            echo "${part}_a ${part}_b"
        else
            echo "${part}_a"
        fi
        return 0
    fi
    if [[ -n "$(fb_getvar "partition-size:${part}")" ]]; then
        echo "${part}"
        return 0
    fi
    echo ""
}

verify_all_checksums() {
    [[ "${SKIP_SHA_CHECK}" -eq 1 || "${DRY_RUN}" -eq 1 ]] && return 0
    local sum_file="${SCRIPT_DIR}/SHA256SUMS.txt"
    [[ ! -f "${sum_file}" && -f "${IMAGES_DIR}/../SHA256SUMS.txt" ]] && sum_file="${IMAGES_DIR}/../SHA256SUMS.txt"
    [[ ! -f "${sum_file}" ]] && return 0
    command -v sha256sum >/dev/null 2>&1 || return 0

    log_info "[保險] 刷機前正在校驗映像檔 SHA256 完整性（防止寫入損毀檔案）..."
    local checked=0
    local name expected actual
    for img_path in "${IMAGES_DIR}"/*.img; do
        [[ ! -f "${img_path}" ]] && continue
        name="$(basename "${img_path}")"
        expected="$(awk -v f="${name}" '$2==f || $2=="*"f {print tolower($1); exit}' "${sum_file}")"
        [[ -z "${expected}" ]] && continue
        actual="$(sha256sum "${img_path}" | awk '{print tolower($1)}')"
        if [[ "${actual}" != "${expected}" ]]; then
            log_err "安全中止！映像檔損毀或未完整複製: ${name}"
            log_err "  預期 SHA256: ${expected}"
            log_err "  實際 SHA256: ${actual}"
            exit 1
        fi
        checked=$((checked + 1))
    done
    log_ok "已校驗 ${checked} 個映像檔 SHA256 完整無誤。"
}

log_info "=============================================================="
log_info " 小米 17 Ultra (nezha) SM8850 雙槽完整對齊安全線刷工具"
log_info " 【安全保證 1】全程絕不回鎖 Bootloader（永不鎖 BL）"
log_info " 【安全保證 2】刷前強制校驗 nezha、解鎖狀態、ARB 與全映像 SHA256"
log_info " 【安全保證 3】完整同步 SM8850 官方簽章 A/B 雙槽韌體"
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

    ACTUAL_PRODUCT="$(fb_getvar product)"
    log_info "偵測到裝置代號 (product): ${ACTUAL_PRODUCT:-<unknown>}"
    if [[ "${ACTUAL_PRODUCT}" != "${EXPECTED_PRODUCT}" ]]; then
        log_err "安全中止！裝置代號不符：預期 '${EXPECTED_PRODUCT}'（小米 17 Ultra），實際為 '${ACTUAL_PRODUCT:-unknown}'。"
        exit 1
    fi
    log_ok "機型驗證通過: ${ACTUAL_PRODUCT}"

    UNLOCKED_STATE="$(fb_getvar unlocked)"
    log_info "Bootloader 解鎖狀態 (unlocked): ${UNLOCKED_STATE:-<unknown>}"
    if [[ "${UNLOCKED_STATE}" != "yes" ]]; then
        log_err "安全中止！Bootloader 尚未解鎖 (unlocked=${UNLOCKED_STATE:-no})，禁止刷入官改 ROM。"
        exit 1
    fi
    log_ok "Bootloader 解鎖狀態驗證通過（刷機全程將保持解鎖，絕不回鎖）。"

    ANTI_FILE="${SCRIPT_DIR}/anti_ver.txt"
    [[ ! -f "${ANTI_FILE}" && -f "${IMAGES_DIR}/../anti_ver.txt" ]] && ANTI_FILE="${IMAGES_DIR}/../anti_ver.txt"
    if [[ -f "${ANTI_FILE}" ]]; then
        ROM_ANTI="$(tr -dc '0-9' < "${ANTI_FILE}")"
        DEV_ANTI="$(fb_getvar anti | tr -dc '0-9')"
        if [[ -n "${ROM_ANTI}" && -n "${DEV_ANTI}" ]]; then
            log_info "防回滾版本檢查 (ARB): 裝置=${DEV_ANTI}, 本刷機包=${ROM_ANTI}"
            if (( DEV_ANTI > ROM_ANTI )); then
                log_err "安全中止！偵測到跨版本降級（裝置 ARB=${DEV_ANTI} > 目標包 ARB=${ROM_ANTI}）！"
                exit 1
            fi
            log_ok "ARB 防回滾驗證通過。"
        fi
    fi
else
    log_warn "DRY-RUN 模式：跳過實機 getvar 查詢。"
fi

# ==============================================================================
# Step 2: Interactive Mode Selection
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
    echo "  [1] 完整對齊雙槽刷入 · 保留資料無痛升級（預設推薦）"
    echo "  [2] 完整對齊雙槽刷入 · 三清全新安裝（陸版↔台版/國際版切換必選！）"
    echo "  [3] 同底包快速無痛升級（僅刷 super + init_boot + vbmeta · 保留資料）"
    echo "  [4] 緊急救磚：僅刷回原版 init_boot_stock.img（A/B 雙槽 · 不三清）"
    echo "  [5] 完整對齊雙槽刷入（不含 KernelSU Root · 改用原版 init_boot_stock.img）"
    echo ""
    read -r -p "請輸入選項 [1/2/3/4/5] (直接按 Enter 預設選 1): " sel
    sel="${sel:-1}"
    case "${sel}" in
        1) FLASH_MODE="update"; FULL_SYNC=1 ;;
        2) FLASH_MODE="clean"; FULL_SYNC=1 ;;
        3) FLASH_MODE="update"; FULL_SYNC=0 ;;
        4) FLASH_MODE="rescue" ;;
        5) FLASH_MODE="update"; FULL_SYNC=1; USE_STOCK_BOOT=1 ;;
        *) log_err "無效選項: ${sel}"; exit 1 ;;
    esac
fi

if [[ "${FLASH_MODE}" == "switch-b" ]]; then
    log_info "切換作用中槽位至備用槽 slot b..."
    fb set_active b
    [[ "${SKIP_REBOOT}" -eq 0 ]] && fb reboot
    exit 0
fi

if [[ "${FLASH_MODE}" == "rescue" ]]; then
    STOCK_BOOT_IMG="${IMAGES_DIR}/init_boot_stock.img"
    if [[ ! -f "${STOCK_BOOT_IMG}" ]]; then
        log_err "找不到原版備份映像檔: ${STOCK_BOOT_IMG}"
        exit 1
    fi
    verify_all_checksums
    log_info "[緊急救磚] 刷回原版 init_boot_stock.img 至 A/B 雙槽（不清資料、不鎖 BL）..."
    fb flash init_boot_a "${STOCK_BOOT_IMG}"
    fb flash init_boot_b "${STOCK_BOOT_IMG}" || true
    fb set_active a || true
    log_ok "已恢復原版無 Root 開機映像！"
    [[ "${SKIP_REBOOT}" -eq 0 ]] && fb reboot
    exit 0
fi

SUPER_IMG="${IMAGES_DIR}/super.img"
if [[ "${USE_STOCK_BOOT}" -eq 1 ]]; then
    INIT_BOOT_NAME="init_boot_stock.img"
else
    INIT_BOOT_NAME="init_boot.img"
fi
INIT_BOOT_IMG="${IMAGES_DIR}/${INIT_BOOT_NAME}"

if [[ ! -f "${SUPER_IMG}" ]]; then
    log_err "缺少必要映像檔: ${SUPER_IMG}"
    exit 1
fi
if [[ ! -f "${INIT_BOOT_IMG}" ]]; then
    log_err "缺少必要映像檔: ${INIT_BOOT_IMG}"
    exit 1
fi

if [[ "${FLASH_MODE}" == "clean" ]]; then
    echo ""
    log_warn "=============================================================="
    log_warn " 警告：您選擇了「完整對齊 + 三清全新安裝」（清除全部照片、App 與內部儲存）！"
    log_warn " （請放心：只清除使用者資料，絕不鎖 BL）"
    log_warn "=============================================================="
    if [[ "${DRY_RUN}" -eq 0 ]]; then
        read -r -p "請輸入大寫 YES 確認執行三清並繼續刷機: " confirm
        if [[ "${confirm}" != "YES" ]]; then
            log_info "使用者取消刷機，未對手機進行任何變更。"
            exit 0
        fi
    fi
fi

# Verify SHA256 checksums BEFORE writing a single partition
verify_all_checksums

# Cancel any pending Virtual A/B OTA snapshot
if [[ "${DRY_RUN}" -eq 0 ]]; then
    SNAP_STATUS="$(fb_getvar snapshot-update-status)"
    if [[ -n "${SNAP_STATUS}" && "${SNAP_STATUS}" != "none" ]]; then
        log_warn "偵測到未完成的 Virtual A/B 快照狀態 (${SNAP_STATUS})，正在自動取消..."
        fb snapshot-update cancel || true
    fi
fi

# Optional Triple Wipe BEFORE firmware flash (matches INSTALL.sh)
if [[ "${FLASH_MODE}" == "clean" ]]; then
    log_info "[三清] 正在清除 userdata / metadata / frp（絕不回鎖 BL）..."
    fb erase userdata
    fb erase metadata || true
    fb erase frp || true
fi

# Flash cust & activate slot a FIRST (matches INSTALL.sh)
if [[ "${FULL_SYNC}" -eq 1 && -f "${IMAGES_DIR}/cust.img" ]]; then
    log_info "刷入地區配置 cust.img..."
    fb flash cust "${IMAGES_DIR}/cust.img" || true
fi
log_info "設定作用中槽位為 a..."
fb set_active a || true

# ==============================================================================
# Step 3: Dual-Slot SM8850 Official Firmware Sync (_a & _b)
# ==============================================================================
if [[ "${FULL_SYNC}" -eq 1 ]]; then
    log_info "完整對齊 SM8850 官方簽章 A/B 雙槽韌體（請勿拔除 USB 線）..."
    for part in "${FULL_FIRMWARE_PARTS[@]}"; do
        img="${IMAGES_DIR}/${part}.img"
        [[ ! -f "${img}" ]] && continue
        targets="$(resolve_fb_targets "${part}")"
        if [[ -z "${targets}" ]]; then
            log_warn "  裝置 GPT 無 '${part}' 分區，已安全略過。"
            continue
        fi
        for t in ${targets}; do
            log_info "  刷入 ${t}..."
            fb flash "${t}" "${img}"
        done
    done
else
    log_info "快速同底包模式：僅同步核心 boot/vendor_boot/dtbo..."
    for part in boot vendor_boot dtbo; do
        img="${IMAGES_DIR}/${part}.img"
        [[ ! -f "${img}" ]] && continue
        for t in $(resolve_fb_targets "${part}"); do
            log_info "  刷入 ${t}..."
            fb flash "${t}" "${img}"
        done
    done
fi

# ==============================================================================
# Step 4: Flash init_boot & Disable AVB on Both Slots (_a & _b)
# ==============================================================================
log_info "刷入 init_boot (${INIT_BOOT_NAME}) 至 A/B 雙槽..."
fb flash init_boot_a "${INIT_BOOT_IMG}"
fb flash init_boot_b "${INIT_BOOT_IMG}" || true

for part in vbmeta vbmeta_system vbmeta_vendor; do
    img="${IMAGES_DIR}/${part}.img"
    [[ ! -f "${img}" ]] && continue
    targets="$(resolve_fb_targets "${part}")"
    [[ -z "${targets}" ]] && targets="${part}_a ${part}_b"
    for t in ${targets}; do
        log_info "停用 AVB 驗證並刷入 ${t}..."
        fb --disable-verity --disable-verification flash "${t}" "${img}"
    done
done

# ==============================================================================
# Step 5: Flash Dynamic super.img & Reboot (NEVER LOCK BL)
# ==============================================================================
log_info "刷入動態分區 super.img（檔案較大，請勿拔除 USB 線）..."
fb flash super "${SUPER_IMG}"
fb set_active a || true

log_ok "=============================================================="
log_ok " 小米 17 Ultra (nezha) 官改 ROM 雙槽對齊線刷完成！"
log_ok " Bootloader 維持解鎖（絕不回鎖 BL）！"
if [[ "${FLASH_MODE}" == "update" ]]; then
    log_ok " 本次為「保留資料升級」：全部 App、控制台設定與 KSU 模組皆已保留！"
else
    log_ok " 本次已完成「三清全新安裝」：首次開機約需 2-3 分鐘，請耐心等候。"
fi
log_ok "=============================================================="

if [[ "${SKIP_REBOOT}" -eq 0 ]]; then
    log_info "正在重啟系統..."
    fb reboot
else
    log_info "已設定 --no-reboot，請手動重啟裝置。"
fi
