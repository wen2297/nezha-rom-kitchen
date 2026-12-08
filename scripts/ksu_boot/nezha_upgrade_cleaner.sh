#!/system/bin/sh
# ==============================================================================
# Nezha ROM Kitchen - Dirty-Upgrade First-Boot Cache Cleaner
# Installed to: /data/adb/post-fs-data.d/nezha_upgrade_cleaner.sh (chmod 0755)
#
# Behavior:
#   - Compares current `ro.build.version.incremental` with last recorded build.
#   - On normal boots (same version): exits immediately with zero overhead.
#   - Right after a painless dirty ROM upgrade (version changed): wipes ONLY
#     system package/resource caches so SystemUI & Settings never crash, while
#     preserving 100% of user apps, app data, NezhaControl props, and KSU modules.
# ==============================================================================

STAMP_FILE="/data/adb/nezha_last_build.ver"
LOG_FILE="/data/adb/nezha_upgrade_cleaner.log"

CUR_VER="$(getprop ro.build.version.incremental)"
[ -z "$CUR_VER" ] && exit 0

LAST_VER=""
[ -f "$STAMP_FILE" ] && LAST_VER="$(cat "$STAMP_FILE" 2>/dev/null)"

# First installation: record baseline without wiping
if [ -z "$LAST_VER" ]; then
    printf '%s\n' "$CUR_VER" > "$STAMP_FILE"
    exit 0
fi

# Normal boot (no upgrade detected): exit immediately
if [ "$CUR_VER" = "$LAST_VER" ]; then
    exit 0
fi

# Dirty ROM upgrade detected! Clear stale system framework/package caches safely.
{
    echo "[$(date '+%Y-%m-%d %H:%M:%S')] Detected dirty upgrade: $LAST_VER -> $CUR_VER"
    rm -rf /data/system/package_cache/* 2>/dev/null || true
    rm -rf /data/resource-cache/* 2>/dev/null || true
    rm -f /data/system/users/0/package-restrictions-cache 2>/dev/null || true
    echo "[$(date '+%Y-%m-%d %H:%M:%S')] Stale system caches cleared safely."
} >> "$LOG_FILE" 2>&1

printf '%s\n' "$CUR_VER" > "$STAMP_FILE"
exit 0
