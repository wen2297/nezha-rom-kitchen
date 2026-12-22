package com.nezha.control;

/**
 * Xiaomi 17 Ultra Focus Ring Mapping Helper (zero logcat polling, zero resident when off).
 * Delegates blocking kernel EV_REL input handling to /system_ext/bin/nezha_ringd.
 */
public final class FocusRingHelper {

    public static final String BIN_RINGD = "/system_ext/bin/nezha_ringd";
    public static final String PROP_RING_MODE = "persist.sys.nezha.ring_mode";

    public static final String MODE_OFF = "off";
    public static final String MODE_VOLUME = "volume";
    public static final String MODE_SCROLL = "scroll";
    public static final String MODE_BRIGHTNESS = "brightness";

    public static final String[] MODES = {MODE_OFF, MODE_VOLUME, MODE_SCROLL, MODE_BRIGHTNESS};
    public static final String[] MODE_LABELS = {"關閉", "音量", "滾動", "亮度"};

    private static volatile boolean sCameraPaused = false;
    private static volatile boolean sScreenOn = true;

    private FocusRingHelper() {
    }

    public static boolean isValidMode(String mode) {
        return MODE_OFF.equals(mode)
                || MODE_VOLUME.equals(mode)
                || MODE_SCROLL.equals(mode)
                || MODE_BRIGHTNESS.equals(mode);
    }

    public static boolean isCameraPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        return "com.android.camera".equals(pkg)
                || "com.miui.camera".equals(pkg)
                || pkg.startsWith("com.xiaomi.camera");
    }

    public static String getSavedMode() {
        String m = PrivilegedHelper.getProp(PROP_RING_MODE, MODE_OFF);
        return isValidMode(m) ? m : MODE_OFF;
    }

    public static boolean isRunningStateExpected() {
        return !MODE_OFF.equals(getSavedMode()) && !sCameraPaused && sScreenOn;
    }

    public static IntegrityHelper.OpResult setMode(String mode) {
        if (!isValidMode(mode)) {
            return new IntegrityHelper.OpResult(false, "不合法的變焦環模式（限 off / volume / scroll / brightness）");
        }
        PrivilegedHelper.setProp(PROP_RING_MODE, mode);
        if (MODE_OFF.equals(mode)) {
            stopRingd();
            return new IntegrityHelper.OpResult(true, "大師變焦環映射已關閉（完全零常駐）");
        }
        if (sCameraPaused || !sScreenOn) {
            stopRingd();
            return new IntegrityHelper.OpResult(true, "已設定變焦環模式為 " + mode + "（離開相機並亮屏後自動啟用）");
        }
        return startRingd(mode);
    }

    public static IntegrityHelper.OpResult startRingd(String mode) {
        if (!isValidMode(mode) || MODE_OFF.equals(mode)) {
            stopRingd();
            return new IntegrityHelper.OpResult(true, "已停止 nezha_ringd");
        }
        String cmd = "pkill -x nezha_ringd >/dev/null 2>&1 || true; "
                + "if [ -x " + BIN_RINGD + " ]; then "
                + "nohup " + BIN_RINGD + " " + SuExecutor.shellQuote(mode) + " </dev/null >/dev/null 2>&1 & "
                + "echo OK; else echo MISSING; fi";
        SuExecutor.Result r = SuExecutor.execRoot(cmd);
        String out = r.stdout != null ? r.stdout.trim() : "";
        if (r.ok && out.contains("OK")) {
            return new IntegrityHelper.OpResult(true, "已啟動大師變焦環映射：" + mode + "（阻塞式零輪詢）");
        }
        return new IntegrityHelper.OpResult(false, "找不到可執行的 " + BIN_RINGD + "：" + r.stderr);
    }

    public static void stopRingd() {
        SuExecutor.execRoot("pkill -x nezha_ringd >/dev/null 2>&1 || true");
    }

    public static void onCameraStateChanged(boolean cameraActive) {
        sCameraPaused = cameraActive;
        String mode = getSavedMode();
        if (MODE_OFF.equals(mode)) {
            return;
        }
        if (cameraActive) {
            stopRingd();
        } else if (sScreenOn) {
            startRingd(mode);
        }
    }

    public static void onScreenStateChanged(boolean screenOn) {
        sScreenOn = screenOn;
        String mode = getSavedMode();
        if (MODE_OFF.equals(mode)) {
            return;
        }
        if (!screenOn) {
            stopRingd();
        } else if (!sCameraPaused) {
            startRingd(mode);
        }
    }
}
