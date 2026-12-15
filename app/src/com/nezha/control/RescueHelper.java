package com.nezha.control;

/**
 * Advanced reboot & one-click rescue backend (Tab 4).
 * All actions execute via KernelSU Root (`su`).
 */
public final class RescueHelper {

    public static final String DEBUG_LOG_PATH = "/sdcard/Download/nezha_debug_log.txt";

    private RescueHelper() {
    }

    public static boolean rebootFastboot() {
        return PrivilegedHelper.execRoot("svc power reboot bootloader || reboot bootloader").ok;
    }

    public static boolean rebootRecovery() {
        return PrivilegedHelper.execRoot("svc power reboot recovery || reboot recovery").ok;
    }

    public static boolean restartSystemUi() {
        return PrivilegedHelper.execRoot("pkill -x com.android.systemui || killall com.android.systemui").ok;
    }

    /**
     * Export last 500 lines of logcat, KSU modules list, SELinux status, and persist.sys.nezha.*
     * to /sdcard/Download/nezha_debug_log.txt.
     */
    public static IntegrityHelper.OpResult exportDebugLog() {
        String script =
                "mkdir -p /sdcard/Download\n"
                        + "{\n"
                        + "  echo '=== NezhaControl Debug Snapshot ==='\n"
                        + "  echo \"Timestamp : $(date '+%Y-%m-%d %H:%M:%S %Z')\"\n"
                        + "  echo \"Device    : $(getprop ro.product.device) ($(getprop ro.product.model))\"\n"
                        + "  echo \"Build     : $(getprop ro.build.version.incremental)\"\n"
                        + "  echo \"Slot      : $(getprop ro.boot.slot_suffix)\"\n"
                        + "  echo \"SELinux   : $(getenforce 2>/dev/null)\"\n"
                        + "  echo ''\n"
                        + "  echo '=== persist.sys.nezha.* Properties ==='\n"
                        + "  getprop | grep -i 'nezha' || true\n"
                        + "  echo ''\n"
                        + "  echo '=== KernelSU Modules (/data/adb/modules) ==='\n"
                        + "  for d in /data/adb/modules/*; do\n"
                        + "    [ -d \"$d\" ] || continue\n"
                        + "    st='ENABLED'\n"
                        + "    [ -f \"$d/disable\" ] && st='DISABLED'\n"
                        + "    [ -f \"$d/remove\" ] && st='REMOVE'\n"
                        + "    nm=$(grep -m1 '^name=' \"$d/module.prop\" 2>/dev/null | cut -d= -f2-)\n"
                        + "    vr=$(grep -m1 '^version=' \"$d/module.prop\" 2>/dev/null | cut -d= -f2-)\n"
                        + "    echo \"  [$(basename \"$d\")] $nm ($vr) -> $st\"\n"
                        + "  done\n"
                        + "  echo ''\n"
                        + "  echo '=== Recent logcat (last 500 lines) ==='\n"
                        + "  logcat -d -t 500 2>&1 || true\n"
                        + "} > " + DEBUG_LOG_PATH + "\n"
                        + "chmod 0644 " + DEBUG_LOG_PATH + " 2>/dev/null || true\n";
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(script);
        if (!res.ok) {
            return new IntegrityHelper.OpResult(false, "匯出日誌失敗（請確認已授權 Root）：" + res.stderr);
        }
        return new IntegrityHelper.OpResult(true, "已匯出排錯日誌至：" + DEBUG_LOG_PATH);
    }

    /**
     * Emergency Safe Mode: touch `disable` in every /data/adb/modules/* and reboot.
     */
    public static boolean triggerEmergencySafeMode() {
        String script =
                "for d in /data/adb/modules/*; do\n"
                        + "  [ -d \"$d\" ] && touch \"$d/disable\"\n"
                        + "done\n"
                        + "sync\n"
                        + "svc power reboot || reboot\n";
        return PrivilegedHelper.execRoot(script).ok;
    }
}
