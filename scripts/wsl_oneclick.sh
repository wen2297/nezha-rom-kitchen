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

# 1. Check and install Ubuntu system packages FIRST only when genuinely missing
NEED_APT=0
for cmd in java python3 curl; do
    command -v "${cmd}" >/dev/null 2>&1 || NEED_APT=1
done
if ! command -v aapt2 >/dev/null 2>&1 && ! command -v aapt >/dev/null 2>&1; then
    local_sdk_aapt2="$(find /opt/android-sdk/build-tools -maxdepth 2 -name aapt2 -type f 2>/dev/null | head -n 1 || true)"
    [[ -z "${local_sdk_aapt2}" ]] && NEED_APT=1
fi

if [[ "${NEED_APT}" -eq 1 ]]; then
    log_info "偵測到缺少必要 Ubuntu 套件（java/aapt/curl），將透過 sudo apt-get 快速補齊（請輸入 Ubuntu 密碼）..."
    "${REPO_ROOT}/scripts/setup_tools.sh" --install-apt
fi

# 2. Auto-download static binary tools if missing
NEED_TOOLS=0
for jar in baksmali.jar smali.jar; do
    [[ ! -s "${REPO_ROOT}/tools/${jar}" ]] && NEED_TOOLS=1
done
for bin in ksud magiskboot payload-dumper-go extract.erofs mkfs.erofs fsck.erofs lpmake lpunpack lpdump; do
    if [[ ! -x "${REPO_ROOT}/tools/${bin}" ]] && ! command -v "${bin}" >/dev/null 2>&1; then
        NEED_TOOLS=1
    fi
done

if [[ "${NEED_TOOLS}" -eq 1 ]]; then
    log_info "自動下載缺失的工具鏈（baksmali / smali / ksud / magiskboot / payload-dumper-go / erofs-tools / lptools）..."
    AUTO_INSTALL=1 "${REPO_ROOT}/scripts/setup_tools.sh"
fi

# 3. Clean stale temporary work dirs & pick optimal storage layout
rm -rf /tmp/nezha_work_* /tmp/nezha_ext_* 2>/dev/null || true

BUILD_TS="$(date +%Y%m%d_%H%M%S)"
OUT_WSL="${REPO_ROOT}/out/nezha_${BUILD_TS}"

get_avail_gb() {
    df -BG --output=avail "$1" 2>/dev/null | tail -n 1 | tr -dc '0-9' || echo "0"
}

TMP_AVAIL_GB="$(get_avail_gb /tmp)"
REPO_AVAIL_GB="$(get_avail_gb "${REPO_ROOT}")"
TMP_AVAIL_GB="${TMP_AVAIL_GB:-0}"
REPO_AVAIL_GB="${REPO_AVAIL_GB:-0}"

EXTRA_ARGS=()
if [[ "${KSU_MODE}" == "no" || "${KSU_MODE}" == "N" || "${KSU_MODE}" == "n" ]]; then
    EXTRA_ARGS+=(--skip-ksu)
fi

if (( TMP_AVAIL_GB >= 22 )); then
    WORK_WSL="/tmp/nezha_work_${BUILD_TS}"
    WORK_LABEL="WSL 原生暫存 (/tmp，剩餘 ${TMP_AVAIL_GB} GB)"
elif (( TMP_AVAIL_GB >= 8 && REPO_AVAIL_GB >= 16 )); then
    # Split storage: heavy flat .img staging on F: drive, EROFS symlink/case-sensitive extraction on POSIX /tmp!
    WORK_WSL="${REPO_ROOT}/work/nezha_${BUILD_TS}"
    EXT_WSL="/tmp/nezha_ext_${BUILD_TS}"
    EXTRA_ARGS+=(--extract-dir "${EXT_WSL}")
    WORK_LABEL="混合雙碟加速（大型映像於倉庫磁碟 ${REPO_AVAIL_GB} GB + EROFS 解包於原生 /tmp ${TMP_AVAIL_GB} GB）"
    log_info "啟用混合雙碟暫存：大型 .img 放倉庫磁碟（不擠爆 C 槽），EROFS 解包放 Linux /tmp（保留完整軟連結與權限）！"
elif (( REPO_AVAIL_GB > TMP_AVAIL_GB )); then
    WORK_WSL="${REPO_ROOT}/work/nezha_${BUILD_TS}"
    WORK_LABEL="倉庫所在磁碟 (${WORK_WSL}，剩餘 ${REPO_AVAIL_GB} GB；因 /tmp 僅剩 ${TMP_AVAIL_GB} GB)"
else
    WORK_WSL="/tmp/nezha_work_${BUILD_TS}"
    WORK_LABEL="/tmp（剩餘 ${TMP_AVAIL_GB} GB；倉庫磁碟剩餘 ${REPO_AVAIL_GB} GB）"
fi

if (( TMP_AVAIL_GB < 14 && REPO_AVAIL_GB < 14 )); then
    log_err "磁碟剩餘空間不足！/tmp 剩餘 ${TMP_AVAIL_GB} GB，倉庫磁碟剩餘 ${REPO_AVAIL_GB} GB（建議至少保留 16 GB 以上可用空間）。"
    exit 1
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
