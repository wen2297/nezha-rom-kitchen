package com.nezha.control;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

import java.util.Locale;

/**
 * Xiaomi 17 Ultra (nezha / SM8850) Surge MCA hardware bypass charging,
 * 2%-hysteresis charge limit daemon with USB unplug watchdog, and Root
 * battery telemetry reader.
 */
public final class BatteryChargeHelper {

    public enum ChargeNodeKind {
        SURGE_MCA,
        SMART_NIGHT,
        NONE
    }

    public static final class BatteryStats {
        public final int level;
        public final float tempC;
        public final float currentMa;
        public final float watts;
        public final int cycleCount;
        public final boolean charging;
        public final String statusText;

        public BatteryStats(int level, float tempC, float currentMa, float watts,
                            int cycleCount, boolean charging, String statusText) {
            this.level = level;
            this.tempC = tempC;
            this.currentMa = currentMa;
            this.watts = watts;
            this.cycleCount = cycleCount;
            this.charging = charging;
            this.statusText = statusText;
        }
    }

    public static final String NODE_MCA_CHARGE_ENABLE =
            "/sys/class/xm_power/charger/charge_interface/charge_enable";
    public static final String NODE_SMART_NIGHT =
            "/sys/class/xm_power/charger/smart_charge/smart_night";

    private static final String CHARGE_DAEMON_PATH = "/data/adb/service.d/nezha_charge_limit.sh";
    private static final String CHARGE_PID_PATH = "/data/adb/nezha_charge_limit.pid";

    private BatteryChargeHelper() {
    }

    /**
     * Probe Xiaomi 17 Surge MCA hardware bypass node first, then smart_night fallback.
     * Returns NONE if neither node exists (UI should hide hardware bypass controls safely).
     */
    public static ChargeNodeKind probeChargeNode() {
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(
                "if [ -e " + NODE_MCA_CHARGE_ENABLE + " ]; then echo MCA; "
                        + "elif [ -e " + NODE_SMART_NIGHT + " ]; then echo SMART_NIGHT; "
                        + "else echo NONE; fi"
        );
        if (!res.ok) {
            return ChargeNodeKind.NONE;
        }
        String out = res.stdout.trim();
        if ("MCA".equals(out)) return ChargeNodeKind.SURGE_MCA;
        if ("SMART_NIGHT".equals(out)) return ChargeNodeKind.SMART_NIGHT;
        return ChargeNodeKind.NONE;
    }

    public static String describeNode(ChargeNodeKind kind) {
        switch (kind) {
            case SURGE_MCA:
                return "Surge MCA 真硬體旁路 (charge_enable)";
            case SMART_NIGHT:
                return "Xiaomi Smart Night 備援節點 (smart_night)";
            default:
                return "未偵測到相容硬體旁路節點";
        }
    }

    public static BatteryStats readStats(Context ctx) {
        int level = -1;
        float tempC = 0f;
        float voltageV = 4.0f;
        float currentMa = 0f;
        boolean charging = false;
        int cycles = -1;
        String statusText = "未知";

        // 1. Base values from Android sticky broadcast (works even without Root)
        try {
            Intent intent = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (intent != null) {
                level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
                tempC = tempTenths / 10.0f;
                int mv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 4000);
                if (mv > 100000) mv = mv / 1000;
                voltageV = mv / 1000.0f;
                int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                charging = (status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL);
                if (status == BatteryManager.BATTERY_STATUS_CHARGING) statusText = "充電中";
                else if (status == BatteryManager.BATTERY_STATUS_FULL) statusText = "已充滿";
                else if (status == BatteryManager.BATTERY_STATUS_NOT_CHARGING) statusText = "停止充電 / 旁路";
                else if (status == BatteryManager.BATTERY_STATUS_DISCHARGING) statusText = "放電中";
                cycles = intent.getIntExtra("android.os.extra.CYCLE_COUNT", -1);
            }
        } catch (Throwable ignored) {
        }

        // 2. High-precision sysfs telemetry via Root (/sys/class/power_supply/battery/*)
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(
                "echo \"CAP=$(cat /sys/class/power_supply/battery/capacity 2>/dev/null)\"\n"
                        + "echo \"CYC=$(cat /sys/class/power_supply/battery/cycle_count 2>/dev/null)\"\n"
                        + "echo \"CUR=$(cat /sys/class/power_supply/battery/current_now 2>/dev/null)\"\n"
                        + "echo \"TMP=$(cat /sys/class/power_supply/battery/temp 2>/dev/null)\"\n"
                        + "echo \"VLT=$(cat /sys/class/power_supply/battery/voltage_now 2>/dev/null)\"\n"
                        + "echo \"STS=$(cat /sys/class/power_supply/battery/status 2>/dev/null)\"\n"
        );
        if (res.ok && res.stdout != null) {
            for (String line : res.stdout.split("\n")) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                if (v.isEmpty()) continue;
                try {
                    if ("CAP".equals(k)) {
                        level = Integer.parseInt(v);
                    } else if ("CYC".equals(k)) {
                        cycles = Integer.parseInt(v);
                    } else if ("CUR".equals(k)) {
                        long rawCur = Long.parseLong(v);
                        // GKI 6.12 power_supply current_now is strictly in uA -> convert to mA
                        currentMa = rawCur / 1000.0f;
                    } else if ("TMP".equals(k)) {
                        tempC = Integer.parseInt(v) / 10.0f;
                    } else if ("VLT".equals(k)) {
                        long rawV = Long.parseLong(v);
                        voltageV = rawV > 100000 ? (rawV / 1_000_000.0f) : (rawV / 1000.0f);
                    } else if ("STS".equals(k)) {
                        if ("Charging".equalsIgnoreCase(v)) {
                            charging = true;
                            statusText = "充電中";
                        } else if ("Full".equalsIgnoreCase(v)) {
                            charging = true;
                            statusText = "已充滿";
                        } else if ("Not charging".equalsIgnoreCase(v)) {
                            charging = false;
                            statusText = "停止充電 / 旁路";
                        } else if ("Discharging".equalsIgnoreCase(v)) {
                            charging = false;
                            statusText = "放電中";
                        }
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }

        if (currentMa == 0f) {
            try {
                BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
                if (bm != null) {
                    int ua = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                    if (ua != Integer.MIN_VALUE && ua != 0) {
                        // GKI 6.12 BATTERY_PROPERTY_CURRENT_NOW is in uA -> convert to mA
                        currentMa = ua / 1000.0f;
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        float rawW = voltageV * Math.abs(currentMa / 1000.0f);
        float watts = charging ? rawW : -rawW;
        return new BatteryStats(level, tempC, currentMa, watts, cycles, charging, statusText);
    }

    public static String formatWatts(float watts) {
        if (Math.abs(watts) < 0.05f) return "0.0W";
        return String.format(Locale.US, "%+.1fW", watts);
    }

    /**
     * Enable/disable pure hardware bypass charging.
     * Primary: write "bypass all 0" (bypass ON) / "bypass all 1" (restore fast charge) to Surge MCA charge_enable.
     * Fallback: write "1" (stop charge) / "0" (resume) to smart_night.
     */
    public static boolean setBypassCharging(boolean enable) {
        String mcaVal = enable ? "bypass all 0" : "bypass all 1";
        String snVal = enable ? "1" : "0";
        String propVal = enable ? "1" : "0";
        String script =
                "APPLIED=0\n"
                        + "if [ -e " + NODE_MCA_CHARGE_ENABLE + " ]; then\n"
                        + "  printf '%s' '" + mcaVal + "' > " + NODE_MCA_CHARGE_ENABLE + " && APPLIED=1\n"
                        + "elif [ -e " + NODE_SMART_NIGHT + " ]; then\n"
                        + "  printf '%s' '" + snVal + "' > " + NODE_SMART_NIGHT + " && APPLIED=1\n"
                        + "fi\n"
                        + "setprop " + NezhaProps.PROP_BYPASS_CHARGE + " " + propVal + "\n"
                        + "[ $APPLIED -eq 1 ]\n";
        return PrivilegedHelper.execRoot(script).ok;
    }

    /**
     * Write hardware pause/resume directly without altering persist.sys.nezha.bypass_charge
     * (used by BatteryWatchdogService for 2% hysteresis charge-limit control).
     */
    public static boolean applyChargePauseRaw(boolean pause) {
        String mcaVal = pause ? "bypass all 0" : "bypass all 1";
        String snVal = pause ? "1" : "0";
        String script =
                "APPLIED=0\n"
                        + "if [ -e " + NODE_MCA_CHARGE_ENABLE + " ]; then\n"
                        + "  printf '%s' '" + mcaVal + "' > " + NODE_MCA_CHARGE_ENABLE + " && APPLIED=1\n"
                        + "elif [ -e " + NODE_SMART_NIGHT + " ]; then\n"
                        + "  printf '%s' '" + snVal + "' > " + NODE_SMART_NIGHT + " && APPLIED=1\n"
                        + "fi\n"
                        + "[ $APPLIED -eq 1 ]\n";
        return PrivilegedHelper.execRoot(script).ok;
    }

    /**
     * USB Unplug Watchdog action: immediately release any bypass/stop-charge vote
     * so the next charger plug-in always charges normally.
     */
    public static void releaseChargingVoteOnUnplug() {
        String script =
                "if [ -e " + NODE_MCA_CHARGE_ENABLE + " ]; then\n"
                        + "  printf '%s' 'bypass all 1' > " + NODE_MCA_CHARGE_ENABLE + " 2>/dev/null || true\n"
                        + "fi\n"
                        + "if [ -e " + NODE_SMART_NIGHT + " ]; then\n"
                        + "  printf '%s' '0' > " + NODE_SMART_NIGHT + " 2>/dev/null || true\n"
                        + "fi\n"
                        + "setprop " + NezhaProps.PROP_BYPASS_CHARGE + " 0 2>/dev/null || true\n";
        PrivilegedHelper.execRoot(script);
    }

    /**
     * Configure charge limit (0 = off, 80 / 85 / 90) with 2% hysteresis
     * (stop at limit%, resume at limit-2%) and USB unplug watchdog.
     */
    public static boolean setChargeLimit(int percent) {
        String stopOldDaemon =
                "if [ -f " + CHARGE_PID_PATH + " ]; then\n"
                        + "  OLD_PID=$(cat " + CHARGE_PID_PATH + " 2>/dev/null)\n"
                        + "  [ -n \"$OLD_PID\" ] && kill \"$OLD_PID\" 2>/dev/null || true\n"
                        + "  rm -f " + CHARGE_PID_PATH + "\n"
                        + "fi\n"
                        + "pkill -f '[n]ezha_charge_limit.sh' 2>/dev/null || true\n";

        StringBuilder cmd = new StringBuilder();
        cmd.append("setprop ").append(NezhaProps.PROP_CHARGE_LIMIT).append(' ').append(percent).append('\n');
        if (percent <= 0) {
            cmd.append("rm -f ").append(CHARGE_DAEMON_PATH).append('\n');
            cmd.append(stopOldDaemon);
            cmd.append("[ -e ").append(NODE_MCA_CHARGE_ENABLE)
                    .append(" ] && printf '%s' 'bypass all 1' > ").append(NODE_MCA_CHARGE_ENABLE).append(" 2>/dev/null || true\n");
            cmd.append("[ -e ").append(NODE_SMART_NIGHT)
                    .append(" ] && printf '%s' '0' > ").append(NODE_SMART_NIGHT).append(" 2>/dev/null || true\n");
            return PrivilegedHelper.execRoot(cmd.toString()).ok;
        }

        String daemonBody =
                "#!/system/bin/sh\n"
                        + "echo $$ > " + CHARGE_PID_PATH + "\n"
                        + "MCA_NODE=\"" + NODE_MCA_CHARGE_ENABLE + "\"\n"
                        + "SN_NODE=\"" + NODE_SMART_NIGHT + "\"\n"
                        + "stop_charge() {\n"
                        + "  if [ -e \"$MCA_NODE\" ]; then\n"
                        + "    printf '%s' 'bypass all 0' > \"$MCA_NODE\" 2>/dev/null\n"
                        + "  elif [ -e \"$SN_NODE\" ]; then\n"
                        + "    printf '%s' '1' > \"$SN_NODE\" 2>/dev/null\n"
                        + "  fi\n"
                        + "}\n"
                        + "resume_charge() {\n"
                        + "  if [ -e \"$MCA_NODE\" ]; then\n"
                        + "    printf '%s' 'bypass all 1' > \"$MCA_NODE\" 2>/dev/null\n"
                        + "  elif [ -e \"$SN_NODE\" ]; then\n"
                        + "    printf '%s' '0' > \"$SN_NODE\" 2>/dev/null\n"
                        + "  fi\n"
                        + "}\n"
                        + "is_usb_online() {\n"
                        + "  for p in /sys/class/power_supply/usb/online /sys/class/power_supply/ac/online /sys/class/power_supply/wireless/online; do\n"
                        + "    if [ -r \"$p\" ] && [ \"$(cat \"$p\" 2>/dev/null)\" = \"1\" ]; then\n"
                        + "      return 0\n"
                        + "    fi\n"
                        + "  done\n"
                        + "  return 1\n"
                        + "}\n"
                        + "[ ! -e \"$MCA_NODE\" ] && [ ! -e \"$SN_NODE\" ] && exit 0\n"
                        + "WAS_ONLINE=0\n"
                        + "while true; do\n"
                        + "  LIM=$(getprop persist.sys.nezha.charge_limit)\n"
                        + "  BYP=$(getprop persist.sys.nezha.bypass_charge)\n"
                        + "  if is_usb_online; then\n"
                        + "    WAS_ONLINE=1\n"
                        + "    if [ \"$BYP\" = \"1\" ]; then\n"
                        + "      stop_charge\n"
                        + "    elif [ -n \"$LIM\" ] && [ \"$LIM\" -ge 60 ] 2>/dev/null; then\n"
                        + "      CAP=$(cat /sys/class/power_supply/battery/capacity 2>/dev/null)\n"
                        + "      if [ -n \"$CAP\" ] && [ \"$CAP\" -ge \"$LIM\" ] 2>/dev/null; then\n"
                        + "        stop_charge\n"
                        + "      elif [ -n \"$CAP\" ] && [ \"$CAP\" -le $((LIM - 2)) ] 2>/dev/null; then\n"
                        + "        resume_charge\n"
                        + "      fi\n"
                        + "    else\n"
                        + "      resume_charge\n"
                        + "      rm -f " + CHARGE_PID_PATH + "\n"
                        + "      exit 0\n"
                        + "    fi\n"
                        + "  else\n"
                        + "    # USB unplug watchdog: release vote immediately so next plug-in charges normally\n"
                        + "    if [ \"$WAS_ONLINE\" = \"1\" ] || [ \"$BYP\" = \"1\" ]; then\n"
                        + "      resume_charge\n"
                        + "      setprop persist.sys.nezha.bypass_charge 0 2>/dev/null || true\n"
                        + "      WAS_ONLINE=0\n"
                        + "    fi\n"
                        + "  fi\n"
                        + "  sleep 10\n"
                        + "done\n";

        cmd.append("mkdir -p /data/adb/service.d\n");
        cmd.append(stopOldDaemon);
        cmd.append("cat << 'NEZHA_EOF' > ").append(CHARGE_DAEMON_PATH).append('\n');
        cmd.append(daemonBody);
        cmd.append("NEZHA_EOF\n");
        cmd.append("chmod 0755 ").append(CHARGE_DAEMON_PATH).append('\n');
        cmd.append("nohup sh ").append(CHARGE_DAEMON_PATH).append(" </dev/null >/dev/null 2>&1 &\n");
        return PrivilegedHelper.execRoot(cmd.toString()).ok;
    }
}
