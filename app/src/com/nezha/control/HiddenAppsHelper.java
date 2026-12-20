package com.nezha.control;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Helper for ROM-Native Hidden App Space (`Settings.Secure["nezha_hide_apps_config"]` +
 * `services.jar` AppsFilterBase hook, zero LSPosed / zero background service).
 *
 * Strictly restricts hideable targets to user-downloaded third-party packages;
 * all core system/GMS/launcher/installer packages are permanently locked against hiding.
 */
public final class HiddenAppsHelper {

    public static final String SECURE_KEY_HIDE_CONFIG = "nezha_hide_apps_config";
    public static final String MIRROR_CONFIG_PATH = "/data/system/nezha_hide_apps.json";

    public static final Set<String> CORE_LOCKED_PACKAGES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "android",
                    "system_server",
                    "com.nezha.control",
                    "com.android.vending",
                    "com.miui.home",
                    "com.mi.android.globallauncher",
                    "com.google.android.gms",
                    "com.google.android.gsf",
                    "com.android.settings",
                    "com.android.systemui",
                    "com.android.permissioncontroller",
                    "com.google.android.permissioncontroller",
                    "com.android.packageinstaller",
                    "com.google.android.packageinstaller",
                    "com.miui.global.packageinstaller",
                    "com.miui.packageinstaller",
                    "com.lbe.security.miui",
                    "com.android.providers.media",
                    "com.android.providers.media.module",
                    "com.google.android.providers.media.module",
                    "com.android.documentsui",
                    "com.google.android.documentsui",
                    "com.android.keychain",
                    "com.android.shell",
                    "com.android.phone",
                    "com.android.providers.settings",
                    "com.xiaomi.finddevice",
                    "com.xiaomi.powerkeeper",
                    "com.miui.securitycenter",
                    "com.xiaomi.xmsf",
                    "com.xiaomi.account"
            ))
    );

    public static final List<String> DEFAULT_ROOT_TOOL_PKGS = Arrays.asList(
            "me.weishu.kernelsu",
            "com.termux",
            "xzr.hkf",
            "com.topjohnwu.magisk"
    );

    public static final class HideConfig {
        public final Set<String> hiddenPkgs = new LinkedHashSet<>();
        public final java.util.Map<String, Set<String>> callerRules = new java.util.LinkedHashMap<>();
        public boolean hideFromPlayStore = true;
        public boolean hideFromLauncher = true;
        public boolean hideFromSystemApps = true;
        public boolean hideFromThirdParty = true;
        public boolean hideFromGms = false;
    }

    public static final class UserAppItem {
        public final String label;
        public final String packageName;

        public UserAppItem(String label, String packageName) {
            this.label = label;
            this.packageName = packageName;
        }
    }

    private HiddenAppsHelper() {
    }

    public static boolean isProtectedTarget(String pkg) {
        return pkg == null || pkg.isEmpty() || CORE_LOCKED_PACKAGES.contains(pkg);
    }

    public static boolean isHideEnabled() {
        return !"0".equals(PrivilegedHelper.getProp(NezhaProps.PROP_HIDE_APPS_ENABLE, "1"));
    }

    public static boolean setHideEnabled(boolean enable) {
        return PrivilegedHelper.setProp(NezhaProps.PROP_HIDE_APPS_ENABLE, enable ? "1" : "0");
    }

    public static boolean isSpaceLockEnabled() {
        return PrivilegedHelper.getPropBool(NezhaProps.PROP_HIDE_SPACE_LOCK, false);
    }

    public static boolean setSpaceLockEnabled(boolean enable) {
        return PrivilegedHelper.setProp(NezhaProps.PROP_HIDE_SPACE_LOCK, enable ? "1" : "0");
    }

    public static HideConfig readConfig(Context ctx) {
        HideConfig cfg = new HideConfig();
        try {
            String raw = PrivilegedHelper.getSetting(ctx, "secure", SECURE_KEY_HIDE_CONFIG, "");
            if (raw == null || raw.trim().isEmpty()) {
                SuExecutor.Result res = SuExecutor.execRoot("cat " + MIRROR_CONFIG_PATH + " 2>/dev/null");
                if (res.ok && res.stdout != null) {
                    raw = res.stdout.trim();
                }
            }
            if (raw == null || raw.trim().isEmpty()) {
                return cfg;
            }
            String jsonText = raw.trim();
            if (!jsonText.startsWith("{")) {
                byte[] decoded = Base64.decode(jsonText, Base64.DEFAULT);
                jsonText = new String(decoded, StandardCharsets.UTF_8).trim();
            }
            if (!jsonText.startsWith("{")) {
                return cfg;
            }
            JSONObject obj = new JSONObject(jsonText);
            JSONArray arr = obj.optJSONArray("hidden_pkgs");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String p = arr.optString(i, "").trim();
                    if (!isProtectedTarget(p) && ArtOptimizerHelper.isSafePackageName(p)) {
                        cfg.hiddenPkgs.add(p);
                    }
                }
            }
            JSONObject crObj = obj.optJSONObject("caller_rules");
            if (crObj != null) {
                java.util.Iterator<String> it = crObj.keys();
                while (it.hasNext()) {
                    String caller = it.next().trim();
                    if (caller.isEmpty() || CORE_LOCKED_PACKAGES.contains(caller)) continue;
                    JSONArray targets = crObj.optJSONArray(caller);
                    if (targets == null) continue;
                    Set<String> tSet = new LinkedHashSet<>();
                    for (int i = 0; i < targets.length(); i++) {
                        String tp = targets.optString(i, "").trim();
                        if (!isProtectedTarget(tp) && ArtOptimizerHelper.isSafePackageName(tp)) {
                            tSet.add(tp);
                        }
                    }
                    if (!tSet.isEmpty()) {
                        cfg.callerRules.put(caller, tSet);
                    }
                }
            }
            cfg.hideFromPlayStore = obj.optBoolean("hide_from_play_store", true);
            cfg.hideFromLauncher = obj.optBoolean("hide_from_launcher", true);
            cfg.hideFromSystemApps = obj.optBoolean("hide_from_system_apps", true);
            cfg.hideFromThirdParty = obj.optBoolean("hide_from_third_party", true);
            cfg.hideFromGms = obj.optBoolean("hide_from_gms", false);
        } catch (Throwable ignored) {
        }
        return cfg;
    }

    public static boolean saveConfig(Context ctx, HideConfig cfg) {
        try {
            HideConfig safe = cfg != null ? cfg : new HideConfig();
            JSONObject root = new JSONObject();
            JSONArray arr = new JSONArray();
            int validCount = 0;
            for (String p : safe.hiddenPkgs) {
                if (!isProtectedTarget(p) && ArtOptimizerHelper.isSafePackageName(p)) {
                    arr.put(p);
                    validCount++;
                }
            }
            root.put("hidden_pkgs", arr);

            JSONObject crObj = new JSONObject();
            int ruleTargets = 0;
            for (java.util.Map.Entry<String, Set<String>> e : safe.callerRules.entrySet()) {
                String caller = e.getKey() != null ? e.getKey().trim() : "";
                if (caller.isEmpty() || CORE_LOCKED_PACKAGES.contains(caller) || e.getValue() == null) {
                    continue;
                }
                JSONArray tArr = new JSONArray();
                for (String tp : e.getValue()) {
                    if (!isProtectedTarget(tp) && ArtOptimizerHelper.isSafePackageName(tp)) {
                        tArr.put(tp);
                        ruleTargets++;
                    }
                }
                if (tArr.length() > 0) {
                    crObj.put(caller, tArr);
                }
            }
            root.put("caller_rules", crObj);
            root.put("hide_from_play_store", safe.hideFromPlayStore);
            root.put("hide_from_launcher", safe.hideFromLauncher);
            root.put("hide_from_system_apps", safe.hideFromSystemApps);
            root.put("hide_from_third_party", safe.hideFromThirdParty);
            root.put("hide_from_gms", safe.hideFromGms);

            String json = root.toString();
            String b64 = Base64.encodeToString(json.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            String nextVer = (validCount > 0 || ruleTargets > 0) ? String.valueOf(System.currentTimeMillis()) : "0";

            String cmd = "settings put secure " + SECURE_KEY_HIDE_CONFIG + " " + SuExecutor.shellQuote(b64) + "\n"
                    + "mkdir -p /data/system\n"
                    + "cat << 'NEZHA_HIDE_EOF' > " + MIRROR_CONFIG_PATH + "\n"
                    + json + "\n"
                    + "NEZHA_HIDE_EOF\n"
                    + "chmod 0644 " + MIRROR_CONFIG_PATH + " 2>/dev/null || true\n"
                    + "chown system:system " + MIRROR_CONFIG_PATH + " 2>/dev/null || true\n"
                    + "setprop " + NezhaProps.PROP_HIDE_APPS_VER + " " + nextVer + "\n";
            return SuExecutor.execRoot(cmd).ok;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Strictly lists ONLY user-downloaded third-party apps (never system or core apps).
     */
    public static List<UserAppItem> listThirdPartyUserApps(Context ctx) {
        List<UserAppItem> list = new ArrayList<>();
        try {
            PackageManager pm = ctx.getPackageManager();
            List<ApplicationInfo> installed = pm.getInstalledApplications(PackageManager.GET_META_DATA);
            for (ApplicationInfo ai : installed) {
                boolean isSystem = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        || (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                if (isSystem) continue;
                if (isProtectedTarget(ai.packageName)) continue;
                CharSequence cs = pm.getApplicationLabel(ai);
                String label = cs != null ? cs.toString().trim() : ai.packageName;
                list.add(new UserAppItem(label, ai.packageName));
            }
            Collections.sort(list, (a, b) -> a.label.compareToIgnoreCase(b.label));
        } catch (Throwable ignored) {
        }
        return list;
    }

    /**
     * Force-stop Play Store and Launchers so cached installed-app lists & icons refresh immediately.
     */
    public static boolean applyAndRefreshViews() {
        String cmd = "am force-stop com.android.vending 2>/dev/null || true\n"
                + "am force-stop com.miui.home 2>/dev/null || true\n"
                + "am force-stop com.mi.android.globallauncher 2>/dev/null || true\n";
        return SuExecutor.execRoot(cmd).ok;
    }

    public static boolean unhideAllAndRefresh(Context ctx) {
        HideConfig cfg = readConfig(ctx);
        cfg.hiddenPkgs.clear();
        boolean ok = saveConfig(ctx, cfg);
        applyAndRefreshViews();
        return ok;
    }
}
