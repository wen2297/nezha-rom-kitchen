#!/usr/bin/env bash
# ==============================================================================
# Nezha ROM Kitchen - One-Click ADB Stock Partition Backup (Requires KSU Root)
# Backs up live init_boot, boot, vendor_boot, dtbo, and vbmeta* partitions
# from the active slot into ./backup/nezha_<timestamp>/ before flashing.
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
TS="$(date +%Y%m%d_%H%M%S)"
OUT_DIR="${1:-${REPO_ROOT}/backup/nezha_${TS}}"

echo "[backup] 等待 ADB 裝置連線..."
adb wait-for-device

DEV="$(adb shell getprop ro.product.device | tr -d '\r\n')"
if [[ "${DEV}" != "nezha" ]]; then
    echo "[ERROR] 裝置代號不符：預期 nezha，實際為 ${DEV}" >&2
    exit 1
fi

SLOT="$(adb shell getprop ro.boot.slot_suffix | tr -d '\r\n')"
[[ -z "${SLOT}" ]] && SLOT="_a"
echo "[backup] 偵測到裝置 nezha，目前槽位: ${SLOT}"

mkdir -p "${OUT_DIR}"
PARTS=(init_boot boot vendor_boot dtbo vbmeta vbmeta_system vbmeta_vendor)
for p in "${PARTS[@]}"; do
    remote_blk="/dev/block/by-name/${p}${SLOT}"
    echo "[backup] 備份 ${p}${SLOT} -> ${OUT_DIR}/${p}${SLOT}.img"
    if adb shell "su -c '[ -e ${remote_blk} ]'" >/dev/null 2>&1; then
        adb shell "su -c 'dd if=${remote_blk} of=/data/local/tmp/bak_${p}.img bs=4M 2>/dev/null'"
        adb pull "/data/local/tmp/bak_${p}.img" "${OUT_DIR}/${p}${SLOT}.img" >/dev/null
        adb shell "su -c 'rm -f /data/local/tmp/bak_${p}.img'"
    else
        echo "[WARN] 跳過不存在的分區: ${remote_blk}"
    fi
done

(cd "${OUT_DIR}" && sha256sum *.img > SHA256SUMS.txt 2>/dev/null || true)
echo "[OK] 關鍵開機分區備份完成: ${OUT_DIR}"
