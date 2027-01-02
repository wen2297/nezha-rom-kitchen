package com.nezha.control;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;

/**
 * Safe Camera, Bluetooth Audio, Display Color Accuracy, and Native Eye-Comfort Helper.
 *
 * Strictly obeys hardware safety invariants:
 *   - NEVER edits /vendor camera HAL/ISP blobs or re-signs Camera APK.
 *   - NEVER edits speaker amplifier calibration or hardware mixer paths.
 *   - NEVER creates software black overlays for dimming; uses Android native
 *     Night Display (`night_display_*`), native Extra Dim (`reduce_bright_colors_*`),
 *     native display color mode settings, and verified hardware DC (`mi_disp 8 1/0`).
 */
public final class MediaEyeHelper {

    public static final String PROP_BT_DISABLE_ABSVOL = "persist.bluetooth.disableabsvol";
    public static final String PROP_CAMERA_SOUND_DISABLED = "persist.sys.camera.sound.disabled";

    public static final String COLOR_PRO = "pro_original";
    public static final String COLOR_ADAPTIVE = "adaptive";
    public static final String COLOR_VIVID = "vivid";

    public static final String[] COLOR_MODES = { COLOR_PRO, COLOR_ADAPTIVE, COLOR_VIVID };
    public static final String[] COLOR_LABELS = { "原色專業", "自適應", "生動" };

    public static final int[] NIGHT_TEMP_PRESETS = { 0, 4500, 4000, 3400 };
    public static final String[] NIGHT_TEMP_LABELS = { "關閉", "4500K 紙感", "4000K 柔和", "3400K 深夜" };

    public static final int[] EXTRA_DIM_LEVELS = { 25, 35, 50 };
    public static final String[] EXTRA_DIM_LABELS = { "輕 25%", "中 35%", "深 50%" };

    private MediaEyeHelper() {
    }

    // -------------------------------------------------------------------------
    // 1. Camera (Zero APK / HAL tampering)
    // -------------------------------------------------------------------------

    public static OpResult setCameraLabEnabled(boolean enable) {
        String cmd = enable
                ? "mkdir -p /sdcard/DCIM/Camera && touch /sdcard/DCIM/Camera/lab_options_visible && am force-stop com.android.camera"
                : "rm -f /sdcard/DCIM/Camera/lab_options_visible && am force-stop com.android.camera";
        SuExecutor.Result r = SuExecutor.execRoot(cmd);
        if (!r.ok) {
            return new OpResult(false, "切換失敗（請確認 Root 授權）");
        }
        return new OpResult(true, enable ? "已開啟相機實驗室並重啟相機" : "已關閉相機實驗室並重啟相機");
    }

    public static boolean isCameraShutterMuteEnabled() {
        return "1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_CAMERA_MUTE, "0"))
                || "1".equals(PrivilegedHelper.getProp(PROP_CAMERA_SOUND_DISABLED, "0"));
    }

    public static OpResult setCameraShutterMute(boolean mute) {
        String val = mute ? "1" : "0";
        String cmd = "setprop " + NezhaProps.PROP_CAMERA_MUTE + " " + val + "\n"
                + "setprop " + PROP_CAMERA_SOUND_DISABLED + " " + val + "\n"
                + "settings put system csc_pref_camera_forced_shuttersound_key " + (mute ? "0" : "1") + " >/dev/null 2>&1 || true";
        SuExecutor.Result r = SuExecutor.execRoot(cmd);
        if (!r.ok) {
            return new OpResult(false, "設定快門靜音失敗（請確認 Root 授權）");
        }
        return new OpResult(true, mute ? "已開啟相機快門靜音（視地區與相機設定生效）" : "已恢復原廠快門音效設定");
    }

    // -------------------------------------------------------------------------
    // 2. Bluetooth Audio & Volume Precision
    // -------------------------------------------------------------------------

    public static boolean isBtAbsoluteVolumeDisabled() {
        String v = PrivilegedHelper.getProp(PROP_BT_DISABLE_ABSVOL, "false");
        return "true".equalsIgnoreCase(v) || "1".equals(v);
    }

    public static OpResult setBtAbsoluteVolumeDisabled(boolean disable) {
        String propVal = disable ? "true" : "false";
        SuExecutor.Result r = SuExecutor.execRoot("setprop " + PROP_BT_DISABLE_ABSVOL + " " + propVal);
        if (!r.ok) {
            return new OpResult(false, "設定失敗（請確認 Root 授權）");
        }
        return new OpResult(true, disable
                ? "已停用藍牙絕對音量（搭配 30 段細微音量，重連耳機生效）"
                : "已恢復系統藍牙絕對音量同步");
    }

    // -------------------------------------------------------------------------
    // 3. Display Color Accuracy (Native Android / HyperOS Color Management)
    // -------------------------------------------------------------------------

    public static boolean isValidColorMode(String mode) {
        for (String m : COLOR_MODES) {
            if (m.equals(mode)) return true;
        }
        return false;
    }

    public static int clampExtraDimLevel(int level) {
        if (level < 15) return 15;
        if (level > 65) return 65;
        return level;
    }

    public static int clampNightTempKelvin(int kelvin) {
        if (kelvin <= 0) return 0;
        if (kelvin < 2500) return 2500;
        if (kelvin > 5500) return 5500;
        return kelvin;
    }

    public static String buildColorModeShellCommand(String mode) {
        String target = isValidColorMode(mode) ? mode : COLOR_PRO;
        int androidMode;
        int miuiMode;
        if (COLOR_ADAPTIVE.equals(target)) {
            androidMode = 1;
            miuiMode = 1;
        } else if (COLOR_VIVID.equals(target)) {
            androidMode = 2;
            miuiMode = 2;
        } else {
            // Original Color PRO / sRGB reference (lowest Delta-E)
            androidMode = 0;
            miuiMode = 3;
        }
        return "settings put system display_color_mode " + androidMode + " >/dev/null 2>&1 || true\n"
                + "settings put system screen_optimize_mode " + miuiMode + " >/dev/null 2>&1 || true\n"
                + "setprop persist.sys.nezha.display_color " + target;
    }

    public static String getSavedColorMode(Context ctx) {
        String prop = PrivilegedHelper.getProp("persist.sys.nezha.display_color", "");
        if (isValidColorMode(prop)) {
            return prop;
        }
        String miui = PrivilegedHelper.getSetting(ctx, "system", "screen_optimize_mode", "");
        if ("3".equals(miui)) return COLOR_PRO;
        if ("2".equals(miui)) return COLOR_VIVID;
        if ("1".equals(miui)) return COLOR_ADAPTIVE;
        String std = PrivilegedHelper.getSetting(ctx, "system", "display_color_mode", "");
        if ("0".equals(std)) return COLOR_PRO;
        if ("2".equals(std)) return COLOR_VIVID;
        return COLOR_ADAPTIVE;
    }

    public static OpResult setColorMode(String mode) {
        String target = isValidColorMode(mode) ? mode : COLOR_PRO;
        SuExecutor.Result r = SuExecutor.execRoot(buildColorModeShellCommand(target));
        if (!r.ok) {
            return new OpResult(false, "色彩模式套用失敗（請確認 Root 授權）");
        }
        String label = COLOR_PRO.equals(target) ? "原色專業 (sRGB/P3 高色準)"
                : (COLOR_VIVID.equals(target) ? "生動模式" : "自適應模式");
        return new OpResult(true, "已套用色彩風格：" + label);
    }

    public static boolean openDisplayColorSettings(Activity activity) {
        String[][] targets = {
                { "com.android.settings", "com.android.settings.display.ScreenColorPreferenceActivity" },
                { "com.android.settings", "com.android.settings.display.DisplayColorModeSettings" }
        };
        for (String[] t : targets) {
            try {
                Intent i = new Intent();
                i.setClassName(t[0], t[1]);
                activity.startActivity(i);
                return true;
            } catch (Throwable ignored) {
            }
        }
        try {
            activity.startActivity(new Intent(Settings.ACTION_DISPLAY_SETTINGS));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // -------------------------------------------------------------------------
    // 4. Native Android Eye Comfort (Night Display + Extra Dim + Night Preset)
    // -------------------------------------------------------------------------

    public static int getNightDisplayTemp(Context ctx) {
        String on = PrivilegedHelper.getSetting(ctx, "secure", "night_display_activated", "0");
        if (!"1".equals(on)) {
            return 0;
        }
        String raw = PrivilegedHelper.getSetting(ctx, "secure", "night_display_color_temperature", "4000");
        try {
            return clampNightTempKelvin(Integer.parseInt(raw.trim()));
        } catch (Throwable ignored) {
            return 4000;
        }
    }

    public static int nearestNightTempIndex(int kelvin) {
        if (kelvin <= 0) return 0;
        int bestIdx = 1;
        int bestDiff = Integer.MAX_VALUE;
        for (int i = 1; i < NIGHT_TEMP_PRESETS.length; i++) {
            int d = Math.abs(NIGHT_TEMP_PRESETS[i] - kelvin);
            if (d < bestDiff) {
                bestDiff = d;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    public static OpResult setNightDisplayTemp(int kelvin) {
        int clamped = clampNightTempKelvin(kelvin);
        String cmd = clamped <= 0
                ? "settings put secure night_display_activated 0"
                : ("settings put secure night_display_color_temperature " + clamped
                        + " && settings put secure night_display_activated 1");
        SuExecutor.Result r = SuExecutor.execRoot(cmd);
        if (!r.ok) {
            return new OpResult(false, "色溫設定失敗（請確認 Root 授權）");
        }
        return new OpResult(true, clamped <= 0
                ? "已關閉原生色溫護眼"
                : ("已套用原生色溫護眼：" + clamped + "K"));
    }

    public static boolean isExtraDimEnabled(Context ctx) {
        return "1".equals(PrivilegedHelper.getSetting(ctx, "secure", "reduce_bright_colors_activated", "0"));
    }

    public static int getExtraDimLevel(Context ctx) {
        String raw = PrivilegedHelper.getSetting(ctx, "secure", "reduce_bright_colors_level", "35");
        try {
            return clampExtraDimLevel(Integer.parseInt(raw.trim()));
        } catch (Throwable ignored) {
            return 35;
        }
    }

    public static int nearestExtraDimIndex(int level) {
        int bestIdx = 1;
        int bestDiff = Integer.MAX_VALUE;
        for (int i = 0; i < EXTRA_DIM_LEVELS.length; i++) {
            int d = Math.abs(EXTRA_DIM_LEVELS[i] - level);
            if (d < bestDiff) {
                bestDiff = d;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    public static OpResult setExtraDim(boolean enable, int level) {
        int lv = clampExtraDimLevel(level);
        String cmd = "settings put secure reduce_bright_colors_level " + lv + "\n"
                + "settings put secure reduce_bright_colors_activated " + (enable ? "1" : "0");
        SuExecutor.Result r = SuExecutor.execRoot(cmd);
        if (!r.ok) {
            return new OpResult(false, "原生極暗設定失敗（請確認 Root 授權）");
        }
        return new OpResult(true, enable
                ? ("已開啟 Android 原生極暗保護（強度 " + lv + "%）")
                : "已關閉 Android 原生極暗保護");
    }

    public static boolean isNightEyeComfortEnabled() {
        return "1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_EYE_COMFORT_NIGHT, "0"));
    }

    /**
     * One-tap Night Eye Comfort preset:
     *   ON  -> Hardware DC (best-effort) + Native Night Display 4200K + Native Extra Dim 35%
     *   OFF -> Extra Dim OFF + Night Display OFF + Hardware DC OFF + Original Color PRO
     */
    public static OpResult setNightEyeComfortMode(boolean enable) {
        if (enable) {
            DisplayDimmingHelper.setHardwareDcEnabled(true);
            String cmd = "setprop " + NezhaProps.PROP_EYE_COMFORT_NIGHT + " 1\n"
                    + "settings put secure night_display_color_temperature 4200\n"
                    + "settings put secure night_display_activated 1\n"
                    + "settings put secure reduce_bright_colors_level 35\n"
                    + "settings put secure reduce_bright_colors_activated 1";
            SuExecutor.Result r = SuExecutor.execRoot(cmd);
            return new OpResult(r.ok, r.ok
                    ? "已開啟深夜護眼：硬體 DC + 4200K 溫潤暖色 + 原生極暗 35%"
                    : "深夜護眼套用失敗（請確認 Root 授權）");
        } else {
            DisplayDimmingHelper.setHardwareDcEnabled(false);
            String cmd = "setprop " + NezhaProps.PROP_EYE_COMFORT_NIGHT + " 0\n"
                    + "settings put secure reduce_bright_colors_activated 0\n"
                    + "settings put secure night_display_activated 0\n"
                    + buildColorModeShellCommand(COLOR_PRO);
            SuExecutor.Result r = SuExecutor.execRoot(cmd);
            return new OpResult(r.ok, r.ok
                    ? "已關閉深夜護眼並恢復原色專業模式"
                    : "還原失敗（請確認 Root 授權）");
        }
    }
}
