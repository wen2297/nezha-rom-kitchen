#!/usr/bin/env bash
# ==============================================================================
# Nezha ROM Kitchen - Deploy NezhaControl (Normal System App) & Root Helper
#
# 1. Installs NezhaControl.apk into system_ext/app/NezhaControl/NezhaControl.apk
#    (fallback: system/system/app or system/app) with 0755/0644 permissions.
# 2. Removes any legacy privapp-permissions-nezha.xml and priv-app/NezhaControl
#    to avoid Android 17 privapp whitelist / AVB boot blackscreen issues.
# 3. Generates executable system_ext/bin/nezha_control_helper (0755) providing:
#    - Xiaomi 17 Surge MCA bypass charging toggle via
#      /sys/class/xm_power/charger/charge_interface/charge_enable
#      (0 = enable bypass / pause charging, 1 = restore charging)
#    - Root safe app freezer:
#      pm disable-user --user 0 <pkg> (freeze) / pm enable <pkg> (unfreeze)
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

EXTRACTED_DIR=""
APK_PATH="${REPO_ROOT}/extras/apks/NezhaControl.apk"

usage() {
    cat << 'EOF'
Usage: scripts/setup_nezha_control.sh --extracted-dir <dir> [--apk <NezhaControl.apk>]

Options:
  --extracted-dir <dir>   Path to unpacked ROM partitions root (containing system_ext/ or system/)
  --apk <path>            Path to signed NezhaControl.apk (default: extras/apks/NezhaControl.apk)
  -h, --help              Show this help
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --extracted-dir) EXTRACTED_DIR="$2"; shift 2 ;;
        --apk)           APK_PATH="$2"; shift 2 ;;
        -h|--help)       usage; exit 0 ;;
        *)
            if [[ -z "${EXTRACTED_DIR}" ]]; then
                EXTRACTED_DIR="$1"
                shift
            else
                echo "[ERROR] Unknown argument: $1" >&2
                usage
                exit 1
            fi
            ;;
    esac
done

if [[ -z "${EXTRACTED_DIR}" || ! -d "${EXTRACTED_DIR}" ]]; then
    echo "[ERROR] --extracted-dir is required and must be an existing directory: ${EXTRACTED_DIR}" >&2
    exit 1
fi

if [[ ! -f "${APK_PATH}" ]]; then
    echo "[ERROR] NezhaControl.apk not found: ${APK_PATH}" >&2
    exit 1
fi

# Determine target partition base (prefer system_ext, fallback to system/system or system)
if [[ -d "${EXTRACTED_DIR}/system_ext" ]]; then
    APP_TARGET_BASE="${EXTRACTED_DIR}/system_ext"
elif [[ -d "${EXTRACTED_DIR}/system/system" ]]; then
    APP_TARGET_BASE="${EXTRACTED_DIR}/system/system"
else
    APP_TARGET_BASE="${EXTRACTED_DIR}/system"
fi

# 1. Remove any stale/legacy privapp-permissions-nezha.xml and priv-app/NezhaControl
for base in "${EXTRACTED_DIR}/system_ext" "${EXTRACTED_DIR}/system/system" "${EXTRACTED_DIR}/system"; do
    [[ ! -d "${base}" ]] && continue
    if [[ -f "${base}/etc/permissions/privapp-permissions-nezha.xml" ]]; then
        rm -f "${base}/etc/permissions/privapp-permissions-nezha.xml"
        echo "[nezha-ctrl] Removed legacy ${base#${EXTRACTED_DIR}/}/etc/permissions/privapp-permissions-nezha.xml"
    fi
    if [[ -d "${base}/priv-app/NezhaControl" ]]; then
        rm -rf "${base}/priv-app/NezhaControl"
        echo "[nezha-ctrl] Removed legacy ${base#${EXTRACTED_DIR}/}/priv-app/NezhaControl/"
    fi
done

# 2. Deploy NezhaControl.apk as normal system app (system_ext/app/NezhaControl/)
install -d -m 0755 "${APP_TARGET_BASE}/app/NezhaControl"
install -m 0644 "${APK_PATH}" "${APP_TARGET_BASE}/app/NezhaControl/NezhaControl.apk"
echo "[nezha-ctrl] Installed NezhaControl.apk -> ${APP_TARGET_BASE#${EXTRACTED_DIR}/}/app/NezhaControl/NezhaControl.apk"

# 3. Generate executable Shell Helper at system_ext/bin/nezha_control_helper
install -d -m 0755 "${APP_TARGET_BASE}/bin"
HELPER_PATH="${APP_TARGET_BASE}/bin/nezha_control_helper"

cat > "${HELPER_PATH}" << 'HELPER_EOF'
#!/system/bin/sh
# ==============================================================================
# nezha_control_helper - Xiaomi 17 Ultra (nezha) Root Helper
#   1. Surge MCA hardware bypass charging toggle
#      (/sys/class/xm_power/charger/charge_interface/charge_enable: 0=bypass, 1=charge)
#   2. Root safe app freezer
#      (pm disable-user --user 0 <pkg> / pm enable <pkg>)
# ==============================================================================

MCA_NODE="/sys/class/xm_power/charger/charge_interface/charge_enable"
SMART_NIGHT_NODE="/sys/class/xm_power/charger/smart_charge/smart_night"

usage() {
    cat << 'EOF'
Usage: nezha_control_helper <command> [args]

Commands:
  bypass <0|1|on|off>   Toggle Xiaomi 17 Surge MCA bypass charging
                        (0 / on  = enable bypass / pause charging)
                        (1 / off = restore normal charging)
  freeze <pkg>          Safely freeze package (pm disable-user --user 0 <pkg>)
  unfreeze <pkg>        Restore frozen package (pm enable <pkg>)
  list-frozen           List disabled packages (pm list packages -d)
  qdisc <cake|fq|fq_codel>  Switch active default-route tc qdisc (never touches IMS)
  uclamp-tier <0|1|2>   Apply adaptive uclamp tier (0=full, 1=cool, 2=protect/restore)
  status                Show charger node availability and current state
EOF
}

validate_pkg() {
    case "$1" in
        ""|*[!A-Za-z0-9._-]*)
            echo "[nezha_control_helper] Invalid package name: $1" >&2
            return 1
            ;;
    esac
    return 0
}

cmd_bypass() {
    local mode="$1"
    local val=""
    case "${mode}" in
        0|on|ON|bypass|enable)
            val="0"
            ;;
        1|off|OFF|resume|disable)
            val="1"
            ;;
        *)
            echo "[nezha_control_helper] Invalid bypass mode: ${mode} (expected 0|1|on|off)" >&2
            return 1
            ;;
    esac

    if [ -e "${MCA_NODE}" ]; then
        if printf '%s' "bypass all ${val}" > "${MCA_NODE}" 2>/dev/null || printf '%s' "${val}" > "${MCA_NODE}" 2>/dev/null; then
            if [ "${val}" = "0" ]; then
                setprop persist.sys.nezha.bypass_charge 1 2>/dev/null || true
                echo "[OK] Surge MCA bypass enabled (charge_enable=0)"
            else
                setprop persist.sys.nezha.bypass_charge 0 2>/dev/null || true
                echo "[OK] Surge MCA normal charging restored (charge_enable=1)"
            fi
            return 0
        fi
    fi

    if [ -e "${SMART_NIGHT_NODE}" ]; then
        if [ "${val}" = "0" ]; then
            printf '%s' "1" > "${SMART_NIGHT_NODE}" 2>/dev/null && {
                setprop persist.sys.nezha.bypass_charge 1 2>/dev/null || true
                echo "[OK] Fallback smart_night pause enabled (smart_night=1)"
                return 0
            }
        else
            printf '%s' "0" > "${SMART_NIGHT_NODE}" 2>/dev/null && {
                setprop persist.sys.nezha.bypass_charge 0 2>/dev/null || true
                echo "[OK] Fallback smart_night charging restored (smart_night=0)"
                return 0
            }
        fi
    fi

    echo "[ERROR] No writable Surge MCA or smart_night charger node found." >&2
    return 1
}

cmd_qdisc() {
    local mode="$1"
    case "${mode}" in
        cake|fq|fq_codel) ;;
        *)
            echo "[nezha_control_helper] Invalid qdisc mode: ${mode} (expected cake|fq|fq_codel)" >&2
            return 1
            ;;
    esac

    setprop persist.sys.nezha.net_qdisc "${mode}" 2>/dev/null || true
    local applied="${mode}"
    local iface=""
    iface="$(ip route get 1.1.1.1 2>/dev/null | awk '{for(i=1;i<=NF;i++) if($i=="dev"){print $(i+1); exit}}')"
    if [ -n "${iface}" ] && command -v tc >/dev/null 2>&1; then
        case "${mode}" in
            cake)
                if tc qdisc replace dev "${iface}" root cake besteffort nat 2>/dev/null; then
                    applied="cake"
                elif tc qdisc replace dev "${iface}" root fq 2>/dev/null; then
                    applied="fq"
                elif tc qdisc replace dev "${iface}" root fq_codel 2>/dev/null; then
                    applied="fq_codel"
                fi
                ;;
            fq)
                if tc qdisc replace dev "${iface}" root fq 2>/dev/null; then
                    applied="fq"
                elif tc qdisc replace dev "${iface}" root fq_codel 2>/dev/null; then
                    applied="fq_codel"
                fi
                ;;
            fq_codel)
                if tc qdisc replace dev "${iface}" root fq_codel 2>/dev/null; then
                    applied="fq_codel"
                elif tc qdisc replace dev "${iface}" root fq 2>/dev/null; then
                    applied="fq"
                fi
                ;;
        esac
    fi
    if [ -w /proc/sys/net/core/default_qdisc ]; then
        printf '%s\n' "${applied}" > /proc/sys/net/core/default_qdisc 2>/dev/null || true
    fi
    echo "[OK] qdisc=${applied} iface=${iface:-none}"
    return 0
}

cmd_uclamp_tier() {
    local tier="$1"
    local bk_dir="/data/adb/nezha_hw_backup"
    case "${tier}" in
        0)
            [ -w /dev/cpuctl/top-app/cpu.uclamp.min ] && printf '10\n' > /dev/cpuctl/top-app/cpu.uclamp.min 2>/dev/null || true
            [ -w /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive ] && printf '1\n' > /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive 2>/dev/null || true
            [ -w /dev/cpuctl/foreground/cpu.uclamp.min ] && printf '5\n' > /dev/cpuctl/foreground/cpu.uclamp.min 2>/dev/null || true
            [ -w /dev/cpuctl/background/cpu.uclamp.max ] && printf '50\n' > /dev/cpuctl/background/cpu.uclamp.max 2>/dev/null || true
            ;;
        1)
            [ -w /dev/cpuctl/top-app/cpu.uclamp.min ] && printf '5\n' > /dev/cpuctl/top-app/cpu.uclamp.min 2>/dev/null || true
            [ -w /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive ] && printf '1\n' > /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive 2>/dev/null || true
            [ -w /dev/cpuctl/foreground/cpu.uclamp.min ] && printf '3\n' > /dev/cpuctl/foreground/cpu.uclamp.min 2>/dev/null || true
            [ -w /dev/cpuctl/background/cpu.uclamp.max ] && printf '50\n' > /dev/cpuctl/background/cpu.uclamp.max 2>/dev/null || true
            ;;
        2)
            [ -f "${bk_dir}/uclamp_top_app_min" ] && [ -w /dev/cpuctl/top-app/cpu.uclamp.min ] && cat "${bk_dir}/uclamp_top_app_min" > /dev/cpuctl/top-app/cpu.uclamp.min 2>/dev/null || true
            [ -f "${bk_dir}/uclamp_top_app_latency" ] && [ -w /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive ] && cat "${bk_dir}/uclamp_top_app_latency" > /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive 2>/dev/null || true
            [ -f "${bk_dir}/uclamp_fg_min" ] && [ -w /dev/cpuctl/foreground/cpu.uclamp.min ] && cat "${bk_dir}/uclamp_fg_min" > /dev/cpuctl/foreground/cpu.uclamp.min 2>/dev/null || true
            [ -f "${bk_dir}/uclamp_bg_max" ] && [ -w /dev/cpuctl/background/cpu.uclamp.max ] && cat "${bk_dir}/uclamp_bg_max" > /dev/cpuctl/background/cpu.uclamp.max 2>/dev/null || true
            ;;
        *)
            echo "[nezha_control_helper] Invalid uclamp tier: ${tier} (expected 0|1|2)" >&2
            return 1
            ;;
    esac
    echo "[OK] uclamp_tier=${tier}"
    return 0
}

cmd_keybox_install() {
    local src="$1"
    local dst="/data/system/nezha_keybox.xml"
    local bak="/data/system/nezha_keybox.xml.bak"
    if [ ! -s "${src}" ]; then
        echo "[nezha_control_helper] Missing source keybox file: ${src}" >&2
        return 1
    fi
    mkdir -p /data/system
    if [ -s "${dst}" ]; then
        cp -f "${dst}" "${bak}" 2>/dev/null || true
    fi
    cp -f "${src}" "${dst}" || return 1
    chmod 0644 "${dst}"
    chown system:system "${dst}" 2>/dev/null || true
    restorecon "${dst}" 2>/dev/null || true
    local b64=""
    b64="$(base64 "${dst}" 2>/dev/null | tr -d '\r\n')"
    if [ -n "${b64}" ]; then
        settings put secure nezha_keybox_xml "${b64}" 2>/dev/null || true
        settings put secure nezha_keybox_mtime "$(date '+%Y-%m-%d %H:%M:%S')" 2>/dev/null || true
    fi
    setprop persist.sys.nezha.keybox_enable 1 2>/dev/null || true
    am force-stop com.google.android.gms.unstable 2>/dev/null || true
    echo "[OK] keybox installed to ${dst} (0644) and synced to Settings.Secure"
    return 0
}

cmd_keybox_remove() {
    setprop persist.sys.nezha.keybox_enable 0 2>/dev/null || true
    settings delete secure nezha_keybox_xml 2>/dev/null || true
    settings delete secure nezha_keybox_mtime 2>/dev/null || true
    rm -f /data/system/nezha_keybox.xml
    am force-stop com.google.android.gms.unstable 2>/dev/null || true
    echo "[OK] keybox removed"
    return 0
}

cmd_freeze() {
    local pkg="$1"
    validate_pkg "${pkg}" || return 1
    pm disable-user --user 0 "${pkg}"
}

cmd_unfreeze() {
    local pkg="$1"
    validate_pkg "${pkg}" || return 1
    pm enable "${pkg}"
}

cmd_status() {
    echo "MCA_NODE=${MCA_NODE} (exists=$([ -e "${MCA_NODE}" ] && echo yes || echo no))"
    echo "SMART_NIGHT_NODE=${SMART_NIGHT_NODE} (exists=$([ -e "${SMART_NIGHT_NODE}" ] && echo yes || echo no))"
    echo "persist.sys.nezha.bypass_charge=$(getprop persist.sys.nezha.bypass_charge)"
    echo "persist.sys.nezha.net_qdisc=$(getprop persist.sys.nezha.net_qdisc)"
    echo "persist.sys.nezha.active_scene=$(getprop persist.sys.nezha.active_scene)"
    echo "keybox_exists=$([ -s /data/system/nezha_keybox.xml ] && echo yes || echo no)"
    echo "battery_capacity=$(cat /sys/class/power_supply/battery/capacity 2>/dev/null || echo unknown)"
    echo "battery_status=$(cat /sys/class/power_supply/battery/status 2>/dev/null || echo unknown)"
}

case "${1:-}" in
    bypass)
        [ $# -lt 2 ] && { usage; exit 1; }
        cmd_bypass "$2"
        ;;
    qdisc)
        [ $# -lt 2 ] && { usage; exit 1; }
        cmd_qdisc "$2"
        ;;
    uclamp-tier)
        [ $# -lt 2 ] && { usage; exit 1; }
        cmd_uclamp_tier "$2"
        ;;
    keybox-install)
        [ $# -lt 2 ] && { usage; exit 1; }
        cmd_keybox_install "$2"
        ;;
    keybox-remove)
        cmd_keybox_remove
        ;;
    freeze)
        [ $# -lt 2 ] && { usage; exit 1; }
        cmd_freeze "$2"
        ;;
    unfreeze)
        [ $# -lt 2 ] && { usage; exit 1; }
        cmd_unfreeze "$2"
        ;;
    list-frozen)
        pm list packages -d
        ;;
    status)
        cmd_status
        ;;
    -h|--help|"")
        usage
        ;;
    *)
        echo "[nezha_control_helper] Unknown command: $1" >&2
        usage
        exit 1
        ;;
esac
HELPER_EOF

chmod 0755 "${HELPER_PATH}"
echo "[nezha-ctrl] Generated executable helper -> ${HELPER_PATH#${EXTRACTED_DIR}/}"

# 4. Compile & install static ARM64 native helpers (nezha_touchctl & nezha_ringd)
CC_ARM64="$(command -v aarch64-linux-gnu-gcc || true)"
for tool_name in nezha_touchctl nezha_ringd; do
    src_c="${REPO_ROOT}/tools/${tool_name}.c"
    prebuilt_bin="${REPO_ROOT}/tools/${tool_name}"
    dst_bin="${APP_TARGET_BASE}/bin/${tool_name}"
    if [[ -f "${src_c}" && -n "${CC_ARM64}" ]]; then
        "${CC_ARM64}" -static -Os -Wall -Wextra -Werror -s -o "${dst_bin}" "${src_c}"
        chmod 0755 "${dst_bin}"
        echo "[nezha-ctrl] Compiled & installed ${tool_name} -> ${dst_bin#${EXTRACTED_DIR}/} (0755)"
    elif [[ -f "${prebuilt_bin}" ]]; then
        install -m 0755 "${prebuilt_bin}" "${dst_bin}"
        echo "[nezha-ctrl] Installed prebuilt ${tool_name} -> ${dst_bin#${EXTRACTED_DIR}/} (0755)"
    elif [[ -f "${src_c}" ]]; then
        echo "[nezha-ctrl] [ERROR] aarch64-linux-gnu-gcc not found and no prebuilt ${tool_name} exists!" >&2
        echo "[nezha-ctrl] [ERROR] Please install it via: sudo apt update && sudo apt install -y gcc-aarch64-linux-gnu" >&2
        exit 1
    fi
done

# 5. Bundle the 5 one-shot KSU boot scripts inside system_ext/etc/nezha/ksu_boot/
#    so NezhaControl automatically self-installs/updates /data/adb/{post-fs-data.d,service.d}
#    on first Root grant without needing a PC ADB script after clean flash.
KSU_BOOT_SRC_DIR="${REPO_ROOT}/scripts/ksu_boot"
KSU_BOOT_DST_DIR="${APP_TARGET_BASE}/etc/nezha/ksu_boot"
if [[ -d "${KSU_BOOT_SRC_DIR}" ]]; then
    install -d -m 0755 "${APP_TARGET_BASE}/etc/nezha" "${KSU_BOOT_DST_DIR}"
    for kb_script in \
        nezha_zram_early.sh \
        nezha_upgrade_cleaner.sh \
        nezha_hw_boot.sh \
        nezha_firewall_boot.sh \
        nezha_tw_tweaks_boot.sh; do
        if [[ -f "${KSU_BOOT_SRC_DIR}/${kb_script}" ]]; then
            install -m 0644 "${KSU_BOOT_SRC_DIR}/${kb_script}" "${KSU_BOOT_DST_DIR}/${kb_script}"
        fi
    done
    echo "[nezha-ctrl] Bundled built-in KSU boot scripts -> ${KSU_BOOT_DST_DIR#${EXTRACTED_DIR}/} (0644)"
fi

# 6. Deploy safe Pixel Experience sysconfig XML (omits static PIXEL_2017..2027_EXPERIENCE
#    so Google Photos Pixel XL dynamic hasSystemFeature hook is never disrupted).
PIXEL_XML_SRC="${REPO_ROOT}/config/nezha_pixel_experience.xml"
if [[ -f "${PIXEL_XML_SRC}" ]]; then
    if [[ -d "${EXTRACTED_DIR}/product" ]]; then
        PIXEL_SYSCONFIG_DIR="${EXTRACTED_DIR}/product/etc/sysconfig"
    else
        PIXEL_SYSCONFIG_DIR="${APP_TARGET_BASE}/etc/sysconfig"
    fi
    install -d -m 0755 "${PIXEL_SYSCONFIG_DIR}"
    install -m 0644 "${PIXEL_XML_SRC}" "${PIXEL_SYSCONFIG_DIR}/nezha_pixel_experience.xml"
    echo "[nezha-ctrl] Installed safe sysconfig -> ${PIXEL_SYSCONFIG_DIR#${EXTRACTED_DIR}/}/nezha_pixel_experience.xml (0644)"
fi
