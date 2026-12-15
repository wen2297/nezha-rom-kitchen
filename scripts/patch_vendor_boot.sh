#!/usr/bin/env bash
# ==============================================================================
# Nezha ROM Kitchen - vendor_boot.img First-Stage fstab AVB Stripper
# Target: Xiaomi 17 Ultra (nezha / SM8850 / HyperOS 3 & 4)
#
# Verified against real-device bootable SM8850 ROMs (Xiaomi.eu / DEADZONE / RYU):
#   - Keeps stock vbmeta.img & vbmeta_system.img (Flags=0, NO --disable-verity/verification)
#   - Removes ONLY `avb` / `avb=...` mount flags inside vendor_boot ramdisk `fstab.*`
#   - Preserves `slotselect`, `logical`, `first_stage_mount`, encryption flags, etc.
#   - Always backs up stock image to `vendor_boot_stock.img` (never overwrites backup)
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
TOOLS_DIR="${ROOT_DIR}/tools"

VENDOR_BOOT=""
OUT_DIR=""
MAGISKBOOT_BIN=""

usage() {
    cat <<EOF
Usage: $(basename "$0") --vendor-boot <vendor_boot.img> --out-dir <out/images> [--magiskboot <path>]

Options:
  --vendor-boot <path>   Path to stock vendor_boot.img
  --out-dir <dir>        Output images directory (writes vendor_boot_stock.img & vendor_boot.img)
  --magiskboot <path>    Optional path to magiskboot binary (auto-detected if omitted)
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --vendor-boot) VENDOR_BOOT="$2"; shift 2 ;;
        --out-dir)     OUT_DIR="$2"; shift 2 ;;
        --magiskboot)  MAGISKBOOT_BIN="$2"; shift 2 ;;
        -h|--help)     usage; exit 0 ;;
        *)             echo "[ERR] Unknown argument: $1" >&2; usage; exit 1 ;;
    esac
done

if [[ -z "${VENDOR_BOOT}" || -z "${OUT_DIR}" ]]; then
    echo "[ERR] --vendor-boot and --out-dir are required." >&2
    usage
    exit 1
fi

if [[ ! -f "${VENDOR_BOOT}" ]]; then
    echo "[ERR] vendor_boot image not found: ${VENDOR_BOOT}" >&2
    exit 1
fi

# Verify stock vendor_boot magic == VNDRBOOT
STOCK_MAGIC="$(head -c 8 "${VENDOR_BOOT}" | tr -d '\0')"
if [[ "${STOCK_MAGIC}" != "VNDRBOOT" ]]; then
    echo "[ERR] Invalid vendor_boot magic (expected 'VNDRBOOT', got '${STOCK_MAGIC}'): ${VENDOR_BOOT}" >&2
    exit 1
fi

# Locate magiskboot
if [[ -z "${MAGISKBOOT_BIN}" ]]; then
    if [[ -x "${TOOLS_DIR}/magiskboot" ]]; then
        MAGISKBOOT_BIN="${TOOLS_DIR}/magiskboot"
    elif command -v magiskboot >/dev/null 2>&1; then
        MAGISKBOOT_BIN="$(command -v magiskboot)"
    fi
fi

if [[ -z "${MAGISKBOOT_BIN}" || ! -x "${MAGISKBOOT_BIN}" ]]; then
    echo "[ERR] magiskboot binary not found!" >&2
    echo "      Run: AUTO_INSTALL=1 bash scripts/setup_tools.sh" >&2
    echo "      Or place x86_64 magiskboot at: ${TOOLS_DIR}/magiskboot" >&2
    exit 1
fi

mkdir -p "${OUT_DIR}"
STOCK_BACKUP="${OUT_DIR}/vendor_boot_stock.img"
OUT_PATCHED="${OUT_DIR}/vendor_boot.img"

# Preserve original stock backup — never overwrite an existing backup
if [[ ! -f "${STOCK_BACKUP}" ]]; then
    cp -f "${VENDOR_BOOT}" "${STOCK_BACKUP}"
    echo "[patch_vboot] Saved stock backup: ${STOCK_BACKUP}"
else
    echo "[patch_vboot] Keeping existing stock backup: ${STOCK_BACKUP}"
fi

WORK_DIR="$(mktemp -d /tmp/nezha_vboot_XXXXXX)"
cleanup() { rm -rf "${WORK_DIR}"; }
trap cleanup EXIT

STOCK_ABS="$(realpath "${STOCK_BACKUP}")"
MAGISKBOOT_ABS="$(realpath "${MAGISKBOOT_BIN}")"

echo "[patch_vboot] Unpacking vendor_boot via magiskboot..."
UNPACK_RC=0
(
    cd "${WORK_DIR}"
    "${MAGISKBOOT_ABS}" unpack -h "${STOCK_ABS}"
) || UNPACK_RC=$?
# magiskboot unpack returns exit code 0 (standard boot) or 3 (vendor_boot) on success
if [[ "${UNPACK_RC}" -ne 0 && "${UNPACK_RC}" -ne 3 ]]; then
    echo "[ERR] magiskboot unpack failed with exit code ${UNPACK_RC}!" >&2
    exit 1
fi
echo "[patch_vboot] magiskboot unpack succeeded (rc=${UNPACK_RC})."

# Collect all cpio ramdisk archives (supports vendor_boot v3 ramdisk.cpio & v4 vendor_ramdisk/*.cpio)
CPIO_LIST=()
if [[ -f "${WORK_DIR}/ramdisk.cpio" ]]; then
    CPIO_LIST+=("${WORK_DIR}/ramdisk.cpio")
fi
if [[ -d "${WORK_DIR}/vendor_ramdisk" ]]; then
    while IFS= read -r c_hit; do
        [[ -n "${c_hit}" ]] && CPIO_LIST+=("${c_hit}")
    done < <(find "${WORK_DIR}/vendor_ramdisk" -maxdepth 2 -type f -name "*.cpio" | sort)
fi
if [[ ${#CPIO_LIST[@]} -eq 0 ]]; then
    mapfile -t CPIO_LIST < <(find "${WORK_DIR}" -maxdepth 3 -type f -name "*.cpio" | sort)
fi
if [[ ${#CPIO_LIST[@]} -eq 0 ]]; then
    echo "[ERR] No ramdisk .cpio archive found after unpacking vendor_boot.img!" >&2
    exit 1
fi

# Helper: list all fstab.* paths inside a CPIO archive using `magiskboot cpio <cpio> "ls"`
# (with pure-Python newc CPIO fallback if needed)
list_cpio_fstabs() {
    local cpio_file="$1"
    local ls_out
    ls_out="$("${MAGISKBOOT_ABS}" cpio "${cpio_file}" "ls" 2>/dev/null || true)"
    if [[ -n "${ls_out}" ]]; then
        printf '%s\n' "${ls_out}" | awk '{print $NF}' | sed 's#^/##' | while IFS= read -r entry; do
            local base="${entry##*/}"
            if [[ "${base}" == fstab.* ]]; then
                printf '%s\n' "${entry}"
            fi
        done
        return 0
    fi
    python3 - "$cpio_file" <<'PYEOF'
import sys, pathlib
data = pathlib.Path(sys.argv[1]).read_bytes()
pos = 0
n = len(data)
while pos + 110 <= n:
    magic = data[pos:pos+6]
    if magic not in (b"070701", b"070702"):
        break
    filesize = int(data[pos+54:pos+62].decode("ascii"), 16)
    namesize = int(data[pos+94:pos+102].decode("ascii"), 16)
    name_start = pos + 110
    name_end = name_start + namesize
    name = data[name_start:name_end].rstrip(b"\x00").decode("utf-8", errors="ignore")
    if name == "TRAILER!!!":
        break
    base = name.rsplit("/", 1)[-1]
    if base.startswith("fstab."):
        print(name)
    data_start = (name_end + 3) & ~3
    pos = (data_start + filesize + 3) & ~3
PYEOF
}

# Helper: detect compression format of a ramdisk file (raw_cpio / lz4 / lz4_legacy / gzip / unknown)
detect_cpio_comp() {
    local f="$1"
    python3 - "$f" <<'PYEOF'
import sys
with open(sys.argv[1], "rb") as rf:
    hdr = rf.read(6)
if hdr in (b"070701", b"070702"):
    print("raw")
elif hdr[:4] == b"\x04\x22\x4d\x18":
    print("lz4")
elif hdr[:4] == b"\x02\x21\x4c\x18":
    print("lz4_legacy")
elif hdr[:2] == b"\x1f\x8b":
    print("gzip")
else:
    print("unknown")
PYEOF
}

TOTAL_REMOVED=0
MODIFIED_FSTABS=0

for cpio_path in "${CPIO_LIST[@]}"; do
    comp_fmt="$(detect_cpio_comp "${cpio_path}")"
    work_cpio="${cpio_path}"
    was_compressed=0

    if [[ "${comp_fmt}" != "raw" ]]; then
        tmp_raw="${cpio_path}.raw"
        if "${MAGISKBOOT_ABS}" decompress "${cpio_path}" "${tmp_raw}" >/dev/null 2>&1; then
            if [[ "$(detect_cpio_comp "${tmp_raw}")" == "raw" ]]; then
                work_cpio="${tmp_raw}"
                was_compressed=1
            else
                rm -f "${tmp_raw}"
                continue
            fi
        else
            rm -f "${tmp_raw}"
            continue
        fi
    fi

    mapfile -t FSTAB_ENTRIES < <(list_cpio_fstabs "${work_cpio}")
    if [[ ${#FSTAB_ENTRIES[@]} -eq 0 ]]; then
        [[ "${was_compressed}" -eq 1 ]] && rm -f "${work_cpio}"
        continue
    fi

    cpio_modified=0
    for entry in "${FSTAB_ENTRIES[@]}"; do
        tmp_fstab="${WORK_DIR}/tmp_fstab_$(basename "${entry}")"
        rm -f "${tmp_fstab}"
        "${MAGISKBOOT_ABS}" cpio "${work_cpio}" "extract ${entry} ${tmp_fstab}" >/dev/null
        strip_out="$(python3 "${SCRIPT_DIR}/selinux_merge.py" strip-fstab-avb --file "${tmp_fstab}")"
        removed_n="$(echo "${strip_out}" | sed -n 's/^removed_avb_flags=//p')"
        removed_n="${removed_n:-0}"
        if [[ "${removed_n}" -gt 0 ]]; then
            echo "[patch_vboot]   Patched ${entry} inside $(basename "${cpio_path}"): removed ${removed_n} AVB flag(s)"
            "${MAGISKBOOT_ABS}" cpio "${work_cpio}" "add 0644 ${entry} ${tmp_fstab}" >/dev/null
            TOTAL_REMOVED=$((TOTAL_REMOVED + removed_n))
            MODIFIED_FSTABS=$((MODIFIED_FSTABS + 1))
            cpio_modified=1
        fi
        rm -f "${tmp_fstab}"
    done

    if [[ "${was_compressed}" -eq 1 ]]; then
        if [[ "${cpio_modified}" -eq 1 ]]; then
            recomp_fmt="${comp_fmt}"
            [[ "${recomp_fmt}" == "unknown" ]] && recomp_fmt="lz4_legacy"
            "${MAGISKBOOT_ABS}" compress="${recomp_fmt}" "${work_cpio}" "${cpio_path}" >/dev/null
        fi
        rm -f "${work_cpio}"
    fi
done

if [[ "${TOTAL_REMOVED}" -lt 1 ]]; then
    echo "[ERR] No 'avb' / 'avb=...' mount flags were found or removed in vendor_boot fstab.*!" >&2
    exit 1
fi

TMP_OUT="${WORK_DIR}/vendor_boot_patched.img"
echo "[patch_vboot] Repacking patched vendor_boot.img..."
(
    cd "${WORK_DIR}"
    "${MAGISKBOOT_ABS}" repack "${STOCK_ABS}" "${TMP_OUT}"
)

if [[ ! -f "${TMP_OUT}" ]]; then
    echo "[ERR] magiskboot repack did not produce ${TMP_OUT}" >&2
    exit 1
fi

PATCHED_MAGIC="$(head -c 8 "${TMP_OUT}" | tr -d '\0')"
if [[ "${PATCHED_MAGIC}" != "VNDRBOOT" ]]; then
    echo "[ERR] Patched vendor_boot magic mismatch (expected 'VNDRBOOT', got '${PATCHED_MAGIC}')" >&2
    exit 1
fi

STOCK_SHA="$(sha256sum "${STOCK_BACKUP}" | awk '{print $1}')"
PATCHED_SHA="$(sha256sum "${TMP_OUT}" | awk '{print $1}')"
if [[ "${STOCK_SHA}" == "${PATCHED_SHA}" ]]; then
    echo "[ERR] Patched vendor_boot.img SHA256 is identical to vendor_boot_stock.img!" >&2
    exit 1
fi

cp -f "${TMP_OUT}" "${OUT_PATCHED}"

echo "[   OK    ] vendor_boot.img AVB fstab patch completed!"
echo "[patch_vboot]   Modified fstab(s) : ${MODIFIED_FSTABS} (removed ${TOTAL_REMOVED} AVB flag(s))"
echo "[patch_vboot]   Stock Backup      : ${STOCK_BACKUP} (sha256:${STOCK_SHA:0:12}...)"
echo "[patch_vboot]   Patched Image     : ${OUT_PATCHED} (sha256:${PATCHED_SHA:0:12}...)"
