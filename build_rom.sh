#!/usr/bin/env bash
# ==============================================================================
# Nezha ROM Kitchen - Xiaomi 17 Ultra (nezha / SM8850 / HyperOS 3/4)
# Plan B Automated Custom Stock ROM Builder
#
# Supports:
#   - Official Fastboot ROM (.tgz / .tar.gz) containing images/super.img
#   - Official Recovery ROM (.zip) containing payload.bin
#
# Pipeline:
#   1. Unpack stock ROM (.tgz or .zip/payload.bin) & logical dynamic partitions
#   2. Debloat CN / Global apps via aapt2 package-name matching
#   3. Patch framework.jar & services.jar with lock-free NezhaHooks + clear ART oat/vdex
#   4. Inject privileged NezhaControl.apk + privapp-permissions-nezha.xml
#   5. Apply safe build_tweaks.prop (zero conflicting GMS spoofing props)
#   6. Patch init_boot.img with KernelSU LKM (auto KMI, default android16-6.12)
#      while keeping init_boot_stock.img backup
#   7. Repack EROFS partitions + Virtual A/B super.img
#   8. Bundle safe flash_rom.sh + install_ksu_modules.sh + SHA256SUMS.txt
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
KMI=""
LKM_KO=""
EROFS_COMP="lz4hc,9"
SUPER_SIZE_OVERRIDE=""
SKIP_DEBLOAT=0
SKIP_FRAMEWORK=0
SKIP_KSU=0
SKIP_APP=0
KEEP_WORK=0
DRY_RUN=0

# Partitions we unpack, modify, and repack as EROFS
MODIFIABLE_PARTITIONS=("system" "system_ext" "product" "mi_ext")

log_info() { printf '\033[1;34m[build]\033[0m %s\n' "$*"; }
log_ok()   { printf '\033[1;32m[ OK  ]\033[0m %s\n' "$*"; }
log_warn() { printf '\033[1;33m[WARN ]\033[0m %s\n' "$*"; }
log_err()  { printf '\033[1;31m[ERROR]\033[0m %s\n' "$*" >&2; }

usage() {
    cat << 'EOF'
Usage: ./build_rom.sh --input <stock_rom.tgz|stock_rom.zip> [options]

Required:
  -i, --input <path>      Official Xiaomi 17 Ultra (nezha) Fastboot .tgz or Recovery .zip

Options:
  -o, --output <dir>      Output release directory (default: ./out/nezha_<timestamp>)
  -w, --work-dir <dir>    Working directory (default: ./work/<timestamp>)
  -r, --region <mode>     Debloat region list: auto | cn | global (default: auto)
  --kmi <kmi>             Override KernelSU GKI KMI (default: auto-detect / android16-6.12)
  --lkm <path.ko>         Optional local kernelsu.ko for offline KSU patching
  --erofs-comp <alg>      mkfs.erofs compression (default: lz4hc,9)
  --super-size <bytes>    Override super.img byte size (default: auto from stock super)
  --skip-debloat          Skip aapt2 debloating step
  --skip-framework        Skip framework.jar / services.jar hook patching
  --skip-ksu              Skip KernelSU init_boot.img patching
  --skip-app              Skip injecting NezhaControl.apk
  --keep-work             Keep work/ directory after build completes
  --dry-run               Validate inputs and print planned build steps without executing
  -h, --help              Show this help
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        -i|--input)       INPUT_ROM="$2"; shift 2 ;;
        -o|--output)      OUT_DIR="$2"; shift 2 ;;
        -w|--work-dir)    WORK_DIR="$2"; shift 2 ;;
        -r|--region)      REGION="$2"; shift 2 ;;
        --kmi)            KMI="$2"; shift 2 ;;
        --lkm)            LKM_KO="$2"; shift 2 ;;
        --erofs-comp)     EROFS_COMP="$2"; shift 2 ;;
        --super-size)     SUPER_SIZE_OVERRIDE="$2"; shift 2 ;;
        --skip-debloat)   SKIP_DEBLOAT=1; shift ;;
        --skip-framework) SKIP_FRAMEWORK=1; shift ;;
        --skip-ksu)       SKIP_KSU=1; shift ;;
        --skip-app)       SKIP_APP=1; shift ;;
        --keep-work)      KEEP_WORK=1; shift ;;
        --dry-run)        DRY_RUN=1; shift ;;
        -h|--help)        usage; exit 0 ;;
        *)                log_err "Unknown option: $1"; usage; exit 1 ;;
    esac
done

if [[ -z "${INPUT_ROM}" ]]; then
    log_err "Missing required --input <rom.tgz|rom.zip>."
    usage
    exit 1
fi

if [[ ! -e "${INPUT_ROM}" ]]; then
    log_err "Input ROM file or directory not found: ${INPUT_ROM}"
    exit 1
fi

case "${REGION}" in
    auto|cn|global) ;;
    *) log_err "Invalid --region '${REGION}'. Must be auto, cn, or global."; exit 1 ;;
esac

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

if [[ "${DRY_RUN}" -eq 1 ]]; then
    log_info "=== DRY-RUN PLAN ==="
    log_info "Input ROM       : ${INPUT_ROM} (${INPUT_EXT})"
    log_info "Region          : ${REGION}"
    log_info "Work Dir        : ${WORK_DIR}"
    log_info "Output Dir      : ${OUT_DIR}"
    log_info "EROFS Comp      : ${EROFS_COMP}"
    log_info "Debloat         : $([[ ${SKIP_DEBLOAT} -eq 0 ]] && echo ENABLED || echo SKIPPED)"
    log_info "Framework Patch : $([[ ${SKIP_FRAMEWORK} -eq 0 ]] && echo ENABLED || echo SKIPPED)"
    log_info "NezhaControl    : $([[ ${SKIP_APP} -eq 0 ]] && echo ENABLED || echo SKIPPED)"
    log_info "KernelSU LKM    : $([[ ${SKIP_KSU} -eq 0 ]] && echo ENABLED || echo SKIPPED)"
    exit 0
fi

# ==============================================================================
# Tool Resolution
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
    # Check Android SDK build-tools for aapt2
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
MKFS_EROFS_BIN="$(require_tool mkfs.erofs)"
LPMAKE_BIN="$(require_tool lpmake)"
PYTHON3_BIN="$(require_tool python3)"

if [[ "${INPUT_EXT}" == "tgz" || "${INPUT_EXT}" == "dir" ]]; then
    SIMG2IMG_BIN="$(require_tool simg2img)"
    LPUNPACK_BIN="$(require_tool lpunpack)"
else
    PDG_BIN="$(require_tool payload-dumper-go)"
fi

EXTRACT_EROFS_BIN="$(find_tool extract.erofs || true)"
FSCK_EROFS_BIN="$(find_tool fsck.erofs || true)"
LPDUMP_BIN="$(find_tool lpdump || true)"

if [[ -z "${EXTRACT_EROFS_BIN}" && -z "${FSCK_EROFS_BIN}" ]]; then
    log_err "Neither extract.erofs nor fsck.erofs found! Install erofs-utils."
    exit 1
fi

# Ensure NezhaControl.apk is built if needed
NEZHA_APK="${EXTRAS_DIR}/apks/NezhaControl.apk"
NEZHA_PRIV_XML="${EXTRAS_DIR}/permissions/privapp-permissions-nezha.xml"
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
    if [[ "${KEEP_WORK}" -eq 0 && -d "${WORK_DIR}" ]]; then
        log_info "Cleaning up working directory: ${WORK_DIR}"
        rm -rf "${WORK_DIR}"
    fi
}
trap cleanup EXIT

mkdir -p "${WORK_DIR}"/{raw_rom,partitions,extracted,repacked,meta} "${OUT_DIR}/images"

# ==============================================================================
# Step 1: Unpack Input ROM (.tgz or .zip payload.bin)
# ==============================================================================
SUPER_META_SIZE=65536
SUPER_META_SLOTS=3
SUPER_GROUP_NAME="qti_dynamic_partitions_a"
SUPER_TOTAL_SIZE=15300820992  # 0x390000000 (14.25 GiB) exact Xiaomi 17 Ultra (nezha) super partition size

is_sparse_image() {
    "${PYTHON3_BIN}" - "$1" << 'PYEOF'
import sys
with open(sys.argv[1], "rb") as f:
    magic = f.read(4)
sys.exit(0 if magic == b"\x3a\xff\x26\xed" else 1)
PYEOF
}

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

    # Copy all non-super firmware & vbmeta & boot images into output
    log_info "Copying stock firmware images (vbmeta, boot, modem, etc.)..."
    find "${IMAGES_SRC}" -maxdepth 1 -type f -name '*.img' ! -name 'super.img' -exec cp -a {} "${OUT_DIR}/images/" \;
    for extra_fw in "${IMAGES_SRC}"/*.elf "${IMAGES_SRC}"/*.mbn "${IMAGES_SRC}"/*.bin; do
        [[ -f "${extra_fw}" ]] && cp -a "${extra_fw}" "${OUT_DIR}/images/"
    done

    STOCK_SUPER="${IMAGES_SRC}/super.img"
    if [[ ! -f "${STOCK_SUPER}" ]]; then
        log_err "super.img not found in ${IMAGES_SRC}."
        exit 1
    fi

    SUPER_RAW="${WORK_DIR}/super.raw.img"
    if is_sparse_image "${STOCK_SUPER}"; then
        log_info "Converting sparse super.img -> raw super.raw.img..."
        "${SIMG2IMG_BIN}" "${STOCK_SUPER}" "${SUPER_RAW}"
    else
        cp -a "${STOCK_SUPER}" "${SUPER_RAW}"
    fi

    SUPER_TOTAL_SIZE="$(stat -c%s "${SUPER_RAW}")"

    # Parse original super geometry with lpdump if available
    if [[ -n "${LPDUMP_BIN}" ]]; then
        log_info "Inspecting original super.img partition layout via lpdump..."
        LPDUMP_OUT="$("${LPDUMP_BIN}" "${SUPER_RAW}" 2>/dev/null || true)"
        echo "${LPDUMP_OUT}" > "${WORK_DIR}/meta/lpdump.txt"
        parsed_slots="$(echo "${LPDUMP_OUT}" | awk '/Metadata slot count:/ {print $4; exit}')"
        parsed_group="$(echo "${LPDUMP_OUT}" | awk '/Name:/ && /dynamic_partitions/ {print $2; exit}')"
        [[ -n "${parsed_slots}" ]] && SUPER_META_SLOTS="${parsed_slots}"
        [[ -n "${parsed_group}" ]] && SUPER_GROUP_NAME="${parsed_group}"
    fi

    log_info "Unpacking dynamic partitions from super.raw.img via lpunpack..."
    "${LPUNPACK_BIN}" "${SUPER_RAW}" "${WORK_DIR}/partitions"
    rm -f "${SUPER_RAW}"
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
            log_warn "  WARNING: ZIP pre-device '${ZIP_PRE_DEVICE}' does not contain 'nezha'!"
        fi
        if [[ -n "${ZIP_SUPER_SZ}" && -z "${SUPER_SIZE_OVERRIDE}" ]]; then
            SUPER_TOTAL_SIZE="${ZIP_SUPER_SZ}"
            log_ok "  Detected exact stock super size from ZIP metadata: ${SUPER_TOTAL_SIZE} bytes"
        fi

        log_info "Step 1: Streaming partitions directly from Recovery .zip using payload-dumper-go (zero extra 7GB payload.bin copy)..."
        if ! "${PDG_BIN}" -o "${WORK_DIR}/raw_rom/dumped" "${INPUT_ROM}"; then
            log_warn "Direct .zip streaming failed; falling back to unzipping payload.bin..."
            unzip -q -o "${INPUT_ROM}" payload.bin -d "${WORK_DIR}/raw_rom"
            if [[ ! -f "${WORK_DIR}/raw_rom/payload.bin" ]]; then
                log_err "payload.bin not found inside ${INPUT_ROM}."
                exit 1
            fi
            "${PDG_BIN}" -o "${WORK_DIR}/raw_rom/dumped" "${WORK_DIR}/raw_rom/payload.bin"
            rm -f "${WORK_DIR}/raw_rom/payload.bin"
        fi
    fi

    # Separate logical dynamic partitions from direct flash images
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
        else
            mv -f "${img}" "${OUT_DIR}/images/${base}.img"
        fi
    done
fi

[[ -n "${SUPER_SIZE_OVERRIDE}" ]] && SUPER_TOTAL_SIZE="${SUPER_SIZE_OVERRIDE}"

# Normalize partition filenames: detect whether stock uses *_a suffix
SLOT_SUFFIX=""
if [[ -f "${WORK_DIR}/partitions/system_a.img" ]]; then
    SLOT_SUFFIX="_a"
fi
log_ok "Dynamic partitions unpacked (slot suffix: '${SLOT_SUFFIX:-none}', super size: ${SUPER_TOTAL_SIZE} bytes)."

# ==============================================================================
# Step 2: Unpack Modifiable EROFS Partitions
# ==============================================================================
extract_erofs_partition() {
    local part="$1"
    local img_path="${WORK_DIR}/partitions/${part}${SLOT_SUFFIX}.img"
    local dest_dir="${WORK_DIR}/extracted/${part}"
    [[ ! -f "${img_path}" || ! -s "${img_path}" ]] && return 0

    log_info "Extracting EROFS partition: ${part} (${img_path})..."
    if [[ -n "${EXTRACT_EROFS_BIN}" ]]; then
        mkdir -p "${WORK_DIR}/extracted"
        "${EXTRACT_EROFS_BIN}" -i "${img_path}" -x -o "${WORK_DIR}/extracted" -T 4 >/dev/null
        # extract.erofs names the output folder after the image filename stem (e.g. system_a -> system)
        if [[ -n "${SLOT_SUFFIX}" && -d "${WORK_DIR}/extracted/${part}${SLOT_SUFFIX}" ]]; then
            rm -rf "${dest_dir}"
            mv -f "${WORK_DIR}/extracted/${part}${SLOT_SUFFIX}" "${dest_dir}"
        fi
    else
        mkdir -p "${dest_dir}"
        "${FSCK_EROFS_BIN}" --extract="${dest_dir}" --overwrite "${img_path}" >/dev/null
    fi
    # Free original image immediately (will be replaced by repacked image in Step 8)
    rm -f "${img_path}"
}

for part in "${MODIFIABLE_PARTITIONS[@]}"; do
    extract_erofs_partition "${part}"
done

# Auto-detect ROM region (CN vs Global) if --region auto
detect_region() {
    local prop_files=(
        "${WORK_DIR}/extracted/product/etc/build.prop"
        "${WORK_DIR}/extracted/system/system/build.prop"
        "${WORK_DIR}/extracted/mi_ext/etc/build.prop"
    )
    for pf in "${prop_files[@]}"; do
        [[ ! -f "${pf}" ]] && continue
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
# Step 3: Debloat via aapt2 Package Name Matching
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
    log_info "Step 3: Debloating using ${DEBLOAT_LIST} via $(basename "${AAPT2_BIN}")..."

    # Compute effective debloat set: (base U debloat_custom) - keep_custom
    CUSTOM_DEBLOAT="${CONFIG_DIR}/debloat_custom.list"
    CUSTOM_KEEP="${CONFIG_DIR}/keep_custom.list"
    RESOLVE_ARGS=(--base "${DEBLOAT_LIST}")
    [[ -f "${CUSTOM_DEBLOAT}" ]] && RESOLVE_ARGS+=(--custom-debloat "${CUSTOM_DEBLOAT}") && log_info "  + Merging custom debloat list: ${CUSTOM_DEBLOAT}"
    [[ -f "${CUSTOM_KEEP}" ]] && RESOLVE_ARGS+=(--custom-keep "${CUSTOM_KEEP}") && log_info "  - Protecting custom keep whitelist: ${CUSTOM_KEEP}"

    declare -A DEBLOAT_SET=()
    while IFS= read -r pkg; do
        [[ -n "${pkg}" ]] && DEBLOAT_SET["${pkg}"]=1
    done < <("${PYTHON3_BIN}" "${SCRIPTS_DIR}/selinux_merge.py" resolve-debloat "${RESOLVE_ARGS[@]}")

    for part in "${MODIFIABLE_PARTITIONS[@]}"; do
        part_root="${WORK_DIR}/extracted/${part}"
        [[ ! -d "${part_root}" ]] && continue

        while IFS= read -r -d '' apk_file; do
            [[ ! -f "${apk_file}" ]] && continue
            pkg_name="$("${AAPT2_BIN}" dump badging "${apk_file}" 2>/dev/null \
                | sed -nE "s/^package: name='([^']+)'.*/\1/p" | head -n 1 || true)"
            [[ -z "${pkg_name}" ]] && continue

            if [[ -n "${DEBLOAT_SET[${pkg_name}]:-}" ]]; then
                apk_dir="$(dirname "${apk_file}")"
                parent_base="$(basename "${apk_dir}")"
                # Remove the app's own subdirectory (never delete top-level app/ or priv-app/)
                if [[ "${parent_base}" != "app" && "${parent_base}" != "priv-app" && "${parent_base}" != "data-app" && "${parent_base}" != "preinstall" ]]; then
                    item_bytes="$(du -sb "${apk_dir}" 2>/dev/null | awk '{print $1}' || echo 0)"
                    rm -rf "${apk_dir}"
                    echo "${pkg_name} (-$(( item_bytes / 1024 )) KB) -> removed dir: ${apk_dir#${WORK_DIR}/extracted/}" >> "${DEBLOAT_REPORT}"
                else
                    item_bytes="$(stat -c%s "${apk_file}" 2>/dev/null || echo 0)"
                    rm -f "${apk_file}"
                    echo "${pkg_name} (-$(( item_bytes / 1024 )) KB) -> removed apk: ${apk_file#${WORK_DIR}/extracted/}" >> "${DEBLOAT_REPORT}"
                fi
                DEBLOAT_FREED_BYTES=$((DEBLOAT_FREED_BYTES + item_bytes))
                DEBLOAT_COUNT=$((DEBLOAT_COUNT + 1))
            fi
        done < <(find "${part_root}" -type f -name '*.apk' -print0)
    done
    DEBLOAT_FREED_MB="$("${PYTHON3_BIN}" -c "print(f'{${DEBLOAT_FREED_BYTES}/1048576:.1f}')")"
    echo "# Total removed: ${DEBLOAT_COUNT} APK(s), freed ${DEBLOAT_FREED_MB} MB" >> "${DEBLOAT_REPORT}"
    log_ok "Debloat complete: removed ${DEBLOAT_COUNT} bloatware APK(s), freed ${DEBLOAT_FREED_MB} MB."
else
    DEBLOAT_FREED_MB="0.0"
    log_warn "Step 3: Skipping debloat (--skip-debloat)."
fi

# ==============================================================================
# Step 4: Framework & Services Patching + ART Cache Cleanup
# ==============================================================================
if [[ "${SKIP_FRAMEWORK}" -eq 0 ]]; then
    SYS_ROOT="${WORK_DIR}/extracted/system"
    if [[ -d "${SYS_ROOT}" ]]; then
        log_info "Step 4: Patching framework.jar & services.jar with NezhaHooks..."
        "${PYTHON3_BIN}" "${SCRIPTS_DIR}/patch_framework.py" \
            --system-root "${SYS_ROOT}" \
            --hooks-dex "${NEZHA_HOOKS_DEX}" \
            --tools-dir "${TOOLS_DIR}" \
            --api-level 35
        log_ok "Framework & services patched and stale ART oat/vdex caches cleared."
    else
        log_warn "Extracted system partition not found; skipping framework patch."
    fi
else
    log_warn "Step 4: Skipping framework patch (--skip-framework)."
fi

# ==============================================================================
# Step 5: Inject Privileged NezhaControl.apk + Permissions XML
# ==============================================================================
if [[ "${SKIP_APP}" -eq 0 ]]; then
    log_info "Step 5: Injecting privileged NezhaControl.apk..."
    if [[ -d "${WORK_DIR}/extracted/system_ext" ]]; then
        APP_TARGET_BASE="${WORK_DIR}/extracted/system_ext"
    elif [[ -d "${WORK_DIR}/extracted/system/system" ]]; then
        APP_TARGET_BASE="${WORK_DIR}/extracted/system/system"
    else
        APP_TARGET_BASE="${WORK_DIR}/extracted/system"
    fi

    install -d -m 0755 "${APP_TARGET_BASE}/priv-app/NezhaControl"
    install -m 0644 "${NEZHA_APK}" "${APP_TARGET_BASE}/priv-app/NezhaControl/NezhaControl.apk"

    install -d -m 0755 "${APP_TARGET_BASE}/etc/permissions"
    install -m 0644 "${NEZHA_PRIV_XML}" "${APP_TARGET_BASE}/etc/permissions/privapp-permissions-nezha.xml"
    log_ok "Injected NezhaControl.apk into ${APP_TARGET_BASE#${WORK_DIR}/extracted/}/priv-app/NezhaControl/"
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
        "${WORK_DIR}/extracted/product/etc/build.prop" \
        "${WORK_DIR}/extracted/system/system/build.prop" \
        "${WORK_DIR}/extracted/system/build.prop"; do
        if [[ -f "${cand}" ]]; then
            TARGET_PROP="${cand}"
            break
        fi
    done

    if [[ -n "${TARGET_PROP}" ]]; then
        "${PYTHON3_BIN}" - "${TWEAKS_PROP}" "${TARGET_PROP}" << 'PYEOF'
import sys
from pathlib import Path

tweaks_path = Path(sys.argv[1])
target_path = Path(sys.argv[2])

FORBIDDEN = (
    "ro.build.fingerprint",
    "ro.product.fingerprint",
    "ro.boot.verifiedbootstate",
    "ro.boot.vbmeta.device_state",
    "ro.build.tags",
    "ro.debuggable",
)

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
    tweaks[k] = v

existing_lines = target_path.read_text(encoding="utf-8", errors="ignore").splitlines()
updated_lines = []
seen = set()
for line in existing_lines:
    stripped = line.strip()
    if stripped and not stripped.startswith("#") and "=" in stripped:
        k = stripped.split("=", 1)[0].strip()
        if k in tweaks:
            updated_lines.append(f"{k}={tweaks[k]}")
            seen.add(k)
            continue
    updated_lines.append(line)

updated_lines.append("")
updated_lines.append("# --- Nezha ROM Kitchen Safe Tweaks ---")
for k, v in tweaks.items():
    if k not in seen:
        updated_lines.append(f"{k}={v}")

target_path.write_text("\n".join(updated_lines) + "\n", encoding="utf-8")
print(f"Applied {len(tweaks)} safe properties to {target_path}")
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
        dst_part="${WORK_DIR}/extracted/${part}"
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
# Step 7: KernelSU (LKM) Patch on init_boot.img (Keep init_boot_stock.img)
# ==============================================================================
if [[ "${SKIP_KSU}" -eq 0 ]]; then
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
else
    log_warn "Step 7: Skipping KernelSU patch (--skip-ksu)."
fi

# ==============================================================================
# Step 8: Repack Modified EROFS Partitions & Build super.img
# ==============================================================================
# CRITICAL: Merge ALL stock SELinux file_contexts ONCE before any extracted
# partition directory is deleted during the repack loop!
MERGED_FILE_CONTEXTS="${WORK_DIR}/meta/merged_file_contexts"
"${PYTHON3_BIN}" "${SCRIPTS_DIR}/selinux_merge.py" merge-contexts \
    --extracted-root "${WORK_DIR}/extracted" \
    --out "${MERGED_FILE_CONTEXTS}"

log_info "Step 8: Repacking modified EROFS partitions..."
for part in "${MODIFIABLE_PARTITIONS[@]}"; do
    part_dir="${WORK_DIR}/extracted/${part}"
    [[ ! -d "${part_dir}" ]] && continue

    fs_cfg="${WORK_DIR}/meta/${part}_fs_config"
    # Locate real stock fs_config dumped by extract.erofs (preserves original UID/GID/capabilities even on NTFS!)
    stock_fs_cfg=""
    for cand in \
        "${WORK_DIR}/extracted/config/${part}${SLOT_SUFFIX}_fs_config" \
        "${WORK_DIR}/extracted/config/${part}_fs_config"; do
        if [[ -f "${cand}" ]]; then
            stock_fs_cfg="${cand}"
            break
        fi
    done

    FS_GEN_ARGS=(
        "${SCRIPTS_DIR}/selinux_merge.py" gen-fs-config
        --part "${part}"
        --part-root "${part_dir}"
        --out "${fs_cfg}"
    )
    [[ -n "${stock_fs_cfg}" ]] && FS_GEN_ARGS+=(--stock-fs-config "${stock_fs_cfg}")
    "${PYTHON3_BIN}" "${FS_GEN_ARGS[@]}"

    out_img="${WORK_DIR}/repacked/${part}${SLOT_SUFFIX}.img"
    mount_pt="/${part}"
    [[ "${part}" == "system" ]] && mount_pt="/"

    log_info "  mkfs.erofs -> ${part}${SLOT_SUFFIX}.img (comp=${EROFS_COMP})"
    "${MKFS_EROFS_BIN}" \
        -z "${EROFS_COMP}" \
        -T 1230768000 \
        --mount-point="${mount_pt}" \
        --fs-config-file="${fs_cfg}" \
        --file-contexts="${MERGED_FILE_CONTEXTS}" \
        "${out_img}" \
        "${part_dir}" >/dev/null

    # Replace unpacked partition image with newly repacked image & free extracted tree
    mv -f "${out_img}" "${WORK_DIR}/partitions/${part}${SLOT_SUFFIX}.img"
    rm -rf "${part_dir}"
done

log_info "Building Virtual A/B dynamic super.img via lpmake..."

# Determine base group name without _a/_b suffix (e.g. qti_dynamic_partitions)
SUPER_GROUP_BASE="${SUPER_GROUP_NAME%_a}"
SUPER_GROUP_BASE="${SUPER_GROUP_BASE%_b}"
GROUP_A="${SUPER_GROUP_BASE}_a"
GROUP_B="${SUPER_GROUP_BASE}_b"

# Collect unique logical partition base names and map slot-A images
declare -A PART_IMG_MAP=()
TOTAL_PARTS_BYTES=0
for p_img in "${WORK_DIR}/partitions"/*.img; do
    [[ ! -f "${p_img}" ]] && continue
    raw_name="$(basename "${p_img}" .img)"
    # Skip empty *_b placeholders from stock lpunpack; we recreate clean _b entries
    if [[ "${raw_name}" == *_b ]]; then
        continue
    fi
    base_name="${raw_name%_a}"
    p_size="$(stat -c%s "${p_img}")"
    p_size_aligned=$(( (p_size + 4095) / 4096 * 4096 ))
    TOTAL_PARTS_BYTES=$((TOTAL_PARTS_BYTES + p_size_aligned))
    PART_IMG_MAP["${base_name}"]="${p_img}"
done

# Ensure super_total_size can hold all partitions + metadata headroom (4 MiB)
MIN_SUPER_NEEDED=$(( TOTAL_PARTS_BYTES + 4194304 ))
if (( MIN_SUPER_NEEDED > SUPER_TOTAL_SIZE )); then
    log_warn "Partition sum (${TOTAL_PARTS_BYTES}) exceeds super size (${SUPER_TOTAL_SIZE}); expanding super size."
    SUPER_TOTAL_SIZE=$(( (MIN_SUPER_NEEDED + 1048575) / 1048576 * 1048576 ))
fi

GROUP_MAX_SIZE=$(( SUPER_TOTAL_SIZE - 4194304 ))

LPMAKE_ARGS=(
    --metadata-size "${SUPER_META_SIZE}"
    --super-name super
    --metadata-slots "${SUPER_META_SLOTS}"
    --virtual-ab
    --device "super:${SUPER_TOTAL_SIZE}"
    --group "${GROUP_A}:${GROUP_MAX_SIZE}"
    --group "${GROUP_B}:${GROUP_MAX_SIZE}"
)

mapfile -t SORTED_PARTS < <(printf '%s\n' "${!PART_IMG_MAP[@]}" | sort)
for base_name in "${SORTED_PARTS[@]}"; do
    p_img="${PART_IMG_MAP[${base_name}]}"
    p_size="$(stat -c%s "${p_img}")"
    p_size_aligned=$(( (p_size + 4095) / 4096 * 4096 ))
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
log_ok "Built Virtual A/B sparse super.img -> ${OUT_DIR}/images/super.img ($(du -h "${OUT_DIR}/images/super.img" | awk '{print $1}'))"

# ==============================================================================
# Step 9: Bundle Release Scripts & Checksums
# ==============================================================================
cp -a "${REPO_ROOT}/flash_rom.sh" "${OUT_DIR}/flash_rom.sh"
chmod +x "${OUT_DIR}/flash_rom.sh"
cp -a "${SCRIPTS_DIR}/install_ksu_modules.sh" "${OUT_DIR}/install_ksu_modules.sh"
chmod +x "${OUT_DIR}/install_ksu_modules.sh"
[[ -f "${REPO_ROOT}/flash_rom.bat" ]] && cp -a "${REPO_ROOT}/flash_rom.bat" "${OUT_DIR}/flash_rom.bat"
[[ -f "${REPO_ROOT}/flash_rom.ps1" ]] && cp -a "${REPO_ROOT}/flash_rom.ps1" "${OUT_DIR}/flash_rom.ps1"
[[ -f "${REPO_ROOT}/install_ksu_modules.bat" ]] && cp -a "${REPO_ROOT}/install_ksu_modules.bat" "${OUT_DIR}/install_ksu_modules.bat"
[[ -f "${REPO_ROOT}/install_ksu_modules.ps1" ]] && cp -a "${REPO_ROOT}/install_ksu_modules.ps1" "${OUT_DIR}/install_ksu_modules.ps1"
if [[ -f "${SCRIPTS_DIR}/ksu_boot/nezha_upgrade_cleaner.sh" ]]; then
    mkdir -p "${OUT_DIR}/ksu_boot"
    cp -a "${SCRIPTS_DIR}/ksu_boot/nezha_upgrade_cleaner.sh" "${OUT_DIR}/ksu_boot/nezha_upgrade_cleaner.sh"
    chmod +x "${OUT_DIR}/ksu_boot/nezha_upgrade_cleaner.sh"
fi
[[ -f "${DEBLOAT_REPORT}" ]] && cp -a "${DEBLOAT_REPORT}" "${OUT_DIR}/debloat_report.txt"

cat > "${OUT_DIR}/BUILD_INFO.txt" << EOF
Device           : Xiaomi 17 Ultra (nezha / SM8850)
Edition          : Nezha ROM Kitchen - Plan B Custom Stock (HyperOS 3/4)
Source ROM       : ${ROM_BASENAME}
Region Profile   : ${REGION}
Build Timestamp  : ${BUILD_TS}
Debloated APKs   : ${DEBLOAT_COUNT} (freed ${DEBLOAT_FREED_MB} MB)
Framework Patch  : $([[ ${SKIP_FRAMEWORK} -eq 0 ]] && echo "Enabled (services.jar + framework.jar + nezha_hooks.dex)" || echo "Skipped")
NezhaControl APK : $([[ ${SKIP_APP} -eq 0 ]] && echo "Preinstalled (priv-app)" || echo "Skipped")
KernelSU (LKM)   : $([[ ${SKIP_KSU} -eq 0 ]] && echo "Enabled (init_boot_stock.img preserved)" || echo "Skipped")
EOF

(cd "${OUT_DIR}/images" && sha256sum *.img > "${OUT_DIR}/SHA256SUMS.txt")

echo ""
log_ok "=================================================================="
log_ok " Nezha Plan-B ROM 建置完成！"
log_ok " 輸出目錄 : ${OUT_DIR}"
log_ok " 線刷指令 : cd \"${OUT_DIR}\" && ./flash_rom.sh"
log_ok " 模組安裝 : 開機後執行 ./install_ksu_modules.sh"
log_ok "=================================================================="
