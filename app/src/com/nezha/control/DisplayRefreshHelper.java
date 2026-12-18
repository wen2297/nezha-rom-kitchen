package com.nezha.control;

import android.content.Context;

/**
 * 100% ROM-Native LTPO 1Hz Standby / Game 120Hz High-Refresh Helper.
 *
 * Strictly zero background polling, zero resident service, and zero writes
 * to /vendor display panel calibration or low-brightness anti-flicker thresholds.
 */
public final class DisplayRefreshHelper {

    public static final String MI_DISPLAY_DYNAMIC_FPS_PATH = "/sys/class/mi_display/disp-DSI-0/dynamic_fps";
    public static final String LOW_BRIGHTNESS_NOTICE =
            "提示：低亮度防閃頻區間與狀態列即時網速可能使面板維持 60Hz，屬硬體正常保護（本功能絕不修改 vendor 面板檔或繞過護眼保護門檻）。";

    public static final class DisplayRefreshStatus {
        public final String minRefreshRate;
        public final String peakRefreshRate;
        public final boolean lock120Hz;
        public final String dynamicFps;
        public final boolean dynamicFpsSupported;

        public DisplayRefreshStatus(
                String minRefreshRate,
                String peakRefreshRate,
                boolean lock120Hz,
                String dynamicFps,
                boolean dynamicFpsSupported
        ) {
            this.minRefreshRate = minRefreshRate;
            this.peakRefreshRate = peakRefreshRate;
            this.lock120Hz = lock120Hz;
            this.dynamicFps = dynamicFps;
            this.dynamicFpsSupported = dynamicFpsSupported;
        }
    }

    private DisplayRefreshHelper() {
    }

    public static boolean enableLtpoStandbyMode(Context ctx) {
        String cmd = "settings put system min_refresh_rate 1.0\n"
                + "settings put system peak_refresh_rate 120.0\n"
                + "setprop " + NezhaProps.PROP_LOCK_120HZ + " 0\n";
        return PrivilegedHelper.execRoot(cmd).ok;
    }

    public static boolean enableGameHighRefreshMode(Context ctx) {
        String cmd = "settings put system min_refresh_rate 120.0\n"
                + "settings put system peak_refresh_rate 120.0\n"
                + "setprop " + NezhaProps.PROP_LOCK_120HZ + " 1\n";
        return PrivilegedHelper.execRoot(cmd).ok;
    }

    public static boolean setRefreshMode(Context ctx, boolean gameHighRefresh) {
        return gameHighRefresh ? enableGameHighRefreshMode(ctx) : enableLtpoStandbyMode(ctx);
    }

    public static boolean isGameHighRefreshEnabled() {
        return PrivilegedHelper.getPropBool(NezhaProps.PROP_LOCK_120HZ, false);
    }

    /**
     * Manual on-demand LTPO diagnostics inspection (zero background polling).
     */
    public static DisplayRefreshStatus inspectStatus(Context ctx) {
        String minHz = "未設定";
        String peakHz = "未設定";
        boolean lock120 = false;
        String dynFps = "不支援或裝置未開放節點";
        boolean dynSupported = false;

        try {
            minHz = PrivilegedHelper.getSetting(ctx, "system", "min_refresh_rate", "未設定");
            peakHz = PrivilegedHelper.getSetting(ctx, "system", "peak_refresh_rate", "未設定");
            lock120 = isGameHighRefreshEnabled();

            PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(
                    "cat " + MI_DISPLAY_DYNAMIC_FPS_PATH + " 2>/dev/null"
            );
            if (res.ok && res.stdout != null && !res.stdout.trim().isEmpty()) {
                dynFps = res.stdout.trim();
                dynSupported = true;
            }
        } catch (Throwable ignored) {
        }

        return new DisplayRefreshStatus(minHz, peakHz, lock120, dynFps, dynSupported);
    }
}
