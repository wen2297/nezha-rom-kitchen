#!/usr/bin/env bash
# ==============================================================================
# Nezha ROM Kitchen - Post-Boot KernelSU Module Ordered Installer
#
# Installs user-supplied modules via ADB + KernelSU (ksud) in strict order:
#   Step 1: ZygiskNext or ReZygisk
#   Step 2: Integrity-Box (Play Integrity / Keybox / TrickyStore stack)
#   Step 3: Any optional extra modules (--extra)
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
if [[ -z "${MODULES_DIR:-}" ]]; then
    for cand in "${SCRIPT_DIR}/modules" "${REPO_ROOT}/modules" "$(cd "${REPO_ROOT}/.." 2>/dev/null && pwd)/modules"; do
        if [[ -d "${cand}" ]]; then
            MODULES_DIR="${cand}"
            break
        fi
    done
    MODULES_DIR="${MODULES_DIR:-${REPO_ROOT}/modules}"
fi

ZYGISK_ZIP=""
INTEGRITY_ZIP=""
EXTRA_ZIPS=()
FORCE_DEVICE=0
CLEANER_ONLY=0
AUTO_REBOOT=""
ADB_SERIAL=()

log_info() { printf '\033[1;34m[ksu-mod]\033[0m %s\n' "$*"; }
log_ok()   { printf '\033[1;32m[  OK   ]\033[0m %s\n' "$*"; }
log_warn() { printf '\033[1;33m[ WARN  ]\033[0m %s\n' "$*"; }
log_err()  { printf '\033[1;31m[ ERROR ]\033[0m %s\n' "$*" >&2; }

usage() {
    cat << 'EOF'
Usage: scripts/install_ksu_modules.sh [options]

Auto-discovers ZygiskNext/ReZygisk and Integrity-Box zip files inside ./modules/
or installs explicitly specified zip paths in strict dependency order, and deploys
the dirty-upgrade first-boot cache cleaner into /data/adb/post-fs-data.d/.

Options:
  --modules-dir <dir>   Directory containing user module zips (default: ./modules)
  --zygisk <zip>        Explicit path to ZygiskNext or ReZygisk .zip (Step 1)
  --integrity <zip>     Explicit path to Integrity-Box .zip (Step 2)
  --extra <zip>         Additional KSU module .zip to install after Step 2 (repeatable)
  --cleaner-only        Only install the dirty-upgrade cache cleaner (skip module zips)
  -s, --serial <id>     ADB device serial number
  --reboot              Reboot automatically after installation
  --no-reboot           Do not prompt for reboot after installation
  --force-device        Skip 'nezha' device codename verification
  -h, --help            Show this help
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --modules-dir)  MODULES_DIR="$2"; shift 2 ;;
        --zygisk)       ZYGISK_ZIP="$2"; shift 2 ;;
        --integrity)    INTEGRITY_ZIP="$2"; shift 2 ;;
        --extra)        EXTRA_ZIPS+=("$2"); shift 2 ;;
        --cleaner-only) CLEANER_ONLY=1; shift ;;
        -s|--serial)    ADB_SERIAL=(-s "$2"); shift 2 ;;
        --reboot)       AUTO_REBOOT="yes"; shift ;;
        --no-reboot)    AUTO_REBOOT="no"; shift ;;
        --force-device) FORCE_DEVICE=1; shift ;;
        -h|--help)      usage; exit 0 ;;
        *)              log_err "Unknown option: $1"; usage; exit 1 ;;
    esac
done

if ! command -v adb >/dev/null 2>&1; then
    log_err "adb not found in PATH. Please install Android platform-tools."
    exit 1
fi

adb_cmd() {
    adb "${ADB_SERIAL[@]}" "$@"
}

# Auto-discover modules from MODULES_DIR if not explicitly supplied
find_first_zip() {
    local dir="$1"
    shift
    [[ ! -d "${dir}" ]] && return 0
    local pat
    for pat in "$@"; do
        local hit
        hit="$(find "${dir}" -maxdepth 1 -type f -iname "${pat}" | sort -V | tail -n 1 || true)"
        if [[ -n "${hit}" ]]; then
            echo "${hit}"
            return 0
        fi
    done
}

if [[ "${CLEANER_ONLY}" -eq 0 ]]; then
    if [[ -z "${ZYGISK_ZIP}" ]]; then
        ZYGISK_ZIP="$(find_first_zip "${MODULES_DIR}" '*ZygiskNext*.zip' '*ReZygisk*.zip' '*zygisk*.zip')"
    fi
    if [[ -z "${INTEGRITY_ZIP}" ]]; then
        INTEGRITY_ZIP="$(find_first_zip "${MODULES_DIR}" '*Integrity-Box*.zip' '*IntegrityBox*.zip' '*TrickyStore*.zip' '*TEESimulator*.zip')"
    fi

    if [[ -z "${ZYGISK_ZIP}" ]]; then
        log_err "找不到 ZygiskNext / ReZygisk 模組壓縮檔！"
        log_err "請將您自行下載的 ZygiskNext-*.zip 或 ReZygisk-*.zip 放入 ${MODULES_DIR}/ 或使用 --zygisk <zip> 指定。"
        exit 1
    fi
    if [[ ! -f "${ZYGISK_ZIP}" ]]; then
        log_err "Zygisk 模組檔案不存在: ${ZYGISK_ZIP}"
        exit 1
    fi

    if [[ -z "${INTEGRITY_ZIP}" ]]; then
        log_err "找不到 Integrity-Box 模組壓縮檔！"
        log_err "請將您自行下載的 Integrity-Box-*.zip 放入 ${MODULES_DIR}/ 或使用 --integrity <zip> 指定。"
        exit 1
    fi
    if [[ ! -f "${INTEGRITY_ZIP}" ]]; then
        log_err "Integrity-Box 模組檔案不存在: ${INTEGRITY_ZIP}"
        exit 1
    fi

    for extra in "${EXTRA_ZIPS[@]}"; do
        if [[ ! -f "${extra}" ]]; then
            log_err "Extra 模組檔案不存在: ${extra}"
            exit 1
        fi
    done
fi

log_info "等待 ADB 裝置連線..."
adb_cmd wait-for-device

DEVICE_CODENAME="$(adb_cmd shell getprop ro.product.device | tr -d '\r\n')"
log_info "已連線裝置代號: ${DEVICE_CODENAME}"
if [[ "${FORCE_DEVICE}" -eq 0 && "${DEVICE_CODENAME}" != "nezha" ]]; then
    log_err "裝置代號不符！預期 'nezha'，實際為 '${DEVICE_CODENAME}'。"
    log_err "若確認要強制安裝，請加上 --force-device。"
    exit 1
fi

log_info "檢查 KernelSU Root 與 ksud 狀態..."
KSU_VER="$(adb_cmd shell 'su -c "/data/adb/ksud -V"' 2>/dev/null | tr -d '\r\n' || true)"
if [[ -z "${KSU_VER}" ]]; then
    log_err "無法透過 KernelSU 取得 Root 權限！"
    log_err "請先在手機端開啟 KernelSU 管理器，確認已授權 Shell (com.android.shell) Root 權限後重試。"
    exit 1
fi
log_ok "KernelSU 就緒 (${KSU_VER})"

check_zygisk_conflicts() {
    log_info "[衝突檢查] 掃描裝置已安裝模組 (/data/adb/modules) 與待安裝清單，防重複 Zygisk 卡開機動畫..."
    local dev_mods
    dev_mods="$(adb_cmd shell 'su -c "for d in /data/adb/modules/*; do [ -d \"\$d\" ] || continue; [ -f \"\$d/disable\" ] || [ -f \"\$d/remove\" ] && continue; id=\$(grep -m1 \"^id=\" \"\$d/module.prop\" 2>/dev/null | cut -d= -f2-); nm=\$(grep -m1 \"^name=\" \"\$d/module.prop\" 2>/dev/null | cut -d= -f2-); echo \"\$(basename \"\$d\")|\${id}|\${nm}\"; done"' 2>/dev/null | tr -d '\r' || true)"

    local -a queued_names=()
    [[ -n "${ZYGISK_ZIP}" ]] && queued_names+=("$(basename "${ZYGISK_ZIP}")")
    [[ -n "${INTEGRITY_ZIP}" ]] && queued_names+=("$(basename "${INTEGRITY_ZIP}")")
    local extra
    for extra in "${EXTRA_ZIPS[@]}"; do
        queued_names+=("$(basename "${extra}")")
    done

    # Also check if MODULES_DIR itself contains multiple distinct Zygisk zips
    local dir_zygisk_list=""
    if [[ -d "${MODULES_DIR}" ]]; then
        dir_zygisk_list="$(find "${MODULES_DIR}" -maxdepth 1 -type f -iname '*zygisk*.zip' -printf '%f\n' 2>/dev/null || true)"
    fi

    local has_zn=0 has_rz=0 has_nz=0 has_shamiko=0
    local line low
    while IFS= read -r line; do
        [[ -z "${line}" ]] && continue
        low="$(echo "${line}" | tr '[:upper:]' '[:lower:]')"
        [[ "${low}" == *rezygisk* ]] && has_rz=1
        [[ "${low}" == *neozygisk* ]] && has_nz=1
        if [[ "${low}" == *zygisknext* || "${low}" == *zygisksu* || "${low}" == *"zygisk next"* ]]; then
            has_zn=1
        fi
        [[ "${low}" == *shamiko* ]] && has_shamiko=1
    done < <(printf '%s\n' "${dev_mods}" "${queued_names[@]}" "${dir_zygisk_list}")

    local -a found_impls=()
    [[ "${has_zn}" -eq 1 ]] && found_impls+=("ZygiskNext")
    [[ "${has_rz}" -eq 1 ]] && found_impls+=("ReZygisk")
    [[ "${has_nz}" -eq 1 ]] && found_impls+=("NeoZygisk")

    if [[ "${#found_impls[@]}" -gt 1 ]]; then
        log_err "=============================================================="
        log_err " [衝突攔截] 偵測到多套 Zygisk 實作同時存在：${found_impls[*]}"
        log_err " 同時啟用多套 Zygisk（ZygiskNext / ReZygisk / NeoZygisk）極高機率導致卡開機動畫！"
        log_err " 請先在手機停用/移除舊的 Zygisk 模組，或從 ${MODULES_DIR}/ 移除重複壓縮檔後重試。"
        log_err "=============================================================="
        exit 1
    fi
    if [[ "${has_rz}" -eq 1 && "${has_shamiko}" -eq 1 ]]; then
        log_err "=============================================================="
        log_err " [衝突攔截] 偵測到不相容組合：ReZygisk + Shamiko！"
        log_err " 請改用 ZygiskNext，或先移除 Shamiko 以防卡開機動畫。"
        log_err "=============================================================="
        exit 1
    fi
    log_ok "[衝突檢查] 通過（無重複 Zygisk 實作或 ReZygisk+Shamiko 衝突）。"
}

if [[ "${CLEANER_ONLY}" -eq 0 ]]; then
    log_warn "【提醒】請先確認純淨系統可穩定正常開機進入桌面後，再安裝與啟用三綠模組！"
    check_zygisk_conflicts
fi

install_module_zip() {
    local step_label="$1"
    local local_zip="$2"
    local base_name
    base_name="$(basename "${local_zip}")"
    local remote_tmp="/data/local/tmp/nezha_mod_${base_name}"

    log_info "[${step_label}] 推送模組: ${base_name}"
    adb_cmd push "${local_zip}" "${remote_tmp}"

    log_info "[${step_label}] 透過 ksud 安裝模組..."
    if ! adb_cmd shell "su -c '/data/adb/ksud module install \"${remote_tmp}\"'"; then
        adb_cmd shell "rm -f '${remote_tmp}'" || true
        log_err "[${step_label}] 安裝失敗: ${base_name}"
        exit 1
    fi

    adb_cmd shell "rm -f '${remote_tmp}'" || true
    log_ok "[${step_label}] 安裝完成: ${base_name}"
}

deploy_one_boot_script() {
    local target_dir="$1"
    local script_name="$2"
    local src=""
    local cand
    for cand in \
        "${SCRIPT_DIR}/ksu_boot/${script_name}" \
        "${REPO_ROOT}/scripts/ksu_boot/${script_name}"; do
        if [[ -f "${cand}" ]]; then
            src="${cand}"
            break
        fi
    done
    if [[ -z "${src}" ]]; then
        log_warn "找不到 ${script_name}，跳過部署至 ${target_dir}/。"
        return 0
    fi
    log_info "[開機腳本] 部署 ${script_name} -> ${target_dir}/${script_name} (0755)"
    adb_cmd push "${src}" "/data/local/tmp/${script_name}" >/dev/null
    adb_cmd shell "su -c \"mkdir -p ${target_dir} && cp -f /data/local/tmp/${script_name} ${target_dir}/${script_name} && chmod 0755 ${target_dir}/${script_name} && rm -f /data/local/tmp/${script_name}\""
}

install_upgrade_cleaner() {
    # post-fs-data.d (early boot, one-shot)
    deploy_one_boot_script "/data/adb/post-fs-data.d" "nezha_zram_early.sh"
    deploy_one_boot_script "/data/adb/post-fs-data.d" "nezha_upgrade_cleaner.sh"
    adb_cmd shell 'su -c "getprop ro.build.version.incremental > /data/adb/nezha_last_build.ver"' >/dev/null 2>&1 || true

    # service.d (late boot, one-shot; Taiwan NTP consolidated into nezha_hw_boot.sh)
    deploy_one_boot_script "/data/adb/service.d" "nezha_hw_boot.sh"
    deploy_one_boot_script "/data/adb/service.d" "nezha_firewall_boot.sh"
    adb_cmd shell 'su -c "rm -f /data/adb/service.d/nezha_tw_tweaks_boot.sh"' >/dev/null 2>&1 || true

    log_ok "[開機腳本] 4 支開機腳本部署完成（post-fs-data.d: 2 / service.d: 2，權限 0755）！"
}

if [[ "${CLEANER_ONLY}" -eq 0 ]]; then
    # Strict Dependency Order:
    # 1. ZygiskNext / ReZygisk FIRST
    install_module_zip "步驟 1/2 - Zygisk" "${ZYGISK_ZIP}"

    # 2. Integrity-Box SECOND
    install_module_zip "步驟 2/2 - Integrity-Box" "${INTEGRITY_ZIP}"

    # 3. Optional Extra Modules
    idx=1
    for extra in "${EXTRA_ZIPS[@]}"; do
        install_module_zip "附加模組 #${idx}" "${extra}"
        idx=$((idx + 1))
    done
fi

# 4. Install dirty-upgrade first-boot cache cleaner into /data/adb/post-fs-data.d/
install_upgrade_cleaner

echo ""
log_info "目前 KernelSU 已安裝模組清單："
adb_cmd shell 'su -c "/data/adb/ksud module list"' || true
echo ""

if [[ "${AUTO_REBOOT}" == "yes" ]]; then
    log_info "正在重啟裝置以啟用所有模組..."
    adb_cmd reboot
elif [[ "${AUTO_REBOOT}" == "no" ]]; then
    log_ok "模組安裝完成！請稍後手動重啟手機以生效。"
else
    read -r -p "所有模組已依序安裝完成，是否立即重啟手機？[Y/n] " ans
    if [[ -z "${ans}" || "${ans}" =~ ^[Yy]$ ]]; then
        log_info "正在重啟裝置..."
        adb_cmd reboot
    else
        log_info "已跳過自動重啟，請記得手動重啟以套用模組。"
    fi
fi
