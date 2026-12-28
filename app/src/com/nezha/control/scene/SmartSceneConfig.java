package com.nezha.control.scene;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.provider.Settings;

import com.nezha.control.NezhaProps;
import com.nezha.control.PrivilegedHelper;
import com.nezha.control.SpeakerAudioHelper;
import com.nezha.control.SuExecutor;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Shared configuration, classification, baseline save/restore, and safe
 * AccessibilityService registration helper for {@link NezhaSceneService}.
 */
public final class SmartSceneConfig {

    public static final String PREFS_NAME = "nezha_smart_scene";
    public static final String KEY_CUSTOM_GAMES = "custom_game_pkgs";
    public static final String KEY_CUSTOM_VIDEOS = "custom_video_pkgs";
    public static final String KEY_LAST_SCENE = "last_scene";

    private static final String KEY_BASELINE_SAVED = "baseline_saved";
    private static final String KEY_BASE_UCLAMP = "base_uclamp_smooth";
    private static final String KEY_BASE_FPS = "base_unlock_fps_throttle";
    private static final String KEY_BASE_SPEAKER = "base_speaker_profile";
    private static final String KEY_BASE_GNET = "base_gaming_net";
    private static final String KEY_BASE_RELAX = "base_relax_bg_kill";
    private static final String KEY_BASE_QDISC = "base_net_qdisc";

    public static final String SCENE_NORMAL = "normal";
    public static final String SCENE_GAME = "game";
    public static final String SCENE_GAME_COOL = "game_cool";
    public static final String SCENE_GAME_PROTECT = "game_protect";
    public static final String SCENE_VIDEO = "video";
    public static final String SCENE_CAMERA = "camera";

    // Battery-safe 3-tier thermal & battery scaling thresholds (with hysteresis)
    public static final int THERMAL_TIER_FULL = 0;
    public static final int THERMAL_TIER_COOL = 1;
    public static final int THERMAL_TIER_PROTECT = 2;

    public static final float THERMAL_TIER1_TEMP_C = 40.0f;
    public static final float THERMAL_TIER2_TEMP_C = 42.0f;
    public static final float THERMAL_RECOVER_TIER0_TEMP_C = 38.5f;
    public static final float THERMAL_RECOVER_TIER1_TEMP_C = 39.5f;
    public static final int BATTERY_TIER2_PCT = 20;
    public static final int BATTERY_RECOVER_PCT = 22;

    private static final String HELPER_BIN = "/system_ext/bin/nezha_control_helper";
    private static final String UCLAMP_BK_DIR = "/data/adb/nezha_hw_backup";

    public static final String SERVICE_COMPONENT = "com.nezha.control/.scene.NezhaSceneService";
    private static final String SERVICE_COMPONENT_FULL = "com.nezha.control/com.nezha.control.scene.NezhaSceneService";

    public static final Set<String> DEFAULT_VIDEO_PKGS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "com.google.android.youtube",
                    "com.netflix.mediaclient",
                    "com.disney.disneyplus",
                    "tw.com.gamer.android.animad",
                    "tv.danmaku.bili",
                    "tv.twitch.android.app"
            ))
    );

    private static final Set<String> IGNORED_SYSTEM_PKGS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "android",
                    "com.android.systemui",
                    "com.nezha.control",
                    "com.android.permissioncontroller",
                    "com.google.android.permissioncontroller",
                    "com.miui.securitycenter",
                    "com.google.android.inputmethod.latin",
                    "com.android.inputmethod.latin",
                    "com.sohu.inputmethod.sogou.xiaomi",
                    "com.baidu.input_mi",
                    "com.iflytek.inputmethod.miui"
            ))
    );

    private static volatile String sLastAppliedScene = null;

    private SmartSceneConfig() {
    }

    public static boolean isEngineEnabled() {
        return PrivilegedHelper.getPropBool(NezhaProps.PROP_SMART_SCENE, false);
    }

    public static boolean isThermalGuardEnabled() {
        return PrivilegedHelper.getPropBool(NezhaProps.PROP_SMART_SCENE_THERMAL, true);
    }

    public static boolean setThermalGuardEnabled(boolean enable) {
        return PrivilegedHelper.setProp(NezhaProps.PROP_SMART_SCENE_THERMAL, enable ? "1" : "0");
    }

    public static boolean isGameScene(String scene) {
        return SCENE_GAME.equals(scene)
                || SCENE_GAME_COOL.equals(scene)
                || SCENE_GAME_PROTECT.equals(scene);
    }

    public static String sceneForGameTier(int tier) {
        if (tier == THERMAL_TIER_PROTECT) return SCENE_GAME_PROTECT;
        if (tier == THERMAL_TIER_COOL) return SCENE_GAME_COOL;
        return SCENE_GAME;
    }

    /**
     * Pure hysteresis state machine for 3-tier battery-safe game scaling:
     *   - Tier 0 (game / 滿血舒適): temp < 40.0°C and battery > 20%
     *   - Tier 1 (game_cool / 溫和降溫): temp >= 40.0°C (recovers to Tier 0 at <= 38.5°C)
     *   - Tier 2 (game_protect / 護電池省溫): temp >= 42.0°C or battery <= 20%
     *       (recovers to Tier 1 at <= 39.5°C && battery > 22%, or Tier 0 at <= 38.5°C && battery > 22%)
     */
    public static int computeThermalTier(int currentTier, float tempC, int batteryPct) {
        boolean lowBattTrigger = (batteryPct >= 0 && batteryPct <= BATTERY_TIER2_PCT);
        boolean battRecovered = (batteryPct < 0 || batteryPct > BATTERY_RECOVER_PCT);

        if (tempC >= THERMAL_TIER2_TEMP_C || lowBattTrigger) {
            return THERMAL_TIER_PROTECT;
        }
        if (currentTier == THERMAL_TIER_PROTECT) {
            if (battRecovered && tempC <= THERMAL_RECOVER_TIER0_TEMP_C) {
                return THERMAL_TIER_FULL;
            }
            if (battRecovered && tempC <= THERMAL_RECOVER_TIER1_TEMP_C) {
                return THERMAL_TIER_COOL;
            }
            if (battRecovered && tempC >= THERMAL_TIER1_TEMP_C) {
                return THERMAL_TIER_COOL;
            }
            return THERMAL_TIER_PROTECT;
        }
        if (tempC >= THERMAL_TIER1_TEMP_C) {
            return THERMAL_TIER_COOL;
        }
        if (currentTier == THERMAL_TIER_COOL) {
            if (tempC <= THERMAL_RECOVER_TIER0_TEMP_C) {
                return THERMAL_TIER_FULL;
            }
            return THERMAL_TIER_COOL;
        }
        return THERMAL_TIER_FULL;
    }

    public static String getActiveScene() {
        String s = PrivilegedHelper.getProp(NezhaProps.PROP_ACTIVE_SCENE, SCENE_NORMAL);
        if (SCENE_GAME.equals(s) || SCENE_GAME_COOL.equals(s) || SCENE_GAME_PROTECT.equals(s)
                || SCENE_VIDEO.equals(s) || SCENE_CAMERA.equals(s)) {
            return s;
        }
        return SCENE_NORMAL;
    }

    public static synchronized void markActiveScene(Context ctx, String scene) {
        String safe = (scene == null || scene.isEmpty()) ? SCENE_NORMAL : scene;
        sLastAppliedScene = safe;
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_LAST_SCENE, safe).apply();
    }

    public static String describeScene(boolean enabled, String scene) {
        if (!enabled) return "已關閉";
        if (SCENE_GAME.equals(scene)) return "遊戲滿血";
        if (SCENE_GAME_COOL.equals(scene)) return "溫和降溫";
        if (SCENE_GAME_PROTECT.equals(scene)) return "護電池省溫";
        if (SCENE_VIDEO.equals(scene)) return "影音省電";
        if (SCENE_CAMERA.equals(scene)) return "相機保護";
        return "日常待命";
    }

    public static Set<String> getCustomPackages(Context ctx, String key) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        Set<String> saved = sp.getStringSet(key, null);
        return saved != null ? new LinkedHashSet<>(saved) : new LinkedHashSet<>();
    }

    public static void setCustomPackages(Context ctx, String key, Set<String> pkgs) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        sp.edit().putStringSet(key, new LinkedHashSet<>(pkgs)).apply();
    }

    public static boolean shouldIgnorePackage(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        if (IGNORED_SYSTEM_PKGS.contains(pkg)) return true;
        String lower = pkg.toLowerCase(java.util.Locale.US);
        if (lower.contains("inputmethod") || lower.contains("keyboard") || lower.contains("volumeui")) {
            return true;
        }
        try {
            String ime = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
            if (ime != null && ime.startsWith(pkg + "/")) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static String classifyPackage(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return SCENE_NORMAL;
        if ("com.miui.home".equals(pkg) || isDefaultLauncher(ctx, pkg)) {
            return SCENE_NORMAL;
        }
        if (getCustomPackages(ctx, KEY_CUSTOM_GAMES).contains(pkg)) {
            return SCENE_GAME;
        }
        if (getCustomPackages(ctx, KEY_CUSTOM_VIDEOS).contains(pkg)) {
            return SCENE_VIDEO;
        }
        if (DEFAULT_VIDEO_PKGS.contains(pkg)) {
            return SCENE_VIDEO;
        }
        try {
            ApplicationInfo ai = ctx.getPackageManager().getApplicationInfo(pkg, 0);
            if (ai.category == ApplicationInfo.CATEGORY_GAME) {
                return SCENE_GAME;
            }
            if (ai.category == ApplicationInfo.CATEGORY_VIDEO) {
                return SCENE_VIDEO;
            }
        } catch (Throwable ignored) {
        }
        return SCENE_NORMAL;
    }

    private static boolean isDefaultLauncher(Context ctx, String pkg) {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = ctx.getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            return ri != null && ri.activityInfo != null && pkg.equals(ri.activityInfo.packageName);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Enables or disables Smart Scene engine safely:
     * - Appends/removes NezhaSceneService in enabled_accessibility_services WITHOUT
     *   overwriting any other accessibility services.
     * - On disable, restores saved baseline settings cleanly.
     */
    public static boolean setEngineEnabled(Context ctx, boolean enable) {
        boolean propOk = PrivilegedHelper.setProp(NezhaProps.PROP_SMART_SCENE, enable ? "1" : "0");
        if (!propOk) {
            return false;
        }
        SuExecutor.Result read = SuExecutor.execRoot("settings get secure enabled_accessibility_services 2>/dev/null || echo ''");
        String current = (read.ok && read.stdout != null) ? read.stdout.trim() : "";
        if ("null".equals(current)) {
            current = "";
        }

        Set<String> services = new LinkedHashSet<>();
        if (!current.isEmpty()) {
            for (String s : current.split(":")) {
                String t = s.trim();
                if (!t.isEmpty() && !SERVICE_COMPONENT.equals(t) && !SERVICE_COMPONENT_FULL.equals(t)) {
                    services.add(t);
                }
            }
        }
        if (enable) {
            services.add(SERVICE_COMPONENT);
        }

        StringBuilder joined = new StringBuilder();
        for (String s : services) {
            if (joined.length() > 0) joined.append(':');
            joined.append(s);
        }

        String cmd;
        if (joined.length() > 0) {
            cmd = "settings put secure enabled_accessibility_services " + SuExecutor.shellQuote(joined.toString())
                    + (enable ? " && settings put secure accessibility_enabled 1" : "");
        } else {
            cmd = "settings delete secure enabled_accessibility_services 2>/dev/null || true";
        }
        SuExecutor.execRoot(cmd);

        if (!enable) {
            restoreBaselineIfSaved(ctx);
            sLastAppliedScene = SCENE_NORMAL;
            PrivilegedHelper.setProp(NezhaProps.PROP_ACTIVE_SCENE, SCENE_NORMAL);
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().putString(KEY_LAST_SCENE, SCENE_NORMAL).apply();
        } else {
            PrivilegedHelper.setProp(NezhaProps.PROP_ACTIVE_SCENE, SCENE_NORMAL);
        }
        return true;
    }

    /**
     * Builds a safe shell snippet to switch active default-route tc qdisc
     * (never touches VoLTE/VoWiFi IMS rmnet_data* interfaces).
     */
    public static String buildQdiscApplySnippet(String mode) {
        String safeMode = ("fq_codel".equals(mode) || "fq".equals(mode)) ? mode : "cake";
        String fallbackBlock;
        if ("fq_codel".equals(safeMode)) {
            fallbackBlock = "tc qdisc replace dev \"$IF\" root fq_codel 2>/dev/null || tc qdisc replace dev \"$IF\" root fq 2>/dev/null || true";
        } else if ("fq".equals(safeMode)) {
            fallbackBlock = "tc qdisc replace dev \"$IF\" root fq 2>/dev/null || tc qdisc replace dev \"$IF\" root fq_codel 2>/dev/null || true";
        } else {
            fallbackBlock = "tc qdisc replace dev \"$IF\" root cake besteffort nat 2>/dev/null || tc qdisc replace dev \"$IF\" root fq 2>/dev/null || tc qdisc replace dev \"$IF\" root fq_codel 2>/dev/null || true";
        }
        return "if [ -x " + HELPER_BIN + " ]; then\n"
                + "  " + HELPER_BIN + " qdisc " + safeMode + " >/dev/null 2>&1 || true\n"
                + "else\n"
                + "  setprop " + NezhaProps.PROP_NET_QDISC + " " + safeMode + "\n"
                + "  IF=\"$(ip route get 1.1.1.1 2>/dev/null | awk '{for(i=1;i<=NF;i++) if($i==\"dev\"){print $(i+1); exit}}')\"\n"
                + "  if [ -n \"$IF\" ] && command -v tc >/dev/null 2>&1; then " + fallbackBlock + "; fi\n"
                + "fi\n";
    }

    /**
     * Builds a safe shell snippet to apply adaptive uclamp tier (0=full, 1=cool, 2=protect/restore).
     */
    public static String buildUclampTierSnippet(int tier) {
        int safeTier = (tier == 1 || tier == 2) ? tier : 0;
        String fallback;
        if (safeTier == 0) {
            fallback = "[ -w /dev/cpuctl/top-app/cpu.uclamp.min ] && printf '10\\n' > /dev/cpuctl/top-app/cpu.uclamp.min 2>/dev/null || true; "
                    + "[ -w /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive ] && printf '1\\n' > /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive 2>/dev/null || true; "
                    + "[ -w /dev/cpuctl/foreground/cpu.uclamp.min ] && printf '5\\n' > /dev/cpuctl/foreground/cpu.uclamp.min 2>/dev/null || true; "
                    + "[ -w /dev/cpuctl/background/cpu.uclamp.max ] && printf '50\\n' > /dev/cpuctl/background/cpu.uclamp.max 2>/dev/null || true";
        } else if (safeTier == 1) {
            fallback = "[ -w /dev/cpuctl/top-app/cpu.uclamp.min ] && printf '5\\n' > /dev/cpuctl/top-app/cpu.uclamp.min 2>/dev/null || true; "
                    + "[ -w /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive ] && printf '1\\n' > /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive 2>/dev/null || true; "
                    + "[ -w /dev/cpuctl/foreground/cpu.uclamp.min ] && printf '3\\n' > /dev/cpuctl/foreground/cpu.uclamp.min 2>/dev/null || true; "
                    + "[ -w /dev/cpuctl/background/cpu.uclamp.max ] && printf '50\\n' > /dev/cpuctl/background/cpu.uclamp.max 2>/dev/null || true";
        } else {
            fallback = "[ -f " + UCLAMP_BK_DIR + "/uclamp_top_app_min ] && [ -w /dev/cpuctl/top-app/cpu.uclamp.min ] && cat " + UCLAMP_BK_DIR + "/uclamp_top_app_min > /dev/cpuctl/top-app/cpu.uclamp.min 2>/dev/null || true; "
                    + "[ -f " + UCLAMP_BK_DIR + "/uclamp_top_app_latency ] && [ -w /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive ] && cat " + UCLAMP_BK_DIR + "/uclamp_top_app_latency > /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive 2>/dev/null || true; "
                    + "[ -f " + UCLAMP_BK_DIR + "/uclamp_fg_min ] && [ -w /dev/cpuctl/foreground/cpu.uclamp.min ] && cat " + UCLAMP_BK_DIR + "/uclamp_fg_min > /dev/cpuctl/foreground/cpu.uclamp.min 2>/dev/null || true; "
                    + "[ -f " + UCLAMP_BK_DIR + "/uclamp_bg_max ] && [ -w /dev/cpuctl/background/cpu.uclamp.max ] && cat " + UCLAMP_BK_DIR + "/uclamp_bg_max > /dev/cpuctl/background/cpu.uclamp.max 2>/dev/null || true";
        }
        return "if [ -x " + HELPER_BIN + " ]; then\n"
                + "  " + HELPER_BIN + " uclamp-tier " + safeTier + " >/dev/null 2>&1 || true\n"
                + "else\n"
                + "  " + fallback + "\n"
                + "fi\n";
    }

    /**
     * Debounced, baseline-preserving scene transition executed strictly on a background thread.
     * Supports 3-tier game scaling: game (tier 0), game_cool (tier 1), game_protect (tier 2).
     */
    public static synchronized void applySceneTransition(Context ctx, String newScene) {
        if (newScene == null) return;
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String prev = sLastAppliedScene != null ? sLastAppliedScene : sp.getString(KEY_LAST_SCENE, SCENE_NORMAL);
        if (newScene.equals(prev)) {
            return;
        }

        if (SCENE_NORMAL.equals(newScene)) {
            restoreBaselineIfSaved(ctx);
            PrivilegedHelper.setProp(NezhaProps.PROP_ACTIVE_SCENE, SCENE_NORMAL);
        } else {
            if (!sp.getBoolean(KEY_BASELINE_SAVED, false)) {
                saveBaseline(ctx);
            }
            if (SCENE_GAME.equals(newScene)) {
                String cmd = "setprop " + NezhaProps.PROP_UCLAMP_SMOOTH + " 1\n"
                        + "setprop " + NezhaProps.PROP_UNLOCK_FPS_THROTTLE + " 1\n"
                        + "setprop " + NezhaProps.PROP_SPEAKER_PROFILE + " " + SpeakerAudioHelper.PROFILE_GAMING + "\n"
                        + "setprop " + NezhaProps.PROP_GAMING_NET + " 1\n"
                        + "setprop " + NezhaProps.PROP_RELAX_BG_KILL + " 1\n"
                        + buildQdiscApplySnippet("cake")
                        + buildUclampTierSnippet(THERMAL_TIER_FULL)
                        + "setprop " + NezhaProps.PROP_ACTIVE_SCENE + " " + SCENE_GAME + "\n";
                SuExecutor.execRoot(cmd);
            } else if (SCENE_GAME_COOL.equals(newScene)) {
                // Tier 1 (40°C): keep high refresh & background keep-alive, step down uclamp & switch CAKE -> fq_codel
                String cmd = "setprop " + NezhaProps.PROP_UCLAMP_SMOOTH + " 1\n"
                        + "setprop " + NezhaProps.PROP_UNLOCK_FPS_THROTTLE + " 1\n"
                        + "setprop " + NezhaProps.PROP_SPEAKER_PROFILE + " " + SpeakerAudioHelper.PROFILE_GAMING + "\n"
                        + "setprop " + NezhaProps.PROP_GAMING_NET + " 1\n"
                        + "setprop " + NezhaProps.PROP_RELAX_BG_KILL + " 1\n"
                        + buildQdiscApplySnippet("fq_codel")
                        + buildUclampTierSnippet(THERMAL_TIER_COOL)
                        + "setprop " + NezhaProps.PROP_ACTIVE_SCENE + " " + SCENE_GAME_COOL + "\n";
                SuExecutor.execRoot(cmd);
            } else if (SCENE_GAME_PROTECT.equals(newScene)) {
                // Tier 2 (42°C or battery <= 20%): battery-safe cooling mode
                String cmd = "setprop " + NezhaProps.PROP_UCLAMP_SMOOTH + " 0\n"
                        + "setprop " + NezhaProps.PROP_UNLOCK_FPS_THROTTLE + " 0\n"
                        + "setprop " + NezhaProps.PROP_SPEAKER_PROFILE + " " + SpeakerAudioHelper.PROFILE_GAMING + "\n"
                        + buildQdiscApplySnippet("fq_codel")
                        + buildUclampTierSnippet(THERMAL_TIER_PROTECT)
                        + "setprop " + NezhaProps.PROP_ACTIVE_SCENE + " " + SCENE_GAME_PROTECT + "\n";
                SuExecutor.execRoot(cmd);
            } else if (SCENE_VIDEO.equals(newScene)) {
                String baseQdisc = sp.getString(KEY_BASE_QDISC, "cake");
                String baseFps = sp.getString(KEY_BASE_FPS, "1");
                String baseRelax = sp.getString(KEY_BASE_RELAX, "1");
                String cmd = "setprop " + NezhaProps.PROP_UCLAMP_SMOOTH + " 0\n"
                        + "setprop " + NezhaProps.PROP_UNLOCK_FPS_THROTTLE + " " + SuExecutor.shellQuote(baseFps) + "\n"
                        + "setprop " + NezhaProps.PROP_RELAX_BG_KILL + " " + SuExecutor.shellQuote(baseRelax) + "\n"
                        + "setprop " + NezhaProps.PROP_SPEAKER_PROFILE + " " + SpeakerAudioHelper.PROFILE_CINEMA + "\n"
                        + (isGameScene(prev) ? buildQdiscApplySnippet(baseQdisc) + buildUclampTierSnippet(THERMAL_TIER_PROTECT) : "")
                        + "setprop " + NezhaProps.PROP_ACTIVE_SCENE + " " + SCENE_VIDEO + "\n";
                SuExecutor.execRoot(cmd);
            }
        }

        sLastAppliedScene = newScene;
        sp.edit().putString(KEY_LAST_SCENE, newScene).apply();
    }

    private static void saveBaseline(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String qdisc = PrivilegedHelper.getProp(NezhaProps.PROP_NET_QDISC, "cake");
        if (!"fq".equals(qdisc) && !"fq_codel".equals(qdisc)) {
            qdisc = "cake";
        }
        sp.edit()
                .putBoolean(KEY_BASELINE_SAVED, true)
                .putString(KEY_BASE_UCLAMP, PrivilegedHelper.getProp(NezhaProps.PROP_UCLAMP_SMOOTH, "1"))
                .putString(KEY_BASE_FPS, PrivilegedHelper.getProp(NezhaProps.PROP_UNLOCK_FPS_THROTTLE, "1"))
                .putString(KEY_BASE_SPEAKER, SpeakerAudioHelper.getSavedProfile())
                .putString(KEY_BASE_GNET, PrivilegedHelper.getProp(NezhaProps.PROP_GAMING_NET, "1"))
                .putString(KEY_BASE_RELAX, PrivilegedHelper.getProp(NezhaProps.PROP_RELAX_BG_KILL, "1"))
                .putString(KEY_BASE_QDISC, qdisc)
                .apply();
    }

    public static void restoreBaselineIfSaved(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (!sp.getBoolean(KEY_BASELINE_SAVED, false)) {
            return;
        }
        String uclamp = sp.getString(KEY_BASE_UCLAMP, "1");
        String fps = sp.getString(KEY_BASE_FPS, "1");
        String spk = sp.getString(KEY_BASE_SPEAKER, SpeakerAudioHelper.PROFILE_STOCK);
        String gnet = sp.getString(KEY_BASE_GNET, "1");
        String relax = sp.getString(KEY_BASE_RELAX, "1");
        String qdisc = sp.getString(KEY_BASE_QDISC, "cake");
        if (!SpeakerAudioHelper.isValidProfile(spk)) {
            spk = SpeakerAudioHelper.PROFILE_STOCK;
        }
        if (!"fq".equals(qdisc) && !"fq_codel".equals(qdisc)) {
            qdisc = "cake";
        }
        String cmd = "setprop " + NezhaProps.PROP_UCLAMP_SMOOTH + " " + SuExecutor.shellQuote(uclamp) + "\n"
                + "setprop " + NezhaProps.PROP_UNLOCK_FPS_THROTTLE + " " + SuExecutor.shellQuote(fps) + "\n"
                + "setprop " + NezhaProps.PROP_SPEAKER_PROFILE + " " + SuExecutor.shellQuote(spk) + "\n"
                + "setprop " + NezhaProps.PROP_GAMING_NET + " " + SuExecutor.shellQuote(gnet) + "\n"
                + "setprop " + NezhaProps.PROP_RELAX_BG_KILL + " " + SuExecutor.shellQuote(relax) + "\n"
                + buildQdiscApplySnippet(qdisc)
                + buildUclampTierSnippet("1".equals(uclamp) ? THERMAL_TIER_FULL : THERMAL_TIER_PROTECT);
        SuExecutor.execRoot(cmd);
        sp.edit().putBoolean(KEY_BASELINE_SAVED, false).apply();
    }
}
