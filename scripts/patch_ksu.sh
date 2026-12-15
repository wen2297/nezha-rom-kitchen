#!/usr/bin/env bash
# ==============================================================================
# Nezha ROM Kitchen - KernelSU (LKM) init_boot.img Patcher
#
# Target: Xiaomi 17 Ultra (nezha / SM8850 / GKI android16-6.12)
# Behavior:
#   - Auto-detects KMI from boot.img / init_boot.img, defaulting to android16-6.12
#   - Preserves original init_boot.img as init_boot_stock.img (emergency fallback)
#   - Patches init_boot.img in LKM mode using ksud boot-patch
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
TOOLS_DIR="${TOOLS_DIR:-${REPO_ROOT}/tools}"

DEFAULT_KMI="android16-6.12"
INIT_BOOT_IN=""
BOOT_IMG=""
OUT_DIR=""
KMI=""
LKM_KO=""
KSUD_BIN="${KSUD_BIN:-}"
MAGISKBOOT_BIN="${MAGISKBOOT_BIN:-}"

log_info() { printf '\033[1;34m[patch_ksu]\033[0m %s\n' "$*"; }
log_ok()   { printf '\033[1;32m[   OK    ]\033[0m %s\n' "$*"; }
log_warn() { printf '\033[1;33m[  WARN   ]\033[0m %s\n' "$*"; }
log_err()  { printf '\033[1;31m[  ERROR  ]\033[0m %s\n' "$*" >&2; }

usage() {
    cat << 'EOF'
Usage: scripts/patch_ksu.sh --init-boot <init_boot.img> --out-dir <dir> [options]

Options:
  --init-boot <path>   Path to stock init_boot.img (required)
  --boot <path>        Optional path to stock boot.img (used for KMI auto-detection)
  --out-dir <dir>      Output directory for init_boot.img & init_boot_stock.img (required)
  --kmi <version>      Override KMI version (default: auto-detect, fallback: android16-6.12)
  --lkm <path.ko>      Optional local kernelsu.ko LKM module (for offline patching)
  --ksud <path>        Explicit path to ksud binary
  --magiskboot <path>  Explicit path to magiskboot binary (optional)
  -h, --help           Show this help
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --init-boot)   INIT_BOOT_IN="$2"; shift 2 ;;
        --boot)        BOOT_IMG="$2"; shift 2 ;;
        --out-dir)     OUT_DIR="$2"; shift 2 ;;
        --kmi)         KMI="$2"; shift 2 ;;
        --lkm)         LKM_KO="$2"; shift 2 ;;
        --ksud)        KSUD_BIN="$2"; shift 2 ;;
        --magiskboot)  MAGISKBOOT_BIN="$2"; shift 2 ;;
        -h|--help)     usage; exit 0 ;;
        *)             log_err "Unknown option: $1"; usage; exit 1 ;;
    esac
done

if [[ -z "${INIT_BOOT_IN}" || -z "${OUT_DIR}" ]]; then
    log_err "--init-boot and --out-dir are required."
    usage
    exit 1
fi

if [[ ! -f "${INIT_BOOT_IN}" ]]; then
    log_err "Stock init_boot.img not found: ${INIT_BOOT_IN}"
    exit 1
fi

# Locate ksud binary
if [[ -z "${KSUD_BIN}" ]]; then
    if [[ -x "${TOOLS_DIR}/ksud" ]]; then
        KSUD_BIN="${TOOLS_DIR}/ksud"
    elif command -v ksud >/dev/null 2>&1; then
        KSUD_BIN="$(command -v ksud)"
    else
        log_err "ksud binary not found. Run: AUTO_INSTALL=1 ./scripts/setup_tools.sh"
        exit 1
    fi
fi

# Auto-locate magiskboot if available (used for LZ4 kernel KMI detection & ksud)
if [[ -z "${MAGISKBOOT_BIN}" ]]; then
    if [[ -x "${TOOLS_DIR}/magiskboot" ]]; then
        MAGISKBOOT_BIN="${TOOLS_DIR}/magiskboot"
    elif command -v magiskboot >/dev/null 2>&1; then
        MAGISKBOOT_BIN="$(command -v magiskboot)"
    fi
fi

# Auto-detect KMI from boot.img (raw, GZIP, or LZ4/lz4_legacy compressed GKI kernel) or init_boot.img
detect_kmi() {
    local img="$1"
    [[ ! -f "${img}" ]] && return 0
    if command -v python3 >/dev/null 2>&1; then
        local py_kmi
        py_kmi="$(python3 - "${img}" << 'PYEOF' 2>/dev/null || true
import re, sys, zlib
data = open(sys.argv[1], "rb").read()
pat1 = re.compile(rb"([0-9]+\.[0-9]+)\.[0-9]+-(android[0-9]{2})")
pat2 = re.compile(rb"(android[0-9]{2}-[0-9]+\.[0-9]+)")

def search_buf(buf: bytes) -> str:
    m = pat1.search(buf)
    if m:
        return f"{m.group(2).decode()}-{m.group(1).decode()}"
    m2 = pat2.search(buf)
    if m2:
        return m2.group(1).decode()
    return ""

hit = search_buf(data)
if hit:
    print(hit)
    sys.exit(0)

# Scan embedded GZIP streams inside GKI boot.img
idx = 0
while True:
    pos = data.find(b"\x1f\x8b\x08", idx)
    if pos < 0:
        break
    idx = pos + 3
    try:
        d = zlib.decompressobj(16 + zlib.MAX_WBITS)
        chunk = d.decompress(data[pos : pos + 16 * 1024 * 1024], 32 * 1024 * 1024)
        hit = search_buf(chunk)
        if hit:
            print(hit)
            sys.exit(0)
    except Exception:
        pass
PYEOF
)"
        if [[ -n "${py_kmi}" ]]; then
            echo "${py_kmi}"
            return 0
        fi
    fi

    # Scan LZ4 / lz4_legacy compressed GKI kernel via magiskboot unpack + decompress (or system lz4 -d)
    local kmi_tmp
    kmi_tmp="$(mktemp -d -t nezha_kmi_XXXXXX)"
    local found_lz4_kmi=""

    scan_file_for_kmi() {
        local f="$1"
        [[ ! -f "${f}" ]] && return 0
        local m
        m="$(grep -aoE '[0-9]+\.[0-9]+\.[0-9]+-android[0-9]{2}' "${f}" 2>/dev/null | head -n 1 || true)"
        if [[ -n "${m}" ]]; then
            local kv av
            kv="$(echo "${m}" | sed -E 's/^([0-9]+\.[0-9]+)\..*/\1/')"
            av="$(echo "${m}" | sed -E 's/.*-(android[0-9]{2})$/\1/')"
            echo "${av}-${kv}"
            return 0
        fi
        m="$(grep -aoE 'android[0-9]{2}-[0-9]+\.[0-9]+' "${f}" 2>/dev/null | head -n 1 || true)"
        if [[ -n "${m}" ]]; then
            echo "${m}"
            return 0
        fi
    }

    if [[ -n "${MAGISKBOOT_BIN}" && -x "${MAGISKBOOT_BIN}" ]]; then
        local img_abs mb_abs u_rc=0
        img_abs="$(realpath "${img}")"
        mb_abs="$(realpath "${MAGISKBOOT_BIN}")"
        (cd "${kmi_tmp}" && "${mb_abs}" unpack "${img_abs}" >/dev/null 2>&1) || u_rc=$?
        if [[ "${u_rc}" -eq 0 || "${u_rc}" -eq 3 ]]; then
            if [[ -f "${kmi_tmp}/kernel" ]]; then
                found_lz4_kmi="$(scan_file_for_kmi "${kmi_tmp}/kernel")"
                if [[ -z "${found_lz4_kmi}" ]]; then
                    if "${mb_abs}" decompress "${kmi_tmp}/kernel" "${kmi_tmp}/kernel.raw" >/dev/null 2>&1; then
                        found_lz4_kmi="$(scan_file_for_kmi "${kmi_tmp}/kernel.raw")"
                    fi
                fi
            fi
        fi
    fi

    if [[ -z "${found_lz4_kmi}" ]] && command -v lz4 >/dev/null 2>&1 && command -v python3 >/dev/null 2>&1; then
        local lz4_off
        lz4_off="$(python3 - "${img}" << 'PYEOF' 2>/dev/null || true
import sys
data = open(sys.argv[1], "rb").read()
for magic in (b"\x04\x22\x4d\x18", b"\x02\x21\x4c\x18"):
    pos = data.find(magic)
    if pos >= 0:
        print(pos)
        break
PYEOF
)"
        if [[ -n "${lz4_off}" ]]; then
            tail -c +"$((lz4_off + 1))" "${img}" 2>/dev/null | lz4 -d -q > "${kmi_tmp}/lz4_kernel.raw" 2>/dev/null || true
            found_lz4_kmi="$(scan_file_for_kmi "${kmi_tmp}/lz4_kernel.raw")"
        fi
    fi

    rm -rf "${kmi_tmp}"
    if [[ -n "${found_lz4_kmi}" ]]; then
        echo "${found_lz4_kmi}"
        return 0
    fi

    local match
    match="$(scan_file_for_kmi "${img}")"
    if [[ -n "${match}" ]]; then
        echo "${match}"
        return 0
    fi
}

if [[ -z "${KMI}" ]]; then
    if [[ -n "${BOOT_IMG}" && -f "${BOOT_IMG}" ]]; then
        KMI="$(detect_kmi "${BOOT_IMG}")"
    fi
    if [[ -z "${KMI}" ]]; then
        KMI="$(detect_kmi "${INIT_BOOT_IN}")"
    fi
    if [[ -z "${KMI}" ]]; then
        KMI="${DEFAULT_KMI}"
        log_warn "Could not auto-detect KMI from images; defaulting to ${KMI} (nezha SM8850 GKI)."
    else
        log_ok "Auto-detected GKI KMI: ${KMI}"
    fi
else
    log_info "Using user-specified KMI: ${KMI}"
fi

mkdir -p "${OUT_DIR}"
STOCK_BACKUP="${OUT_DIR}/init_boot_stock.img"
PATCHED_OUT="${OUT_DIR}/init_boot.img"

# Preserve original stock init_boot.img (never overwrite an existing stock backup)
if [[ ! -f "${STOCK_BACKUP}" ]]; then
    cp -f "${INIT_BOOT_IN}" "${STOCK_BACKUP}"
    log_ok "Saved stock backup: ${STOCK_BACKUP}"
else
    log_info "Preserving existing stock backup: ${STOCK_BACKUP}"
fi

WORK_TMP="$(mktemp -d -t nezha_ksu_XXXXXX)"
trap 'rm -rf "${WORK_TMP}"' EXIT

KSUD_ARGS=(
    boot-patch
    -b "${STOCK_BACKUP}"
    --kmi "${KMI}"
    -o "${WORK_TMP}"
)

if [[ -n "${LKM_KO}" ]]; then
    if [[ ! -f "${LKM_KO}" ]]; then
        log_err "Specified LKM file not found: ${LKM_KO}"
        exit 1
    fi
    KSUD_ARGS+=(-m "${LKM_KO}")
fi

if [[ -n "${MAGISKBOOT_BIN}" && -x "${MAGISKBOOT_BIN}" ]]; then
    export PATH="$(dirname "${MAGISKBOOT_BIN}"):${PATH}"
    if "${KSUD_BIN}" boot-patch --help 2>&1 | grep -q -- "--magiskboot"; then
        KSUD_ARGS+=(--magiskboot "${MAGISKBOOT_BIN}")
    fi
fi

log_info "Running KernelSU LKM patch: ${KSUD_BIN} ${KSUD_ARGS[*]}"
"${KSUD_BIN}" "${KSUD_ARGS[@]}"

GENERATED_IMG="$(find "${WORK_TMP}" -maxdepth 1 -type f -name 'kernelsu_patched_*.img' | head -n 1 || true)"
if [[ -z "${GENERATED_IMG}" ]]; then
    GENERATED_IMG="$(find "${WORK_TMP}" -maxdepth 1 -type f -name '*.img' | head -n 1 || true)"
fi

if [[ -z "${GENERATED_IMG}" || ! -s "${GENERATED_IMG}" ]]; then
    log_err "ksud did not produce a patched init_boot image in ${WORK_TMP}."
    exit 1
fi

mv -f "${GENERATED_IMG}" "${PATCHED_OUT}"

STOCK_SHA="$(sha256sum "${STOCK_BACKUP}" | awk '{print $1}')"
PATCHED_SHA="$(sha256sum "${PATCHED_OUT}" | awk '{print $1}')"

if [[ "${STOCK_SHA}" == "${PATCHED_SHA}" ]]; then
    log_err "Patched init_boot.img is identical to stock! Patching may have failed."
    exit 1
fi

log_ok "KernelSU LKM patch completed!"
log_info "  KMI          : ${KMI}"
log_info "  Stock Backup : ${STOCK_BACKUP} (sha256:${STOCK_SHA:0:12}...)"
log_info "  Patched Boot : ${PATCHED_OUT} (sha256:${PATCHED_SHA:0:12}...)"
