package com.nezha.util;

import android.app.ActivityThread;
import android.content.ContentResolver;
import android.content.Context;
import android.os.SystemProperties;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 100% ROM-Native App Visibility Filter Hook Bridge for services.jar
 * ({@code com.android.server.pm.AppsFilterBase.shouldFilterApplication}).
 *
 * Placed in bootclasspath (framework.jar via nezha_hooks.dex) and references
 * ONLY public Android SDK + SystemProperties + ActivityThread APIs so it
 * can never raise NoClassDefFoundError inside system_server.
 *
 * Anti-Bootloop / Anti-Deadlock Guarantees:
 *   1. Hot-path instant bypass: if hide_apps_enable=="0" or hide_apps_ver is empty/"0",
 *      returns false immediately with ZERO Binder / SettingsProvider calls.
 *   2. ThreadLocal re-entrancy guard prevents infinite recursion if SettingsProvider
 *      itself triggers a package visibility lookup.
 *   3. Hardcoded immutable pass-through for root (0), system core (1000 / Settings /
 *      SystemUI / PermissionController / PackageInstaller / Providers / Control Center),
 *      self-queries (callingAppId == targetAppId), and null isolatedProcess callers.
 *   4. All external entry points wrapped in try-catch(Throwable) returning false on error.
 */
public final class NezhaHideUtils {

    public static final String PROP_HIDE_APPS_ENABLE = "persist.sys.nezha.hide_apps_enable";
    public static final String PROP_HIDE_APPS_VER = "persist.sys.nezha.hide_apps_ver";
    public static final String SECURE_KEY_HIDE_CONFIG = "nezha_hide_apps_config";
    public static final String MIRROR_CONFIG_PATH = "/data/system/nezha_hide_apps.json";

    public static final String NEZHA_CONTROL_PKG = "com.nezha.control";
    public static final String PLAY_STORE_PKG = "com.android.vending";

    private static final int SYSTEM_UID = 1000;
    private static final int FIRST_APPLICATION_UID = 10000;
    private static final int PER_USER_RANGE = 100000;

    public static final Set<String> LAUNCHER_PKGS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "com.miui.home",
                    "com.mi.android.globallauncher"
            ))
    );

    public static final Set<String> GMS_PKGS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "com.google.android.gms",
                    "com.google.android.gsf"
            ))
    );

    public static final Set<String> CORE_ALWAYS_ALLOW_CALLERS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "android",
                    "system_server",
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
                    NEZHA_CONTROL_PKG,
                    "com.xiaomi.finddevice",
                    "com.xiaomi.account"
            ))
    );

    public static final Set<String> CORE_PROTECTED_TARGETS;
    static {
        Set<String> protectedSet = new HashSet<>(CORE_ALWAYS_ALLOW_CALLERS);
        protectedSet.add(PLAY_STORE_PKG);
        protectedSet.addAll(LAUNCHER_PKGS);
        protectedSet.addAll(GMS_PKGS);
        protectedSet.addAll(Arrays.asList(
                "com.android.phone",
                "com.android.providers.settings",
                "com.miui.securitycenter",
                "com.xiaomi.powerkeeper",
                "com.xiaomi.xmsf"
        ));
        CORE_PROTECTED_TARGETS = Collections.unmodifiableSet(protectedSet);
    }

    public static final Set<String> EXPLICIT_FILTERABLE_SYSTEM_APPS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "com.xiaomi.mipicks",
                    "com.xiaomi.market",
                    "com.miui.securitycenter",
                    "com.miui.analytics",
                    "com.miui.msa.global",
                    "com.miui.systemAdSolution",
                    "com.miui.hybrid",
                    "com.miui.daemon"
            ))
    );

    public static final class HideConfig {
        public final Set<String> hiddenPkgs;
        public final boolean hideFromPlayStore;
        public final boolean hideFromLauncher;
        public final boolean hideFromSystemApps;
        public final boolean hideFromThirdParty;
        public final boolean hideFromGms;

        public HideConfig(
                Set<String> hiddenPkgs,
                boolean hideFromPlayStore,
                boolean hideFromLauncher,
                boolean hideFromSystemApps,
                boolean hideFromThirdParty,
                boolean hideFromGms
        ) {
            this.hiddenPkgs = hiddenPkgs != null
                    ? Collections.unmodifiableSet(new HashSet<>(hiddenPkgs))
                    : Collections.emptySet();
            this.hideFromPlayStore = hideFromPlayStore;
            this.hideFromLauncher = hideFromLauncher;
            this.hideFromSystemApps = hideFromSystemApps;
            this.hideFromThirdParty = hideFromThirdParty;
            this.hideFromGms = hideFromGms;
        }
    }

    private static volatile String sCachedVer = null;
    private static volatile HideConfig sCachedConfig = null;
    private static final ThreadLocal<Boolean> sInLoad = new ThreadLocal<>();

    private static final Object NO_METHOD_SENTINEL = new Object();
    private static final Map<String, Object> sMethodCache = new ConcurrentHashMap<>();

    private NezhaHideUtils() {
    }

    public static boolean isProtectedTarget(String packageName) {
        return packageName == null || packageName.isEmpty() || CORE_PROTECTED_TARGETS.contains(packageName);
    }

    /**
     * Primary hook entry invoked at the start of
     * {@code AppsFilterBase.shouldFilterApplication(...)}.
     *
     * @return {@code true} to force filtering (hide target from caller),
     *         {@code false} to fall through to AOSP/HyperOS original visibility check.
     */
    public static boolean shouldFilterApplication(
            int callingUid,
            Object callingSetting,
            Object targetPkgSetting,
            int userId
    ) {
        try {
            if (targetPkgSetting == null) {
                return false;
            }
            if ("0".equals(SystemProperties.get(PROP_HIDE_APPS_ENABLE, "1"))) {
                return false;
            }
            final String ver = SystemProperties.get(PROP_HIDE_APPS_VER, "");
            if (ver == null || ver.isEmpty() || "0".equals(ver)) {
                return false;
            }

            final String targetPkg = extractPackageName(targetPkgSetting);
            if (isProtectedTarget(targetPkg)) {
                return false;
            }

            final HideConfig cfg = loadConfigCached(ver);
            if (cfg == null || cfg.hiddenPkgs.isEmpty() || !cfg.hiddenPkgs.contains(targetPkg)) {
                return false;
            }

            final int targetUid = extractAppId(targetPkgSetting);
            final Set<String> callingPackages = extractCallingPackages(callingSetting);
            final boolean callingIsSystem = extractIsSystem(callingSetting);

            return evaluateFilter(callingUid, callingPackages, callingIsSystem, targetUid, targetPkg, cfg);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Pure deterministic visibility evaluation logic (directly unit-testable on JVM).
     */
    public static boolean evaluateFilter(
            int callingUid,
            Set<String> callingPackages,
            boolean callingIsSystem,
            int targetUid,
            String targetPkg,
            HideConfig cfg
    ) {
        if (isProtectedTarget(targetPkg)) {
            return false;
        }
        if (cfg == null || !cfg.hiddenPkgs.contains(targetPkg)) {
            return false;
        }

        final int callingAppId = callingUid >= 0 ? (callingUid % PER_USER_RANGE) : -1;
        final int targetAppId = targetUid >= 0 ? (targetUid % PER_USER_RANGE) : -1;

        // 3. Always allow self-queries (callingAppId == targetAppId or caller contains targetPkg)
        if (callingAppId > 0 && targetAppId > 0 && callingAppId == targetAppId) {
            return false;
        }
        final Set<String> callers = callingPackages != null ? callingPackages : Collections.emptySet();
        if (callers.contains(targetPkg)) {
            return false;
        }

        // 4. Always allow NezhaControl (so user can launch hidden apps from Hidden Space)
        if (callers.contains(NEZHA_CONTROL_PKG)) {
            return false;
        }

        // 5. Always allow root
        if (callingAppId == 0) {
            return false;
        }

        // 6. Hardened system UID 1000 pass-through
        if (callingAppId == SYSTEM_UID) {
            if (callers.isEmpty() || callers.contains("android")) {
                return false;
            }
            for (String caller : callers) {
                if (CORE_ALWAYS_ALLOW_CALLERS.contains(caller)) {
                    return false;
                }
            }
            if (callers.size() == 1) {
                String sole = callers.iterator().next();
                if (EXPLICIT_FILTERABLE_SYSTEM_APPS.contains(sole)) {
                    return cfg.hideFromSystemApps;
                }
            }
            return false;
        }

        // 7. Always allow other fixed core system daemon UIDs (< 10000)
        if (callingAppId >= 0 && callingAppId < FIRST_APPLICATION_UID) {
            return false;
        }

        // 8. isolatedProcess / null callingPackages protection (never NPE, never misfilter)
        if (callers.isEmpty()) {
            return false;
        }

        // 9. Always allow core system UI / installer / permission / media callers
        for (String caller : callers) {
            if (CORE_ALWAYS_ALLOW_CALLERS.contains(caller)) {
                return false;
            }
        }

        // 10. Play Store visibility toggle
        if (callers.contains(PLAY_STORE_PKG)) {
            return cfg.hideFromPlayStore;
        }

        // 11. Launchers visibility toggle
        for (String launcher : LAUNCHER_PKGS) {
            if (callers.contains(launcher)) {
                return cfg.hideFromLauncher;
            }
        }

        // 12. GMS / GSF visibility toggle (optional, default false)
        for (String gms : GMS_PKGS) {
            if (callers.contains(gms)) {
                return cfg.hideFromGms;
            }
        }

        // 13. Non-core system preinstalled apps / Xiaomi scanners
        if (callingIsSystem) {
            return cfg.hideFromSystemApps;
        }
        for (String caller : callers) {
            if (EXPLICIT_FILTERABLE_SYSTEM_APPS.contains(caller)) {
                return cfg.hideFromSystemApps;
            }
        }

        // 14. General third-party apps (callingAppId >= 10000)
        return cfg.hideFromThirdParty;
    }

    public static HideConfig parseConfig(String rawBase64OrJson) {
        if (rawBase64OrJson == null) {
            return null;
        }
        String trimmed = rawBase64OrJson.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String jsonText = trimmed;
        if (!trimmed.startsWith("{")) {
            try {
                byte[] decoded = Base64.getDecoder().decode(trimmed);
                jsonText = new String(decoded, StandardCharsets.UTF_8).trim();
            } catch (Throwable ignored) {
                return null;
            }
        }
        if (!jsonText.startsWith("{")) {
            return null;
        }
        try {
            JSONObject obj = new JSONObject(jsonText);
            Set<String> pkgs = new HashSet<>();
            JSONArray arr = obj.optJSONArray("hidden_pkgs");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String p = arr.optString(i, "").trim();
                    if (!p.isEmpty() && !isProtectedTarget(p)) {
                        pkgs.add(p);
                    }
                }
            }
            return new HideConfig(
                    pkgs,
                    obj.optBoolean("hide_from_play_store", true),
                    obj.optBoolean("hide_from_launcher", true),
                    obj.optBoolean("hide_from_system_apps", true),
                    obj.optBoolean("hide_from_third_party", true),
                    obj.optBoolean("hide_from_gms", false)
            );
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static HideConfig loadConfigCached(String ver) {
        if (ver.equals(sCachedVer) && sCachedConfig != null) {
            return sCachedConfig;
        }
        if (Boolean.TRUE.equals(sInLoad.get())) {
            return sCachedConfig;
        }
        sInLoad.set(Boolean.TRUE);
        try {
            String raw = null;
            ContentResolver cr = getSystemContentResolver();
            if (cr != null) {
                try {
                    raw = Settings.Secure.getString(cr, SECURE_KEY_HIDE_CONFIG);
                } catch (Throwable ignored) {
                }
            }
            if (raw == null || raw.trim().isEmpty()) {
                raw = readMirrorFile();
            }
            HideConfig parsed = parseConfig(raw);
            if (parsed != null) {
                sCachedConfig = parsed;
                sCachedVer = ver;
                return parsed;
            }
            HideConfig emptyCfg = new HideConfig(Collections.emptySet(), true, true, true, true, false);
            sCachedConfig = emptyCfg;
            sCachedVer = ver;
            return emptyCfg;
        } catch (Throwable ignored) {
            return sCachedConfig;
        } finally {
            sInLoad.remove();
        }
    }

    private static ContentResolver getSystemContentResolver() {
        try {
            Object app = ActivityThread.currentApplication();
            if (app instanceof Context) {
                ContentResolver cr = ((Context) app).getContentResolver();
                if (cr != null) return cr;
            }
        } catch (Throwable ignored) {
        }
        try {
            Method mCur = ActivityThread.class.getMethod("currentActivityThread");
            Object at = mCur.invoke(null);
            if (at != null) {
                Method mSysCtx = at.getClass().getMethod("getSystemContext");
                Object ctx = mSysCtx.invoke(at);
                if (ctx instanceof Context) {
                    return ((Context) ctx).getContentResolver();
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String readMirrorFile() {
        try {
            File f = new File(MIRROR_CONFIG_PATH);
            if (!f.isFile() || !f.canRead()) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                char[] buf = new char[2048];
                int n;
                while ((n = br.read(buf)) > 0) {
                    sb.append(buf, 0, n);
                    if (sb.length() > 512 * 1024) break;
                }
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method findCachedMethod(Class<?> cls, String name) {
        if (cls == null) return null;
        String key = cls.getName() + "#" + name;
        Object cached = sMethodCache.get(key);
        if (cached == NO_METHOD_SENTINEL) return null;
        if (cached instanceof Method) return (Method) cached;
        try {
            Method m = cls.getMethod(name);
            m.setAccessible(true);
            sMethodCache.put(key, m);
            return m;
        } catch (Throwable ignored) {
            sMethodCache.put(key, NO_METHOD_SENTINEL);
            return null;
        }
    }

    private static Object invokeNoArg(Object obj, String methodName) {
        if (obj == null) return null;
        Method m = findCachedMethod(obj.getClass(), methodName);
        if (m == null) return null;
        try {
            return m.invoke(obj);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String extractPackageName(Object pkgSetting) {
        if (pkgSetting == null) return null;
        if (pkgSetting instanceof String) return (String) pkgSetting;
        Object res = invokeNoArg(pkgSetting, "getPackageName");
        if (res instanceof String && !((String) res).isEmpty()) {
            return (String) res;
        }
        res = invokeNoArg(pkgSetting, "getName");
        if (res instanceof String && !((String) res).isEmpty()) {
            return (String) res;
        }
        return null;
    }

    private static int extractAppId(Object pkgSetting) {
        if (pkgSetting == null) return -1;
        Object res = invokeNoArg(pkgSetting, "getAppId");
        if (res instanceof Number) {
            return ((Number) res).intValue();
        }
        return -1;
    }

    private static boolean extractIsSystem(Object setting) {
        if (setting == null) return false;
        Object res = invokeNoArg(setting, "isSystem");
        if (res instanceof Boolean) {
            return (Boolean) res;
        }
        // For SharedUserSetting: check contained PackageStates (supports Iterable, Map, WatchedArraySet)
        Object pkgStates = invokeNoArg(setting, "getPackageStates");
        if (pkgStates == null) {
            pkgStates = invokeNoArg(setting, "getPackages");
        }
        List<Object> items = new ArrayList<>();
        collectContainerItems(pkgStates, items);
        for (Object item : items) {
            Object sysVal = invokeNoArg(item, "isSystem");
            if (sysVal instanceof Boolean && (Boolean) sysVal) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> extractCallingPackages(Object callingSetting) {
        if (callingSetting == null) {
            return Collections.emptySet();
        }
        if (callingSetting instanceof String) {
            String s = ((String) callingSetting).trim();
            return s.isEmpty() ? Collections.emptySet() : Collections.singleton(s);
        }
        Set<String> out = new HashSet<>();
        Object explicitPkg = invokeNoArg(callingSetting, "getPackageName");
        if (explicitPkg instanceof String && !((String) explicitPkg).isEmpty()) {
            out.add((String) explicitPkg);
            return out;
        }

        // Check SharedUserSetting.getPackageStates() or getPackages() (ArrayMap / WatchedArraySet / Iterable)
        Object pkgStates = invokeNoArg(callingSetting, "getPackageStates");
        if (pkgStates == null) {
            pkgStates = invokeNoArg(callingSetting, "getPackages");
        }
        if (pkgStates instanceof Map<?, ?>) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) pkgStates).entrySet()) {
                if (e.getKey() instanceof String && !((String) e.getKey()).isEmpty()) {
                    out.add((String) e.getKey());
                } else {
                    String pn = extractPackageName(e.getValue());
                    if (pn != null && !pn.isEmpty()) out.add(pn);
                }
            }
        } else {
            List<Object> items = new ArrayList<>();
            collectContainerItems(pkgStates != null ? pkgStates : callingSetting, items);
            for (Object item : items) {
                String pn = extractPackageName(item);
                if (pn != null && !pn.isEmpty()) {
                    out.add(pn);
                }
            }
        }

        if (out.isEmpty()) {
            String directPkg = extractPackageName(callingSetting);
            if (directPkg != null && !directPkg.contains(":")) {
                out.add(directPkg);
            }
        }
        return out;
    }

    private static void collectContainerItems(Object obj, List<Object> out) {
        if (obj == null) return;
        if (obj instanceof Iterable<?>) {
            for (Object item : (Iterable<?>) obj) {
                out.add(item);
            }
            return;
        }
        if (obj instanceof Map<?, ?>) {
            out.addAll(((Map<?, ?>) obj).values());
            return;
        }
        // WatchedArraySet / WatchedArrayMap: try untrackedStorage() first
        Object untracked = invokeNoArg(obj, "untrackedStorage");
        if (untracked != null && untracked != obj) {
            collectContainerItems(untracked, out);
            return;
        }
        // ArraySet / ArrayMap fallback via size() + valueAt(int)
        Object szObj = invokeNoArg(obj, "size");
        if (szObj instanceof Number) {
            int sz = ((Number) szObj).intValue();
            if (sz > 0) {
                try {
                    Method valueAt = obj.getClass().getMethod("valueAt", int.class);
                    valueAt.setAccessible(true);
                    for (int i = 0; i < sz; i++) {
                        out.add(valueAt.invoke(obj, i));
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
