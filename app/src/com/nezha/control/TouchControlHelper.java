package com.nezha.control;

/**
 * 300Hz Touch Sampling, Wet-Hand & Edge Palm Rejection Helper.
 * Routes strictly through SuExecutor -> /system_ext/bin/nezha_touchctl.
 * Zero polling, zero direct Java sysfs File probes.
 */
public final class TouchControlHelper {

    public static final String BIN_TOUCHCTL = "/system_ext/bin/nezha_touchctl";
    public static final String PROP_TOUCH_RATE = "persist.sys.nezha.touch_rate";
    public static final String PROP_TOUCH_WET = "persist.sys.nezha.touch_wet";
    public static final String PROP_TOUCH_EDGE = "persist.sys.nezha.touch_edge";

    public static final String RATE_AUTO = "auto";
    public static final String RATE_300 = "300";
    public static final String RATE_ECO = "eco";

    private TouchControlHelper() {
    }

    public static boolean isValidRateMode(String mode) {
        return RATE_AUTO.equals(mode) || RATE_300.equals(mode) || RATE_ECO.equals(mode);
    }

    public static boolean isValidEdgeLevel(int level) {
        return level >= 0 && level <= 3;
    }

    public static boolean isGameTurboActive() {
        String g1 = PrivilegedHelper.getProp("vendor.touch.game_mode", "0");
        String g2 = PrivilegedHelper.getProp("persist.sys.miui.game.mode", "0");
        return "1".equals(g1) || "1".equals(g2);
    }

    public static String getSavedRateMode() {
        String v = PrivilegedHelper.getProp(PROP_TOUCH_RATE, RATE_AUTO);
        return isValidRateMode(v) ? v : RATE_AUTO;
    }

    public static boolean getSavedWetMode() {
        return "1".equals(PrivilegedHelper.getProp(PROP_TOUCH_WET, "0"));
    }

    public static int getSavedEdgeLevel() {
        int lv = PrivilegedHelper.getPropInt(PROP_TOUCH_EDGE, 0);
        return isValidEdgeLevel(lv) ? lv : 0;
    }

    public static IntegrityHelper.OpResult setRateMode(String mode) {
        if (!isValidRateMode(mode)) {
            return new IntegrityHelper.OpResult(false, "不合法的觸控取樣模式（限 auto / 300 / eco）");
        }
        PrivilegedHelper.setProp(PROP_TOUCH_RATE, mode);
        if (isGameTurboActive() && RATE_ECO.equals(mode)) {
            return new IntegrityHelper.OpResult(true, "已儲存偏好；偵測到 Game Turbo 啟用中，暫時避讓不強制降頻");
        }
        SuExecutor.Result r = SuExecutor.execRoot(
                BIN_TOUCHCTL + " " + SuExecutor.shellQuote(mode)
        );
        if (r.ok) {
            return new IntegrityHelper.OpResult(true, "已套用觸控取樣模式：" + mode);
        }
        return new IntegrityHelper.OpResult(false, "已儲存偏好，但執行 nezha_touchctl 失敗：" + r.stderr);
    }

    public static IntegrityHelper.OpResult setWetMode(boolean enable) {
        String val = enable ? "1" : "0";
        PrivilegedHelper.setProp(PROP_TOUCH_WET, val);
        SuExecutor.Result r = SuExecutor.execRoot(BIN_TOUCHCTL + " wet " + val);
        return new IntegrityHelper.OpResult(
                r.ok,
                r.ok ? ("濕手觸控已" + (enable ? "開啟" : "關閉")) : ("已儲存偏好，節點寫入失敗：" + r.stderr)
        );
    }

    public static IntegrityHelper.OpResult setEdgeLevel(int level) {
        if (!isValidEdgeLevel(level)) {
            return new IntegrityHelper.OpResult(false, "不合法的邊緣防誤觸等級（限 0..3）");
        }
        PrivilegedHelper.setProp(PROP_TOUCH_EDGE, String.valueOf(level));
        SuExecutor.Result r = SuExecutor.execRoot(BIN_TOUCHCTL + " edge " + level);
        return new IntegrityHelper.OpResult(
                r.ok,
                r.ok ? ("邊緣防誤觸等級已設為 " + level) : ("已儲存偏好，節點寫入失敗：" + r.stderr)
        );
    }
}
