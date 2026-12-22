#!/system/bin/sh
# ==============================================================================
# Nezha ROM Kitchen - Dirty-Upgrade First-Boot Cache Cleaner (Composite Stamp)
# Installed to: /data/adb/post-fs-data.d/nezha_upgrade_cleaner.sh (chmod 0755)
#
# Behavior:
#   - Tracks composite fingerprint:
#       `${INC}|${CTRL_VER}|${BUILD_TS}`
#     using `ro.build.version.incremental`, `ro.nezha.control.version_code`,
#     and `ro.nezha.rom.build_ts`.
#   - Even on same-base ROM rebuilds (same HyperOS incremental version), any
#     NezhaControl version or build timestamp change wipes ONLY stale system
#     package/resource caches so SystemUI / Settings / NezhaControl never crash.
#   - On normal boots (identical fingerprint): exits immediately with zero overhead.
# ==============================================================================

STAMP_FILE="/data/adb/nezha_last_build.ver"
LOG_FILE="/data/adb/nezha_upgrade_cleaner.log"

INC="$(getprop ro.build.version.incremental)"
CTRL_VER="$(getprop ro.nezha.control.version_code)"
BUILD_TS="$(getprop ro.nezha.rom.build_ts)"

[ -z "$INC" ] && [ -z "$CTRL_VER" ] && [ -z "$BUILD_TS" ] && exit 0

CURRENT_FINGERPRINT="${INC}|${CTRL_VER}|${BUILD_TS}"

LAST_FINGERPRINT=""
[ -f "$STAMP_FILE" ] && LAST_FINGERPRINT="$(cat "$STAMP_FILE" 2>/dev/null)"

# First installation: record baseline without wiping
if [ -z "$LAST_FINGERPRINT" ]; then
    printf '%s\n' "$CURRENT_FINGERPRINT" > "$STAMP_FILE"
    exit 0
fi

# Normal boot (no upgrade or rebuild detected): exit immediately
if [ "$CURRENT_FINGERPRINT" = "$LAST_FINGERPRINT" ]; then
    exit 0
fi

# Upgrade or same-base ROM rebuild detected! Clear stale system caches safely.
{
    echo "[$(date '+%Y-%m-%d %H:%M:%S')] Detected upgrade/rebuild: $LAST_FINGERPRINT -> $CURRENT_FINGERPRINT"
    rm -rf /data/system/package_cache/* 2>/dev/null || true
    rm -rf /data/resource-cache/* 2>/dev/null || true
    rm -f /data/system/users/0/package-restrictions-cache 2>/dev/null || true

    # Remove deprecated QS tile entries to prevent SystemUI crash loops on dirty upgrade
    CUR_TILES="$(settings get secure sysui_qs_tiles 2>/dev/null || true)"
    if [ -n "$CUR_TILES" ] && [ "$CUR_TILES" != "null" ]; then
        CLEAN_TILES=""
        OLD_IFS="$IFS"
        IFS=','
        for t in $CUR_TILES; do
            case "$t" in
                "custom(com.nezha.control/.DcDimmingTileService)"|"custom(com.nezha.control/.BypassChargeTileService)")
                    echo "[$(date '+%Y-%m-%d %H:%M:%S')] Removed deprecated QS tile: $t"
                    ;;
                *)
                    if [ -z "$CLEAN_TILES" ]; then
                        CLEAN_TILES="$t"
                    else
                        CLEAN_TILES="${CLEAN_TILES},${t}"
                    fi
                    ;;
            esac
        done
        IFS="$OLD_IFS"
        if [ "$CLEAN_TILES" != "$CUR_TILES" ]; then
            settings put secure sysui_qs_tiles "$CLEAN_TILES" 2>/dev/null || true
        fi
    fi

    echo "[$(date '+%Y-%m-%d %H:%M:%S')] Stale system caches cleared safely."
} >> "$LOG_FILE" 2>&1

printf '%s\n' "$CURRENT_FINGERPRINT" > "$STAMP_FILE"
exit 0
