#!/usr/bin/env bash
# ==============================================================================
# Nezha ROM Kitchen - Toolchain Setup & Auto-Installer
#
# Usage:
#   ./scripts/setup_tools.sh                    # Check tools only
#   AUTO_INSTALL=1 ./scripts/setup_tools.sh     # Auto-download baksmali, smali, ksud, payload-dumper-go
#   ./scripts/setup_tools.sh --auto-install     # Same as AUTO_INSTALL=1
#   ./scripts/setup_tools.sh --install-apt      # Also install system apt packages (sudo)
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
TOOLS_DIR="${TOOLS_DIR:-${REPO_ROOT}/tools}"

AUTO_INSTALL="${AUTO_INSTALL:-0}"
INSTALL_APT=0
FORCE_DOWNLOAD=0

# Pinned fallback URLs when GitHub API rate-limits or returns unexpected assets
FALLBACK_BAKSMALI_URL="https://github.com/google/smali/releases/download/v3.0.9/baksmali-3.0.9-fat.jar"
FALLBACK_SMALI_URL="https://github.com/google/smali/releases/download/v3.0.9/smali-3.0.9-fat.jar"
FALLBACK_KSUD_X86_URL="https://github.com/tiann/KernelSU/releases/latest/download/ksud-x86_64-unknown-linux-musl"
FALLBACK_KSUD_ARM_URL="https://github.com/tiann/KernelSU/releases/latest/download/ksud-aarch64-unknown-linux-musl"
FALLBACK_PDG_VERSION="1.2.2"

log_info() { printf '\033[1;34m[setup]\033[0m %s\n' "$*"; }
log_ok()   { printf '\033[1;32m[  OK ]\033[0m %s\n' "$*"; }
log_warn() { printf '\033[1;33m[WARN ]\033[0m %s\n' "$*"; }
log_err()  { printf '\033[1;31m[ERROR]\033[0m %s\n' "$*" >&2; }

usage() {
    cat << 'EOF'
Usage: scripts/setup_tools.sh [options]

Options:
  --auto-install      Download baksmali.jar, smali.jar, ksud, payload-dumper-go into tools/
                      (also enabled by setting AUTO_INSTALL=1)
  --install-apt       Install required Ubuntu/Debian packages via sudo apt-get
  --force             Re-download tools even if already present in tools/
  --tools-dir <dir>   Custom tools output directory (default: ./tools)
  -h, --help          Show this help
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --auto-install) AUTO_INSTALL=1; shift ;;
        --install-apt)  INSTALL_APT=1; shift ;;
        --force)        FORCE_DOWNLOAD=1; shift ;;
        --tools-dir)    TOOLS_DIR="$2"; shift 2 ;;
        -h|--help)      usage; exit 0 ;;
        *)              log_err "Unknown option: $1"; usage; exit 1 ;;
    esac
done

mkdir -p "${TOOLS_DIR}"

HOST_ARCH="$(uname -m)"
case "${HOST_ARCH}" in
    x86_64|amd64)
        PDG_ARCH="linux_amd64"
        KSUD_ARCH="x86_64"
        FALLBACK_KSUD_URL="${FALLBACK_KSUD_X86_URL}"
        ;;
    aarch64|arm64)
        PDG_ARCH="linux_arm64"
        KSUD_ARCH="aarch64"
        FALLBACK_KSUD_URL="${FALLBACK_KSUD_ARM_URL}"
        ;;
    *)
        log_err "Unsupported host architecture: ${HOST_ARCH}"
        exit 1
        ;;
esac

# Resolve latest GitHub release asset URL matching a regex via Python (no jq dependency required)
gh_latest_asset_url() {
    local repo="$1"
    local pattern="$2"
    local api_url="https://api.github.com/repos/${repo}/releases/latest"
    local auth_hdr=()
    if [[ -n "${GITHUB_TOKEN:-}" ]]; then
        auth_hdr=(-H "Authorization: Bearer ${GITHUB_TOKEN}")
    fi
    curl -fsSL --connect-timeout 15 --max-time 30 \
        -H "Accept: application/vnd.github+json" \
        "${auth_hdr[@]}" "${api_url}" 2>/dev/null \
    | python3 -c '
import json, re, sys
pat = re.compile(sys.argv[1])
try:
    data = json.load(sys.stdin)
except Exception:
    sys.exit(0)
for asset in data.get("assets", []):
    name = asset.get("name", "")
    url = asset.get("browser_download_url", "")
    if pat.search(name) and url:
        print(url)
        break
' "${pattern}" || true
}

download_file() {
    local url="$1"
    local dest="$2"
    local tmp="${dest}.tmp.$$"
    log_info "Downloading ${url} -> ${dest}"
    if curl -fsSL --retry 3 --retry-delay 2 --connect-timeout 20 -o "${tmp}" "${url}"; then
        mv -f "${tmp}" "${dest}"
        return 0
    fi
    rm -f "${tmp}"
    return 1
}

install_baksmali_and_smali() {
    local bak_dest="${TOOLS_DIR}/baksmali.jar"
    local sma_dest="${TOOLS_DIR}/smali.jar"

    if [[ "${FORCE_DOWNLOAD}" -eq 1 || ! -s "${bak_dest}" ]]; then
        local url
        url="$(gh_latest_asset_url "google/smali" '^baksmali-.*-fat\.jar$')"
        [[ -z "${url}" ]] && url="${FALLBACK_BAKSMALI_URL}"
        download_file "${url}" "${bak_dest}"
    else
        log_ok "baksmali.jar already installed (${bak_dest})"
    fi

    if [[ "${FORCE_DOWNLOAD}" -eq 1 || ! -s "${sma_dest}" ]]; then
        local url
        url="$(gh_latest_asset_url "google/smali" '^smali-.*-fat\.jar$')"
        [[ -z "${url}" ]] && url="${FALLBACK_SMALI_URL}"
        download_file "${url}" "${sma_dest}"
    else
        log_ok "smali.jar already installed (${sma_dest})"
    fi
}

install_ksud() {
    local dest="${TOOLS_DIR}/ksud"
    if [[ "${FORCE_DOWNLOAD}" -eq 0 && -x "${dest}" ]]; then
        log_ok "ksud already installed (${dest})"
        return 0
    fi

    local url
    url="$(gh_latest_asset_url "tiann/KernelSU" "ksud.*${KSUD_ARCH}.*linux")"
    [[ -z "${url}" ]] && url="${FALLBACK_KSUD_URL}"

    local tmp_dir
    tmp_dir="$(mktemp -d)"
    trap 'rm -rf "${tmp_dir}"' RETURN

    if [[ "${url}" == *.tar.gz || "${url}" == *.tgz ]]; then
        download_file "${url}" "${tmp_dir}/ksud.tar.gz"
        tar -xzf "${tmp_dir}/ksud.tar.gz" -C "${tmp_dir}"
        local bin
        bin="$(find "${tmp_dir}" -type f -name 'ksud*' ! -name '*.tar.gz' | head -n 1)"
        mv -f "${bin}" "${dest}"
    elif [[ "${url}" == *.zip ]]; then
        download_file "${url}" "${tmp_dir}/ksud.zip"
        unzip -q -o "${tmp_dir}/ksud.zip" -d "${tmp_dir}"
        local bin
        bin="$(find "${tmp_dir}" -type f -name 'ksud*' ! -name '*.zip' | head -n 1)"
        mv -f "${bin}" "${dest}"
    else
        download_file "${url}" "${dest}"
    fi
    chmod +x "${dest}"
    log_ok "Installed ksud -> ${dest}"
}

install_payload_dumper_go() {
    local dest="${TOOLS_DIR}/payload-dumper-go"
    if [[ "${FORCE_DOWNLOAD}" -eq 0 && -x "${dest}" ]]; then
        log_ok "payload-dumper-go already installed (${dest})"
        return 0
    fi

    local url
    url="$(gh_latest_asset_url "ssut/payload-dumper-go" "${PDG_ARCH}\.tar\.gz$")"
    if [[ -z "${url}" ]]; then
        url="https://github.com/ssut/payload-dumper-go/releases/download/${FALLBACK_PDG_VERSION}/payload-dumper-go_${FALLBACK_PDG_VERSION}_${PDG_ARCH}.tar.gz"
    fi

    local tmp_dir
    tmp_dir="$(mktemp -d)"
    trap 'rm -rf "${tmp_dir}"' RETURN

    download_file "${url}" "${tmp_dir}/pdg.tar.gz"
    tar -xzf "${tmp_dir}/pdg.tar.gz" -C "${tmp_dir}"
    local bin
    bin="$(find "${tmp_dir}" -type f -name 'payload-dumper-go' | head -n 1)"
    if [[ -z "${bin}" ]]; then
        log_err "payload-dumper-go binary not found inside archive."
        return 1
    fi
    mv -f "${bin}" "${dest}"
    chmod +x "${dest}"
    log_ok "Installed payload-dumper-go -> ${dest}"
}

if [[ "${INSTALL_APT}" -eq 1 ]]; then
    log_info "Installing system packages via apt-get..."
    sudo apt-get update -y
    sudo apt-get install -y \
        erofs-utils \
        android-sdk-libsparse-utils \
        adb \
        fastboot \
        aapt2 \
        unzip \
        zip \
        tar \
        curl \
        python3 \
        openjdk-21-jre-headless
fi

if [[ "${AUTO_INSTALL}" == "1" ]]; then
    log_info "AUTO_INSTALL=1 active: downloading ROM kitchen binary tools into ${TOOLS_DIR}..."
    install_baksmali_and_smali
    install_ksud
    install_payload_dumper_go
else
    log_info "Checking installed tools (run with AUTO_INSTALL=1 to auto-download tools/)..."
fi

# ==============================================================================
# Verification Summary
# ==============================================================================
echo ""
log_info "=== Toolchain Status Summary ==="

check_cmd() {
    local name="$1"
    local hint="$2"
    if command -v "${name}" >/dev/null 2>&1; then
        log_ok "$(printf '%-20s %s' "${name}" "$(command -v "${name}")")"
    elif [[ -x "${TOOLS_DIR}/${name}" ]]; then
        log_ok "$(printf '%-20s %s' "${name}" "${TOOLS_DIR}/${name}")"
    elif [[ "${name}" == "aapt2" ]]; then
        local sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}"
        local hit
        hit="$(find "${sdk}/build-tools" -maxdepth 2 -name aapt2 -type f 2>/dev/null | sort -V | tail -n 1 || true)"
        if [[ -n "${hit}" && -x "${hit}" ]]; then
            log_ok "$(printf '%-20s %s' "${name}" "${hit}")"
        else
            log_warn "$(printf '%-20s MISSING (%s)' "${name}" "${hint}")"
        fi
    else
        log_warn "$(printf '%-20s MISSING (%s)' "${name}" "${hint}")"
    fi
}

check_jar() {
    local name="$1"
    if [[ -s "${TOOLS_DIR}/${name}" ]]; then
        log_ok "$(printf '%-20s %s (%s bytes)' "${name}" "${TOOLS_DIR}/${name}" "$(stat -c%s "${TOOLS_DIR}/${name}")")"
    else
        log_warn "$(printf '%-20s MISSING (run AUTO_INSTALL=1 ./scripts/setup_tools.sh)' "${name}")"
    fi
}

check_cmd java            "apt install openjdk-21-jre-headless"
check_cmd python3         "apt install python3"
check_cmd aapt2           "apt install aapt2 or Android SDK build-tools"
check_cmd mkfs.erofs      "apt install erofs-utils"
check_cmd fsck.erofs      "apt install erofs-utils"
check_cmd simg2img        "apt install android-sdk-libsparse-utils"
check_cmd img2simg        "apt install android-sdk-libsparse-utils"
check_cmd lpmake          "build from AOSP android-tools or install android-sdk-platform-tools"
check_cmd lpunpack        "build from AOSP android-tools or install android-sdk-platform-tools"
check_cmd fastboot        "apt install fastboot"
check_cmd adb             "apt install adb"
check_jar baksmali.jar
check_jar smali.jar
check_cmd ksud            "AUTO_INSTALL=1 ./scripts/setup_tools.sh"
check_cmd payload-dumper-go "AUTO_INSTALL=1 ./scripts/setup_tools.sh"
