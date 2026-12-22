#!/system/bin/sh
# ==============================================================================
# nezha_zram_early.sh - One-shot post-fs-data ZRAM algorithm selector
#
# Safety invariants:
#   - ONLY writes comp_algorithm when /sys/block/zram0/disksize reads 0.
#   - NEVER runs swapoff and NEVER loops/waits.
#   - Records exact outcome to /data/adb/nezha_zram_status.
# ==============================================================================

STATUS_FILE="/data/adb/nezha_zram_status"
DISKSIZE_NODE="/sys/block/zram0/disksize"
ALGO_NODE="/sys/block/zram0/comp_algorithm"

write_status() {
    mkdir -p /data/adb 2>/dev/null || true
    printf '%s\n' "$1" > "${STATUS_FILE}" 2>/dev/null || true
}

TARGET_ALGO="$(getprop persist.sys.nezha.zram_algo 2>/dev/null || true)"
case "${TARGET_ALGO}" in
    "" ) TARGET_ALGO="lz4" ;;
    stock)
        write_status "stock_kept"
        exit 0
        ;;
    lz4|lzo-rle|zstd) ;;
    *)
        write_status "unsupported:${TARGET_ALGO}"
        exit 0
        ;;
esac

if [ ! -r "${DISKSIZE_NODE}" ] || [ ! -r "${ALGO_NODE}" ]; then
    write_status "unsupported:missing_nodes"
    exit 0
fi

CUR_SIZE="$(cat "${DISKSIZE_NODE}" 2>/dev/null | tr -d '[:space:]')"
if [ "${CUR_SIZE}" != "0" ]; then
    write_status "skipped_already_active"
    exit 0
fi

AVAIL_ALGOS="$(cat "${ALGO_NODE}" 2>/dev/null || true)"
case " ${AVAIL_ALGOS} " in
    *" ${TARGET_ALGO} "*|*" [${TARGET_ALGO}] "*)
        if [ -w "${ALGO_NODE}" ] && printf '%s' "${TARGET_ALGO}" > "${ALGO_NODE}" 2>/dev/null; then
            write_status "applied:${TARGET_ALGO}"
        else
            write_status "unsupported:write_failed"
        fi
        ;;
    *)
        write_status "unsupported:${TARGET_ALGO}"
        ;;
esac

exit 0
