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

    public static final String SCENE_NORMAL = "normal";
    public static final String SCENE_GAME = "game";
    public static final String SCENE_VIDEO = "video";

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

    public static String getActiveScene() {
        String s = PrivilegedHelper.getProp(NezhaProps.PROP_ACTIVE_SCENE, SCENE_NORMAL);
        if (SCENE_GAME.equals(s) || SCENE_VIDEO.equals(s)) {
            return s;
        }
        return SCENE_NORMAL;
    }

    public static String describeScene(boolean enabled, String scene) {
        if (!enabled) return "已關閉";
        if (SCENE_GAME.equals(scene)) return "遊戲中";
        if (SCENE_VIDEO.equals(scene)) return "影音中";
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
     * Debounced, baseline-preserving scene transition executed strictly on a background thread.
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
                        + "setprop " + NezhaProps.PROP_ACTIVE_SCENE + " " + SCENE_GAME + "\n";
                SuExecutor.execRoot(cmd);
            } else if (SCENE_VIDEO.equals(newScene)) {
                String cmd = "setprop " + NezhaProps.PROP_UCLAMP_SMOOTH + " 0\n"
                        + "setprop " + NezhaProps.PROP_SPEAKER_PROFILE + " " + SpeakerAudioHelper.PROFILE_CINEMA + "\n"
                        + "setprop " + NezhaProps.PROP_ACTIVE_SCENE + " " + SCENE_VIDEO + "\n";
                SuExecutor.execRoot(cmd);
            }
        }

        sLastAppliedScene = newScene;
        sp.edit().putString(KEY_LAST_SCENE, newScene).apply();
    }

    private static void saveBaseline(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        sp.edit()
                .putBoolean(KEY_BASELINE_SAVED, true)
                .putString(KEY_BASE_UCLAMP, PrivilegedHelper.getProp(NezhaProps.PROP_UCLAMP_SMOOTH, "1"))
                .putString(KEY_BASE_FPS, PrivilegedHelper.getProp(NezhaProps.PROP_UNLOCK_FPS_THROTTLE, "1"))
                .putString(KEY_BASE_SPEAKER, SpeakerAudioHelper.getSavedProfile())
                .putString(KEY_BASE_GNET, PrivilegedHelper.getProp(NezhaProps.PROP_GAMING_NET, "1"))
                .putString(KEY_BASE_RELAX, PrivilegedHelper.getProp(NezhaProps.PROP_RELAX_BG_KILL, "1"))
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
        if (!SpeakerAudioHelper.isValidProfile(spk)) {
            spk = SpeakerAudioHelper.PROFILE_STOCK;
        }
        String cmd = "setprop " + NezhaProps.PROP_UCLAMP_SMOOTH + " " + SuExecutor.shellQuote(uclamp) + "\n"
                + "setprop " + NezhaProps.PROP_UNLOCK_FPS_THROTTLE + " " + SuExecutor.shellQuote(fps) + "\n"
                + "setprop " + NezhaProps.PROP_SPEAKER_PROFILE + " " + SuExecutor.shellQuote(spk) + "\n"
                + "setprop " + NezhaProps.PROP_GAMING_NET + " " + SuExecutor.shellQuote(gnet) + "\n"
                + "setprop " + NezhaProps.PROP_RELAX_BG_KILL + " " + SuExecutor.shellQuote(relax) + "\n";
        SuExecutor.execRoot(cmd);
        sp.edit().putBoolean(KEY_BASELINE_SAVED, false).apply();
    }
}
