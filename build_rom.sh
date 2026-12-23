#!/usr/bin/env bash
# ==============================================================================
# Nezha ROM Kitchen - Xiaomi 17 Ultra (nezha / SM8850 / HyperOS 3/4)
# Plan B Automated Custom Stock ROM Builder
#
# Supports:
#   - Official Fastboot ROM (.tgz / .tar.gz) containing images/super.img
#   - Already-extracted Fastboot ROM folder (any name, or directly inside input/)
#   - Official Recovery ROM (.zip) containing payload.bin, or standalone payload.bin
#
# Pipeline:
#   1. Unpack stock ROM & normalize logical dynamic partitions (<part>_a -> <part>)
#   2. Unpack modifiable EROFS partitions preserving stock fs_config & file_contexts
#   3. Debloat CN / Global / TW apps via aapt2/aapt package-name matching
#   4. Patch framework.jar, services.jar & miui-services.jar with lock-free NezhaHooks
#   5. Inject normal system app NezhaControl.apk + ARM64 native helpers + built-in KSU boot scripts
#   6. Apply safe build_tweaks.prop (zero conflicting GMS spoofing props), overlays & Dark Eclipse bootanimation
#   7. Patch init_boot.img with KernelSU LKM (or Custom No-KSU GKI + LKM) & strip vendor_boot fstab AVB
#   8. Repack EROFS partitions (exact per-inode SELinux/UID/GID/caps/UUID) + super.img
#   9. Bundle safe anti-hardbrick flashers + verify_rom_package + SHA256SUMS.txt
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="${SCRIPT_DIR}"
TOOLS_DIR="${TOOLS_DIR:-${REPO_ROOT}/tools}"
CONFIG_DIR="${REPO_ROOT}/config"
EXTRAS_DIR="${REPO_ROOT}/extras"
SCRIPTS_DIR="${REPO_ROOT}/scripts"

INPUT_ROM=""
REGION="auto"
OUT_DIR=""
WORK_DIR=""
EXTRACTED_DIR=""
KMI=""
LKM_KO=""
EROFS_COMP="lz4hc,9"
SUPER_SIZE_OVERRIDE=""
SKIP_DEBLOAT=0
SKIP_FRAMEWORK=0
SKIP_SPOOF=0
SKIP_KEYBOX=0
SKIP_INSTALL_BYPASS=0
SKIP_APP_HIDE=0
SKIP_SCENE_HOOK=0
SKIP_ART_TWEAKS=0
SKIP_KSU=0
SKIP_APP=0
SKIP_VENDOR_BOOT=0
CUSTOM_BOOT=""
SKIP_CUSTOM_BOOT=0
CUSTOM_BOOT_HAS_KSU=0
NO_CUSTOM_BOOTANIM=0
FAST_BUILD=0
REUSE_EXTRACTED=0
KEEP_WORK=0
DRY_RUN=0

# Partitions we unpack, modify, and repack as EROFS
MODIFIABLE_PARTITIONS=("system" "system_ext" "product" "mi_ext")

# Strict minimal allowlist of high-level OS/kernel images copied into out/nezha_*/images/.
# NEVER touches Qualcomm bootloader/EDL chain (xbl/abl/tz/hyp/uefi/tme/aop/shrm/keymint),
# radio/VM firmware (modem/dsp/bluetooth/pvmfw/vm-bootsys), userdata, persist, cust, or gpt_*.
SAFE_FLASH_IMAGES=(
    vbmeta vbmeta_system vbmeta_vendor
    init_boot boot vendor_boot dtbo
)

log_info() { printf '\033[1;34m[build]\033[0m %s\n' "$*"; }
log_ok()   { printf '\033[1;32m[ OK  ]\033[0m %s\n' "$*"; }
log_warn() { printf '\033[1;33m[WARN ]\033[0m %s\n' "$*"; }
log_err()  { printf '\033[1;31m[ERROR]\033[0m %s\n' "$*" >&2; }

usage() {
    cat << 'EOF'
Usage: ./build_rom.sh --input <stock_rom_dir|stock_rom.tgz|stock_rom.zip> [options]

Required:
  -i, --input <path>        Official Xiaomi 17 Ultra (nezha) extracted folder, .tgz, .zip, or payload.bin

Options:
  -o, --output <dir>        Output release directory (default: ./out/nezha_<timestamp>)
  -w, --work-dir <dir>      Working directory for partition images (default: ./work/nezha_<timestamp>)
  --extract-dir <dir>       POSIX working directory for extracted EROFS trees (default: <work-dir>/extracted)
  -r, --region <mode>       Debloat region list: auto | cn | global | tw (alias: tw_global) (default: auto)
  --kmi <kmi>               Override KernelSU GKI KMI (default: auto-detect / android16-6.12)
  --lkm <path.ko>           Optional local kernelsu.ko for offline KSU patching
  --custom-boot <path>      Custom No-KSU GKI boot.img (backs up boot_stock.img, KEEPS LKM patch_ksu.sh on init_boot)
  --custom-boot-has-ksu     Optional: declare custom boot.img already embeds KSU (skips patch_ksu.sh)
  --skip-custom-boot        Force stock boot + LKM mode even if extras/kernel/boot.img exists
  --erofs-comp <alg>        mkfs.erofs compression (default: lz4hc,9)
  --fast-build              Use fast `lz4` EROFS compression instead of `lz4hc,9` for quick test builds
  --reuse-extracted         Reuse existing --work-dir / --extract-dir without re-unpacking the stock ROM
  --super-size <bytes>      Override super.img byte size (default: auto from stock super)
  --no-debloat              Skip all physical system App debloating (alias: --skip-debloat)
  --skip-debloat            Alias for --no-debloat
  --no-framework-patch      Skip framework.jar / services.jar smali patching (alias: --skip-framework)
  --skip-framework          Alias for --no-framework-patch
  --skip-spoof              Skip Per-App Device Spoofing hooks in framework.jar
  --skip-keybox             Skip ROM-native Keybox attestation hook in framework.jar
  --skip-install-bypass     Skip APK install security scan bypass hooks in services/miui-services
  --skip-app-hide           Skip ROM-native hidden app visibility hook in services.jar (AppsFilterBase)
  --skip-scene-hook         Skip event-driven top-activity scene switch hook in services.jar (NezhaSceneHook)
  --skip-art-tweaks         Skip Android 17 ART Service & USAP properties from build_tweaks.prop
  --no-custom-bootanim      Keep stock bootanimation.zip instead of generating Dark Eclipse (1200x2608@60fps)
  --skip-ksu                Skip KernelSU init_boot.img patching
  --skip-vendor-boot        Skip vendor_boot.img fstab AVB stripping (for synthetic tests only)
  --skip-app                Skip injecting NezhaControl.apk
  --keep-work               Keep work/ directory after build completes
  --dry-run                 Validate inputs and print planned build steps without executing
  -h, --help                Show this help
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        -i|--input)           INPUT_ROM="$2"; shift 2 ;;
        -o|--output)          OUT_DIR="$2"; shift 2 ;;
        -w|--work-dir)        WORK_DIR="$2"; shift 2 ;;
        --extract-dir)        EXTRACTED_DIR="$2"; shift 2 ;;
        -r|--region)          REGION="$2"; shift 2 ;;
        --kmi)                KMI="$2"; shift 2 ;;
        --lkm)                LKM_KO="$2"; shift 2 ;;
        --custom-boot)        CUSTOM_BOOT="$2"; shift 2 ;;
        --custom-boot-has-ksu) CUSTOM_BOOT_HAS_KSU=1; shift ;;
        --skip-custom-boot)   SKIP_CUSTOM_BOOT=1; shift ;;
        --erofs-comp)         EROFS_COMP="$2"; shift 2 ;;
        --fast-build)         FAST_BUILD=1; EROFS_COMP="lz4"; shift ;;
        --reuse-extracted)    REUSE_EXTRACTED=1; KEEP_WORK=1; shift ;;
        --super-size)         SUPER_SIZE_OVERRIDE="$2"; shift 2 ;;
        --no-debloat|--skip-debloat)         SKIP_DEBLOAT=1; shift ;;
        --no-framework-patch|--skip-framework) SKIP_FRAMEWORK=1; shift ;;
        --skip-spoof)         SKIP_SPOOF=1; shift ;;
        --skip-keybox)        SKIP_KEYBOX=1; shift ;;
        --skip-install-bypass) SKIP_INSTALL_BYPASS=1; shift ;;
        --skip-app-hide)      SKIP_APP_HIDE=1; shift ;;
        --skip-scene-hook)    SKIP_SCENE_HOOK=1; shift ;;
        --skip-art-tweaks)    SKIP_ART_TWEAKS=1; shift ;;
        --no-custom-bootanim) NO_CUSTOM_BOOTANIM=1; shift ;;
        --skip-ksu)           SKIP_KSU=1; shift ;;
        --skip-vendor-boot)   SKIP_VENDOR_BOOT=1; shift ;;
        --skip-app)           SKIP_APP=1; shift ;;
        --keep-work)          KEEP_WORK=1; shift ;;
        --dry-run)            DRY_RUN=1; shift ;;
        -h|--help)            usage; exit 0 ;;
        *)                    log_err "Unknown option: $1"; usage; exit 1 ;;
    esac
done

if [[ -z "${INPUT_ROM}" ]]; then
    log_err "Missing required --input <extracted_folder|rom.tgz|rom.zip>."
    usage
    exit 1
fi

if [[ ! -e "${INPUT_ROM}" ]]; then
    log_err "Input ROM file or directory not found: ${INPUT_ROM}"
    exit 1
fi

case "${REGION}" in
    auto|cn|global|tw) ;;
    tw_global) REGION="tw" ;;
    *) log_err "Invalid --region '${REGION}'. Must be auto, cn, global, tw, or tw_global."; exit 1 ;;
esac

# Auto-detect custom No-KSU GKI kernel image if not explicitly specified or skipped
CUSTOM_BOOT_MODE=0
if [[ -n "${CUSTOM_BOOT}" && "${SKIP_CUSTOM_BOOT}" -eq 1 ]]; then
    log_warn "Both --custom-boot and --skip-custom-boot supplied; honoring --skip-custom-boot (LKM mode)."
    CUSTOM_BOOT=""
elif [[ -n "${CUSTOM_BOOT}" ]]; then
    if [[ ! -f "${CUSTOM_BOOT}" ]]; then
        log_err "Custom GKI boot.img not found: ${CUSTOM_BOOT}"
        exit 1
    fi
    CUSTOM_BOOT_MODE=1
elif [[ "${SKIP_CUSTOM_BOOT}" -eq 0 && -f "${EXTRAS_DIR}/kernel/boot.img" ]]; then
    CUSTOM_BOOT="${EXTRAS_DIR}/kernel/boot.img"
    CUSTOM_BOOT_MODE=1
    log_ok "Auto-detected custom GKI kernel image: ${CUSTOM_BOOT} (No-KSU GKI + LKM KernelSU enabled; pass --skip-custom-boot for stock boot)."
fi

INPUT_EXT=""
if [[ -d "${INPUT_ROM}" ]]; then
    INPUT_EXT="dir"
else
    case "${INPUT_ROM}" in
        *.tgz|*.tar.gz) INPUT_EXT="tgz" ;;
        *.zip)          INPUT_EXT="zip" ;;
        *.bin)          INPUT_EXT="bin" ;;
        *)
            log_err "Unsupported ROM format: ${INPUT_ROM} (expected extracted folder, .tgz, .tar.gz, .zip, or payload.bin)"
            exit 1
            ;;
    esac
fi

BUILD_TS="$(date +%Y%m%d_%H%M%S)"
ROM_BASENAME="$(basename "${INPUT_ROM}")"
OUT_DIR="${OUT_DIR:-${REPO_ROOT}/out/nezha_${BUILD_TS}}"
WORK_DIR="${WORK_DIR:-${REPO_ROOT}/work/nezha_${BUILD_TS}}"
EXTRACTED_DIR="${EXTRACTED_DIR:-${WORK_DIR}/extracted}"

if [[ "${DRY_RUN}" -eq 1 ]]; then
    log_info "=== DRY-RUN PLAN ==="
    log_info "Input ROM       : ${INPUT_ROM} (${INPUT_EXT})"
    log_info "Region          : ${REGION}"
    log_info "Work Dir        : ${WORK_DIR}"
    log_info "Extract Dir     : ${EXTRACTED_DIR}"
    log_info "Output Dir      : ${OUT_DIR}"
    log_info "EROFS Comp      : ${EROFS_COMP} (fast-build=${FAST_BUILD})"
    log_info "Reuse Extracted : ${REUSE_EXTRACTED}"
    log_info "Debloat         : $([[ ${SKIP_DEBLOAT} -eq 0 ]] && echo ENABLED || echo SKIPPED)"
    log_info "Framework Patch : $([[ ${SKIP_FRAMEWORK} -eq 0 ]] && echo ENABLED || echo SKIPPED)"
    log_info "App Hide Hook   : $([[ ${SKIP_APP_HIDE} -eq 0 ]] && echo ENABLED || echo SKIPPED)"
    log_info "Scene Auto Hook : $([[ ${SKIP_SCENE_HOOK} -eq 0 ]] && echo ENABLED || echo SKIPPED)"
    log_info "NezhaControl    : $([[ ${SKIP_APP} -eq 0 ]] && echo ENABLED || echo SKIPPED)"
    log_info "ART/USAP Tweaks : $([[ ${SKIP_ART_TWEAKS} -eq 0 ]] && echo ENABLED || echo SKIPPED)"
    log_info "Boot Animation  : $([[ ${NO_CUSTOM_BOOTANIM} -eq 0 ]] && echo 'Custom Nezha Dark Eclipse (1200x2608@60fps)' || echo 'Stock (--no-custom-bootanim)')"
    if [[ "${CUSTOM_BOOT_MODE}" -eq 1 ]]; then
        if [[ "${CUSTOM_BOOT_HAS_KSU}" -eq 1 ]]; then
            log_info "Kernel Mode     : CUSTOM GKI (built-in KSU; skips patch_ksu.sh): ${CUSTOM_BOOT}"
        else
            log_info "Kernel Mode     : CUSTOM No-KSU GKI + LKM KernelSU (keeps patch_ksu.sh): ${CUSTOM_BOOT}"
        fi
    else
        log_info "KernelSU LKM    : $([[ ${SKIP_KSU} -eq 0 ]] && echo ENABLED || echo SKIPPED)"
    fi
    log_info "Vendor Boot AVB : $([[ ${SKIP_VENDOR_BOOT} -eq 0 ]] && echo ENABLED || echo SKIPPED)"
    exit 0
fi

# ==============================================================================
# Tool Resolution (Gate 1: strictly require extract.erofs — NO fsck.erofs fallback!)
# ==============================================================================
find_tool() {
    local name="$1"
    if [[ -x "${TOOLS_DIR}/${name}" ]]; then
        echo "${TOOLS_DIR}/${name}"
        return 0
    fi
    if command -v "${name}" >/dev/null 2>&1; then
        command -v "${name}"
        return 0
    fi
    if [[ "${name}" == "aapt2" ]]; then
        local sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}"
        local hit
        hit="$(find "${sdk}/build-tools" -maxdepth 2 -name aapt2 -type f 2>/dev/null | sort -V | tail -n 1 || true)"
        if [[ -n "${hit}" && -x "${hit}" ]]; then
            echo "${hit}"
            return 0
        fi
    fi
    return 1
}

require_tool() {
    local name="$1"
    local path
    if ! path="$(find_tool "${name}")"; then
        log_err "Required tool '${name}' not found! Run: AUTO_INSTALL=1 ./scripts/setup_tools.sh"
        exit 1
    fi
    echo "${path}"
}

AAPT2_BIN="$(find_tool aapt2 || find_tool aapt || true)"
if [[ -z "${AAPT2_BIN}" ]]; then
    log_err "Neither aapt2 nor aapt found! Install aapt or Android SDK build-tools."
    exit 1
fi
EXTRACT_EROFS_BIN="$(require_tool extract.erofs)"
MKFS_EROFS_BIN="$(require_tool mkfs.erofs)"
LPMAKE_BIN="$(require_tool lpmake)"
PYTHON3_BIN="$(require_tool python3)"

SIMG2IMG_BIN="$(find_tool simg2img || true)"
if [[ "${INPUT_EXT}" == "tgz" || "${INPUT_EXT}" == "dir" ]]; then
    LPUNPACK_BIN="$(require_tool lpunpack)"
else
    PDG_BIN="$(require_tool payload-dumper-go)"
fi

FSCK_EROFS_BIN="$(find_tool fsck.erofs || true)"
LPDUMP_BIN="$(find_tool lpdump || true)"

# Ensure NezhaControl.apk is built if needed
NEZHA_APK="${EXTRAS_DIR}/apks/NezhaControl.apk"
if [[ "${SKIP_APP}" -eq 0 && ! -f "${NEZHA_APK}" ]]; then
    log_warn "NezhaControl.apk missing; building via app/build_apk.sh..."
    "${REPO_ROOT}/app/build_apk.sh"
fi

# Ensure nezha_hooks.dex is compiled if needed
NEZHA_HOOKS_DEX="${SCRIPTS_DIR}/hooks/nezha_hooks.dex"
if [[ "${SKIP_FRAMEWORK}" -eq 0 && ! -f "${NEZHA_HOOKS_DEX}" ]]; then
    log_warn "nezha_hooks.dex missing; compiling via scripts/hooks/build_hooks.sh..."
    "${SCRIPTS_DIR}/hooks/build_hooks.sh"
fi

cleanup() {
    if [[ "${KEEP_WORK}" -eq 0 ]]; then
        if [[ -n "${EXTRACTED_DIR}" && -d "${EXTRACTED_DIR}" && "${EXTRACTED_DIR}" != "${WORK_DIR}"* ]]; then
            rm -rf "${EXTRACTED_DIR}"
        fi
        if [[ -n "${WORK_DIR}" && -d "${WORK_DIR}" ]]; then
            log_info "Cleaning up working directory: ${WORK_DIR}"
            rm -rf "${WORK_DIR}"
        fi
    fi
}
trap cleanup EXIT

mkdir -p "${WORK_DIR}"/{raw_rom,partitions,repacked,meta} "${EXTRACTED_DIR}" "${OUT_DIR}/images"

# ==============================================================================
# Step 1: Unpack Input ROM (extracted folder, .tgz, .zip, or payload.bin)
# ==============================================================================
SUPER_META_SIZE=65536
SUPER_META_SLOTS=3
SUPER_GROUP_BASE="qti_dynamic_partitions"
SUPER_GROUP_MAX_SIZE=""
SUPER_ALIGNMENT=1048576
SUPER_BLOCK_SIZE=4096
SUPER_VIRTUAL_AB=1
SUPER_TOTAL_SIZE=15300820992  # 0x390000000 (14.25 GiB) exact Xiaomi 17 Ultra (nezha) super partition size

is_sparse_image() {
    "${PYTHON3_BIN}" - "$1" << 'PYEOF'
import sys
with open(sys.argv[1], "rb") as f:
    magic = f.read(4)
sys.exit(0 if magic == b"\x3a\xff\x26\xed" else 1)
PYEOF
}

is_safe_flash_image() {
    local cand="$1"
    local s
    for s in "${SAFE_FLASH_IMAGES[@]}"; do
        if [[ "${cand}" == "${s}" ]]; then
            return 0
        fi
    done
    return 1
}

copy_safe_tgz_firmware() {
    local src_dir="$1"
    local dst_dir="$2"
    local part
    for part in "${SAFE_FLASH_IMAGES[@]}"; do
        if [[ -f "${src_dir}/${part}.img" ]]; then
            cp -a "${src_dir}/${part}.img" "${dst_dir}/${part}.img"
        fi
    done
}

REUSED_OK=0
if [[ "${REUSE_EXTRACTED}" -eq 1 && -d "${EXTRACTED_DIR}/system" && -f "${EXTRACTED_DIR}/config/system_file_contexts" ]]; then
    log_ok "Step 1-2: Reusing existing extracted ROM tree at ${EXTRACTED_DIR} (--reuse-extracted)."
    if [[ -f "${WORK_DIR}/meta/super_geom.env" ]]; then
        # shellcheck disable=SC1090
        source "${WORK_DIR}/meta/super_geom.env"
    fi
    if [[ "${INPUT_EXT}" == "dir" ]]; then
        if [[ -f "${INPUT_ROM}/super.img" ]]; then
            copy_safe_tgz_firmware "${INPUT_ROM}" "${OUT_DIR}/images"
        elif [[ -d "${INPUT_ROM}/images" ]]; then
            copy_safe_tgz_firmware "${INPUT_ROM}/images" "${OUT_DIR}/images"
        fi
    fi
    REUSED_OK=1
fi

if [[ "${REUSED_OK}" -eq 0 ]]; then
if [[ "${INPUT_EXT}" == "tgz" || "${INPUT_EXT}" == "dir" ]]; then
    RAW_ROM_SRC="${WORK_DIR}/raw_rom"
    if [[ "${INPUT_EXT}" == "dir" ]]; then
        log_info "Step 1: Using already-extracted Fastboot ROM folder directly (skipping .tgz extraction!): ${INPUT_ROM}"
        RAW_ROM_SRC="${INPUT_ROM}"
    else
        log_info "Step 1: Extracting Fastboot .tgz archive..."
        if ! tar --no-same-owner --no-same-permissions -xzf "${INPUT_ROM}" -C "${WORK_DIR}/raw_rom" 2>"${WORK_DIR}/meta/tar.err"; then
            if grep -qi "Function not implemented" "${WORK_DIR}/meta/tar.err"; then
                log_warn "GNU tar hit WSL1 openat2 ENOSYS on Windows drive; extracting cleanly via Python tarfile..."
                rm -rf "${WORK_DIR}/raw_rom"/*
                "${PYTHON3_BIN}" - "${INPUT_ROM}" "${WORK_DIR}/raw_rom" << 'PYEOF'
import os, sys, tarfile
src, dst = sys.argv[1], sys.argv[2]
dst_real = os.path.realpath(dst)
with tarfile.open(src, "r:*") as tf:
    for m in tf.getmembers():
        target = os.path.realpath(os.path.join(dst_real, m.name))
        if not (target == dst_real or target.startswith(dst_real + os.sep)):
            continue
        if m.isdir():
            os.makedirs(target, exist_ok=True)
        elif m.isfile():
            os.makedirs(os.path.dirname(target), exist_ok=True)
            with tf.extractfile(m) as rf, open(target, "wb") as wf:
                while True:
                    buf = rf.read(4 * 1024 * 1024)
                    if not buf:
                        break
                    wf.write(buf)
print("Python tarfile extraction completed.")
PYEOF
            else
                cat "${WORK_DIR}/meta/tar.err" >&2
                exit 1
            fi
        fi
    fi

    # Extract Xiaomi Anti-Rollback version (CURRENT_ANTI_VER) if present in stock flash scripts
    ANTI_VER="$("${PYTHON3_BIN}" "${SCRIPTS_DIR}/selinux_merge.py" extract-anti --raw-rom-dir "${RAW_ROM_SRC}" || true)"
    if [[ -n "${ANTI_VER}" ]]; then
        echo "${ANTI_VER}" > "${OUT_DIR}/anti_ver.txt"
        log_ok "Captured stock Xiaomi Anti-Rollback (ARB) version: ${ANTI_VER}"
    fi

    if [[ -f "${RAW_ROM_SRC}/super.img" ]]; then
        IMAGES_SRC="${RAW_ROM_SRC}"
    elif [[ -d "${RAW_ROM_SRC}/images" ]]; then
        IMAGES_SRC="${RAW_ROM_SRC}/images"
    else
        IMAGES_SRC="$(find "${RAW_ROM_SRC}" -maxdepth 3 -type d -name images | head -n 1 || true)"
    fi
    if [[ -z "${IMAGES_SRC}" || ! -f "${IMAGES_SRC}/super.img" ]]; then
        log_err "Could not locate images/super.img inside ${RAW_ROM_SRC}."
        exit 1
    fi

    log_info "Gate 1: Copying high-level allowlist images ONLY (vbmeta*, boot, vendor_boot, dtbo, init_boot)..."
    copy_safe_tgz_firmware "${IMAGES_SRC}" "${OUT_DIR}/images"

    STOCK_SUPER="${IMAGES_SRC}/super.img"
    # If extracted from .tgz into WORK_DIR/raw_rom, purge unused raw_rom files (userdata.img, etc.) immediately
    if [[ "${INPUT_EXT}" == "tgz" ]]; then
        find "${WORK_DIR}/raw_rom" -type f ! -samefile "${STOCK_SUPER}" -delete 2>/dev/null || true
    fi

    SUPER_RAW="${WORK_DIR}/super.raw.img"
    CLEAN_SUPER_RAW=1
    if is_sparse_image "${STOCK_SUPER}"; then
        log_info "Converting sparse super.img -> raw super.raw.img..."
        if [[ -n "${SIMG2IMG_BIN}" ]]; then
            "${SIMG2IMG_BIN}" "${STOCK_SUPER}" "${SUPER_RAW}"
        else
            "${PYTHON3_BIN}" "${SCRIPTS_DIR}/selinux_merge.py" unsparse --src "${STOCK_SUPER}" --dst "${SUPER_RAW}" >/dev/null
        fi
        # Free sparse super inside temporary raw_rom (NEVER touch user's INPUT_ROM directory!)
        if [[ "${INPUT_EXT}" == "tgz" ]]; then
            rm -f "${STOCK_SUPER}"
        fi
    else
        if [[ "${INPUT_EXT}" == "dir" ]]; then
            # Zero-copy: read user's raw super.img directly without duplicating 15 GB!
            SUPER_RAW="${STOCK_SUPER}"
            CLEAN_SUPER_RAW=0
        else
            mv -f "${STOCK_SUPER}" "${SUPER_RAW}"
        fi
    fi

    SUPER_TOTAL_SIZE="$(stat -c%s "${SUPER_RAW}")"

    # Parse exact stock super geometry via lpdump (both text + JSON)
    if [[ -n "${LPDUMP_BIN}" ]]; then
        log_info "Inspecting original super.img partition geometry via lpdump..."
        "${LPDUMP_BIN}" "${SUPER_RAW}" > "${WORK_DIR}/meta/lpdump.txt" 2>/dev/null || true
        "${LPDUMP_BIN}" -j "${SUPER_RAW}" > "${WORK_DIR}/meta/lpdump.json" 2>/dev/null || true
        while IFS='=' read -r k v; do
            case "${k}" in
                metadata_size)  [[ -n "${v}" ]] && SUPER_META_SIZE="${v}" ;;
                metadata_slots) [[ -n "${v}" ]] && SUPER_META_SLOTS="${v}" ;;
                group_base)     [[ -n "${v}" ]] && SUPER_GROUP_BASE="${v}" ;;
                group_max_size) [[ -n "${v}" ]] && SUPER_GROUP_MAX_SIZE="${v}" ;;
                total_size)     [[ -n "${v}" ]] && SUPER_TOTAL_SIZE="${v}" ;;
                alignment)      [[ -n "${v}" ]] && SUPER_ALIGNMENT="${v}" ;;
                block_size)     [[ -n "${v}" ]] && SUPER_BLOCK_SIZE="${v}" ;;
                virtual_ab)     [[ -n "${v}" ]] && SUPER_VIRTUAL_AB="${v}" ;;
            esac
        done < <(
            "${PYTHON3_BIN}" "${SCRIPTS_DIR}/selinux_merge.py" parse-lpdump \
                --text-file "${WORK_DIR}/meta/lpdump.txt" \
                --json-file "${WORK_DIR}/meta/lpdump.json"
        )
    fi

    log_info "Unpacking dynamic partitions from super image via lpunpack..."
    "${LPUNPACK_BIN}" "${SUPER_RAW}" "${WORK_DIR}/partitions"
    if [[ "${CLEAN_SUPER_RAW}" -eq 1 ]]; then
        rm -f "${SUPER_RAW}"
    fi
else
    if [[ "${INPUT_EXT}" == "bin" ]]; then
        log_info "Step 1: Dumping partitions directly from payload.bin using payload-dumper-go..."
        "${PDG_BIN}" -o "${WORK_DIR}/raw_rom/dumped" "${INPUT_ROM}"
    else
        log_info "Step 1: Pre-flight inspecting Recovery .zip metadata..."
        ZIP_META="$("${PYTHON3_BIN}" "${SCRIPTS_DIR}/selinux_merge.py" inspect-zip --zip "${INPUT_ROM}" 2>/dev/null || true)"
        ZIP_HAS_PAYLOAD="$(echo "${ZIP_META}" | awk -F= '$1=="has_payload"{print $2}')"
        ZIP_PRE_DEVICE="$(echo "${ZIP_META}" | awk -F= '$1=="pre-device"{print $2}')"
        ZIP_POST_VER="$(echo "${ZIP_META}" | awk -F= '$1=="post-build-incremental"{print $2}')"
        ZIP_SUPER_SZ="$(echo "${ZIP_META}" | awk -F= '$1=="super_partition_size"{print $2}')"
        if [[ "${ZIP_HAS_PAYLOAD}" != "1" ]]; then
            log_err "Pre-flight failed: payload.bin not found inside ${INPUT_ROM}!"
            exit 1
        fi
        [[ -n "${ZIP_PRE_DEVICE}" ]] && log_info "  ZIP pre-device   : ${ZIP_PRE_DEVICE}"
        [[ -n "${ZIP_POST_VER}" ]] && log_info "  ZIP build version: ${ZIP_POST_VER}"
        if [[ -n "${ZIP_PRE_DEVICE}" && "${ZIP_PRE_DEVICE}" != *nezha* ]]; then
            log_err "Gate 1 ABORT: Recovery .zip pre-device '${ZIP_PRE_DEVICE}' is NOT for 'nezha'!"
            exit 1
        fi
        if [[ -n "${ZIP_SUPER_SZ}" && -z "${SUPER_SIZE_OVERRIDE}" ]]; then
            SUPER_TOTAL_SIZE="${ZIP_SUPER_SZ}"
            log_ok "  Detected exact stock super size from ZIP metadata: ${SUPER_TOTAL_SIZE} bytes"
        fi

        log_info "Step 1: Streaming partitions directly from Recovery .zip using payload-dumper-go..."
        if ! "${PDG_BIN}" -o "${WORK_DIR}/raw_rom/dumped" "${INPUT_ROM}"; then
            log_warn "Direct .zip streaming failed; falling back to extracting payload.bin..."
            if command -v unzip >/dev/null 2>&1; then
                unzip -q -o "${INPUT_ROM}" payload.bin -d "${WORK_DIR}/raw_rom"
            else
                "${PYTHON3_BIN}" -m zipfile -e "${INPUT_ROM}" "${WORK_DIR}/raw_rom"
            fi
            if [[ ! -f "${WORK_DIR}/raw_rom/payload.bin" ]]; then
                log_err "payload.bin not found inside ${INPUT_ROM}."
                exit 1
            fi
            "${PDG_BIN}" -o "${WORK_DIR}/raw_rom/dumped" "${WORK_DIR}/raw_rom/payload.bin"
            rm -f "${WORK_DIR}/raw_rom/payload.bin"
        fi
    fi

    # Separate logical dynamic partitions from safe high-level allowlist firmware images
    DYNAMIC_CANDIDATES=(
        system system_ext product mi_ext mi_product vendor odm
        system_dlkm vendor_dlkm odm_dlkm
    )
    for img in "${WORK_DIR}/raw_rom/dumped"/*.img; do
        [[ ! -f "${img}" ]] && continue
        base="$(basename "${img}" .img)"
        is_dyn=0
        for d in "${DYNAMIC_CANDIDATES[@]}"; do
            if [[ "${base}" == "${d}" || "${base}" == "${d}_a" ]]; then
                is_dyn=1
                break
            fi
        done
        if [[ "${is_dyn}" -eq 1 ]]; then
            mv -f "${img}" "${WORK_DIR}/partitions/${base}.img"
        elif is_safe_flash_image "${base}"; then
            mv -f "${img}" "${OUT_DIR}/images/${base}.img"
        else
            # Gate 1: Drop all low-level bootloader/radio/VM images immediately
            rm -f "${img}"
        fi
    done
fi

[[ -n "${SUPER_SIZE_OVERRIDE}" ]] && SUPER_TOTAL_SIZE="${SUPER_SIZE_OVERRIDE}"

# Save super geometry for --reuse-extracted
cat > "${WORK_DIR}/meta/super_geom.env" << EOF
SUPER_META_SIZE=${SUPER_META_SIZE}
SUPER_META_SLOTS=${SUPER_META_SLOTS}
SUPER_GROUP_BASE=${SUPER_GROUP_BASE}
SUPER_GROUP_MAX_SIZE=${SUPER_GROUP_MAX_SIZE}
SUPER_ALIGNMENT=${SUPER_ALIGNMENT}
SUPER_BLOCK_SIZE=${SUPER_BLOCK_SIZE}
SUPER_VIRTUAL_AB=${SUPER_VIRTUAL_AB}
SUPER_TOTAL_SIZE=${SUPER_TOTAL_SIZE}
EOF

# Canonicalize dynamic partition filenames immediately (<part>_a.img -> <part>.img, drop empty *_b.img)
rm -f "${WORK_DIR}/partitions"/*_b.img
for a_img in "${WORK_DIR}/partitions"/*_a.img; do
    [[ ! -f "${a_img}" ]] && continue
    clean_base="$(basename "${a_img}" _a.img)"
    mv -f "${a_img}" "${WORK_DIR}/partitions/${clean_base}.img"
done

if [[ ! -f "${WORK_DIR}/partitions/system.img" || ! -s "${WORK_DIR}/partitions/system.img" ]]; then
    log_err "Critical dynamic partition 'system.img' missing or empty after unpacking!"
    exit 1
fi

if [[ ! -f "${OUT_DIR}/images/vbmeta.img" ]]; then
    log_warn "vbmeta.img was not found in input ROM; ensure stock vbmeta.img is present."
fi
if [[ ! -f "${OUT_DIR}/images/vbmeta_system.img" ]]; then
    log_warn "vbmeta_system.img was not found in input ROM."
fi
# Note: vbmeta_vendor.img is OPTIONAL (absent on HyperOS 4 nezha) and never causes an error.

log_ok "Dynamic partitions normalized (super size: ${SUPER_TOTAL_SIZE} bytes, group: ${SUPER_GROUP_BASE})."

# ==============================================================================
# Step 2: Unpack Modifiable EROFS Partitions (Gate 1: strict extract.erofs + config check)
# ==============================================================================
extract_erofs_partition() {
    local part="$1"
    local img_path="${WORK_DIR}/partitions/${part}.img"
    local dest_dir="${EXTRACTED_DIR}/${part}"
    [[ ! -f "${img_path}" || ! -s "${img_path}" ]] && return 0

    log_info "Extracting EROFS partition: ${part} (${img_path})..."
    mkdir -p "${EXTRACTED_DIR}"
    "${EXTRACT_EROFS_BIN}" -i "${img_path}" -x -o "${EXTRACTED_DIR}" -T 4 >/dev/null
    if [[ ! -d "${dest_dir}" ]]; then
        log_err "Failed to extract EROFS partition '${part}' into ${dest_dir}!"
        exit 1
    fi
    # Gate 1: Verify extract.erofs dumped all 3 metadata files (file_contexts, fs_config, mkfs_options)
    local req_meta
    for req_meta in \
        "${EXTRACTED_DIR}/config/${part}_file_contexts" \
        "${EXTRACTED_DIR}/config/${part}_fs_config" \
        "${EXTRACTED_DIR}/config/${part}_mkfs_options"; do
        if [[ ! -f "${req_meta}" ]]; then
            log_err "Gate 1 ABORT: Missing EROFS metadata file '${req_meta}' for partition '${part}'!"
            log_err "Refusing to repack without exact per-inode SELinux contexts & Linux capabilities."
            exit 1
        fi
    done
    # Free unpacked raw image when not keeping work
    if [[ "${KEEP_WORK}" -eq 0 ]]; then
        rm -f "${img_path}"
    fi
}

for part in "${MODIFIABLE_PARTITIONS[@]}"; do
    extract_erofs_partition "${part}"
done
fi  # end REUSED_OK == 0

# Gate 1: Verify extracted ROM belongs to Xiaomi 17 Ultra (nezha)
verify_extracted_device() {
    local found_dev=""
    local pf
    for pf in \
        "${EXTRACTED_DIR}/product/etc/build.prop" \
        "${EXTRACTED_DIR}/system/system/build.prop" \
        "${EXTRACTED_DIR}/mi_ext/etc/build.prop"; do
        [[ ! -f "${pf}" ]] && continue
        local dev_val
        dev_val="$(sed -nE 's/^ro\.product\.(product\.|system\.|mod_)?device=(.+)$/\2/p' "${pf}" | head -n 1 | tr -d '\r\n' || true)"
        if [[ -n "${dev_val}" ]]; then
            found_dev="${dev_val}"
            if [[ "${dev_val}" == *nezha* ]]; then
                log_ok "Gate 1: Verified ROM target device property = ${dev_val}"
                return 0
            fi
        fi
    done
    if [[ -n "${found_dev}" ]]; then
        log_err "Gate 1 ABORT: Extracted ROM device '${found_dev}' is NOT 'nezha'! Refusing to build."
        exit 1
    fi
}
verify_extracted_device

# Auto-detect ROM region (CN vs Global vs Taiwan) if --region auto
detect_region() {
    case "${ROM_BASENAME}" in
        *tw_global*|*TWXM*)
            echo "tw"
            return 0
            ;;
    esac
    local prop_files=(
        "${EXTRACTED_DIR}/product/etc/build.prop"
        "${EXTRACTED_DIR}/system/system/build.prop"
        "${EXTRACTED_DIR}/mi_ext/etc/build.prop"
    )
    for pf in "${prop_files[@]}"; do
        [[ ! -f "${pf}" ]] && continue
        if grep -qiE '^ro\.product\.mod_device=.*tw_global' "${pf}" || \
           grep -qiE '^ro\.miui\.build\.region=tw\b' "${pf}" || \
           grep -qiE '^ro\.(product\.|system\.)?build\.version\.incremental=.*TWXM' "${pf}"; then
            echo "tw"
            return 0
        fi
        if grep -qiE '^ro\.product\.mod_device=.*_global' "${pf}" || \
           grep -qiE '^ro\.miui\.build\.region=(global|eea|tw|in|ru|id)' "${pf}"; then
            echo "global"
            return 0
        fi
    done
    echo "cn"
}

if [[ "${REGION}" == "auto" ]]; then
    REGION="$(detect_region)"
    log_ok "Auto-detected ROM region: ${REGION}"
fi

# ==============================================================================
# Step 3: Debloat via aapt2 Package Name Matching (Gate 2: Protected Whitelist)
# ==============================================================================
DEBLOAT_COUNT=0
DEBLOAT_FREED_BYTES=0
DEBLOAT_REPORT="${WORK_DIR}/meta/debloat_report.txt"
: > "${DEBLOAT_REPORT}"

if [[ "${SKIP_DEBLOAT}" -eq 0 ]]; then
    DEBLOAT_LIST="${CONFIG_DIR}/debloat_${REGION}.list"
    if [[ ! -f "${DEBLOAT_LIST}" ]]; then
        log_err "Debloat list not found: ${DEBLOAT_LIST}"
        exit 1
    fi
    log_info "Step 3: Debloating using ${DEBLOAT_LIST} (region=${REGION}) via $(basename "${AAPT2_BIN}")..."

    CUSTOM_DEBLOAT="${CONFIG_DIR}/debloat_custom.list"
    CUSTOM_KEEP="${CONFIG_DIR}/keep_custom.list"
    RESOLVE_ARGS=(--base "${DEBLOAT_LIST}")

    [[ -f "${CUSTOM_DEBLOAT}" ]] && RESOLVE_ARGS+=(--custom-debloat "${CUSTOM_DEBLOAT}") && log_info "  + Merging custom debloat list: ${CUSTOM_DEBLOAT}"
    if [[ "${REGION}" == "tw" ]]; then
        MERGED_KEEP="${WORK_DIR}/meta/tw_merged_keep.list"
        : > "${MERGED_KEEP}"
        [[ -f "${CONFIG_DIR}/keep_tw.list" ]] && cat "${CONFIG_DIR}/keep_tw.list" >> "${MERGED_KEEP}" && printf '\n' >> "${MERGED_KEEP}"
        [[ -f "${CUSTOM_KEEP}" ]] && cat "${CUSTOM_KEEP}" >> "${MERGED_KEEP}" && printf '\n' >> "${MERGED_KEEP}"
        RESOLVE_ARGS+=(--custom-keep "${MERGED_KEEP}")
        log_info "  - Protecting TW whitelist: keep_tw.list (+ keep_custom.list if present)"
    else
        [[ -f "${CUSTOM_KEEP}" ]] && RESOLVE_ARGS+=(--custom-keep "${CUSTOM_KEEP}") && log_info "  - Protecting custom keep whitelist: ${CUSTOM_KEEP}"
    fi

    RESOLVED_DEBLOAT_FILE="${WORK_DIR}/meta/resolved_debloat.list"
    "${PYTHON3_BIN}" "${SCRIPTS_DIR}/selinux_merge.py" resolve-debloat "${RESOLVE_ARGS[@]}" > "${RESOLVED_DEBLOAT_FILE}"

    # Gate 2a: Intercept any protected core package in the resolved debloat list immediately
    if ! "${PYTHON3_BIN}" "${SCRIPTS_DIR}/selinux_merge.py" check-debloat-safe --packages-file "${RESOLVED_DEBLOAT_FILE}"; then
        log_err "Gate 2 ABORT: 精簡清單命中核心不可刪保護白名單！請移除上述受保護套件後重試。"
        exit 1
    fi

    declare -A DEBLOAT_SET=()
    while IFS= read -r pkg; do
        [[ -n "${pkg}" ]] && DEBLOAT_SET["${pkg}"]=1
    done < "${RESOLVED_DEBLOAT_FILE}"

    # Gate 2b: Scan & print ALL planned deletions before deleting any file
    PLANNED_PKGS_FILE="${WORK_DIR}/meta/planned_debloat_pkgs.txt"
    : > "${PLANNED_PKGS_FILE}"
    PLANNED_PKGS=()
    PLANNED_TARGETS=()
    PLANNED_KINDS=()

    for part in "${MODIFIABLE_PARTITIONS[@]}"; do
        part_root="${EXTRACTED_DIR}/${part}"
        [[ ! -d "${part_root}" ]] && continue

        while IFS= read -r -d '' apk_file; do
            [[ ! -f "${apk_file}" ]] && continue
            pkg_name="$("${AAPT2_BIN}" dump badging "${apk_file}" 2>/dev/null \
                | sed -nE "s/^package: name='([^']+)'.*/\1/p" | head -n 1 || true)"
            [[ -z "${pkg_name}" ]] && continue

            if [[ -n "${DEBLOAT_SET[${pkg_name}]:-}" ]]; then
                apk_dir="$(dirname "${apk_file}")"
                parent_base="$(basename "${apk_dir}")"
                echo "${pkg_name}" >> "${PLANNED_PKGS_FILE}"
                PLANNED_PKGS+=("${pkg_name}")
                if [[ "${parent_base}" != "app" && "${parent_base}" != "priv-app" && "${parent_base}" != "data-app" && "${parent_base}" != "preinstall" ]]; then
                    PLANNED_TARGETS+=("${apk_dir}")
                    PLANNED_KINDS+=("dir")
                else
                    PLANNED_TARGETS+=("${apk_file}")
                    PLANNED_KINDS+=("apk")
                fi
            fi
        done < <(find "${part_root}" -type f -name '*.apk' -print0)
    done

    log_info "Gate 2: 本次預計精簡刪除清單（共 ${#PLANNED_PKGS[@]} 項）："
    for idx in "${!PLANNED_PKGS[@]}"; do
        log_info "  - [${PLANNED_KINDS[${idx}]}] ${PLANNED_PKGS[${idx}]} -> ${PLANNED_TARGETS[${idx}]#${EXTRACTED_DIR}/}"
    done

    # Cross-check actual matched packages against hardcoded core protected whitelist
    if ! "${PYTHON3_BIN}" "${SCRIPTS_DIR}/selinux_merge.py" check-debloat-safe --packages-file "${PLANNED_PKGS_FILE}"; then
        log_err "Gate 2 ABORT: 實際掃描命中核心不可刪保護套件，已中止刪除！"
        exit 1
    fi
    log_ok "Gate 2: 核心不可刪保護白名單交叉比對通過，開始執行精簡..."

    for idx in "${!PLANNED_PKGS[@]}"; do
        pkg_name="${PLANNED_PKGS[${idx}]}"
        target_path="${PLANNED_TARGETS[${idx}]}"
        kind="${PLANNED_KINDS[${idx}]}"
        [[ ! -e "${target_path}" ]] && continue
        if [[ "${kind}" == "dir" ]]; then
            item_bytes="$(du -sb "${target_path}" 2>/dev/null | awk '{print $1}' || echo 0)"
            rm -rf "${target_path}"
            echo "${pkg_name} (-$(( item_bytes / 1024 )) KB) -> removed dir: ${target_path#${EXTRACTED_DIR}/}" >> "${DEBLOAT_REPORT}"
        else
            item_bytes="$(stat -c%s "${target_path}" 2>/dev/null || echo 0)"
            rm -f "${target_path}"
            echo "${pkg_name} (-$(( item_bytes / 1024 )) KB) -> removed apk: ${target_path#${EXTRACTED_DIR}/}" >> "${DEBLOAT_REPORT}"
        fi
        DEBLOAT_FREED_BYTES=$((DEBLOAT_FREED_BYTES + item_bytes))
        DEBLOAT_COUNT=$((DEBLOAT_COUNT + 1))
    done

    DEBLOAT_FREED_MB="$("${PYTHON3_BIN}" -c "print(f'{${DEBLOAT_FREED_BYTES}/1048576:.1f}')")"
    echo "# Total removed: ${DEBLOAT_COUNT} APK(s), freed ${DEBLOAT_FREED_MB} MB" >> "${DEBLOAT_REPORT}"
    log_ok "Debloat complete: removed ${DEBLOAT_COUNT} bloatware APK(s), freed ${DEBLOAT_FREED_MB} MB."
else
    DEBLOAT_FREED_MB="0.0"
    log_warn "Step 3: Skipping debloat (--no-debloat)."
fi

# ==============================================================================
# Step 4: Framework & Services Patching + ART / fs-verity Cache Cleanup
# ==============================================================================
if [[ "${SKIP_FRAMEWORK}" -eq 0 ]]; then
    SYS_ROOT="${EXTRACTED_DIR}/system"
    if [[ -d "${SYS_ROOT}" ]]; then
        log_info "Step 4: Patching framework.jar & services.jar with NezhaHooks..."
        PF_ARGS=(
            --system-root "${SYS_ROOT}"
            --hooks-dex "${NEZHA_HOOKS_DEX}"
            --tools-dir "${TOOLS_DIR}"
            --api-level 34
            --report-out "${OUT_DIR}/framework_patch_report.txt"
        )
        [[ "${SKIP_SPOOF}" -eq 1 ]] && PF_ARGS+=(--skip-spoof)
        [[ "${SKIP_KEYBOX}" -eq 1 ]] && PF_ARGS+=(--skip-keybox)
        [[ "${SKIP_INSTALL_BYPASS}" -eq 1 ]] && PF_ARGS+=(--skip-install-bypass)
        [[ "${SKIP_APP_HIDE}" -eq 1 ]] && PF_ARGS+=(--skip-app-hide)
        [[ "${SKIP_SCENE_HOOK}" -eq 1 ]] && PF_ARGS+=(--skip-scene-hook)
        "${PYTHON3_BIN}" "${SCRIPTS_DIR}/patch_framework.py" "${PF_ARGS[@]}"
        log_ok "Framework & services patched and stale ART/fsv_meta caches cleared."
    else
        log_err "Extracted system partition (${SYS_ROOT}) not found; cannot patch framework!"
        exit 1
    fi
else
    log_warn "Step 4: Skipping framework patch (--skip-framework)."
fi

# ==============================================================================
# Step 5: Inject NezhaControl.apk (Normal System App) & Root Control Helper
# ==============================================================================
if [[ "${SKIP_APP}" -eq 0 ]]; then
    log_info "Step 5: Deploying NezhaControl.apk (system app) & nezha_control_helper via setup_nezha_control.sh..."
    bash "${SCRIPTS_DIR}/setup_nezha_control.sh" \
        --extracted-dir "${EXTRACTED_DIR}" \
        --apk "${NEZHA_APK}"
    log_ok "NezhaControl.apk & nezha_control_helper deployed (legacy privapp XML cleaned)."
else
    log_warn "Step 5: Skipping NezhaControl.apk injection (--skip-app)."
fi

# ==============================================================================
# Step 6: Apply Safe build_tweaks.prop (Zero Conflicting GMS Spoof Props)
# ==============================================================================
TWEAKS_PROP="${CONFIG_DIR}/build_tweaks.prop"
if [[ -f "${TWEAKS_PROP}" ]]; then
    log_info "Step 6: Applying safe build_tweaks.prop..."
    TARGET_PROP=""
    for cand in \
        "${EXTRACTED_DIR}/product/etc/build.prop" \
        "${EXTRACTED_DIR}/system/system/build.prop" \
        "${EXTRACTED_DIR}/system/build.prop"; do
        if [[ -f "${cand}" ]]; then
            TARGET_PROP="${cand}"
            break
        fi
    done

    NEZHA_CTRL_VCODE=""
    NEZHA_CTRL_VNAME=""
    if [[ "${SKIP_APP}" -eq 0 && -f "${NEZHA_APK}" && -n "${AAPT2_BIN:-}" ]]; then
        CTRL_BADGING="$("${AAPT2_BIN}" dump badging "${NEZHA_APK}" 2>/dev/null | head -n 1 || true)"
        NEZHA_CTRL_VCODE="$(printf '%s\n' "${CTRL_BADGING}" | sed -nE "s/.*versionCode='([0-9]+)'.*/\1/p" | head -n 1 || true)"
        NEZHA_CTRL_VNAME="$(printf '%s\n' "${CTRL_BADGING}" | sed -nE "s/.*versionName='([^']+)'.*/\1/p" | head -n 1 || true)"
        if [[ -n "${NEZHA_CTRL_VCODE}" ]]; then
            log_info "  Detected NezhaControl.apk version: ${NEZHA_CTRL_VNAME:-unknown} (code=${NEZHA_CTRL_VCODE})"
        fi
    fi

    if [[ -n "${TARGET_PROP}" ]]; then
        "${PYTHON3_BIN}" - "${TWEAKS_PROP}" "${TARGET_PROP}" "${SKIP_ART_TWEAKS}" "${NEZHA_CTRL_VCODE}" "${NEZHA_CTRL_VNAME}" "${BUILD_TS}" << 'PYEOF'
import sys
from pathlib import Path

tweaks_path = Path(sys.argv[1])
target_path = Path(sys.argv[2])
skip_art = len(sys.argv) > 3 and sys.argv[3] == "1"
ctrl_vcode = sys.argv[4].strip() if len(sys.argv) > 4 else ""
ctrl_vname = sys.argv[5].strip() if len(sys.argv) > 5 else ""
build_ts = sys.argv[6].strip() if len(sys.argv) > 6 else ""

FORBIDDEN = (
    "ro.build.fingerprint",
    "ro.product.fingerprint",
    "ro.system.build.fingerprint",
    "ro.vendor.build.fingerprint",
    "ro.boot.verifiedbootstate",
    "ro.boot.vbmeta.device_state",
    "ro.boot.flash.locked",
    "ro.build.tags",
    "ro.build.type",
    "ro.debuggable",
    "ro.secure",
    "persist.sys.pihooks",
)

SLOW_BOOT_DEXOPT_KEYS = {
    "pm.dexopt.first-boot",
    "pm.dexopt.boot-after-ota",
    "pm.dexopt.boot-after-mainline-update",
}

ART_USAP_KEYS = {
    "pm.dexopt.bg-dexopt",
    "pm.dexopt.shared",
    "dalvik.vm.dex2oat-threads",
    "dalvik.vm.background-dex2oat-threads",
    "pm.dexopt.bg-dexopt.concurrency",
    "dalvik.vm.usap_pool_enabled",
    "dalvik.vm.usap_pool_size_max",
    "dalvik.vm.usap_pool_size_min",
    "dalvik.vm.usap_refill_threshold",
}

MARKER = "# --- Nezha ROM Kitchen Safe Tweaks ---"

tweaks = {}
for raw in tweaks_path.read_text(encoding="utf-8").splitlines():
    line = raw.strip()
    if not line or line.startswith("#") or "=" not in line:
        continue
    k, v = line.split("=", 1)
    k, v = k.strip(), v.strip()
    for bad in FORBIDDEN:
        if k.startswith(bad):
            raise SystemExit(f"ERROR: Forbidden GMS spoof prop '{k}' in build_tweaks.prop!")
    if k in SLOW_BOOT_DEXOPT_KEYS and v.lower() in ("speed", "everything"):
        raise SystemExit(f"ERROR: Forbidden slow first-boot dexopt prop '{k}={v}' in build_tweaks.prop!")
    if skip_art and k in ART_USAP_KEYS:
        continue
    tweaks[k] = v

if ctrl_vcode:
    tweaks["ro.nezha.control.version_code"] = ctrl_vcode
if ctrl_vname:
    tweaks["ro.nezha.control.version_name"] = ctrl_vname
if build_ts:
    tweaks["ro.nezha.rom.build_ts"] = build_ts

existing_lines = target_path.read_text(encoding="utf-8", errors="ignore").splitlines()
updated_lines = []
seen = set()
for line in existing_lines:
    stripped = line.strip()
    if stripped == MARKER:
        continue
    if stripped and not stripped.startswith("#") and "=" in stripped:
        k, v = stripped.split("=", 1)
        k, v = k.strip(), v.strip()
        if k in SLOW_BOOT_DEXOPT_KEYS and v.lower() in ("speed", "everything"):
            raise SystemExit(f"ERROR: Existing target prop '{k}={v}' slows first boot!")
        if k in tweaks:
            if k not in seen:
                updated_lines.append(f"{k}={tweaks[k]}")
                seen.add(k)
            continue
    updated_lines.append(line)

while updated_lines and updated_lines[-1] == "":
    updated_lines.pop()

updated_lines.append("")
updated_lines.append(MARKER)
for k, v in tweaks.items():
    if k not in seen:
        updated_lines.append(f"{k}={v}")
        seen.add(k)

target_path.write_text("\n".join(updated_lines) + "\n", encoding="utf-8")
print(f"Applied {len(tweaks)} safe properties to {target_path} (skip_art={skip_art})")
PYEOF
    else
        log_warn "No target build.prop found; skipping build_tweaks.prop."
    fi
fi

# ==============================================================================
# Step 6.5: Inject Custom Overlays (extras/overlay/{system,system_ext,product,mi_ext})
# ==============================================================================
OVERLAY_ROOT="${EXTRAS_DIR}/overlay"
if [[ -d "${OVERLAY_ROOT}" ]]; then
    OVERLAY_COPIED=0
    for part in "${MODIFIABLE_PARTITIONS[@]}"; do
        src_part="${OVERLAY_ROOT}/${part}"
        dst_part="${EXTRACTED_DIR}/${part}"
        if [[ -d "${src_part}" && -d "${dst_part}" ]]; then
            while IFS= read -r -d '' f; do
                [[ "$(basename "${f}")" == "README.md" ]] && continue
                rel="${f#${src_part}/}"
                mkdir -p "$(dirname "${dst_part}/${rel}")"
                cp -a "${f}" "${dst_part}/${rel}"
                OVERLAY_COPIED=$((OVERLAY_COPIED + 1))
            done < <(find "${src_part}" -type f -print0)
        fi
    done
    if (( OVERLAY_COPIED > 0 )); then
        log_ok "Step 6.5: Injected ${OVERLAY_COPIED} custom overlay file(s) from extras/overlay/."
    fi
fi

# ==============================================================================
# Step 6.6: Generate & Inject Custom "Dark Eclipse" Boot Animation (1200x2608@60fps)
# ==============================================================================
CUSTOM_BOOTANIM_INSTALLED=0
if [[ "${NO_CUSTOM_BOOTANIM}" -eq 0 ]]; then
    BOOTANIM_GEN="${REPO_ROOT}/tools/gen_bootanimation.py"
    if [[ ! -f "${BOOTANIM_GEN}" ]]; then
        log_err "找不到開機動畫產生器: ${BOOTANIM_GEN}"
        exit 1
    fi
    if ! "${PYTHON3_BIN}" -c "import PIL" >/dev/null 2>&1; then
        log_err "缺少 Pillow (PIL)！請先執行: sudo apt install -y python3-pil"
        log_err "（若要略過自訂開機動畫，可改加 --no-custom-bootanim）"
        exit 1
    fi
    GEN_ANIM_ZIP="${WORK_DIR}/bootanimation.zip"
    log_info "Step 6.6: Generating Dark Eclipse bootanimation.zip (1200x2608@60fps, 24-bit RGB, ZIP_STORED)..."
    "${PYTHON3_BIN}" "${BOOTANIM_GEN}" --output "${GEN_ANIM_ZIP}"

    REPLACED_ANIM_COUNT=0
    HAS_PROD_MEDIA_ANIM=0
    for part in "${MODIFIABLE_PARTITIONS[@]}"; do
        part_dir="${EXTRACTED_DIR}/${part}"
        [[ ! -d "${part_dir}" ]] && continue

        # 1) All bootanimation*.zip files across partition (exclude bin/lib directories)
        while IFS= read -r -d '' anim_dst; do
            install -m 0644 -o 0 -g 0 "${GEN_ANIM_ZIP}" "${anim_dst}" 2>/dev/null \
                || install -m 0644 "${GEN_ANIM_ZIP}" "${anim_dst}"
            rel_dst="${anim_dst#${EXTRACTED_DIR}/}"
            log_ok "  Replaced boot animation -> ${rel_dst} (0644)"
            REPLACED_ANIM_COUNT=$((REPLACED_ANIM_COUNT + 1))
            [[ "${rel_dst}" == "product/media/bootanimation.zip" ]] && HAS_PROD_MEDIA_ANIM=1
        done < <(
            find "${part_dir}" -type f \
                -not -path '*/bin/*' -not -path '*/lib/*' -not -path '*/lib64/*' \
                -iname 'bootanimation*.zip' -print0
        )

        # 2) Any *theme* / precust_theme bootanimation file (non-.mtz) with ZIP magic PK\x03\x04
        while IFS= read -r -d '' theme_dst; do
            MAGIC_HEX="$("${PYTHON3_BIN}" -c "import sys; print(open(sys.argv[1],'rb').read(4).hex())" "${theme_dst}" 2>/dev/null || true)"
            if [[ "${MAGIC_HEX}" == "504b0304" ]]; then
                install -m 0644 -o 0 -g 0 "${GEN_ANIM_ZIP}" "${theme_dst}" 2>/dev/null \
                    || install -m 0644 "${GEN_ANIM_ZIP}" "${theme_dst}"
                rel_dst="${theme_dst#${EXTRACTED_DIR}/}"
                log_ok "  Synced theme boot animation -> ${rel_dst} (ZIP magic PK\\x03\\x04)"
                REPLACED_ANIM_COUNT=$((REPLACED_ANIM_COUNT + 1))
            fi
        done < <(
            find "${part_dir}" -type f \
                -not -path '*/bin/*' -not -path '*/lib/*' -not -path '*/lib64/*' \
                \( -path '*theme*' -o -path '*precust_theme*' \) \
                -iname '*bootanimation*' -not -iname '*.mtz' -not -iname 'bootanimation*.zip' -print0
        )
    done

    # Fallback: ensure product/media/bootanimation.zip exists if product/ is unpacked
    if [[ "${HAS_PROD_MEDIA_ANIM}" -eq 0 && -d "${EXTRACTED_DIR}/product" ]]; then
        PROD_MEDIA_DIR="${EXTRACTED_DIR}/product/media"
        mkdir -p "${PROD_MEDIA_DIR}"
        install -m 0644 -o 0 -g 0 "${GEN_ANIM_ZIP}" "${PROD_MEDIA_DIR}/bootanimation.zip" 2>/dev/null \
            || install -m 0644 "${GEN_ANIM_ZIP}" "${PROD_MEDIA_DIR}/bootanimation.zip"
        log_ok "  Installed fallback product/media/bootanimation.zip (0644)"
        REPLACED_ANIM_COUNT=$((REPLACED_ANIM_COUNT + 1))
    fi

    if (( REPLACED_ANIM_COUNT > 0 )); then
        CUSTOM_BOOTANIM_INSTALLED=1
        log_ok "Step 6.6: Replaced/installed ${REPLACED_ANIM_COUNT} boot animation target(s) across ROM partitions."
    else
        log_warn "Step 6.6: No modifiable partition found for bootanimation injection."
    fi
else
    log_info "Step 6.6: Keeping stock bootanimation.zip (--no-custom-bootanim)."
fi

# ==============================================================================
# Step 7: Kernel Mode (Custom No-KSU GKI + LKM KernelSU, Built-in KSU GKI, or Stock + LKM)
# ==============================================================================
CUSTOM_BOOT_SHA256=""
RUN_LKM_PATCH=0
if [[ "${CUSTOM_BOOT_MODE}" -eq 1 ]]; then
    STOCK_BOOT="${OUT_DIR}/images/boot.img"
    STOCK_INIT_BOOT="${OUT_DIR}/images/init_boot.img"
    if [[ -f "${STOCK_BOOT}" && ! -f "${OUT_DIR}/images/boot_stock.img" ]]; then
        cp -a "${STOCK_BOOT}" "${OUT_DIR}/images/boot_stock.img"
        log_ok "  Backed up stock boot.img -> boot_stock.img"
    fi
    cp -a "${CUSTOM_BOOT}" "${OUT_DIR}/images/boot.img"
    CUSTOM_BOOT_SHA256="$(sha256sum "${OUT_DIR}/images/boot.img" | awk '{print $1}')"
    if [[ "${CUSTOM_BOOT_HAS_KSU}" -eq 1 ]]; then
        log_info "Step 7: Custom GKI (built-in KSU) mode active -> ${CUSTOM_BOOT} (sha256:${CUSTOM_BOOT_SHA256:0:12}...)"
        if [[ -f "${STOCK_INIT_BOOT}" ]]; then
            cp -a "${STOCK_INIT_BOOT}" "${OUT_DIR}/images/init_boot_stock.img"
            log_ok "  Skipped patch_ksu.sh (--custom-boot-has-ksu): init_boot.img == init_boot_stock.img."
        fi
    else
        log_info "Step 7: Custom No-KSU GKI + LKM KernelSU mode active -> ${CUSTOM_BOOT} (sha256:${CUSTOM_BOOT_SHA256:0:12}...)"
        RUN_LKM_PATCH=1
    fi
elif [[ "${SKIP_KSU}" -eq 0 ]]; then
    RUN_LKM_PATCH=1
else
    log_warn "Step 7: Skipping KernelSU patch (--skip-ksu)."
fi

if [[ "${RUN_LKM_PATCH}" -eq 1 && "${SKIP_KSU}" -eq 0 ]]; then
    STOCK_INIT_BOOT="${OUT_DIR}/images/init_boot.img"
    STOCK_BOOT="${OUT_DIR}/images/boot.img"
    if [[ -f "${STOCK_INIT_BOOT}" ]]; then
        log_info "Step 7: Patching init_boot.img with KernelSU LKM..."
        KSU_CMD=("${SCRIPTS_DIR}/patch_ksu.sh" --init-boot "${STOCK_INIT_BOOT}" --out-dir "${OUT_DIR}/images")
        [[ -f "${STOCK_BOOT}" ]] && KSU_CMD+=(--boot "${STOCK_BOOT}")
        [[ -n "${KMI}" ]] && KSU_CMD+=(--kmi "${KMI}")
        [[ -n "${LKM_KO}" ]] && KSU_CMD+=(--lkm "${LKM_KO}")
        "${KSU_CMD[@]}"
    else
        log_warn "init_boot.img not found in extracted stock images; skipping KernelSU patch."
    fi
elif [[ "${RUN_LKM_PATCH}" -eq 1 && "${SKIP_KSU}" -eq 1 ]]; then
    log_warn "Step 7: Skipping KernelSU patch (--skip-ksu)."
fi

# ==============================================================================
# Step 7.5: SM8850 vendor_boot.img First-Stage fstab AVB Strip
#           (Keep stock vbmeta Flags=0 + vendor_boot_stock.img backup)
# ==============================================================================
if [[ "${SKIP_VENDOR_BOOT}" -eq 0 ]]; then
    STOCK_VENDOR_BOOT="${OUT_DIR}/images/vendor_boot.img"
    if [[ -f "${STOCK_VENDOR_BOOT}" ]]; then
        log_info "Step 7.5: Stripping fstab AVB flags from vendor_boot.img (keeping vendor_boot_stock.img)..."
        "${SCRIPTS_DIR}/patch_vendor_boot.sh" \
            --vendor-boot "${STOCK_VENDOR_BOOT}" \
            --out-dir "${OUT_DIR}/images"
    else
        log_err "建置中止！找不到 ${STOCK_VENDOR_BOOT}！SM8850 在 vbmeta Flags=0 模式下必須對 vendor_boot.img 執行 fstab 去 AVB，否則將無法開機！"
        log_err "請改用完整官方 .tgz 線刷包（含 vendor_boot.img），或於合成測試時明確加上 --skip-vendor-boot。"
        exit 1
    fi
else
    log_warn "Step 7.5: Skipping vendor_boot fstab AVB patch (--skip-vendor-boot)."
fi

# Capture exact stock HyperOS incremental version before Step 8 deletes extracted trees
STOCK_BUILD_VER="unknown"
for pf in \
    "${EXTRACTED_DIR}/product/etc/build.prop" \
    "${EXTRACTED_DIR}/system/system/build.prop" \
    "${EXTRACTED_DIR}/mi_ext/etc/build.prop"; do
    if [[ -f "${pf}" ]]; then
        v="$(sed -nE 's/^ro\.(product\.|system\.)?build\.version\.incremental=(.+)$/\2/p' "${pf}" | head -n 1 | tr -d '\r\n' || true)"
        if [[ -n "${v}" ]]; then
            STOCK_BUILD_VER="${v}"
            break
        fi
    fi
done

# ==============================================================================
# Step 8: Repack Modified EROFS Partitions & Build super.img
# ==============================================================================
# Pre-cache mount-prefixed SELinux contexts once in case fsck.erofs fallback was used
FALLBACK_MERGED_FC="${WORK_DIR}/meta/fallback_merged_file_contexts"
"${PYTHON3_BIN}" "${SCRIPTS_DIR}/selinux_merge.py" merge-contexts \
    --extracted-root "${EXTRACTED_DIR}" \
    --out "${FALLBACK_MERGED_FC}" >/dev/null

log_info "Step 8: Repacking modified EROFS partitions..."
for part in "${MODIFIABLE_PARTITIONS[@]}"; do
    part_dir="${EXTRACTED_DIR}/${part}"
    [[ ! -d "${part_dir}" ]] && continue

    fs_cfg="${WORK_DIR}/meta/${part}_fs_config"
    fc_cfg="${WORK_DIR}/meta/${part}_file_contexts"

    PREP_OUT="$(
        "${PYTHON3_BIN}" "${SCRIPTS_DIR}/selinux_merge.py" prepare-erofs-repack \
            --extracted-root "${EXTRACTED_DIR}" \
            --part "${part}" \
            --part-root "${part_dir}" \
            --fs-config "${fs_cfg}" \
            --file-contexts "${fc_cfg}"
    )"
    p_mode="$(echo "${PREP_OUT}" | awk -F= '$1=="mode"{print $2}')"
    p_mnt="$(echo "${PREP_OUT}" | awk -F= '$1=="mount_point"{print $2}')"
    p_uuid="$(echo "${PREP_OUT}" | awk -F= '$1=="uuid"{print $2}')"
    p_ts="$(echo "${PREP_OUT}" | awk -F= '$1=="timestamp"{print $2}')"
    p_fs_n="$(echo "${PREP_OUT}" | awk -F= '$1=="fs_entries"{print $2}')"
    p_fc_n="$(echo "${PREP_OUT}" | awk -F= '$1=="fc_entries"{print $2}')"
    [[ -z "${p_ts}" ]] && p_ts="1230768000"

    if [[ "${p_mode}" != "unprefixed" ]]; then
        fc_cfg="${FALLBACK_MERGED_FC}"
    fi

    out_img="${WORK_DIR}/repacked/${part}.img"
    MKFS_ARGS=(
        -z "${EROFS_COMP}"
        -T "${p_ts}"
        "--fs-config-file=${fs_cfg}"
        "--file-contexts=${fc_cfg}"
    )
    [[ -n "${p_uuid}" ]] && MKFS_ARGS+=(-U "${p_uuid}")
    [[ -n "${p_mnt}" ]] && MKFS_ARGS+=("--mount-point=${p_mnt}")
    MKFS_ARGS+=("${out_img}" "${part_dir}")

    log_info "  mkfs.erofs -> ${part}.img (mode=${p_mode}, fs=${p_fs_n}, selinux=${p_fc_n}, comp=${EROFS_COMP})"
    "${MKFS_EROFS_BIN}" "${MKFS_ARGS[@]}" >/dev/null

    if [[ ! -s "${out_img}" ]]; then
        log_err "mkfs.erofs failed to produce non-empty ${out_img}!"
        exit 1
    fi
    if [[ -n "${FSCK_EROFS_BIN}" ]]; then
        "${FSCK_EROFS_BIN}" "${out_img}" >/dev/null
    fi

    # Move repacked partition into place and free extracted directory unless KEEP_WORK=1
    mv -f "${out_img}" "${WORK_DIR}/partitions/${part}.img"
    if [[ "${KEEP_WORK}" -eq 0 ]]; then
        rm -rf "${part_dir}"
    fi
done

log_info "Building dynamic super.img via lpmake..."

GROUP_A="${SUPER_GROUP_BASE}_a"
GROUP_B="${SUPER_GROUP_BASE}_b"

declare -A PART_IMG_MAP=()
TOTAL_PARTS_BYTES=0
for p_img in "${WORK_DIR}/partitions"/*.img; do
    [[ ! -f "${p_img}" ]] && continue
    raw_name="$(basename "${p_img}" .img)"
    [[ "${raw_name}" == *_b ]] && continue
    base_name="${raw_name%_a}"
    p_size="$(stat -c%s "${p_img}")"
    p_size_aligned=$(( (p_size + SUPER_BLOCK_SIZE - 1) / SUPER_BLOCK_SIZE * SUPER_BLOCK_SIZE ))
    TOTAL_PARTS_BYTES=$((TOTAL_PARTS_BYTES + p_size_aligned))
    PART_IMG_MAP["${base_name}"]="${p_img}"
done

# Enforce physical super partition hardware capacity limit (never silently inflate!)
MAX_SUPER_LIMIT="${SUPER_TOTAL_SIZE}"
MIN_SUPER_NEEDED=$(( TOTAL_PARTS_BYTES + 4194304 ))
if (( MIN_SUPER_NEEDED > MAX_SUPER_LIMIT )); then
    log_err "建置中止！所有動態分區總和 + metadata (${MIN_SUPER_NEEDED} bytes) 超出實體 super 分區容量上限 (${MAX_SUPER_LIMIT} bytes)！"
    log_err "請在 config/debloat_custom.list 精簡更多 App，或提高 --erofs-comp 壓縮率後重試。"
    exit 1
fi

if [[ -n "${SUPER_GROUP_MAX_SIZE}" ]] && (( SUPER_GROUP_MAX_SIZE >= TOTAL_PARTS_BYTES && SUPER_GROUP_MAX_SIZE < SUPER_TOTAL_SIZE )); then
    GROUP_MAX_SIZE="${SUPER_GROUP_MAX_SIZE}"
else
    GROUP_MAX_SIZE=$(( SUPER_TOTAL_SIZE - 4194304 ))
fi

LPMAKE_ARGS=(
    --metadata-size "${SUPER_META_SIZE}"
    --super-name super
    --metadata-slots "${SUPER_META_SLOTS}"
    --block-size "${SUPER_BLOCK_SIZE}"
    --device "super:${SUPER_TOTAL_SIZE}:${SUPER_ALIGNMENT}:0"
    --group "${GROUP_A}:${GROUP_MAX_SIZE}"
    --group "${GROUP_B}:${GROUP_MAX_SIZE}"
)
if [[ "${SUPER_VIRTUAL_AB}" == "1" ]]; then
    LPMAKE_ARGS+=(--virtual-ab)
fi

mapfile -t SORTED_PARTS < <(printf '%s\n' "${!PART_IMG_MAP[@]}" | sort)
for base_name in "${SORTED_PARTS[@]}"; do
    p_img="${PART_IMG_MAP[${base_name}]}"
    p_size="$(stat -c%s "${p_img}")"
    p_size_aligned=$(( (p_size + SUPER_BLOCK_SIZE - 1) / SUPER_BLOCK_SIZE * SUPER_BLOCK_SIZE ))
    if [[ "${p_size}" -gt 0 ]]; then
        LPMAKE_ARGS+=(--partition "${base_name}_a:readonly:${p_size_aligned}:${GROUP_A}")
        LPMAKE_ARGS+=(--image "${base_name}_a=${p_img}")
    else
        LPMAKE_ARGS+=(--partition "${base_name}_a:readonly:0:${GROUP_A}")
    fi
    LPMAKE_ARGS+=(--partition "${base_name}_b:readonly:0:${GROUP_B}")
done

LPMAKE_ARGS+=(--sparse --output "${OUT_DIR}/images/super.img")
"${LPMAKE_BIN}" "${LPMAKE_ARGS[@]}"

if [[ ! -s "${OUT_DIR}/images/super.img" ]]; then
    log_err "lpmake failed to produce ${OUT_DIR}/images/super.img!"
    exit 1
fi
log_ok "Built sparse super.img -> ${OUT_DIR}/images/super.img ($(du -h "${OUT_DIR}/images/super.img" | awk '{print $1}'))"

log_info "Verifying generated release images (sparse super, AVB0 vbmeta, ANDROID! boot, VNDRBOOT vendor_boot, zero bootloader files)..."
"${PYTHON3_BIN}" "${SCRIPTS_DIR}/selinux_merge.py" verify-images \
    --images-dir "${OUT_DIR}/images" \
    --max-super-bytes "${MAX_SUPER_LIMIT}"

# ==============================================================================
# Step 9: Bundle Release Scripts & Checksums
# ==============================================================================
cp -a "${REPO_ROOT}/flash_rom.sh" "${OUT_DIR}/flash_rom.sh"
chmod +x "${OUT_DIR}/flash_rom.sh"
cp -a "${SCRIPTS_DIR}/install_ksu_modules.sh" "${OUT_DIR}/install_ksu_modules.sh"
chmod +x "${OUT_DIR}/install_ksu_modules.sh"
[[ -f "${REPO_ROOT}/flash_rom.bat" ]] && cp -a "${REPO_ROOT}/flash_rom.bat" "${OUT_DIR}/flash_rom.bat"
[[ -f "${REPO_ROOT}/flash_rom.ps1" ]] && cp -a "${REPO_ROOT}/flash_rom.ps1" "${OUT_DIR}/flash_rom.ps1"
[[ -f "${REPO_ROOT}/Check_ROM_Before_Flash.bat" ]] && cp -a "${REPO_ROOT}/Check_ROM_Before_Flash.bat" "${OUT_DIR}/Check_ROM_Before_Flash.bat"
[[ -f "${REPO_ROOT}/Check_ROM_Before_Flash.ps1" ]] && cp -a "${REPO_ROOT}/Check_ROM_Before_Flash.ps1" "${OUT_DIR}/Check_ROM_Before_Flash.ps1"
[[ -f "${REPO_ROOT}/install_ksu_modules.bat" ]] && cp -a "${REPO_ROOT}/install_ksu_modules.bat" "${OUT_DIR}/install_ksu_modules.bat"
[[ -f "${REPO_ROOT}/install_ksu_modules.ps1" ]] && cp -a "${REPO_ROOT}/install_ksu_modules.ps1" "${OUT_DIR}/install_ksu_modules.ps1"
mkdir -p "${OUT_DIR}/ksu_boot"
for kb_script in nezha_upgrade_cleaner.sh nezha_firewall_boot.sh nezha_tw_tweaks_boot.sh nezha_zram_early.sh nezha_hw_boot.sh; do
    if [[ -f "${SCRIPTS_DIR}/ksu_boot/${kb_script}" ]]; then
        cp -a "${SCRIPTS_DIR}/ksu_boot/${kb_script}" "${OUT_DIR}/ksu_boot/${kb_script}"
        chmod +x "${OUT_DIR}/ksu_boot/${kb_script}"
    fi
done
[[ -f "${DEBLOAT_REPORT}" ]] && cp -a "${DEBLOAT_REPORT}" "${OUT_DIR}/debloat_report.txt"

REGION_INFO="${REGION}"
if [[ "${REGION}" == "tw" ]]; then
    REGION_INFO="tw (debloat_tw.list + keep_tw.list)"
fi

if [[ "${CUSTOM_BOOT_MODE}" -eq 1 ]]; then
    if [[ "${CUSTOM_BOOT_HAS_KSU}" -eq 1 ]]; then
        KERNEL_MODE_INFO="Custom GKI (built-in KSU, $(basename "${CUSTOM_BOOT}"), sha256=${CUSTOM_BOOT_SHA256:-unknown}; boot_stock.img preserved; init_boot == init_boot_stock)"
    else
        KERNEL_MODE_INFO="Custom No-KSU GKI + LKM KernelSU ($(basename "${CUSTOM_BOOT}"), sha256=${CUSTOM_BOOT_SHA256:-unknown}; boot_stock.img & init_boot_stock.img preserved)"
    fi
elif [[ "${SKIP_KSU}" -eq 0 ]]; then
    KERNEL_MODE_INFO="LKM (KernelSU on init_boot.img; init_boot_stock.img preserved; WARNING: DO NOT mix with custom GKI boot.img)"
else
    KERNEL_MODE_INFO="Stock (no KernelSU patch)"
fi

APK_INFO="Skipped"
if [[ "${SKIP_APP}" -eq 0 ]]; then
    if [[ -f "${NEZHA_APK}" ]]; then
        APK_BYTES="$(stat -c%s "${NEZHA_APK}" 2>/dev/null || echo 0)"
        APK_INFO="Preinstalled (system app) - versionName=${NEZHA_CTRL_VNAME:-unknown}, versionCode=${NEZHA_CTRL_VCODE:-unknown}, bytes=${APK_BYTES}"
    else
        APK_INFO="Preinstalled (system app)"
    fi
fi

cat > "${OUT_DIR}/BUILD_INFO.txt" << EOF
Device           : Xiaomi 17 Ultra (nezha / SM8850)
Edition          : Nezha ROM Kitchen - Plan B Custom Stock (HyperOS 3/4)
Source ROM       : ${ROM_BASENAME}
Base Version     : ${STOCK_BUILD_VER}
Region Profile   : ${REGION_INFO}
Build Timestamp  : ${BUILD_TS}
EROFS Comp       : ${EROFS_COMP}
Debloated APKs   : ${DEBLOAT_COUNT} (freed ${DEBLOAT_FREED_MB} MB)
Framework Patch  : $([[ ${SKIP_FRAMEWORK} -eq 0 ]] && echo "Enabled (framework.jar + services.jar + miui-services.jar + nezha_hooks.dex; NezhaHooks, NezhaPropsUtils, NezhaKeyboxProvider, NezhaHideUtils, NezhaSceneHook, NezhaBiometricHook, NezhaUiHook)" || echo "Skipped")
App Hide Hook    : $([[ ${SKIP_FRAMEWORK} -eq 0 && ${SKIP_APP_HIDE} -eq 0 ]] && echo "Enabled (AppsFilterBase.shouldFilterApplication)" || echo "Skipped")
Scene Auto Hook  : $([[ ${SKIP_FRAMEWORK} -eq 0 && ${SKIP_SCENE_HOOK} -eq 0 ]] && echo "Enabled (NezhaSceneHook + transient overlay guard + camera yield)" || echo "Skipped")
NezhaControl APK : ${APK_INFO}
ART/USAP Tweaks  : $([[ ${SKIP_ART_TWEAKS} -eq 0 ]] && echo "Enabled (bg-dexopt=speed-profile, USAP pool)" || echo "Skipped (--skip-art-tweaks)")
Boot Animation   : $([[ ${CUSTOM_BOOTANIM_INSTALLED} -eq 1 ]] && echo "Custom Nezha Dark Eclipse (1200x2608@60fps)" || echo "Stock")
Kernel Mode      : ${KERNEL_MODE_INFO}
KernelSU (LKM)   : $([[ ${CUSTOM_BOOT_MODE} -eq 1 && ${CUSTOM_BOOT_HAS_KSU} -eq 1 ]] && echo "Skipped (--custom-boot-has-ksu)" || ([[ ${SKIP_KSU} -eq 0 ]] && echo "Enabled (init_boot_stock.img preserved)" || echo "Skipped"))
Vendor Boot AVB  : $([[ ${SKIP_VENDOR_BOOT} -eq 0 && -f "${OUT_DIR}/images/vendor_boot_stock.img" ]] && echo "Enabled (fstab avb stripped; vendor_boot_stock.img preserved; vbmeta Flags=0)" || echo "Skipped/Not present")
EOF

(cd "${OUT_DIR}/images" && sha256sum *.img > "${OUT_DIR}/SHA256SUMS.txt")

echo ""
log_ok "=================================================================="
log_ok " Nezha Plan-B ROM 建置完成！"
log_ok " 輸出目錄 : ${OUT_DIR}"
log_ok " 步驟 1   : 先執行 Check_ROM_Before_Flash.bat（簽發體檢通行證 PREFLASH_VERIFIED.json）"
log_ok " 步驟 2   : 體檢全綠後再執行 flash_rom.bat / ./flash_rom.sh 安全線刷"
log_ok " 步驟 3   : 開機後執行 install_ksu_modules.bat / ./install_ksu_modules.sh"
log_ok "=================================================================="
