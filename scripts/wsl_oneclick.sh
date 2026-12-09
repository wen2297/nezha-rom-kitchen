#!/usr/bin/env bash
# ==============================================================================
# Nezha ROM Kitchen - WSL2 One-Click Build Driver (called by OneClick_Build_Nezha.bat)
#
# Runs inside WSL2 Linux inheriting the Windows repo directory as $PWD, so paths
# with spaces or Chinese characters work cleanly without cmd.exe escaping issues.
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
cd "${REPO_ROOT}"

ROM_INPUT_RAW="${1:-}"
REGION_ARG="${2:-auto}"
KSU_MODE="${3:-yes}"

log_info() { printf '\033[1;34m[WSL]\033[0m %s\n' "$*"; }
log_ok()   { printf '\033[1;32m[OK ]\033[0m %s\n' "$*"; }
log_err()  { printf '\033[1;31m[ERR]\033[0m %s\n' "$*" >&2; }

if [[ -z "${ROM_INPUT_RAW}" ]]; then
    log_err "未收到官方 ROM 檔案路徑參數。"
    exit 1
fi

# Convert Windows path (X:/... or X:\...) to WSL path reliably
convert_win_to_wsl() {
    local p="$1"
    if [[ "${p}" =~ ^([A-Za-z]):[/\\](.*)$ ]]; then
        local drv="${BASH_REMATCH[1],,}"
        local rest="${BASH_REMATCH[2]//\\//}"
        if command -v wslpath >/dev/null 2>&1; then
            local converted
            converted="$(wslpath -u "${drv^^}:\\${rest//\//\\}" 2>/dev/null || true)"
            if [[ -n "${converted}" && -e "${converted}" ]]; then
                echo "${converted}"
                return 0
            fi
        fi
        echo "/mnt/${drv}/${rest}"
        return 0
    fi
    echo "${p}"
}

ROM_WSL="$(convert_win_to_wsl "${ROM_INPUT_RAW}")"

if [[ ! -e "${ROM_WSL}" ]]; then
    log_err "找不到官方底包檔案或資料夾: ${ROM_WSL}"
    log_err "（原始傳入參數: ${ROM_INPUT_RAW}）"
    exit 1
fi

# Ensure all shell scripts are executable
chmod +x \
    "${REPO_ROOT}/build_rom.sh" \
    "${REPO_ROOT}/flash_rom.sh" \
    "${REPO_ROOT}"/scripts/*.sh \
    "${REPO_ROOT}"/scripts/hooks/*.sh \
    "${REPO_ROOT}"/scripts/ksu_boot/*.sh \
    "${REPO_ROOT}/app/build_apk.sh" 2>/dev/null || true

# 1. Check and install Ubuntu system packages FIRST (so unzip/java/aapt/simg2img exist)
NEED_APT=0
for cmd in simg2img java python3 unzip zip curl; do
    command -v "${cmd}" >/dev/null 2>&1 || NEED_APT=1
done
if ! command -v aapt2 >/dev/null 2>&1 && ! command -v aapt >/dev/null 2>&1; then
    NEED_APT=1
fi

if [[ "${NEED_APT}" -eq 1 ]]; then
    log_info "偵測到缺少 Ubuntu 系統套件（unzip/java/aapt/simg2img 等），將透過 sudo apt-get 自動安裝（請輸入您剛才設定的 Ubuntu 密碼）..."
    "${REPO_ROOT}/scripts/setup_tools.sh" --install-apt
fi

# 2. Auto-download binary tools if missing
NEED_TOOLS=0
for jar in baksmali.jar smali.jar; do
    [[ ! -s "${REPO_ROOT}/tools/${jar}" ]] && NEED_TOOLS=1
done
for bin in ksud payload-dumper-go extract.erofs lpmake lpunpack; do
    if [[ ! -x "${REPO_ROOT}/tools/${bin}" ]] && ! command -v "${bin}" >/dev/null 2>&1; then
        NEED_TOOLS=1
    fi
done

if [[ "${NEED_TOOLS}" -eq 1 ]]; then
    log_info "自動下載缺失的工具鏈（baksmali / smali / ksud / payload-dumper-go / extract.erofs / lpmake / lpunpack）..."
    AUTO_INSTALL=1 "${REPO_ROOT}/scripts/setup_tools.sh"
fi

# 3. Clean stale temporary work dirs & pick a drive with enough free space (>= 18 GB)
rm -rf /tmp/nezha_work_* 2>/dev/null || true

BUILD_TS="$(date +%Y%m%d_%H%M%S)"
OUT_WSL="${REPO_ROOT}/out/nezha_${BUILD_TS}"

get_avail_gb() {
    df -BG --output=avail "$1" 2>/dev/null | tail -n 1 | tr -dc '0-9' || echo "0"
}

TMP_AVAIL_GB="$(get_avail_gb /tmp)"
REPO_AVAIL_GB="$(get_avail_gb "${REPO_ROOT}")"
TMP_AVAIL_GB="${TMP_AVAIL_GB:-0}"
REPO_AVAIL_GB="${REPO_AVAIL_GB:-0}"

if (( TMP_AVAIL_GB >= 20 )); then
    WORK_WSL="/tmp/nezha_work_${BUILD_TS}"
    WORK_LABEL="WSL 高速暫存 (/tmp，剩餘 ${TMP_AVAIL_GB} GB)"
elif (( REPO_AVAIL_GB > TMP_AVAIL_GB )); then
    WORK_WSL="${REPO_ROOT}/work/nezha_${BUILD_TS}"
    WORK_LABEL="倉庫所在磁碟 (${WORK_WSL}，剩餘 ${REPO_AVAIL_GB} GB；因 /tmp 僅剩 ${TMP_AVAIL_GB} GB)"
    log_info "偵測到 C 槽 (/tmp) 剩餘空間不足 (${TMP_AVAIL_GB} GB)，自動改用資料夾所在磁碟 (${REPO_AVAIL_GB} GB) 作為暫存區！"
else
    WORK_WSL="/tmp/nezha_work_${BUILD_TS}"
    WORK_LABEL="/tmp（剩餘 ${TMP_AVAIL_GB} GB；倉庫磁碟剩餘 ${REPO_AVAIL_GB} GB）"
fi

if (( TMP_AVAIL_GB < 14 && REPO_AVAIL_GB < 14 )); then
    log_err "磁碟剩餘空間不足！/tmp 剩餘 ${TMP_AVAIL_GB} GB，倉庫磁碟剩餘 ${REPO_AVAIL_GB} GB（建議至少保留 18 GB 以上可用空間）。"
    exit 1
fi

EXTRA_ARGS=()
if [[ "${KSU_MODE}" == "no" || "${KSU_MODE}" == "N" || "${KSU_MODE}" == "n" ]]; then
    EXTRA_ARGS+=(--skip-ksu)
fi

log_info "輸入底包   : ${ROM_WSL}"
log_info "精簡模式   : ${REGION_ARG}"
log_info "工作暫存區 : ${WORK_LABEL}"
log_info "輸出目錄   : ${OUT_WSL}"
echo ""

"${REPO_ROOT}/build_rom.sh" \
    --input "${ROM_WSL}" \
    --region "${REGION_ARG}" \
    --work-dir "${WORK_WSL}" \
    --output "${OUT_WSL}" \
    "${EXTRA_ARGS[@]}"

# Record Windows output path so OneClick_Build_Nezha.bat can open it in Explorer
mkdir -p "${REPO_ROOT}/out"
if command -v wslpath >/dev/null 2>&1; then
    wslpath -w "${OUT_WSL}" > "${REPO_ROOT}/out/.last_output_win.txt"
else
    echo "${OUT_WSL}" > "${REPO_ROOT}/out/.last_output_win.txt"
fi
log_ok "WSL 一鍵建置流程完成！"
