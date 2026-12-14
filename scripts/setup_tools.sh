#!/usr/bin/env bash
# ==============================================================================
# Nezha ROM Kitchen - Toolchain Setup & Auto-Installer
#
# Usage:
#   ./scripts/setup_tools.sh                    # Check tools only
#   AUTO_INSTALL=1 ./scripts/setup_tools.sh     # Auto-download baksmali, smali, ksud,
#                                               # payload-dumper-go, extract.erofs, lpmake/lpunpack/lpdump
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

# Live-verified fallback URLs when GitHub API rate-limits
FALLBACK_BAKSMALI_URL="https://github.com/baksmali/smali/releases/download/3.0.10/baksmali-3.0.10-fat.jar"
FALLBACK_SMALI_URL="https://github.com/baksmali/smali/releases/download/3.0.10/smali-3.0.10-fat.jar"
FALLBACK_KSUD_X86_URL="https://github.com/tiann/KernelSU/releases/latest/download/ksud-x86_64-unknown-linux-musl"
FALLBACK_KSUD_ARM_URL="https://github.com/tiann/KernelSU/releases/latest/download/ksud-aarch64-unknown-linux-musl"
FALLBACK_PDG_VERSION="2.1.0"
FALLBACK_EROFS_X86_URL="https://github.com/sekaiacg/erofs-tools/releases/download/v1.9.4-261112/erofs-tools-v1.9.4-gf36cadb5-261112-Linux_x86_64.zip"
FALLBACK_EROFS_ARM_URL="https://github.com/sekaiacg/erofs-tools/releases/download/v1.9.4-261112/erofs-tools-v1.9.4-gf36cadb5-261112-Linux_aarch64.zip"
LPTOOLS_RAW_BASE="https://raw.githubusercontent.com/ravindu644/android-lptools-static-x86_64/main"

log_info() { printf '\033[1;34m[setup]\033[0m %s\n' "$*"; }
log_ok()   { printf '\033[1;32m[  OK ]\033[0m %s\n' "$*"; }
log_warn() { printf '\033[1;33m[WARN ]\033[0m %s\n' "$*"; }
log_err()  { printf '\033[1;31m[ERROR]\033[0m %s\n' "$*" >&2; }

usage() {
    cat << 'EOF'
Usage: scripts/setup_tools.sh [options]

Options:
  --auto-install      Download baksmali.jar, smali.jar, ksud, payload-dumper-go,
                      extract.erofs, lpmake, lpunpack, and lpdump into tools/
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
        EROFS_ARCH="Linux_x86_64"
        FALLBACK_KSUD_URL="${FALLBACK_KSUD_X86_URL}"
        FALLBACK_EROFS_URL="${FALLBACK_EROFS_X86_URL}"
        ;;
    aarch64|arm64)
        PDG_ARCH="linux_arm64"
        KSUD_ARCH="aarch64"
        EROFS_ARCH="Linux_aarch64"
        FALLBACK_KSUD_URL="${FALLBACK_KSUD_ARM_URL}"
        FALLBACK_EROFS_URL="${FALLBACK_EROFS_ARM_URL}"
        ;;
    *)
        log_err "Unsupported host architecture: ${HOST_ARCH}"
        exit 1
        ;;
esac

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

verify_elf() {
    python3 -c 'import sys; d=open(sys.argv[1],"rb").read(4); sys.exit(0 if d==b"\x7fELF" else 1)' "$1"
}

install_baksmali_and_smali() {
    local bak_dest="${TOOLS_DIR}/baksmali.jar"
    local sma_dest="${TOOLS_DIR}/smali.jar"

    if [[ "${FORCE_DOWNLOAD}" -eq 1 || ! -s "${bak_dest}" ]]; then
        local url
        url="$(gh_latest_asset_url "baksmali/smali" '^baksmali-.*-fat\.jar$')"
        [[ -z "${url}" ]] && url="${FALLBACK_BAKSMALI_URL}"
        download_file "${url}" "${bak_dest}"
    else
        log_ok "baksmali.jar already installed (${bak_dest})"
    fi

    if [[ "${FORCE_DOWNLOAD}" -eq 1 || ! -s "${sma_dest}" ]]; then
        local url
        url="$(gh_latest_asset_url "baksmali/smali" '^smali-.*-fat\.jar$')"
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
    url="$(gh_latest_asset_url "tiann/KernelSU" "^ksud-${KSUD_ARCH}-unknown-linux-musl$")"
    [[ -z "${url}" ]] && url="${FALLBACK_KSUD_URL}"

    download_file "${url}" "${dest}"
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

install_erofs_tools() {
    if [[ "${FORCE_DOWNLOAD}" -eq 0 && -x "${TOOLS_DIR}/extract.erofs" && -x "${TOOLS_DIR}/mkfs.erofs" && -x "${TOOLS_DIR}/fsck.erofs" ]]; then
        log_ok "erofs-tools already installed (${TOOLS_DIR}/{extract,mkfs,fsck}.erofs)"
        return 0
    fi

    local url
    url="$(gh_latest_asset_url "sekaiacg/erofs-tools" "${EROFS_ARCH}\.zip$")"
    [[ -z "${url}" ]] && url="${FALLBACK_EROFS_URL}"

    local tmp_dir
    tmp_dir="$(mktemp -d)"
    trap 'rm -rf "${tmp_dir}"' RETURN

    if download_file "${url}" "${tmp_dir}/erofs.zip"; then
        if command -v unzip >/dev/null 2>&1; then
            unzip -q -o "${tmp_dir}/erofs.zip" -d "${tmp_dir}"
        else
            python3 -m zipfile -e "${tmp_dir}/erofs.zip" "${tmp_dir}"
        fi
        for bin_name in extract.erofs mkfs.erofs fsck.erofs dump.erofs; do
            local hit
            hit="$(find "${tmp_dir}" -type f -name "${bin_name}" | head -n 1 || true)"
            if [[ -n "${hit}" ]]; then
                mv -f "${hit}" "${TOOLS_DIR}/${bin_name}"
                chmod +x "${TOOLS_DIR}/${bin_name}"
                log_ok "Installed ${bin_name} -> ${TOOLS_DIR}/${bin_name}"
            fi
        done
    else
        log_warn "Failed to download erofs-tools; falling back to system erofs-utils."
    fi
}

install_lp_tools() {
    if [[ "${KSUD_ARCH}" != "x86_64" ]]; then
        log_warn "Prebuilt static lpmake/lpunpack auto-download currently targets x86_64; please install android-tools for ${KSUD_ARCH}."
        return 0
    fi
    for tool in lpmake lpunpack lpdump; do
        local dest="${TOOLS_DIR}/${tool}"
        if [[ "${FORCE_DOWNLOAD}" -eq 0 && -x "${dest}" ]]; then
            log_ok "${tool} already installed (${dest})"
            continue
        fi
        if download_file "${LPTOOLS_RAW_BASE}/${tool}" "${dest}"; then
            if verify_elf "${dest}"; then
                chmod +x "${dest}"
                log_ok "Installed static ${tool} -> ${dest}"
            else
                rm -f "${dest}"
                log_warn "Downloaded ${tool} failed ELF check; removed."
            fi
        else
            log_warn "Failed to download ${tool}; install manually if needed."
        fi
    done
}

install_magiskboot() {
    local dest="${TOOLS_DIR}/magiskboot"
    if [[ "${FORCE_DOWNLOAD}" -eq 0 && -x "${dest}" ]]; then
        log_ok "magiskboot already installed (${dest})"
        return 0
    fi
    if [[ "${KSUD_ARCH}" != "x86_64" ]]; then
        log_warn "Prebuilt magiskboot auto-download currently targets x86_64; please install magiskboot manually for ${KSUD_ARCH}."
        return 0
    fi

    local url
    url="$(gh_latest_asset_url "topjohnwu/Magisk" "^Magisk-v[0-9.]+\.apk$")"
    [[ -z "${url}" ]] && url="https://github.com/topjohnwu/Magisk/releases/download/v28.1/Magisk-v28.1.apk"

    local tmp_dir
    tmp_dir="$(mktemp -d)"
    trap 'rm -rf "${tmp_dir}"' RETURN

    if download_file "${url}" "${tmp_dir}/Magisk.apk"; then
        python3 - "${tmp_dir}/Magisk.apk" "${dest}" <<'PYEOF'
import sys, zipfile
apk_path, out_path = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk_path, "r") as zf:
    candidates = [n for n in zf.namelist() if n.endswith("lib/x86_64/libmagiskboot.so")]
    if not candidates:
        sys.exit(1)
    with open(out_path, "wb") as wf:
        wf.write(zf.read(candidates[0]))
PYEOF
        if verify_elf "${dest}"; then
            chmod +x "${dest}"
            log_ok "Installed magiskboot -> ${dest}"
        else
            rm -f "${dest}"
            log_warn "Extracted magiskboot failed ELF check; removed."
        fi
    else
        log_warn "Failed to download Magisk APK for magiskboot; install tools/magiskboot manually."
    fi
}

if [[ "${INSTALL_APT}" -eq 1 ]]; then
    APT_PKGS=()
    command -v java >/dev/null 2>&1    || APT_PKGS+=(openjdk-21-jre-headless)
    command -v python3 >/dev/null 2>&1 || APT_PKGS+=(python3)
    command -v curl >/dev/null 2>&1    || APT_PKGS+=(curl ca-certificates)
    command -v unzip >/dev/null 2>&1   || APT_PKGS+=(unzip)
    command -v zip >/dev/null 2>&1     || APT_PKGS+=(zip)
    command -v tar >/dev/null 2>&1     || APT_PKGS+=(tar)
    command -v simg2img >/dev/null 2>&1 || APT_PKGS+=(android-sdk-libsparse-utils)
    if ! command -v aapt2 >/dev/null 2>&1 && ! command -v aapt >/dev/null 2>&1; then
        APT_PKGS+=(aapt)
    fi
    if [[ ! -x "${TOOLS_DIR}/mkfs.erofs" ]] && ! command -v mkfs.erofs >/dev/null 2>&1; then
        APT_PKGS+=(erofs-utils)
    fi

    if (( ${#APT_PKGS[@]} > 0 )); then
        log_info "Installing missing system packages via apt-get: ${APT_PKGS[*]}"
        sudo DEBIAN_FRONTEND=noninteractive apt-get update -y
        sudo DEBIAN_FRONTEND=noninteractive apt-get install -y --no-upgrade --no-install-recommends "${APT_PKGS[@]}"
    else
        log_ok "All required Ubuntu system packages are already installed."
    fi
fi

if [[ "${AUTO_INSTALL}" == "1" ]]; then
    log_info "AUTO_INSTALL=1 active: downloading ROM kitchen binary tools into ${TOOLS_DIR}..."
    install_baksmali_and_smali
    install_ksud
    install_payload_dumper_go
    install_erofs_tools
    install_lp_tools
    install_magiskboot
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
    if [[ -x "${TOOLS_DIR}/${name}" ]]; then
        log_ok "$(printf '%-20s %s' "${name}" "${TOOLS_DIR}/${name}")"
    elif command -v "${name}" >/dev/null 2>&1; then
        log_ok "$(printf '%-20s %s' "${name}" "$(command -v "${name}")")"
    elif [[ "${name}" == "aapt2" ]]; then
        local sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}"
        local hit
        hit="$(find "${sdk}/build-tools" -maxdepth 2 -name aapt2 -type f 2>/dev/null | sort -V | tail -n 1 || true)"
        if [[ -n "${hit}" && -x "${hit}" ]]; then
            log_ok "$(printf '%-20s %s' "${name}" "${hit}")"
        elif command -v aapt >/dev/null 2>&1; then
            log_ok "$(printf '%-20s %s (aapt fallback)' "${name}" "$(command -v aapt)")"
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
check_cmd aapt2           "apt install aapt or Android SDK build-tools"
check_cmd extract.erofs   "AUTO_INSTALL=1 ./scripts/setup_tools.sh"
check_cmd mkfs.erofs      "apt install erofs-utils or AUTO_INSTALL=1"
check_cmd fsck.erofs      "apt install erofs-utils or AUTO_INSTALL=1"
check_cmd simg2img        "apt install android-sdk-libsparse-utils"
check_cmd img2simg        "apt install android-sdk-libsparse-utils"
check_cmd lpmake          "AUTO_INSTALL=1 ./scripts/setup_tools.sh"
check_cmd lpunpack        "AUTO_INSTALL=1 ./scripts/setup_tools.sh"
check_cmd lpdump          "AUTO_INSTALL=1 ./scripts/setup_tools.sh"
check_cmd fastboot        "apt install fastboot"
check_cmd adb             "apt install adb"
check_jar baksmali.jar
check_jar smali.jar
check_cmd ksud            "AUTO_INSTALL=1 ./scripts/setup_tools.sh"
check_cmd magiskboot      "AUTO_INSTALL=1 ./scripts/setup_tools.sh"
check_cmd payload-dumper-go "AUTO_INSTALL=1 ./scripts/setup_tools.sh"
