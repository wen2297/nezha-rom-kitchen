#!/usr/bin/env bash
# ==============================================================================
# Nezha ROM Kitchen - Ultra-Safe Fastboot Flasher (Anti-Hardbrick Edition)
#
# Target Device : Xiaomi 17 Ultra (codename: nezha, SM8850)
# Anti-Hardbrick Guarantees (Fastboot ALWAYS Survives):
#   1. NEVER locks Bootloader (strictly zero lock commands)
#   2. NEVER touches Qualcomm bootloader/radio/VM/sensitive chain (xbl/abl/tz/
#      hyp/uefi/aop/shrm/devcfg/keymint/modem/dsp/bluetooth/pvmfw/cust/persist)
#   3. Hardcoded 1-to-1 high-level allowlist + SHA256SUMS.txt verification
#   4. Stock vbmeta Flags=0 (NO --disable-verity/--disable-verification); AVB
#      is stripped cleanly from vendor_boot fstab while keeping *_stock.img
#   5. Verifies product == "nezha", unlocked == "yes", ARB, and super capacity
#   6. Note on Slot B: under shared-super Virtual A/B, Slot B is NOT an
#      independent fallback OS; real rescue relies on intact Fastboot +
#      init_boot_stock.img / vendor_boot_stock.img backups.
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
IMAGES_DIR="${SCRIPT_DIR}/images"
EXPECTED_PRODUCT="nezha"

FLASH_MODE="auto"     # auto (interactive if tty, else update) | update | clean | rescue | switch-b
USE_STOCK_BOOT=0
RESCUE_VENDOR_BOOT=0
ALLOW_UNVERIFIED=0
SKIP_SHA_CHECK=0
AUTO_YES=0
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

【五重防死機安全保證】
  1. 全程絕不回鎖 Bootloader（永不鎖 BL）
  2. 絕不刷寫高通底層引導/基頻/VM/敏感分區（永保 Fastboot 模式不進 9008）
  3. 嚴格 11 檔 1 對 1 高層白名單 ＋ 刷前 SHA256 ＋ 二進位魔術字/Flags=0 覆核
  4. 強制校驗 PREFLASH_VERIFIED.json 體檢通行證（防刷未驗包或過期舊包）
  5. 多裝置／FastbootD／低電量 (<3.7V)／ARB／super 邏輯容量即時攔截
     （註：共享 super 架構下 Slot B 非獨立備援系統，真正救磚依賴完好 Fastboot 與 stock 備份）

Options:
  --images-dir <dir>         映像檔目錄 (預設: ./images)
  --mode <update|clean|ask>  update = 保留資料無痛升級（不三清）
                             clean  = 三清全新安裝（清除 userdata 與 metadata，需輸入 YES）
                             ask    = 互動式現場選擇要不要三清（互動終端預設）
  --rescue-boot              緊急救磚：預設僅刷回原版 init_boot_stock.img（不三清）
  --rescue-vendor-boot       搭配 --rescue-boot 一併刷回原版 vendor_boot_stock.img（預設不覆寫）
  --switch-slot-b            進階切換作用中槽位至 slot b
  --stock-boot               刷入完整官改 ROM 但改用原版 init_boot_stock.img（不含 KernelSU）
  --allow-unverified         允許略過 PREFLASH_VERIFIED.json 體檢通行證（高風險，不建議）
  --skip-sha-check           跳過刷前 SHA256SUMS.txt 校驗
  -y, --yes                  跳過刷寫前確認提示（非互動自動化用）
  -s, --serial <id>          指定 fastboot 裝置序號
  --no-reboot                刷完後不自動重啟
  --dry-run                  僅顯示即將執行的 fastboot 指令，不實際寫入裝置
  -h, --help                 顯示說明
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --images-dir)         IMAGES_DIR="$2"; shift 2 ;;
        --mode)               FLASH_MODE="$2"; shift 2 ;;
        --rescue-boot)        FLASH_MODE="rescue"; shift ;;
        --rescue-vendor-boot) RESCUE_VENDOR_BOOT=1; shift ;;
        --switch-slot-b)      FLASH_MODE="switch-b"; shift ;;
        --stock-boot)         USE_STOCK_BOOT=1; shift ;;
        --allow-unverified)   ALLOW_UNVERIFIED=1; shift ;;
        --skip-sha-check)     SKIP_SHA_CHECK=1; shift ;;
        -y|--yes)             AUTO_YES=1; shift ;;
        -s|--serial)          FASTBOOT_SERIAL=(-s "$2"); shift 2 ;;
        --no-reboot)          SKIP_REBOOT=1; shift ;;
        --dry-run)            DRY_RUN=1; shift ;;
        -h|--help)            usage; exit 0 ;;
        *)                    log_err "Unknown option: $1"; usage; exit 1 ;;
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

RELEASE_DIR="$(cd "${IMAGES_DIR}/.." 2>/dev/null && pwd || echo "${SCRIPT_DIR}")"

# Gate 4: Strict 11-file high-level allowlist check
check_images_allowlist() {
    local f fname
    for f in "${IMAGES_DIR}"/*; do
        [[ ! -f "${f}" ]] && continue
        fname="$(basename "${f}")"
        case "${fname}" in
            vbmeta.img|vbmeta_system.img|vbmeta_vendor.img|boot.img|boot_stock.img|vendor_boot.img|vendor_boot_stock.img|dtbo.img|init_boot.img|init_boot_stock.img|super.img)
                ;;
            *)
                log_err "Gate 4 安全中止！映像目錄混入非 11 檔高層白名單檔案: ${fname}"
                log_err "為杜絕 9008 死機，拒絕執行刷寫！請移除此檔案並重新檢查刷機包。"
                exit 1
                ;;
        esac
    done
    log_ok "Gate 4: 映像目錄嚴格 11 檔高層白名單複核通過（零底層/基頻/敏感禁區檔案）。"
}

fb() {
    if [[ "${DRY_RUN}" -eq 1 ]]; then
        printf '[DRY-RUN] fastboot %s\n' "$*"
        return 0
    fi
    fastboot "${FASTBOOT_SERIAL[@]}" "$@"
}

fb_getvar() {
    local var="$1"
    local out
    out="$(fastboot "${FASTBOOT_SERIAL[@]}" getvar "${var}" 2>&1 || true)"
    printf '%s\n' "${out}" \
        | awk -F': ' -v k="${var}" '
            {
                k1 = tolower($1)
                sub(/^[[:space:]]+/, "", k1)
                sub(/^\(bootloader\)[[:space:]]*/, "", k1)
                sub(/[[:space:]]+$/, "", k1)
                if (k1 == tolower(k) && val == "") {
                    val = $2
                }
            }
            END { print val }
        ' \
        | tr -d '\r\n '
}

resolve_sum_file() {
    if [[ -f "${RELEASE_DIR}/SHA256SUMS.txt" ]]; then
        echo "${RELEASE_DIR}/SHA256SUMS.txt"
    elif [[ -f "${SCRIPT_DIR}/SHA256SUMS.txt" ]]; then
        echo "${SCRIPT_DIR}/SHA256SUMS.txt"
    else
        echo ""
    fi
}

verify_preflash_passport() {
    local passport_file="${RELEASE_DIR}/PREFLASH_VERIFIED.json"
    [[ ! -f "${passport_file}" && -f "${SCRIPT_DIR}/PREFLASH_VERIFIED.json" ]] && passport_file="${SCRIPT_DIR}/PREFLASH_VERIFIED.json"
    local sum_file
    sum_file="$(resolve_sum_file)"

    if [[ "${ALLOW_UNVERIFIED}" -eq 1 ]]; then
        log_warn "=============================================================="
        log_warn " [高風險警告] 已指定 --allow-unverified，跳過 PREFLASH_VERIFIED.json 體檢通行證驗證！"
        log_warn "=============================================================="
        return 0
    fi

    if [[ ! -f "${passport_file}" ]]; then
        log_err "安全中止！找不到刷前體檢通行證 PREFLASH_VERIFIED.json！"
        log_err "請先執行 Check_ROM_Before_Flash.bat（或 python3 scripts/verify_rom_package.py --release-dir \"${RELEASE_DIR}\"）通過體檢後再刷機。"
        exit 1
    fi
    if [[ -z "${sum_file}" || ! -f "${sum_file}" ]]; then
        log_err "安全中止！找不到 SHA256SUMS.txt，無法驗證 PREFLASH_VERIFIED.json 雜湊綁定！"
        exit 1
    fi

    if ! python3 - "${passport_file}" "${sum_file}" << 'PYEOF'
import hashlib, json, sys
from pathlib import Path
p_path, s_path = Path(sys.argv[1]), Path(sys.argv[2])
try:
    data = json.loads(p_path.read_text(encoding="utf-8"))
except Exception as exc:
    print(f"PREFLASH_VERIFIED.json 解析失敗: {exc}", file=sys.stderr)
    sys.exit(1)
if data.get("status") != "PASS":
    print(f"PREFLASH_VERIFIED.json status={data.get('status')!r} != 'PASS'", file=sys.stderr)
    sys.exit(1)
expected_h = str(data.get("sha256sums_hash", "")).lower().strip()
actual_h = hashlib.sha256(s_path.read_bytes()).hexdigest().lower()
if not expected_h or expected_h != actual_h:
    print(f"PREFLASH_VERIFIED.json 已過期或與當前 SHA256SUMS.txt 不符！expected={expected_h[:12]} actual={actual_h[:12]}", file=sys.stderr)
    sys.exit(1)
PYEOF
    then
        log_err "安全中止！體檢通行證驗證失敗！請重新執行 Check_ROM_Before_Flash.bat 後再刷機。"
        exit 1
    fi
    log_ok "體檢通行證驗證通過: PREFLASH_VERIFIED.json (status=PASS, 與 SHA256SUMS.txt 100% 綁定)。"
}

verify_checksums() {
    if [[ "${SKIP_SHA_CHECK}" -eq 1 ]]; then
        log_warn "已指定 --skip-sha-check，跳過 SHA256SUMS.txt 完整性校驗。"
        return 0
    fi
    local sum_file
    sum_file="$(resolve_sum_file)"
    if [[ -z "${sum_file}" || ! -f "${sum_file}" ]]; then
        log_err "安全中止！找不到 SHA256SUMS.txt，禁止在缺少雜湊清單的狀況下刷機！（若確需強制跳過請加 --skip-sha-check）"
        exit 1
    fi
    if ! command -v sha256sum >/dev/null 2>&1; then
        log_err "安全中止！系統缺少 sha256sum 指令，無法驗證映像檔完整性！"
        exit 1
    fi

    log_info "[保險] 刷機前正在校驗映像檔 SHA256 完整性（嚴禁缺檔靜默跳過）..."
    local name expected actual
    for name in "$@"; do
        [[ ! -f "${IMAGES_DIR}/${name}" ]] && continue
        expected="$(awk -v f="${name}" '$2==f || $2=="*"f {print tolower($1); exit}' "${sum_file}")"
        if [[ -z "${expected}" ]]; then
            log_err "安全中止！待刷映像檔 '${name}' 未列於 SHA256SUMS.txt 清單中，拒絕寫入！"
            exit 1
        fi
        actual="$(sha256sum "${IMAGES_DIR}/${name}" | awk '{print tolower($1)}')"
        if [[ "${actual}" != "${expected}" ]]; then
            log_err "安全中止！映像檔損毀或未完整複製: ${name}"
            log_err "  預期 SHA256: ${expected}"
            log_err "  實際 SHA256: ${actual}"
            exit 1
        fi
        log_ok "  校驗通過: ${name}"
    done
}

verify_binary_headers() {
    local mode_kind="$1"
    shift
    python3 - "${IMAGES_DIR}" "${mode_kind}" "$@" << 'PYEOF'
import struct, sys
from pathlib import Path

images_dir = Path(sys.argv[1])
mode_kind = sys.argv[2]
files = sys.argv[3:]

if mode_kind == "full":
    for req_vb in ("vbmeta.img", "vbmeta_system.img"):
        if not (images_dir / req_vb).is_file():
            print(f"安全中止！缺少必要原廠 AVB 映像檔: {req_vb}", file=sys.stderr)
            sys.exit(1)

for fname in files:
    p = images_dir / fname
    if not p.is_file():
        continue
    with p.open("rb") as rf:
        hdr = rf.read(124)
    if fname.startswith("vbmeta") and fname.endswith(".img"):
        if len(hdr) < 124 or hdr[:4] != b"AVB0":
            print(f"安全中止！{fname} 非合法 AVB0 映像檔（或長度 < 124 bytes）！", file=sys.stderr)
            sys.exit(1)
        if hdr[123] != 0:
            print(f"安全中止！{fname} Flags byte[123]=0x{hdr[123]:02x} != 0（SM8850 必須為原廠 Flags=0）！", file=sys.stderr)
            sys.exit(1)
    elif fname in ("boot.img", "boot_stock.img", "init_boot.img", "init_boot_stock.img"):
        if hdr[:8] != b"ANDROID!":
            print(f"安全中止！{fname} 開頭魔術字非 ANDROID!！", file=sys.stderr)
            sys.exit(1)
    elif fname in ("vendor_boot.img", "vendor_boot_stock.img"):
        if hdr[:8] != b"VNDRBOOT":
            print(f"安全中止！{fname} 開頭魔術字非 VNDRBOOT！", file=sys.stderr)
            sys.exit(1)
    elif fname == "super.img":
        if len(hdr) < 28:
            print("安全中止！super.img 檔案過小！", file=sys.stderr)
            sys.exit(1)
        magic = struct.unpack_from("<I", hdr, 0)[0]
        if magic != 0xED26FF3A:
            print(f"安全中止！super.img 非合法 Android Sparse 映像 (magic=0x{magic:08x})！", file=sys.stderr)
            sys.exit(1)
PYEOF
    log_ok "二進位魔術字與 vbmeta Flags=0 覆核全數通過。"
}

log_info "=============================================================="
log_info " 小米 17 Ultra (nezha) 方案 B 五重防死機安全線刷工具"
log_info " 【保險 1】全程絕不回鎖 Bootloader（永不鎖 BL）"
log_info " 【保險 2】絕不刷寫高通底層引導/基頻/VM/敏感分區（永不進 9008）"
log_info " 【保險 3】11 檔 1 對 1 白名單 ＋ SHA256 ＋ 二進位魔術字/Flags=0"
log_info " 【保險 4】強制校驗 PREFLASH_VERIFIED.json 體檢通行證"
log_info " 【保險 5】多裝置／FastbootD／低電量／ARB／super 容量即時攔截"
log_info "=============================================================="

# ==============================================================================
# Step 1: Pre-Flight Safety Checks (Fastboot Version, Multi-Device, Mode, Battery, Product, BL, ARB)
# ==============================================================================
if [[ "${DRY_RUN}" -eq 0 ]]; then
    if ! command -v fastboot >/dev/null 2>&1; then
        log_err "找不到 fastboot 指令！請先安裝 Android Platform Tools。"
        exit 1
    fi

    # Check fastboot tool version (warn if major < 34)
    FB_VER_LINE="$(fastboot --version 2>&1 | head -n 1 || true)"
    FB_MAJOR="$(echo "${FB_VER_LINE}" | sed -nE 's/.*version[[:space:]]+([0-9]+)\..*/\1/p' | head -n 1 || true)"
    if [[ -n "${FB_MAJOR}" && "${FB_MAJOR}" -lt 34 ]]; then
        log_warn "偵測到較舊版本 fastboot (${FB_VER_LINE})！建議升級至 Android Platform Tools r34+ 以完整支援 SM8850。"
    fi

    log_info "正在檢查 Fastboot 裝置連線..."
    if [[ ${#FASTBOOT_SERIAL[@]} -eq 0 ]]; then
        mapfile -t FB_DEVS < <(fastboot devices | awk '$2=="fastboot"{print $1}')
        if [[ ${#FB_DEVS[@]} -eq 0 ]]; then
            log_err "未偵測到處於 Fastboot 模式的裝置！請將手機關機後長按「音量下 + 電源鍵」進入 Fastboot。"
            exit 1
        elif [[ ${#FB_DEVS[@]} -gt 1 ]]; then
            log_err "安全中止！同時偵測到 ${#FB_DEVS[@]} 台 Fastboot 裝置 (${FB_DEVS[*]})！"
            log_err "為防誤刷錯機型，請拔除多餘手機，或使用 -s <序號> 明確指定目標裝置。"
            exit 1
        fi
    else
        if [[ -z "$(fastboot "${FASTBOOT_SERIAL[@]}" devices | awk '$2=="fastboot"{print $1}')" ]]; then
            log_err "未偵測到指定序號的 Fastboot 裝置！"
            exit 1
        fi
    fi

    # Guard against accidental FastbootD (userspace) mode
    IS_USERSPACE="$(fb_getvar is-userspace)"
    if [[ "${IS_USERSPACE}" == "yes" ]]; then
        log_err "安全中止！偵測到手機目前處於 FastbootD (is-userspace=yes) 模式！"
        log_err "請先執行 'fastboot reboot bootloader' 回到橘色 Bootloader Fastboot 畫面後再刷機。"
        exit 1
    fi

    # Guard against low battery (< 3700 mV / 3.7 V) to prevent power-off mid-super flash
    BAT_RAW="$(fb_getvar battery-voltage)"
    if [[ -n "${BAT_RAW}" ]]; then
        BAT_MV="$(python3 - "${BAT_RAW}" << 'PYEOF' 2>/dev/null || true
import re, sys
s = sys.argv[1].strip().lower()
m = re.search(r"([0-9]+(?:\.[0-9]+)?)", s)
if m:
    val = float(m.group(1))
    if "mv" in s or val > 100.0:
        print(int(val))
    else:
        print(int(val * 1000))
PYEOF
)"
        if [[ -n "${BAT_MV}" ]]; then
            log_info "裝置電池電壓 (battery-voltage): ${BAT_MV} mV (${BAT_RAW})"
            if (( BAT_MV >= 2000 && BAT_MV < 3700 )); then
                log_err "安全中止！裝置電量過低 (${BAT_MV} mV < 3700 mV 安全門檻)！"
                log_err "寫入大型 super.img 中途斷電恐造成系統損毀，請先充電後再試。"
                exit 1
            elif (( BAT_MV < 2000 )); then
                log_warn "電池電壓讀值異常或感測器未上報 (${BAT_MV} mV)，請自行確認手機電量高於 30% 後繼續。"
            fi
        fi
    fi

    # Print device telemetry (current-slot, max-download-size, version-bootloader, version-baseband, oem hwid)
    CUR_SLOT="$(fb_getvar current-slot)"
    MAX_DL="$(fb_getvar max-download-size)"
    VER_BL="$(fb_getvar version-bootloader)"
    VER_BB="$(fb_getvar version-baseband)"
    OEM_HWID="$(fastboot "${FASTBOOT_SERIAL[@]}" oem hwid 2>&1 | tr '\r\n' ' ' | sed -E 's/[[:space:]]+/ /g' | cut -c1-120 || true)"
    log_info "裝置資訊: slot=${CUR_SLOT:-?} | max-dl=${MAX_DL:-?} | bl=${VER_BL:-?} | bb=${VER_BB:-?}"
    [[ -n "${OEM_HWID}" ]] && log_info "裝置 HWID: ${OEM_HWID}"

    BUILD_INFO_F="${RELEASE_DIR}/BUILD_INFO.txt"
    if [[ -f "${BUILD_INFO_F}" && -n "${OEM_HWID}" ]] && ! [[ "${OEM_HWID}" =~ ([Ff][Aa][Ii][Ll][Ee][Dd]|[Uu][Nn][Kk][Nn][Oo][Ww][Nn][[:space:]]+[Cc][Oo][Mm][Mm][Aa][Nn][Dd]) ]]; then
        ROM_REGION="$(sed -nE 's/^Region Profile[[:space:]]*:[[:space:]]*(.+)$/\1/p' "${BUILD_INFO_F}" | head -n 1 | tr -d '\r\n ' || true)"
        if [[ "${ROM_REGION}" == "global" && "${OEM_HWID}" =~ (^|[^[:alnum:]_])[Cc][Nn]([^[:alnum:]_]|$) ]]; then
            log_warn "跨區提醒：裝置 HWID 含 CN 標記，但本刷機包為 global 國際版；請確認已先以官方同區線刷包 flash_all 對齊底層韌體！"
        elif [[ "${ROM_REGION}" == "cn" && "${OEM_HWID}" =~ (^|[^[:alnum:]_])([Gg][Ll][Oo][Bb][Aa][Ll]|[Ee][Ee][Aa]|[Tt][Ww])([^[:alnum:]_]|$) ]]; then
            log_warn "跨區提醒：裝置 HWID 含國際/台版標記，但本刷機包為 cn 陸版；請確認已先以官方同區線刷包 flash_all 對齊底層韌體！"
        fi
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
    ANTI_FILE="${RELEASE_DIR}/anti_ver.txt"
    [[ ! -f "${ANTI_FILE}" && -f "${SCRIPT_DIR}/anti_ver.txt" ]] && ANTI_FILE="${SCRIPT_DIR}/anti_ver.txt"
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
else
    log_warn "DRY-RUN 模式：跳過實機 getvar 查詢（仍強制執行白名單、體檢通行證、SHA256 與二進位標頭驗證）。"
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
    echo "請選擇本次安裝模式（全部模式皆「永保 Fastboot · 絕不鎖 BL」）："
    echo "  [1] 保留資料無痛升級（不三清 · 預設）"
    echo "  [2] 三清全新安裝（清除全部資料 · 建議首次從官方轉官改時使用）"
    echo "  [3] 緊急救磚：僅刷回原版 init_boot_stock.img（2 秒完成 · 不三清）"
    echo "  [4] 刷入完整官改 ROM（不含 KernelSU Root · 不三清）"
    echo "  [5] 進階救援（重啟至 Recovery / FastbootD / ADB 停用全部 KSU 模組）"
    echo ""
    read -r -p "請輸入選項 [1/2/3/4/5] (直接按 Enter 預設選 1 - 不三清升級): " sel
    sel="${sel:-1}"
    case "${sel}" in
        1) FLASH_MODE="update" ;;
        2) FLASH_MODE="clean" ;;
        3) FLASH_MODE="rescue" ;;
        4) FLASH_MODE="update"; USE_STOCK_BOOT=1 ;;
        5)
            echo "  [A] 重啟至 Recovery  |  [B] 重啟至 FastbootD  |  [C] ADB 停用全部 KSU 模組"
            read -r -p "請選擇 [A/B/C]: " sub
            case "${sub}" in
                A|a) fb reboot recovery; exit 0 ;;
                B|b) fb reboot fastboot; exit 0 ;;
                C|c)
                    adb wait-for-device
                    adb shell 'su -c "for d in /data/adb/modules/*; do [ -d \"\$d\" ] && touch \"\$d/disable\"; done"'
                    adb reboot
                    exit 0
                    ;;
                *) exit 0 ;;
            esac
            ;;
        *) log_err "無效選項: ${sel}"; exit 1 ;;
    esac
fi

if [[ "${FLASH_MODE}" == "switch-b" ]]; then
    log_info "[緊急逃生] 切換作用中槽位至備用槽 slot b..."
    fb set_active b
    [[ "${SKIP_REBOOT}" -eq 0 ]] && fb reboot
    exit 0
fi

if [[ "${FLASH_MODE}" == "rescue" ]]; then
    check_images_allowlist
    STOCK_BOOT_IMG="${IMAGES_DIR}/init_boot_stock.img"
    STOCK_VBOOT_IMG="${IMAGES_DIR}/vendor_boot_stock.img"
    if [[ ! -f "${STOCK_BOOT_IMG}" ]]; then
        log_err "找不到原版備份映像檔: ${STOCK_BOOT_IMG}"
        exit 1
    fi
    DO_RESCUE_VBOOT=0
    if [[ -f "${STOCK_VBOOT_IMG}" ]]; then
        if [[ "${RESCUE_VENDOR_BOOT}" -eq 1 ]]; then
            DO_RESCUE_VBOOT=1
        elif [[ "${DRY_RUN}" -eq 0 && -t 0 ]]; then
            echo ""
            log_warn "偵測到原廠 vendor_boot_stock.img。"
            log_warn "注意：原廠 vendor_boot 帶有 AVB 驗證，若手機仍安裝修改過的 super.img，覆寫回去可能無法開機！"
            read -r -p "是否也要一併刷回 vendor_boot_stock.img -> vendor_boot_a？[y/N] (預設 N 僅救回 init_boot): " rv_ans
            if [[ "${rv_ans}" =~ ^[Yy]$ ]]; then
                DO_RESCUE_VBOOT=1
            fi
        fi
    fi

    DO_RESCUE_KERNEL=0
    STOCK_KERNEL_IMG="${IMAGES_DIR}/boot_stock.img"
    if [[ -f "${STOCK_KERNEL_IMG}" && "${DRY_RUN}" -eq 0 && -t 0 ]]; then
        echo ""
        log_warn "偵測到原廠核心 boot_stock.img（自編 GKI 模式備份）。"
        read -r -p "是否也要一併刷回 boot_stock.img -> boot_a？[y/N] (預設 N 僅救回 init_boot): " rk_ans
        if [[ "${rk_ans}" =~ ^[Yy]$ ]]; then
            DO_RESCUE_KERNEL=1
        fi
    fi

    RESCUE_LIST=("init_boot_stock.img")
    [[ "${DO_RESCUE_VBOOT}" -eq 1 ]] && RESCUE_LIST+=("vendor_boot_stock.img")
    [[ "${DO_RESCUE_KERNEL}" -eq 1 ]] && RESCUE_LIST+=("boot_stock.img")
    verify_checksums "${RESCUE_LIST[@]}"
    verify_binary_headers "rescue" "${RESCUE_LIST[@]}"

    log_info "[緊急救磚] 刷回原版 init_boot_stock.img -> init_boot_a（不清資料、不鎖 BL）..."
    fb flash init_boot_a "${STOCK_BOOT_IMG}"
    if [[ "${DO_RESCUE_VBOOT}" -eq 1 ]]; then
        log_info "[緊急救磚] 依使用者要求一併刷回 vendor_boot_stock.img -> vendor_boot_a..."
        fb flash vendor_boot_a "${STOCK_VBOOT_IMG}"
    fi
    if [[ "${DO_RESCUE_KERNEL}" -eq 1 ]]; then
        log_info "[緊急救磚] 依使用者要求一併刷回 boot_stock.img -> boot_a..."
        fb flash boot_a "${STOCK_KERNEL_IMG}"
    fi
    fb set_active a || true
    log_ok "已恢復原版無 Root 開機映像！"
    [[ "${SKIP_REBOOT}" -eq 0 ]] && fb reboot
    exit 0
fi

# Gate 4: Strictly verify 10-file allowlist + PREFLASH_VERIFIED.json passport before doing anything
check_images_allowlist
verify_preflash_passport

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

# Verify SHA256 checksums & binary magic/Flags=0 BEFORE writing a single partition
verify_checksums "vbmeta.img" "vbmeta_system.img" "vbmeta_vendor.img" "boot.img" "vendor_boot.img" "dtbo.img" "${INIT_BOOT_NAME}" "super.img"
verify_binary_headers "full" "vbmeta.img" "vbmeta_system.img" "vbmeta_vendor.img" "boot.img" "vendor_boot.img" "dtbo.img" "${INIT_BOOT_NAME}" "super.img"

get_sparse_logical_size() {
    local img="$1"
    if command -v python3 >/dev/null 2>&1; then
        python3 - "$img" << 'PYEOF'
import os, struct, sys
p = sys.argv[1]
sz = os.path.getsize(p)
if sz >= 28:
    with open(p, "rb") as f:
        hdr = f.read(28)
    magic, _maj, _min, _fh, _ch, blk_sz, total_blks, _tc, _crc = struct.unpack("<IHHHHIIII", hdr)
    if magic == 0xED26FF3A and blk_sz > 0 and total_blks > 0:
        print(blk_sz * total_blks)
        sys.exit(0)
print(sz)
PYEOF
    else
        stat -c%s "$img"
    fi
}

# Verify physical super partition capacity against sparse logical size & cancel pending OTA snapshot
if [[ "${DRY_RUN}" -eq 0 ]]; then
    DEV_SUPER_HEX="$(fb_getvar partition-size:super)"
    if [[ "${DEV_SUPER_HEX}" =~ ^0x([0-9a-fA-F]+)$ ]]; then
        DEV_SUPER_BYTES=$(( 16#${BASH_REMATCH[1]} ))
        LOCAL_SUPER_BYTES="$(get_sparse_logical_size "${SUPER_IMG}")"
        if (( LOCAL_SUPER_BYTES > DEV_SUPER_BYTES )); then
            log_err "安全中止！本機 super.img 邏輯大小 (${LOCAL_SUPER_BYTES} bytes) 大於手機實體 super 分區 (${DEV_SUPER_BYTES} bytes)！"
            exit 1
        fi
        log_ok "手機實體 super 容量充足 (邏輯大小 ${LOCAL_SUPER_BYTES} B <= 實體 ${DEV_SUPER_BYTES} B)。"
    fi

    SNAP_STATUS="$(fb_getvar snapshot-update-status)"
    if [[ -n "${SNAP_STATUS}" && "${SNAP_STATUS}" != "none" ]]; then
        log_warn "偵測到未完成的 Virtual A/B 快照狀態 (${SNAP_STATUS})，正在自動取消以確保順利刷入..."
        fb snapshot-update cancel || true
    fi
fi

resolve_fb_target() {
    local part="$1"
    if [[ "${DRY_RUN}" -eq 1 ]]; then
        echo "${part}_a"
        return 0
    fi
    local has_slot
    has_slot="$(fb_getvar "has-slot:${part}")"
    if [[ "${has_slot}" == "yes" ]]; then
        echo "${part}_a"
        return 0
    elif [[ "${has_slot}" == "no" ]]; then
        local sz_no
        sz_no="$(fb_getvar "partition-size:${part}")"
        if [[ -n "${sz_no}" ]]; then
            echo "${part}"
            return 0
        fi
    fi
    local sz_a sz_raw
    sz_a="$(fb_getvar "partition-size:${part}_a")"
    if [[ -n "${sz_a}" ]]; then
        echo "${part}_a"
        return 0
    fi
    sz_raw="$(fb_getvar "partition-size:${part}")"
    if [[ -n "${sz_raw}" ]]; then
        echo "${part}"
        return 0
    fi
    echo ""
}

# Gate 4: Build hardcoded 1-to-1 flash plan (source filename -> exact target partition & slot)
PLAN_SRCS=()
PLAN_TARGETS=()
for part in vbmeta vbmeta_system vbmeta_vendor boot vendor_boot dtbo; do
    img="${IMAGES_DIR}/${part}.img"
    if [[ -f "${img}" ]]; then
        t="$(resolve_fb_target "${part}")"
        [[ -z "${t}" ]] && t="${part}_a"
        PLAN_SRCS+=("${part}.img")
        PLAN_TARGETS+=("${t}")
    fi
done
PLAN_SRCS+=("${INIT_BOOT_NAME}")
PLAN_TARGETS+=("init_boot_a")
PLAN_SRCS+=("super.img")
PLAN_TARGETS+=("super")

echo ""
log_info "================ [Gate 4] 刷寫前 1 對 1 分區明細確認 ================"
for idx in "${!PLAN_SRCS[@]}"; do
    printf '  [%d] %-24s -> %s\n' "$((idx + 1))" "${PLAN_SRCS[${idx}]}" "${PLAN_TARGETS[${idx}]}"
done
log_info "  - vbmeta 刷寫模式 : 原廠 Flags=0（一般 flash，無停用旗標）"
log_info "  - 清除資料模式    : $([[ "${FLASH_MODE}" == "clean" ]] && echo "三清 (erase userdata + erase metadata)" || echo "保留資料無痛升級")"
log_info "  - Bootloader 狀態 : 維持解鎖（絕不鎖 BL · 絕不動高通底層）"
log_info "====================================================================="

# Confirm AFTER printing the full 1-to-1 plan table!
if [[ "${FLASH_MODE}" == "clean" ]]; then
    log_warn "警告：您選擇了「三清全新安裝」（清除全部照片、App 與內部儲存，絕不鎖 BL）！"
    if [[ "${DRY_RUN}" -eq 0 ]]; then
        read -r -p "確認以上 1 對 1 分區寫入明細並執行三清？請輸入大寫 YES 繼續: " confirm
        if [[ "${confirm}" != "YES" ]]; then
            log_info "使用者取消刷機，未對手機進行任何變更。"
            exit 0
        fi
    fi
elif [[ "${DRY_RUN}" -eq 0 && "${AUTO_YES}" -eq 0 && -t 0 ]]; then
    read -r -p "確認以上 1 對 1 刷寫清單無誤？按 Enter 開始寫入，或輸入 N 取消: " go_ans
    if [[ "${go_ans}" =~ ^[Nn]$ ]]; then
        log_info "使用者取消刷機，未對手機進行任何變更。"
        exit 0
    fi
fi

# 預先啟用 slot a（清除任何殘留 slot-unbootable:a 標記）
log_info "預先啟用 slot a 並重置開機重試計數..."
fb set_active a || true

# ==============================================================================
# Step 3-5: Execute 1-to-1 Allowlist Plan (plain flash for all vbmeta* Flags=0)
# ==============================================================================
for idx in "${!PLAN_SRCS[@]}"; do
    src_name="${PLAN_SRCS[${idx}]}"
    target_part="${PLAN_TARGETS[${idx}]}"
    log_info "刷入 ${src_name} -> ${target_part}..."
    fb flash "${target_part}" "${IMAGES_DIR}/${src_name}"
done

log_info "確認作用中槽位為 a..."
fb set_active a || true

# ==============================================================================
# Step 6: Optional Triple Wipe (clean mode only) & Reboot (NEVER LOCK BL)
# ==============================================================================
if [[ "${FLASH_MODE}" == "clean" ]]; then
    log_info "執行三清（清除 userdata 與 metadata，絕不回鎖 BL）..."
    fb erase userdata
    fb erase metadata || true
fi

log_ok "=============================================================="
log_ok " 小米 17 Ultra (nezha) 官改 ROM 線刷完成！"
log_ok " Bootloader 維持解鎖 · 高通引導鏈完好 · Fastboot 100% 隨時可進！"
if [[ "${FLASH_MODE}" == "update" ]]; then
    log_ok " 本次為「保留資料升級」：全部 App、控制台設定與 KSU 模組皆已保留！"
    log_ok " 如遇介面異常或版本顯示未更新，可手動清除快取："
    log_ok "   su -c \"rm -rf /data/system/package_cache/* && reboot\""
else
    log_ok " 本次已完成「三清全新安裝」：首次開機約需 2-3 分鐘，請耐心等候。"
fi
if [[ -f "${IMAGES_DIR}/boot_stock.img" ]]; then
    log_ok " 純 GKI 模式提醒：若需一鍵退回原廠內核，可執行："
    log_ok "   fastboot flash boot_a images/boot_stock.img"
fi
log_ok "=============================================================="

if [[ "${SKIP_REBOOT}" -eq 0 ]]; then
    log_info "正在重啟系統..."
    fb reboot
else
    log_info "已設定 --no-reboot，請手動重啟裝置。"
fi
