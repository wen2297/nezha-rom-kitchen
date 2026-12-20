package com.nezha.control;

import android.content.Context;

/**
 * Advanced reboot & one-click rescue backend (Tab 4).
 * All actions execute via unified {@link SuExecutor}.
 */
public final class RescueHelper {

    public static final String DEBUG_LOG_PATH = "/sdcard/Download/nezha_debug_<timestamp>.zip";

    private RescueHelper() {
    }

    public static boolean rebootFastboot() {
        return SuExecutor.execRoot("svc power reboot bootloader || reboot bootloader").ok;
    }

    public static boolean rebootRecovery() {
        return SuExecutor.execRoot("svc power reboot recovery || reboot recovery").ok;
    }

    public static boolean restartSystemUi() {
        return SuExecutor.execRoot("pkill -x com.android.systemui || killall com.android.systemui").ok;
    }

    public static boolean clearPackageCacheAndReboot() {
        return SuExecutor.execRoot("rm -rf /data/system/package_cache/* && sync && (svc power reboot || reboot)").ok;
    }

    public static IntegrityHelper.OpResult exportDebugLog(Context ctx) {
        return DebugBundleHelper.exportDebugBundle(ctx);
    }

    /**
     * Emergency Safe Mode: touch `disable` in every /data/adb/modules/*, flip safe_mode=1, and reboot.
     */
    public static boolean triggerEmergencySafeMode() {
        String script =
                "setprop " + NezhaProps.PROP_SAFE_MODE + " 1 2>/dev/null || true\n"
                        + "for d in /data/adb/modules/*; do\n"
                        + "  [ -d \"$d\" ] && touch \"$d/disable\"\n"
                        + "done\n"
                        + "sync\n"
                        + "svc power reboot || reboot\n";
        return SuExecutor.execRoot(script).ok;
    }
}
