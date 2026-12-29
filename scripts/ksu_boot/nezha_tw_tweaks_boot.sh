#!/system/bin/sh
# ==============================================================================
# Nezha ROM Kitchen - One-Shot Taiwan Region Tweaks (NTP server)
# Installed to: /data/adb/service.d/nezha_tw_tweaks_boot.sh (chmod 0755)
#
# Sets Taiwan National Standard Time NTP server once if unset, then exits.
# Zero background polling.
# ==============================================================================

# Fast-path: exit immediately if NTP is already configured (e.g. by nezha_hw_boot.sh)
CUR_NTP="$(settings get global ntp_server 2>/dev/null | tr -d '\r\n')"
if [ -n "$CUR_NTP" ] && [ "$CUR_NTP" != "null" ]; then
    exit 0
fi

i=0
while [ "$i" -lt 15 ]; do
    [ "$(getprop sys.boot_completed)" = "1" ] && break
    sleep 1
    i=$((i + 1))
done

CUR_NTP="$(settings get global ntp_server 2>/dev/null | tr -d '\r\n')"
if [ -z "$CUR_NTP" ] || [ "$CUR_NTP" = "null" ]; then
    settings put global ntp_server clock.stdtime.gov.tw 2>/dev/null || true
fi
exit 0
