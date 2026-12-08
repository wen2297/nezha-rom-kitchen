package com.nezha.control;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

import java.util.Locale;

/**
 * Battery health telemetry, Qualcomm SM8850 bypass charging (input_suspend),
 * and KernelSU service.d charge-limit daemon controller.
 */
public final class BatteryChargeHelper {

    public static final class BatteryStats {
        public final int level;
        public final float tempC;
        public final float watts;
        public final int cycleCount;
        public final boolean charging;

        public BatteryStats(int level, float tempC, float watts, int cycleCount, boolean charging) {
            this.level = level;
            this.tempC = tempC;
            this.watts = watts;
            this.cycleCount = cycleCount;
            this.charging = charging;
        }
    }

    private static final String[] SUSPEND_NODES = {
            "/sys/class/power_supply/battery/input_suspend",
            "/sys/class/qcom-battery/input_suspend"
    };

    private static final String CHARGE_DAEMON_PATH = "/data/adb/service.d/nezha_charge_limit.sh";

    private BatteryChargeHelper() {
    }

    public static BatteryStats readStats(Context ctx) {
        int level = -1;
        float tempC = 0f;
        float voltageV = 4.0f;
        boolean charging = false;
        int cycles = -1;

        try {
            Intent intent = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (intent != null) {
                level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
                tempC = tempTenths / 10.0f;
                int mv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 4000);
                if (mv > 100000) mv = mv / 1000; // handle uV if reported
                voltageV = mv / 1000.0f;
                int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                charging = (status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL);
                cycles = intent.getIntExtra("android.os.extra.CYCLE_COUNT", -1);
            }
        } catch (Throwable ignored) {
        }

        float watts = 0f;
        try {
            BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                int ua = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                if (ua != Integer.MIN_VALUE && ua != 0) {
                    // Normalize uA vs mA (some Qualcomm kernels report uA, some mA)
                    float amps = Math.abs(ua) > 20000 ? (ua / 1_000_000f) : (ua / 1_000f);
                    float rawW = voltageV * Math.abs(amps);
                    watts = charging ? rawW : -rawW;
                }
            }
        } catch (Throwable ignored) {
        }

        if (cycles < 0) {
            PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(
                    "cat /sys/class/power_supply/battery/cycle_count 2>/dev/null || echo -1"
            );
            if (res.ok) {
                try {
                    cycles = Integer.parseInt(res.stdout.trim());
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return new BatteryStats(level, tempC, watts, cycles, charging);
    }

    public static String formatWatts(float watts) {
        if (Math.abs(watts) < 0.05f) return "0.0W";
        return String.format(Locale.US, "%+.1fW", watts);
    }

    public static boolean setBypassCharging(boolean enable) {
        String val = enable ? "1" : "0";
        StringBuilder script = new StringBuilder();
        script.append("APPLIED=0\n");
        for (String node : SUSPEND_NODES) {
            script.append("if [ -w ").append(node).append(" ]; then echo ")
                  .append(val).append(" > ").append(node).append(" && APPLIED=1; fi\n");
        }
        // Fallback Xiaomi/Qualcomm charging_enabled node (inverted polarity)
        String inv = enable ? "0" : "1";
        script.append("if [ $APPLIED -eq 0 ] && [ -w /sys/class/power_supply/battery/charging_enabled ]; then ")
              .append("echo ").append(inv).append(" > /sys/class/power_supply/battery/charging_enabled && APPLIED=1; fi\n");
        script.append("setprop ").append(NezhaProps.PROP_BYPASS_CHARGE).append(' ').append(val).append('\n');
        script.append("[ $APPLIED -eq 1 ]\n");
        return PrivilegedHelper.execRoot(script.toString()).ok;
    }

    public static boolean setChargeLimit(int percent) {
        StringBuilder cmd = new StringBuilder();
        cmd.append("setprop ").append(NezhaProps.PROP_CHARGE_LIMIT).append(' ').append(percent).append('\n');
        if (percent <= 0) {
            cmd.append("rm -f ").append(CHARGE_DAEMON_PATH).append('\n');
            cmd.append("pkill -f nezha_charge_limit.sh 2>/dev/null || true\n");
            for (String node : SUSPEND_NODES) {
                cmd.append("[ -w ").append(node).append(" ] && echo 0 > ").append(node).append(" || true\n");
            }
            return PrivilegedHelper.execRoot(cmd.toString()).ok;
        }

        String daemonBody =
                "#!/system/bin/sh\n"
                + "NODE=\"\"\n"
                + "for n in /sys/class/power_supply/battery/input_suspend /sys/class/qcom-battery/input_suspend; do\n"
                + "  [ -w \"$n\" ] && NODE=\"$n\" && break\n"
                + "done\n"
                + "[ -z \"$NODE\" ] && exit 0\n"
                + "while true; do\n"
                + "  LIM=$(getprop persist.sys.nezha.charge_limit)\n"
                + "  BYP=$(getprop persist.sys.nezha.bypass_charge)\n"
                + "  if [ \"$BYP\" = \"1\" ]; then\n"
                + "    echo 1 > \"$NODE\" 2>/dev/null\n"
                + "  elif [ -n \"$LIM\" ] && [ \"$LIM\" -ge 60 ] 2>/dev/null; then\n"
                + "    CAP=$(cat /sys/class/power_supply/battery/capacity 2>/dev/null)\n"
                + "    if [ -n \"$CAP\" ] && [ \"$CAP\" -ge \"$LIM\" ] 2>/dev/null; then\n"
                + "      echo 1 > \"$NODE\" 2>/dev/null\n"
                + "    elif [ -n \"$CAP\" ] && [ \"$CAP\" -le $((LIM - 3)) ] 2>/dev/null; then\n"
                + "      echo 0 > \"$NODE\" 2>/dev/null\n"
                + "    fi\n"
                + "  else\n"
                + "    echo 0 > \"$NODE\" 2>/dev/null\n"
                + "    exit 0\n"
                + "  fi\n"
                + "  sleep 30\n"
                + "done\n";

        cmd.append("mkdir -p /data/adb/service.d\n");
        cmd.append("cat << 'NEZHA_EOF' > ").append(CHARGE_DAEMON_PATH).append('\n');
        cmd.append(daemonBody);
        cmd.append("NEZHA_EOF\n");
        cmd.append("chmod 0755 ").append(CHARGE_DAEMON_PATH).append('\n');
        cmd.append("pkill -f nezha_charge_limit.sh 2>/dev/null || true\n");
        cmd.append("nohup sh ").append(CHARGE_DAEMON_PATH).append(" >/dev/null 2>&1 &\n");
        return PrivilegedHelper.execRoot(cmd.toString()).ok;
    }
}
