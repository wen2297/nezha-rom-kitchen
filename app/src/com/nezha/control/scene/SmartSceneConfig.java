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
    public static final String KEY_CUSTOM_SOCIAL = "custom_social_pkgs";
    public static final String KEY_LAST_SCENE = "last_scene";
    public static final String KEY_VIDEO_ROTATE_UNLOCK = "video_rotate_unlock";
    public static final String KEY_GAME_BRIGHTNESS_LOCK = "game_brightness_lock";
    public static final String KEY_GAME_BYPASS_LINK = "game_bypass_link";
    public static final String PROP_RUNTIME_SCENE = "sys.nezha.active_scene";

    private static final String KEY_BASELINE_SAVED = "baseline_saved";
    private static final String KEY_BASE_UCLAMP = "base_uclamp_smooth";
    private static final String KEY_BASE_FPS = "base_unlock_fps_throttle";
    private static final String KEY_BASE_SPEAKER = "base_speaker_profile";
    private static final String KEY_BASE_GNET = "base_gaming_net";
    private static final String KEY_BASE_RELAX = "base_relax_bg_kill";
    private static final String KEY_BASE_QDISC = "base_net_qdisc";
    private static final String KEY_BASE_MIN_HZ = "base_min_hz";
    private static final String KEY_BASE_ROTATE = "base_accel_rotate";
    private static final String KEY_BASE_BRIGHT_MODE = "base_bright_mode";

    public static final String SCENE_NORMAL = "normal";
    public static final String SCENE_GAME = "game";
    public static final String SCENE_GAME_COOL = "game_cool";
    public static final String SCENE_GAME_PROTECT = "game_protect";
    public static final String SCENE_VIDEO = "video";
    public static final String SCENE_SOCIAL = "social";
    public static final String SCENE_CAMERA = "camera";

    // Battery-safe 3-tier thermal & battery scaling thresholds (with hysteresis)
    public static final int THERMAL_TIER_FULL = 0;
    public static final int THERMAL_TIER_COOL = 1;
    public static final int THERMAL_TIER_PROTECT = 2;
    public static final int THERMAL_TIER_VIDEO = 3;
    public static final int THERMAL_TIER_SOCIAL = 4;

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
                    "tv.twitch.android.app",
                    "com.cht.hamivideo",
                    "net.fetnet.fetvod",
                    "com.iqiyi.i18n",
                    "com.linetv.android",
                    "com.catchplay.asiaplay",
                    "com.tv.litv.mobile.android"
            ))
    );

    public static final Set<String> DEFAULT_SOCIAL_PKGS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "com.instagram.android",
                    "com.instagram.barcelona",
                    "com.facebook.katana",
                    "com.zhiliaoapp.musically",
                    "com.ss.android.ugc.trill",
                    "com.twitter.android",
                    "com.reddit.frontpage",
                    "com.sparkslab.dcardreader"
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

    private static final java.util.concurrent.ConcurrentHashMap<String, String> sClassifyCache =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile String sCachedImePkg = "";
    private static volatile long sCachedImeAtMs = 0L;
    private static volatile String sCachedLauncherPkg = "";
    private static volatile long sCachedLauncherAtMs = 0L;

    public static String getActiveScene() {
        String rt = PrivilegedHelper.getProp(PROP_RUNTIME_SCENE, "");
        String s = (rt != null && !rt.isEmpty())
                ? rt
                : PrivilegedHelper.getProp(NezhaProps.PROP_ACTIVE_SCENE, SCENE_NORMAL);
        if (SCENE_GAME.equals(s) || SCENE_GAME_COOL.equals(s) || SCENE_GAME_PROTECT.equals(s)
                || SCENE_VIDEO.equals(s) || SCENE_SOCIAL.equals(s) || SCENE_CAMERA.equals(s)) {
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
        if (SCENE_SOCIAL.equals(scene)) return "滑社群省電";
        if (SCENE_CAMERA.equals(scene)) return "相機保護";
        return "日常待命";
    }

    public static boolean isVideoRotateUnlockEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_VIDEO_ROTATE_UNLOCK, true);
    }

    public static void setVideoRotateUnlockEnabled(Context ctx, boolean enable) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_VIDEO_ROTATE_UNLOCK, enable).apply();
    }

    public static boolean isGameBrightnessLockEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_GAME_BRIGHTNESS_LOCK, true);
    }

    public static void setGameBrightnessLockEnabled(Context ctx, boolean enable) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_GAME_BRIGHTNESS_LOCK, enable).apply();
    }

    public static boolean isGameBypassLinkEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_GAME_BYPASS_LINK, false);
    }

    public static void setGameBypassLinkEnabled(Context ctx, boolean enable) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_GAME_BYPASS_LINK, enable).apply();
    }

    public static Set<String> getCustomPackages(Context ctx, String key) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        Set<String> saved = sp.getStringSet(key, null);
        return saved != null ? new LinkedHashSet<>(saved) : new LinkedHashSet<>();
    }

    public static void setCustomPackages(Context ctx, String key, Set<String> pkgs) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        sp.edit().putStringSet(key, new LinkedHashSet<>(pkgs)).apply();
        sClassifyCache.clear();
    }

    public static boolean shouldIgnorePackage(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        if (IGNORED_SYSTEM_PKGS.contains(pkg)) return true;
        String lower = pkg.toLowerCase(java.util.Locale.US);
        if (lower.contains("inputmethod") || lower.contains("keyboard") || lower.contains("volumeui")) {
            return true;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        String imePkg = sCachedImePkg;
        if (sCachedImeAtMs == 0L || (now - sCachedImeAtMs) > 30_000L) {
            try {
                String ime = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
                if (ime != null && ime.contains("/")) {
                    imePkg = ime.substring(0, ime.indexOf('/'));
                } else {
                    imePkg = "";
                }
            } catch (Throwable ignored) {
                imePkg = "";
            }
            sCachedImePkg = imePkg;
            sCachedImeAtMs = now;
        }
        return !imePkg.isEmpty() && imePkg.equals(pkg);
    }

    public static String classifyPackage(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return SCENE_NORMAL;
        if ("com.miui.home".equals(pkg) || isDefaultLauncher(ctx, pkg)) {
            return SCENE_NORMAL;
        }
        String cached = sClassifyCache.get(pkg);
        if (cached != null) {
            return cached;
        }
        String result = SCENE_NORMAL;
        if (getCustomPackages(ctx, KEY_CUSTOM_GAMES).contains(pkg)) {
            result = SCENE_GAME;
        } else if (getCustomPackages(ctx, KEY_CUSTOM_VIDEOS).contains(pkg)) {
            result = SCENE_VIDEO;
        } else if (getCustomPackages(ctx, KEY_CUSTOM_SOCIAL).contains(pkg)) {
            result = SCENE_SOCIAL;
        } else if (DEFAULT_VIDEO_PKGS.contains(pkg)) {
            result = SCENE_VIDEO;
        } else if (DEFAULT_SOCIAL_PKGS.contains(pkg)) {
            result = SCENE_SOCIAL;
        } else {
            try {
                ApplicationInfo ai = ctx.getPackageManager().getApplicationInfo(pkg, 0);
                if (ai.category == ApplicationInfo.CATEGORY_GAME) {
                    result = SCENE_GAME;
                } else if (ai.category == ApplicationInfo.CATEGORY_VIDEO) {
                    result = SCENE_VIDEO;
                }
            } catch (Throwable ignored) {
            }
        }
        sClassifyCache.put(pkg, result);
        return result;
    }

    private static boolean isDefaultLauncher(Context ctx, String pkg) {
        long now = android.os.SystemClock.elapsedRealtime();
        String cached = sCachedLauncherPkg;
        if (sCachedLauncherAtMs == 0L || (now - sCachedLauncherAtMs) > 60_000L) {
            try {
                Intent home = new Intent(Intent.ACTION_MAIN);
                home.addCategory(Intent.CATEGORY_HOME);
                ResolveInfo ri = ctx.getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
                cached = (ri != null && ri.activityInfo != null) ? ri.activityInfo.packageName : "";
            } catch (Throwable ignored) {
                cached = "";
            }
            sCachedLauncherPkg = cached;
            sCachedLauncherAtMs = now;
        }
        return !cached.isEmpty() && cached.equals(pkg);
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
            SuExecutor.execRoot("setprop " + PROP_RUNTIME_SCENE + " " + SCENE_NORMAL + " && setprop " + NezhaProps.PROP_ACTIVE_SCENE + " " + SCENE_NORMAL);
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().putString(KEY_LAST_SCENE, SCENE_NORMAL).apply();
        } else {
            SuExecutor.execRoot("setprop " + PROP_RUNTIME_SCENE + " " + SCENE_NORMAL + " && setprop " + NezhaProps.PROP_ACTIVE_SCENE + " " + SCENE_NORMAL);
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
                + "  IF=\"$(ip route get 1.1.1.1 2>/dev/null | awk '{for(i=1;i<=NF;i++) if($i==\"dev\"){print $(i+1); exit}}')\"\n"
                + "  if [ -n \"$IF\" ] && command -v tc >/dev/null 2>&1; then " + fallbackBlock + "; fi\n"
                + "fi\n";
    }

    /**
     * Builds a safe shell snippet to apply adaptive uclamp tier:
     *   0 = full game (10/1/5/50), 1 = cool game (5/1/3/50), 2 = protect/restore stock,
     *   3 = video power-save (0/0/0/30), 4 = social scroll (6/0/3/35).
     */
    public static String buildUclampTierSnippet(int tier) {
        if (tier == THERMAL_TIER_VIDEO) {
            return "[ -w /dev/cpuctl/top-app/cpu.uclamp.min ] && printf '0\\n' > /dev/cpuctl/top-app/cpu.uclamp.min 2>/dev/null || true\n"
                    + "[ -w /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive ] && printf '0\\n' > /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive 2>/dev/null || true\n"
                    + "[ -w /dev/cpuctl/foreground/cpu.uclamp.min ] && printf '0\\n' > /dev/cpuctl/foreground/cpu.uclamp.min 2>/dev/null || true\n"
                    + "[ -w /dev/cpuctl/background/cpu.uclamp.max ] && printf '30\\n' > /dev/cpuctl/background/cpu.uclamp.max 2>/dev/null || true\n";
        }
        if (tier == THERMAL_TIER_SOCIAL) {
            return "[ -w /dev/cpuctl/top-app/cpu.uclamp.min ] && printf '6\\n' > /dev/cpuctl/top-app/cpu.uclamp.min 2>/dev/null || true\n"
                    + "[ -w /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive ] && printf '0\\n' > /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive 2>/dev/null || true\n"
                    + "[ -w /dev/cpuctl/foreground/cpu.uclamp.min ] && printf '3\\n' > /dev/cpuctl/foreground/cpu.uclamp.min 2>/dev/null || true\n"
                    + "[ -w /dev/cpuctl/background/cpu.uclamp.max ] && printf '35\\n' > /dev/cpuctl/background/cpu.uclamp.max 2>/dev/null || true\n";
        }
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
     * Supports 5 scenes: normal, video, social, game (tier 0/1/2), camera (managed in service).
     * Writes volatile RAM prop sys.nezha.active_scene on every transition to reduce flash churn.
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
            SuExecutor.execRoot("setprop " + PROP_RUNTIME_SCENE + " " + SCENE_NORMAL);
        } else {
            if (!sp.getBoolean(KEY_BASELINE_SAVED, false)) {
                saveBaseline(ctx);
            }
            String baseMinHz = sp.getString(KEY_BASE_MIN_HZ, "");
            String baseRotate = sp.getString(KEY_BASE_ROTATE, "0");
            String baseBrightMode = sp.getString(KEY_BASE_BRIGHT_MODE, "1");
            String restoreHz = (!baseMinHz.isEmpty() && !"null".equals(baseMinHz))
                    ? ("settings put system min_refresh_rate " + SuExecutor.shellQuote(baseMinHz) + "\n")
                    : "";
            StringBuilder cmd = new StringBuilder();
            if (SCENE_GAME.equals(newScene)) {
                cmd.append("setprop ").append(NezhaProps.PROP_UNLOCK_FPS_THROTTLE).append(" 1\n")
                        .append("setprop ").append(NezhaProps.PROP_SPEAKER_PROFILE).append(" ").append(SpeakerAudioHelper.PROFILE_GAMING).append("\n")
                        .append("setprop ").append(NezhaProps.PROP_RELAX_BG_KILL).append(" 1\n")
                        .append(buildQdiscApplySnippet("cake"))
                        .append(buildUclampTierSnippet(THERMAL_TIER_FULL));
                if (isGameBrightnessLockEnabled(ctx)) {
                    cmd.append("settings put system screen_brightness_mode 0\n");
                }
                cmd.append("setprop ").append(PROP_RUNTIME_SCENE).append(" ").append(SCENE_GAME).append("\n");
            } else if (SCENE_GAME_COOL.equals(newScene)) {
                // Tier 1 (40°C): keep high refresh & background keep-alive, step down uclamp & switch CAKE -> fq_codel
                cmd.append("setprop ").append(NezhaProps.PROP_UNLOCK_FPS_THROTTLE).append(" 1\n")
                        .append("setprop ").append(NezhaProps.PROP_SPEAKER_PROFILE).append(" ").append(SpeakerAudioHelper.PROFILE_GAMING).append("\n")
                        .append("setprop ").append(NezhaProps.PROP_RELAX_BG_KILL).append(" 1\n")
                        .append(buildQdiscApplySnippet("fq_codel"))
                        .append(buildUclampTierSnippet(THERMAL_TIER_COOL))
                        .append("setprop ").append(PROP_RUNTIME_SCENE).append(" ").append(SCENE_GAME_COOL).append("\n");
            } else if (SCENE_GAME_PROTECT.equals(newScene)) {
                // Tier 2 (42°C or battery <= 20%): battery-safe cooling mode
                cmd.append("setprop ").append(NezhaProps.PROP_UNLOCK_FPS_THROTTLE).append(" 0\n")
                        .append("setprop ").append(NezhaProps.PROP_SPEAKER_PROFILE).append(" ").append(SpeakerAudioHelper.PROFILE_GAMING).append("\n")
                        .append(buildQdiscApplySnippet("fq_codel"))
                        .append(buildUclampTierSnippet(THERMAL_TIER_PROTECT))
                        .append("setprop ").append(PROP_RUNTIME_SCENE).append(" ").append(SCENE_GAME_PROTECT).append("\n");
            } else if (SCENE_VIDEO.equals(newScene)) {
                // Power-save video mode: pause min_refresh_rate floor so LTPO drops cleanly to 24/30/60Hz
                cmd.append("setprop ").append(NezhaProps.PROP_UNLOCK_FPS_THROTTLE).append(" 0\n")
                        .append("setprop ").append(NezhaProps.PROP_SPEAKER_PROFILE).append(" ").append(SpeakerAudioHelper.PROFILE_CINEMA).append("\n")
                        .append("settings delete system min_refresh_rate >/dev/null 2>&1 || true\n")
                        .append(buildQdiscApplySnippet("fq"))
                        .append(buildUclampTierSnippet(THERMAL_TIER_VIDEO));
                if (isVideoRotateUnlockEnabled(ctx)) {
                    cmd.append("settings put system accelerometer_rotation 1\n");
                }
                if (isGameScene(prev) && isGameBrightnessLockEnabled(ctx)) {
                    cmd.append("settings put system screen_brightness_mode ").append(SuExecutor.shellQuote(baseBrightMode)).append("\n");
                }
                cmd.append("setprop ").append(PROP_RUNTIME_SCENE).append(" ").append(SCENE_VIDEO).append("\n");
            } else if (SCENE_SOCIAL.equals(newScene)) {
                // Balanced social scrolling: light uclamp floor (6/3/35), adaptive LTPO, fq qdisc
                String baseSpk = sp.getString(KEY_BASE_SPEAKER, SpeakerAudioHelper.PROFILE_STOCK);
                String baseRelax = sp.getString(KEY_BASE_RELAX, "1");
                cmd.append("setprop ").append(NezhaProps.PROP_UNLOCK_FPS_THROTTLE).append(" 0\n")
                        .append("setprop ").append(NezhaProps.PROP_RELAX_BG_KILL).append(" ").append(SuExecutor.shellQuote(baseRelax)).append("\n")
                        .append("setprop ").append(NezhaProps.PROP_SPEAKER_PROFILE).append(" ").append(SuExecutor.shellQuote(baseSpk)).append("\n")
                        .append(restoreHz)
                        .append(buildQdiscApplySnippet("fq"))
                        .append(buildUclampTierSnippet(THERMAL_TIER_SOCIAL));
                if (SCENE_VIDEO.equals(prev) && isVideoRotateUnlockEnabled(ctx)) {
                    cmd.append("settings put system accelerometer_rotation ").append(SuExecutor.shellQuote(baseRotate)).append("\n");
                }
                if (isGameScene(prev) && isGameBrightnessLockEnabled(ctx)) {
                    cmd.append("settings put system screen_brightness_mode ").append(SuExecutor.shellQuote(baseBrightMode)).append("\n");
                }
                cmd.append("setprop ").append(PROP_RUNTIME_SCENE).append(" ").append(SCENE_SOCIAL).append("\n");
            }
            if (cmd.length() > 0) {
                SuExecutor.execRoot(cmd.toString());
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
        String minHz = PrivilegedHelper.getSetting(ctx, "system", "min_refresh_rate", "");
        String rot = PrivilegedHelper.getSetting(ctx, "system", "accelerometer_rotation", "0");
        String bMode = PrivilegedHelper.getSetting(ctx, "system", "screen_brightness_mode", "1");
        sp.edit()
                .putBoolean(KEY_BASELINE_SAVED, true)
                .putString(KEY_BASE_UCLAMP, PrivilegedHelper.getProp(NezhaProps.PROP_UCLAMP_SMOOTH, "1"))
                .putString(KEY_BASE_FPS, PrivilegedHelper.getProp(NezhaProps.PROP_UNLOCK_FPS_THROTTLE, "1"))
                .putString(KEY_BASE_SPEAKER, SpeakerAudioHelper.getSavedProfile())
                .putString(KEY_BASE_GNET, PrivilegedHelper.getProp(NezhaProps.PROP_GAMING_NET, "1"))
                .putString(KEY_BASE_RELAX, PrivilegedHelper.getProp(NezhaProps.PROP_RELAX_BG_KILL, "1"))
                .putString(KEY_BASE_QDISC, qdisc)
                .putString(KEY_BASE_MIN_HZ, minHz)
                .putString(KEY_BASE_ROTATE, "1".equals(rot) ? "1" : "0")
                .putString(KEY_BASE_BRIGHT_MODE, "0".equals(bMode) ? "0" : "1")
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
        String minHz = sp.getString(KEY_BASE_MIN_HZ, "");
        String rot = sp.getString(KEY_BASE_ROTATE, "0");
        String bMode = sp.getString(KEY_BASE_BRIGHT_MODE, "1");
        if (!SpeakerAudioHelper.isValidProfile(spk)) {
            spk = SpeakerAudioHelper.PROFILE_STOCK;
        }
        if (!"fq".equals(qdisc) && !"fq_codel".equals(qdisc)) {
            qdisc = "cake";
        }
        StringBuilder cmd = new StringBuilder();
        cmd.append("setprop ").append(NezhaProps.PROP_UCLAMP_SMOOTH).append(" ").append(SuExecutor.shellQuote(uclamp)).append("\n")
                .append("setprop ").append(NezhaProps.PROP_UNLOCK_FPS_THROTTLE).append(" ").append(SuExecutor.shellQuote(fps)).append("\n")
                .append("setprop ").append(NezhaProps.PROP_SPEAKER_PROFILE).append(" ").append(SuExecutor.shellQuote(spk)).append("\n")
                .append("setprop ").append(NezhaProps.PROP_GAMING_NET).append(" ").append(SuExecutor.shellQuote(gnet)).append("\n")
                .append("setprop ").append(NezhaProps.PROP_RELAX_BG_KILL).append(" ").append(SuExecutor.shellQuote(relax)).append("\n");
        if (isVideoRotateUnlockEnabled(ctx)) {
            cmd.append("settings put system accelerometer_rotation ").append(SuExecutor.shellQuote(rot)).append("\n");
        }
        if (isGameBrightnessLockEnabled(ctx)) {
            cmd.append("settings put system screen_brightness_mode ").append(SuExecutor.shellQuote(bMode)).append("\n");
        }
        if (!minHz.isEmpty() && !"null".equals(minHz)) {
            cmd.append("settings put system min_refresh_rate ").append(SuExecutor.shellQuote(minHz)).append("\n");
        }
        cmd.append(buildQdiscApplySnippet(qdisc))
                .append(buildUclampTierSnippet("1".equals(uclamp) ? THERMAL_TIER_FULL : THERMAL_TIER_PROTECT));
        SuExecutor.execRoot(cmd.toString());
        sp.edit().putBoolean(KEY_BASELINE_SAVED, false).apply();
    }
}
