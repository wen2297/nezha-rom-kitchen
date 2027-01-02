#!/system/bin/sh
# ==============================================================================
# nezha_hw_boot.sh - One-shot service-phase hardware/network/handover script
#
# Runs once at boot and exits immediately (zero polling, zero resident loop).
# Covers:
#   1. Network CC (bbr3 -> bbr fallback + fq, or cubic + fq_codel)
#   2. Taiwan CHT CGNAT / 464XLAT tuning (backs up stock sysctls once;
#      tc qdisc replace applies ONLY to active default route from `ip route get 1.1.1.1`)
#   3. ADIOS I/O scheduler (backs up stock schedulers once)
#   4. One-shot legacy NezhaTuner voter handover (`nezha all 1` / `nezha all 0`)
#      and conditional LINE Doze removal if /data/adb/nezha_tuner/line_doze_added exists
#   5. Restore saved 300Hz touch / display / focus ring / Taiwan NTP preferences
# ==============================================================================

BACKUP_DIR="/data/adb/nezha_hw_backup"
MCA_CHARGE_NODE="/sys/class/xm_power/charger/charge_interface/charge_enable"
MCA_SUSPEND_NODE="/sys/class/xm_power/charger/charge_interface/input_suspend"
LINE_DOZE_FLAG="/data/adb/nezha_tuner/line_doze_added"

mkdir -p "${BACKUP_DIR}" 2>/dev/null || true

backup_sysctl_once() {
    local name="$1"
    local path="$2"
    local out="${BACKUP_DIR}/sysctl_${name}"
    if [ ! -f "${out}" ] && [ -r "${path}" ]; then
        cat "${path}" > "${out}" 2>/dev/null || true
    fi
}

restore_sysctl_if_backed_up() {
    local name="$1"
    local path="$2"
    local out="${BACKUP_DIR}/sysctl_${name}"
    if [ -f "${out}" ] && [ -w "${path}" ]; then
        cat "${out}" > "${path}" 2>/dev/null || true
    fi
}

# Wait briefly for boot_completed only when not running in unit-test dry mode
if [ "${NEZHA_DRY_RUN:-0}" != "1" ]; then
    i=0
    while [ "$i" -lt 60 ]; do
        [ "$(getprop sys.boot_completed 2>/dev/null)" = "1" ] && break
        sleep 1
        i=$((i + 1))
    done
fi

# 1. One-shot legacy NezhaTuner charger voter release (NEVER touches blacklisted MCA nodes)
if [ -w "${MCA_CHARGE_NODE}" ]; then
    printf 'nezha all 1\n' > "${MCA_CHARGE_NODE}" 2>/dev/null || true
fi
if [ -w "${MCA_SUSPEND_NODE}" ]; then
    printf 'nezha all 0\n' > "${MCA_SUSPEND_NODE}" 2>/dev/null || true
fi

# 2. Conditional LINE Doze whitelist cleanup (ONLY when legacy flag file exists)
if [ -f "${LINE_DOZE_FLAG}" ]; then
    dumpsys deviceidle whitelist -jp.naver.line.android >/dev/null 2>&1 || true
    rm -f "${LINE_DOZE_FLAG}" 2>/dev/null || true
fi

# 3. Network congestion control & qdisc (default: bbr3 -> bbr fallback; qdisc: cake -> fq -> fq_codel)
NET_MODE="$(getprop persist.sys.nezha.net_cc_mode 2>/dev/null || true)"
[ -z "${NET_MODE}" ] && NET_MODE="bbr3"

GAMING_NET="$(getprop persist.sys.nezha.gaming_net 2>/dev/null || true)"
[ -z "${GAMING_NET}" ] && GAMING_NET="1"

NET_QDISC="$(getprop persist.sys.nezha.net_qdisc 2>/dev/null || true)"
[ -z "${NET_QDISC}" ] && NET_QDISC="cake"
if [ "${GAMING_NET}" = "0" ]; then
    NET_QDISC="fq"
fi
case "${NET_QDISC}" in
    cake|fq|fq_codel) ;;
    *) NET_QDISC="cake" ;;
esac

QDISC_TARGET="fq"
CC_TARGET="cubic"
if [ "${NET_MODE}" = "cubic" ]; then
    CC_TARGET="cubic"
    QDISC_TARGET="fq_codel"
else
    AVAIL_CC="$(cat /proc/sys/net/ipv4/tcp_available_congestion_control 2>/dev/null || true)"
    case " ${AVAIL_CC} " in
        *" bbr3 "*) CC_TARGET="bbr3" ;;
        *" bbr "*)  CC_TARGET="bbr" ;;
        *)          CC_TARGET="cubic"; QDISC_TARGET="fq_codel" ;;
    esac
fi

if [ -w /proc/sys/net/ipv4/tcp_congestion_control ]; then
    printf '%s\n' "${CC_TARGET}" > /proc/sys/net/ipv4/tcp_congestion_control 2>/dev/null || true
fi

# Apply tc qdisc ONLY on active default-route interface(s) (IPv4/CLAT + IPv6; protect non-default IMS rmnet_data*)
QDISC_APPLIED="${NET_QDISC}"
DEFAULT_IFACES="$(
    {
        ip route get 1.1.1.1 2>/dev/null
        ip -6 route get 2606:4700:4700::1111 2>/dev/null
    } | awk '{for(i=1;i<=NF;i++) if($i=="dev"){print $(i+1); break}}' | sort -u
)"
if [ -n "${DEFAULT_IFACES}" ] && command -v tc >/dev/null 2>&1; then
    for DEFAULT_IFACE in ${DEFAULT_IFACES}; do
        if [ "${NET_QDISC}" = "fq_codel" ]; then
            if tc qdisc replace dev "${DEFAULT_IFACE}" root fq_codel 2>/dev/null; then
                QDISC_APPLIED="fq_codel"
            else
                QDISC_APPLIED="${QDISC_TARGET}"
            fi
        elif [ "${NET_QDISC}" = "cake" ] && [ "${GAMING_NET}" = "1" ]; then
            if tc qdisc replace dev "${DEFAULT_IFACE}" root cake besteffort nat 2>/dev/null; then
                QDISC_APPLIED="cake"
            elif tc qdisc replace dev "${DEFAULT_IFACE}" root fq 2>/dev/null; then
                QDISC_APPLIED="fq"
            elif tc qdisc replace dev "${DEFAULT_IFACE}" root fq_codel 2>/dev/null; then
                QDISC_APPLIED="fq_codel"
            else
                QDISC_APPLIED="${QDISC_TARGET}"
            fi
        else
            if tc qdisc replace dev "${DEFAULT_IFACE}" root fq 2>/dev/null; then
                QDISC_APPLIED="fq"
            elif tc qdisc replace dev "${DEFAULT_IFACE}" root fq_codel 2>/dev/null; then
                QDISC_APPLIED="fq_codel"
            else
                QDISC_APPLIED="${QDISC_TARGET}"
            fi
        fi
    done
fi

if [ -w /proc/sys/net/core/default_qdisc ]; then
    if ! printf '%s\n' "${QDISC_APPLIED}" > /proc/sys/net/core/default_qdisc 2>/dev/null; then
        if ! printf '%s\n' "fq" > /proc/sys/net/core/default_qdisc 2>/dev/null; then
            printf '%s\n' "fq_codel" > /proc/sys/net/core/default_qdisc 2>/dev/null || true
        fi
    fi
fi

# 4. Taiwan CHT CGNAT / 464XLAT tuning (default enabled; tcp_ecn=2 passive only for TW/APAC game servers)
CGNAT_EN="$(getprop persist.sys.nezha.net_cgnat_enable 2>/dev/null || true)"
[ -z "${CGNAT_EN}" ] && CGNAT_EN="1"
KA_TIME="$(getprop persist.sys.nezha.net_keepalive_time 2>/dev/null || true)"
case "${KA_TIME}" in
    240|300|480) ;;
    *) KA_TIME="240" ;;
esac

if [ "${CGNAT_EN}" = "1" ]; then
    backup_sysctl_once tcp_keepalive_time /proc/sys/net/ipv4/tcp_keepalive_time
    backup_sysctl_once tcp_keepalive_intvl /proc/sys/net/ipv4/tcp_keepalive_intvl
    backup_sysctl_once tcp_keepalive_probes /proc/sys/net/ipv4/tcp_keepalive_probes
    backup_sysctl_once tcp_mtu_probing /proc/sys/net/ipv4/tcp_mtu_probing
    backup_sysctl_once tcp_ecn /proc/sys/net/ipv4/tcp_ecn
    backup_sysctl_once tcp_slow_start_after_idle /proc/sys/net/ipv4/tcp_slow_start_after_idle

    sysctl -w \
        "net.ipv4.tcp_keepalive_time=${KA_TIME}" \
        "net.ipv4.tcp_keepalive_intvl=30" \
        "net.ipv4.tcp_keepalive_probes=4" \
        "net.ipv4.tcp_mtu_probing=1" \
        "net.ipv4.tcp_ecn=2" \
        "net.ipv4.tcp_slow_start_after_idle=0" >/dev/null 2>&1 || true
else
    restore_sysctl_if_backed_up tcp_keepalive_time /proc/sys/net/ipv4/tcp_keepalive_time
    restore_sysctl_if_backed_up tcp_keepalive_intvl /proc/sys/net/ipv4/tcp_keepalive_intvl
    restore_sysctl_if_backed_up tcp_keepalive_probes /proc/sys/net/ipv4/tcp_keepalive_probes
    restore_sysctl_if_backed_up tcp_mtu_probing /proc/sys/net/ipv4/tcp_mtu_probing
    restore_sysctl_if_backed_up tcp_ecn /proc/sys/net/ipv4/tcp_ecn
    restore_sysctl_if_backed_up tcp_slow_start_after_idle /proc/sys/net/ipv4/tcp_slow_start_after_idle
fi

# 5. ADIOS I/O scheduler (default enabled, backs up original per block device once)
ADIOS_EN="$(getprop persist.sys.nezha.io_adios_enable 2>/dev/null || true)"
[ -z "${ADIOS_EN}" ] && ADIOS_EN="1"
for sched in /sys/block/sd*/queue/scheduler; do
    [ -r "${sched}" ] && [ -w "${sched}" ] || continue
    dev_name="$(basename "$(dirname "$(dirname "${sched}")")")"
    bk="${BACKUP_DIR}/iosched_${dev_name}"
    if [ ! -f "${bk}" ]; then
        cur="$(sed -n 's/.*\[\([^]]*\)\].*/\1/p' "${sched}" 2>/dev/null)"
        [ -n "${cur}" ] && printf '%s\n' "${cur}" > "${bk}" 2>/dev/null || true
    fi
    if [ "${ADIOS_EN}" = "1" ]; then
        case " $(cat "${sched}" 2>/dev/null) " in
            *" adios "*|*" [adios] "*)
                printf 'adios\n' > "${sched}" 2>/dev/null || true
                ;;
        esac
    else
        if [ -f "${bk}" ]; then
            orig="$(cat "${bk}" 2>/dev/null | tr -d '[:space:]')"
            [ -n "${orig}" ] && printf '%s\n' "${orig}" > "${sched}" 2>/dev/null || true
        fi
    fi
done

# 6. Restore saved touch preferences (via /system_ext/bin/nezha_touchctl)
if [ -x /system_ext/bin/nezha_touchctl ]; then
    TRATE="$(getprop persist.sys.nezha.touch_rate 2>/dev/null || true)"
    case "${TRATE}" in
        auto|300|eco) /system_ext/bin/nezha_touchctl "${TRATE}" >/dev/null 2>&1 || true ;;
    esac
    TWET="$(getprop persist.sys.nezha.touch_wet 2>/dev/null || true)"
    case "${TWET}" in
        0|1) /system_ext/bin/nezha_touchctl wet "${TWET}" >/dev/null 2>&1 || true ;;
    esac
    TEDGE="$(getprop persist.sys.nezha.touch_edge 2>/dev/null || true)"
    case "${TEDGE}" in
        0|1|2|3) /system_ext/bin/nezha_touchctl edge "${TEDGE}" >/dev/null 2>&1 || true ;;
    esac
fi

# 7. Restore saved focus ring daemon ONLY if mode != off (zero resident when off)
RING_MODE="$(getprop persist.sys.nezha.ring_mode 2>/dev/null || true)"
case "${RING_MODE}" in
    volume|scroll|brightness)
        if [ -x /system_ext/bin/nezha_ringd ]; then
            pkill -x nezha_ringd >/dev/null 2>&1 || true
            nohup /system_ext/bin/nezha_ringd "${RING_MODE}" </dev/null >/dev/null 2>&1 &
        fi
        ;;
    *)
        pkill -x nezha_ringd >/dev/null 2>&1 || true
        ;;
esac

# 8. One-shot Taiwan NTP server (only when unset)
CUR_NTP="$(settings get global ntp_server 2>/dev/null || true)"
if [ -z "${CUR_NTP}" ] || [ "${CUR_NTP}" = "null" ]; then
    settings put global ntp_server clock.stdtime.gov.tw >/dev/null 2>&1 || true
fi

# 9. One-shot Linux cgroup v2 background app freezer & memory compaction (zero polling)
settings put global cached_apps_freezer enabled >/dev/null 2>&1 || true
device_config put activity_manager use_compaction true >/dev/null 2>&1 || true
device_config put activity_manager freeze_debounce_timeout 5000 >/dev/null 2>&1 || true
MAX_CACHED="$(getprop persist.sys.nezha.max_cached_procs 2>/dev/null || true)"
case "${MAX_CACHED}" in
    32|48|64) ;;
    *) MAX_CACHED="48" ;;
esac
device_config put activity_manager max_cached_processes "${MAX_CACHED}" >/dev/null 2>&1 || true

# 10. One-shot idempotent cleanup of deprecated QS tile entries (runs after sys.boot_completed=1)
CUR_TILES="$(settings get secure sysui_qs_tiles 2>/dev/null || true)"
if [ -n "${CUR_TILES}" ] && [ "${CUR_TILES}" != "null" ]; then
    CLEAN_TILES=""
    OLD_IFS="${IFS}"
    IFS=','
    for t in ${CUR_TILES}; do
        case "${t}" in
            "custom(com.nezha.control/.DcDimmingTileService)"|"custom(com.nezha.control/.BypassChargeTileService)")
                ;;
            *)
                if [ -z "${CLEAN_TILES}" ]; then
                    CLEAN_TILES="${t}"
                else
                    CLEAN_TILES="${CLEAN_TILES},${t}"
                fi
                ;;
        esac
    done
    IFS="${OLD_IFS}"
    if [ "${CLEAN_TILES}" != "${CUR_TILES}" ]; then
        settings put secure sysui_qs_tiles "${CLEAN_TILES}" >/dev/null 2>&1 || true
    fi
fi

# 11. One-shot uclamp & AOSP Smooth Feel tuning (aligned with build_tweaks.prop)
#     uclamp_smooth default = 1 (10/1/5/50); aosp_smooth=1 supersedes with 18/1/5/50 + sf=15 + no window blur + 60-120Hz floor.
UCLAMP_SMOOTH="$(getprop persist.sys.nezha.uclamp_smooth 2>/dev/null || true)"
[ -z "${UCLAMP_SMOOTH}" ] && UCLAMP_SMOOTH="1"
AOSP_SMOOTH="$(getprop persist.sys.nezha.aosp_smooth 2>/dev/null || true)"
[ -z "${AOSP_SMOOTH}" ] && AOSP_SMOOTH="0"

backup_uclamp_once() {
    local name="$1"
    local path="$2"
    local out="${BACKUP_DIR}/uclamp_${name}"
    if [ ! -f "${out}" ] && [ -r "${path}" ]; then
        cat "${path}" > "${out}" 2>/dev/null || true
    fi
}

restore_uclamp_if_backed_up() {
    local name="$1"
    local path="$2"
    local out="${BACKUP_DIR}/uclamp_${name}"
    if [ -f "${out}" ] && [ -w "${path}" ]; then
        cat "${out}" > "${path}" >/dev/null 2>&1 || true
    fi
}

write_uclamp_node() {
    local path="$1"
    local val="$2"
    if [ -w "${path}" ]; then
        printf '%s\n' "${val}" > "${path}" >/dev/null 2>&1 || true
    fi
}

if [ "${AOSP_SMOOTH}" = "1" ] || [ "${UCLAMP_SMOOTH}" = "1" ]; then
    backup_uclamp_once top_app_min /dev/cpuctl/top-app/cpu.uclamp.min
    backup_uclamp_once top_app_latency /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive
    backup_uclamp_once fg_min /dev/cpuctl/foreground/cpu.uclamp.min
    backup_uclamp_once bg_max /dev/cpuctl/background/cpu.uclamp.max

    if [ "${AOSP_SMOOTH}" = "1" ]; then
        AOSP_LTPO="$(getprop persist.sys.nezha.aosp_smooth_ltpo 2>/dev/null || true)"
        [ -z "${AOSP_LTPO}" ] && AOSP_LTPO="1"
        settings put global disable_window_blurs 1 >/dev/null 2>&1 || true
        if [ "${AOSP_LTPO}" = "1" ]; then
            write_uclamp_node /dev/cpuctl/top-app/cpu.uclamp.min 12
        else
            write_uclamp_node /dev/cpuctl/top-app/cpu.uclamp.min 18
        fi
        write_uclamp_node /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive 1
        write_uclamp_node /dev/cpuctl/foreground/cpu.uclamp.min 5
        write_uclamp_node /dev/cpuctl/background/cpu.uclamp.max 50
        if [ -w /dev/cpuctl/sf/cpu.uclamp.min ]; then
            echo 15 > /dev/cpuctl/sf/cpu.uclamp.min 2>/dev/null || true
        elif [ -w /dev/cpuctl/display/cpu.uclamp.min ]; then
            echo 15 > /dev/cpuctl/display/cpu.uclamp.min 2>/dev/null || true
        elif command -v uclampset >/dev/null 2>&1; then
            SF_PID="$(pidof surfaceflinger 2>/dev/null | awk '{print $1}')"
            [ -n "$SF_PID" ] && uclampset -p "$SF_PID" -m 150 2>/dev/null || true
        fi
        if [ "${AOSP_LTPO}" = "1" ]; then
            settings delete system min_refresh_rate >/dev/null 2>&1 || true
        else
            settings put system min_refresh_rate 60.0 >/dev/null 2>&1 || true
        fi
        settings put system peak_refresh_rate 120.0 >/dev/null 2>&1 || true
    else
        write_uclamp_node /dev/cpuctl/top-app/cpu.uclamp.min 10
        write_uclamp_node /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive 1
        write_uclamp_node /dev/cpuctl/foreground/cpu.uclamp.min 5
        write_uclamp_node /dev/cpuctl/background/cpu.uclamp.max 50
    fi
else
    restore_uclamp_if_backed_up top_app_min /dev/cpuctl/top-app/cpu.uclamp.min
    restore_uclamp_if_backed_up top_app_latency /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive
    restore_uclamp_if_backed_up fg_min /dev/cpuctl/foreground/cpu.uclamp.min
    restore_uclamp_if_backed_up bg_max /dev/cpuctl/background/cpu.uclamp.max
fi

# 12. One-shot background core UI & AOSP interaction path AOT compilation (once per build incremental)
#     Waits for sys.boot_completed=1 + 90s idle delay in a detached subshell so
#     boot time is unaffected and SLOW_BOOT_DEXOPT_KEYS remain untouched.
UI_STAMP_FILE="${BACKUP_DIR}/ui_speed_compiled.ver"
UI_CUR_VER="$(getprop ro.build.version.incremental 2>/dev/null || true)"
UI_LAST_VER=""
[ -f "${UI_STAMP_FILE}" ] && UI_LAST_VER="$(cat "${UI_STAMP_FILE}" 2>/dev/null || true)"

if [ "${NEZHA_DRY_RUN:-0}" != "1" ] && [ -n "${UI_CUR_VER}" ] && [ "${UI_CUR_VER}" != "${UI_LAST_VER}" ]; then
    (
        j=0
        while [ "$j" -lt 60 ]; do
            [ "$(getprop sys.boot_completed 2>/dev/null)" = "1" ] && break
            sleep 2
            j=$((j + 1))
        done
        sleep 90
        for ui_pkg in com.miui.home com.android.systemui com.android.settings; do
            cmd package compile -m speed -f "${ui_pkg}" >/dev/null 2>&1 || true
        done
        for aosp_pkg in \
            com.android.camera \
            com.google.android.permissioncontroller \
            com.android.permissioncontroller \
            com.google.android.inputmethod.latin \
            com.android.intentresolver \
            com.google.android.documentsui \
            com.android.documentsui; do
            cmd package compile -m speed-profile -f "${aosp_pkg}" >/dev/null 2>&1 || true
        done
        printf '%s\n' "${UI_CUR_VER}" > "${UI_STAMP_FILE}" 2>/dev/null || true
    ) </dev/null >/dev/null 2>&1 &
fi

# 13. One-shot vm.vfs_cache_pressure tuning (respects FastLaunchActivity setting; default 60)
VFS_BK="${BACKUP_DIR}/vfs_cache_pressure"
if [ ! -f "${VFS_BK}" ] && [ -r /proc/sys/vm/vfs_cache_pressure ]; then
    cat /proc/sys/vm/vfs_cache_pressure > "${VFS_BK}" 2>/dev/null || true
fi
VFS_TARGET="$(getprop persist.sys.nezha.vfs_cache_pressure 2>/dev/null || true)"
case "${VFS_TARGET}" in
    60|100) ;;
    *) VFS_TARGET="60" ;;
esac
sysctl -w "vm.vfs_cache_pressure=${VFS_TARGET}" >/dev/null 2>&1 || true

# 14. Read-only ROM speaker audio profile boot status log (never touches mixer_paths/ACDB)
SPK_PROFILE="$(getprop persist.sys.nezha.speaker_profile 2>/dev/null || true)"
[ -z "${SPK_PROFILE}" ] && SPK_PROFILE="stock"
if [ "${SPK_PROFILE}" != "stock" ]; then
    command -v log >/dev/null 2>&1 && log -t NezhaHwBoot "speaker_profile=${SPK_PROFILE}" 2>/dev/null || true
    printf '%s\n' "${SPK_PROFILE}" > "${BACKUP_DIR}/speaker_profile.state" 2>/dev/null || true
fi

# 15. One-shot near-AOSP large-RAM memory/IO smoothness & Predictive Back (zero extra drain)
#     Lowers unnecessary ZRAM thrashing (swappiness=35) and smooths UFS dirty writeback
#     while enabling Android 16/17 native Predictive Back animation.
AOSP_MEM_IO="$(getprop persist.sys.nezha.aosp_mem_io 2>/dev/null || true)"
[ -z "${AOSP_MEM_IO}" ] && AOSP_MEM_IO="1"
if [ "${AOSP_MEM_IO}" = "1" ]; then
    backup_sysctl_once vm_swappiness /proc/sys/vm/swappiness
    backup_sysctl_once vm_dirty_bg_ratio /proc/sys/vm/dirty_background_ratio
    backup_sysctl_once vm_dirty_ratio /proc/sys/vm/dirty_ratio
    backup_sysctl_once vm_dirty_writeback /proc/sys/vm/dirty_writeback_centisecs
    sysctl -w \
        "vm.swappiness=35" \
        "vm.dirty_background_ratio=5" \
        "vm.dirty_ratio=15" \
        "vm.dirty_writeback_centisecs=300" >/dev/null 2>&1 || true
    settings put global enable_back_animation 1 >/dev/null 2>&1 || true
else
    restore_sysctl_if_backed_up vm_swappiness /proc/sys/vm/swappiness
    restore_sysctl_if_backed_up vm_dirty_bg_ratio /proc/sys/vm/dirty_background_ratio
    restore_sysctl_if_backed_up vm_dirty_ratio /proc/sys/vm/dirty_ratio
    restore_sysctl_if_backed_up vm_dirty_writeback /proc/sys/vm/dirty_writeback_centisecs
fi

exit 0
