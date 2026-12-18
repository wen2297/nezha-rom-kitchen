package com.nezha.control;

import android.content.Context;

import java.util.Locale;

/**
 * 100% ROM-Native Native-Like Animation Feel Helper (zero background service, zero polling).
 *
 * Manages:
 *   - global/window_animation_scale
 *   - global/transition_animation_scale
 *   - global/animator_duration_scale
 *   - global/miui_home_animation_rate (0=Elegant, 1=Balanced, 2=Fast)
 *
 * Never disables or uninstalls com.miui.home (preserves HyperOS full-screen gestures).
 */
public final class AnimationHelper {

    public static final String SETTING_WINDOW_SCALE = "window_animation_scale";
    public static final String SETTING_TRANSITION_SCALE = "transition_animation_scale";
    public static final String SETTING_ANIMATOR_SCALE = "animator_duration_scale";
    public static final String SETTING_MIUI_HOME_RATE = "miui_home_animation_rate";
    public static final String SECURE_KEY_ANIM_CONFIG = "nezha_anim_config";

    public static final String LAUNCHER_PKG = "com.miui.home";

    public static final String[] SCALE_OPTIONS = {"0.0", "0.5", "0.75", "0.85", "1.0", "1.25"};
    public static final int[] MIUI_RATE_VALUES = {0, 1, 2};
    public static final String[] MIUI_RATE_LABELS = {"優雅 (0)", "均衡 (1)", "快速 (2)"};

    public static final class AnimConfig {
        public final String windowScale;
        public final String transitionScale;
        public final String animatorScale;
        public final int miuiHomeRate;

        public AnimConfig(String windowScale, String transitionScale, String animatorScale, int miuiHomeRate) {
            this.windowScale = sanitizeScale(windowScale, "1.0");
            this.transitionScale = sanitizeScale(transitionScale, "1.0");
            this.animatorScale = sanitizeScale(animatorScale, "1.0");
            this.miuiHomeRate = sanitizeMiuiRate(miuiHomeRate);
        }

        public String toCsv() {
            return windowScale + "," + transitionScale + "," + animatorScale + "," + miuiHomeRate;
        }

        public static AnimConfig fromCsv(String csv) {
            if (csv == null || csv.trim().isEmpty()) {
                return PRESET_STOCK;
            }
            String[] parts = csv.trim().split(",");
            if (parts.length < 4) {
                return PRESET_STOCK;
            }
            int rate = 1;
            try {
                rate = Integer.parseInt(parts[3].trim());
            } catch (NumberFormatException ignored) {
            }
            return new AnimConfig(parts[0], parts[1], parts[2], rate);
        }
    }

    // Three built-in presets
    public static final AnimConfig PRESET_AOSP_CRISP = new AnimConfig("0.75", "0.75", "0.75", 2);
    public static final AnimConfig PRESET_FAST = new AnimConfig("0.5", "0.5", "0.5", 2);
    public static final AnimConfig PRESET_STOCK = new AnimConfig("1.0", "1.0", "1.0", 1);

    private AnimationHelper() {
    }

    public static String sanitizeScale(String raw, String fallback) {
        String safeFallback = (fallback != null && !fallback.isEmpty()) ? fallback : "1.0";
        if (raw == null) return safeFallback;
        try {
            float v = Float.parseFloat(raw.trim());
            if (Float.isNaN(v) || Float.isInfinite(v)) return safeFallback;
            if (v < 0.0f) v = 0.0f;
            if (v > 1.5f) v = 1.5f;
            for (String opt : SCALE_OPTIONS) {
                if (Math.abs(v - Float.parseFloat(opt)) < 0.005f) {
                    return opt;
                }
            }
            return String.format(Locale.US, "%.2f", v).replaceAll("0$", "").replaceAll("\\.$", ".0");
        } catch (NumberFormatException ignored) {
            return safeFallback;
        }
    }

    public static int sanitizeMiuiRate(int rate) {
        if (rate < 0 || rate > 2) return 1;
        return rate;
    }

    public static AnimConfig readCurrentConfig(Context ctx) {
        String w = PrivilegedHelper.getSetting(ctx, "global", SETTING_WINDOW_SCALE, "1.0");
        String t = PrivilegedHelper.getSetting(ctx, "global", SETTING_TRANSITION_SCALE, "1.0");
        String a = PrivilegedHelper.getSetting(ctx, "global", SETTING_ANIMATOR_SCALE, "1.0");
        String rStr = PrivilegedHelper.getSetting(ctx, "global", SETTING_MIUI_HOME_RATE, "1");
        int rate = 1;
        try {
            rate = Integer.parseInt(rStr.trim());
        } catch (NumberFormatException ignored) {
        }
        return new AnimConfig(w, t, a, rate);
    }

    public static boolean applyConfig(Context ctx, AnimConfig cfg) {
        AnimConfig safe = cfg != null ? cfg : PRESET_STOCK;
        String cmd = "settings put global " + SETTING_WINDOW_SCALE + " " + PrivilegedHelper.shellQuote(safe.windowScale) + "\n"
                + "settings put global " + SETTING_TRANSITION_SCALE + " " + PrivilegedHelper.shellQuote(safe.transitionScale) + "\n"
                + "settings put global " + SETTING_ANIMATOR_SCALE + " " + PrivilegedHelper.shellQuote(safe.animatorScale) + "\n"
                + "settings put global " + SETTING_MIUI_HOME_RATE + " " + safe.miuiHomeRate + "\n"
                + "settings put secure " + SECURE_KEY_ANIM_CONFIG + " " + PrivilegedHelper.shellQuote(safe.toCsv()) + "\n";
        return PrivilegedHelper.execRoot(cmd).ok;
    }

    public static boolean isBootApplyEnabled() {
        return PrivilegedHelper.getPropBool(NezhaProps.PROP_ANIM_BOOT_APPLY, false);
    }

    public static boolean setBootApplyEnabled(Context ctx, boolean enable, AnimConfig currentCfg) {
        StringBuilder cmd = new StringBuilder();
        cmd.append("setprop ").append(NezhaProps.PROP_ANIM_BOOT_APPLY).append(enable ? " 1\n" : " 0\n");
        if (currentCfg != null) {
            cmd.append("settings put secure ").append(SECURE_KEY_ANIM_CONFIG)
                    .append(' ').append(PrivilegedHelper.shellQuote(currentCfg.toCsv())).append('\n');
        }
        return PrivilegedHelper.execRoot(cmd.toString()).ok;
    }

    /**
     * One-shot boot application invoked from BatteryWatchdogReceiver (ACTION_BOOT_COMPLETED).
     * Never spawns any resident service or polling timer.
     */
    public static boolean applySavedConfigOnBoot(Context ctx) {
        if (!isBootApplyEnabled()) {
            return true;
        }
        String csv = PrivilegedHelper.getSetting(ctx, "secure", SECURE_KEY_ANIM_CONFIG, "");
        if (csv == null || csv.trim().isEmpty()) {
            return true;
        }
        AnimConfig saved = AnimConfig.fromCsv(csv);
        return applyConfig(ctx, saved);
    }

    /**
     * Refresh HyperOS launcher (`am force-stop com.miui.home`) ONLY when explicitly tapped by user.
     * NEVER disables or removes com.miui.home.
     */
    public static boolean refreshLauncher() {
        return PrivilegedHelper.execRoot("am force-stop " + LAUNCHER_PKG).ok;
    }
}
