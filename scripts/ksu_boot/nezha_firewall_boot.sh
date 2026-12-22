#!/system/bin/sh
# ==============================================================================
# Nezha ROM Kitchen - One-Shot Per-App Firewall Restorer (NEZHA_FW chain)
# Installed to: /data/adb/service.d/nezha_firewall_boot.sh (chmod 0755)
#
# Runs ONCE after boot completes, applies blocked UIDs from
# Settings.Secure["nezha_fw_blocked_pkgs"] to the dedicated NEZHA_FW chain
# (iptables + ip6tables), and exits immediately (ZERO background polling).
# Never touches system bw_* chains or UIDs < 10000.
# ==============================================================================

CHAIN="NEZHA_FW"

# Wait briefly (bounded) until Android settings service is ready
i=0
while [ "$i" -lt 30 ]; do
    [ "$(getprop sys.boot_completed)" = "1" ] && break
    sleep 1
    i=$((i + 1))
done

# Always ensure clean custom chain without touching system bw_* rules
for IPT in iptables ip6tables; do
    command -v "$IPT" >/dev/null 2>&1 || continue
    "$IPT" -N "$CHAIN" 2>/dev/null || true
    "$IPT" -F "$CHAIN" 2>/dev/null || true
    if ! "$IPT" -C OUTPUT -j "$CHAIN" 2>/dev/null; then
        "$IPT" -I OUTPUT 1 -j "$CHAIN" 2>/dev/null || true
    fi
done

BLOCKED="$(settings get secure nezha_fw_blocked_pkgs 2>/dev/null | tr -d '\r\n')"
[ -z "$BLOCKED" ] && exit 0
[ "$BLOCKED" = "null" ] && exit 0

OLD_IFS="$IFS"
IFS=','
for pkg in $BLOCKED; do
    IFS="$OLD_IFS"
    pkg="$(printf '%s' "$pkg" | tr -d ' \t')"
    case "$pkg" in
        ""|com.android.phone|com.android.systemui|com.google.android.gms|com.nezha.control)
            IFS=','
            continue
            ;;
    esac
    # Resolve UID from /data/system/packages.list or pm list packages -U
    uid=""
    if [ -r /data/system/packages.list ]; then
        uid="$(awk -v p="$pkg" '$1==p {print $2; exit}' /data/system/packages.list 2>/dev/null)"
    fi
    if [ -z "$uid" ]; then
        uid="$(pm list packages -U "$pkg" 2>/dev/null | awk -F'uid:' -v p="package:$pkg " 'index($0,p)==1 {print $2; exit}' | tr -d ' \r\n')"
    fi
    case "$uid" in
        ''|*[!0-9]*)
            IFS=','
            continue
            ;;
    esac
    # Hard guardrail: NEVER block system/core UIDs (< 10000)
    if [ "$uid" -lt 10000 ]; then
        IFS=','
        continue
    fi
    for IPT in iptables ip6tables; do
        command -v "$IPT" >/dev/null 2>&1 || continue
        "$IPT" -A "$CHAIN" -m owner --uid-owner "$uid" -j REJECT 2>/dev/null || true
    done
    IFS=','
done
IFS="$OLD_IFS"
exit 0
