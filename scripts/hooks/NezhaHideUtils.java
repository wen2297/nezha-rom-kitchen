package com.nezha.util;

import android.app.ActivityThread;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 100% ROM-Native App Visibility Filter Hook Bridge for services.jar
 * ({@code com.android.server.pm.AppsFilterBase.shouldFilterApplication}).
 *
 * Wave 3 Upgrade:
 *   - Supports BOTH global {@code hidden_pkgs} AND per-caller selective {@code caller_rules}
 *     ({@code callerPkg -> Set<targetPkg>}, HMA-style fine-grained hiding).
 *   - Pre-resolves immutable {@code callerAppIds} maps inside the volatile {@link Snapshot}
 *     so hot-path lookups perform ZERO I/O, ZERO Base64 decode, ZERO JSON parse, and ZERO heavy locks.
 *   - Technical boundary: Java-layer AppsFilterBase filtering masks PackageManager queries only;
 *     it cannot intercept raw Linux syscalls or direct {@code /sdcard/Android/data/} directory probing.
 */
public final class NezhaHideUtils {

    public static final String PROP_SAFE_MODE = "persist.sys.nezha.safe_mode";
    public static final String PROP_HIDE_APPS_ENABLE = "persist.sys.nezha.hide_apps_enable";
    public static final String PROP_HIDE_APPS_VER = "persist.sys.nezha.hide_apps_ver";
    public static final String SECURE_KEY_HIDE_CONFIG = "nezha_hide_apps_config";
    public static final String MIRROR_CONFIG_PATH = "/data/system/nezha_hide_apps.json";

    public static final String NEZHA_CONTROL_PKG = "com.nezha.control";
    public static final String PLAY_STORE_PKG = "com.android.vending";

    private static final int SYSTEM_UID = 1000;
    private static final int FIRST_APPLICATION_UID = 10000;
    private static final int PER_USER_RANGE = 100000;
    private static final int[] EMPTY_INT_ARRAY = new int[0];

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
        public final Map<String, Set<String>> callerRules;
        public final Set<String> allTargetedPkgs;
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
            this(hiddenPkgs, Collections.emptyMap(), hideFromPlayStore, hideFromLauncher,
                    hideFromSystemApps, hideFromThirdParty, hideFromGms);
        }

        public HideConfig(
                Set<String> hiddenPkgs,
                Map<String, Set<String>> callerRules,
                boolean hideFromPlayStore,
                boolean hideFromLauncher,
                boolean hideFromSystemApps,
                boolean hideFromThirdParty,
                boolean hideFromGms
        ) {
            this.hiddenPkgs = hiddenPkgs != null
                    ? Collections.unmodifiableSet(new HashSet<>(hiddenPkgs))
                    : Collections.emptySet();
            Map<String, Set<String>> safeRules = new HashMap<>();
            Set<String> allTargets = new HashSet<>(this.hiddenPkgs);
            if (callerRules != null) {
                for (Map.Entry<String, Set<String>> entry : callerRules.entrySet()) {
                    String caller = entry.getKey() != null ? entry.getKey().trim() : "";
                    if (caller.isEmpty() || CORE_ALWAYS_ALLOW_CALLERS.contains(caller)) {
                        continue;
                    }
                    Set<String> filteredTargets = new HashSet<>();
                    if (entry.getValue() != null) {
                        for (String tgt : entry.getValue()) {
                            String clean = tgt != null ? tgt.trim() : "";
                            if (!clean.isEmpty() && !isProtectedTarget(clean)) {
                                filteredTargets.add(clean);
                                allTargets.add(clean);
                            }
                        }
                    }
                    if (!filteredTargets.isEmpty()) {
                        safeRules.put(caller, Collections.unmodifiableSet(filteredTargets));
                    }
                }
            }
            this.callerRules = Collections.unmodifiableMap(safeRules);
            this.allTargetedPkgs = Collections.unmodifiableSet(allTargets);
            this.hideFromPlayStore = hideFromPlayStore;
            this.hideFromLauncher = hideFromLauncher;
            this.hideFromSystemApps = hideFromSystemApps;
            this.hideFromThirdParty = hideFromThirdParty;
            this.hideFromGms = hideFromGms;
        }

        public boolean hasAnyRule() {
            return !hiddenPkgs.isEmpty() || !callerRules.isEmpty();
        }
    }

    /**
     * Immutable hot-path state snapshot swapped atomically via a volatile reference.
     */
    public static final class Snapshot {
        public final String ver;
        public final boolean enabled;
        public final Set<String> hiddenPkgs;
        public final int[] hiddenAppIds;
        public final Map<String, Set<Integer>> callerTargetAppIds;
        public final boolean allAppIdsResolved;
        public final HideConfig config;

        public Snapshot(
                String ver,
                boolean enabled,
                HideConfig config,
                int[] hiddenAppIds,
                boolean allAppIdsResolved
        ) {
            this(ver, enabled, config, hiddenAppIds, Collections.emptyMap(), allAppIdsResolved);
        }

        public Snapshot(
                String ver,
                boolean enabled,
                HideConfig config,
                int[] hiddenAppIds,
                Map<String, Set<Integer>> callerTargetAppIds,
                boolean allAppIdsResolved
        ) {
            this.ver = ver != null ? ver : "";
            this.config = config;
            this.hiddenPkgs = config != null ? config.hiddenPkgs : Collections.emptySet();
            this.enabled = enabled && config != null && config.hasAnyRule();
            this.hiddenAppIds = hiddenAppIds != null ? hiddenAppIds : EMPTY_INT_ARRAY;
            this.callerTargetAppIds = callerTargetAppIds != null
                    ? Collections.unmodifiableMap(callerTargetAppIds)
                    : Collections.emptyMap();
            this.allAppIdsResolved = allAppIdsResolved;
        }
    }

    private static final HideConfig EMPTY_CONFIG = new HideConfig(
            Collections.emptySet(), Collections.emptyMap(), true, true, true, true, false
    );
    private static final Snapshot EMPTY_SNAPSHOT = new Snapshot(
            "", false, EMPTY_CONFIG, EMPTY_INT_ARRAY, Collections.emptyMap(), true
    );

    private static volatile Snapshot sSnapshot = EMPTY_SNAPSHOT;
    private static final AtomicInteger sReloadCount = new AtomicInteger(0);
    private static final ThreadLocal<Boolean> sInLoad = new ThreadLocal<>();

    private static final Object NO_METHOD_SENTINEL = new Object();
    private static final Map<String, Object> sMethodCache = new ConcurrentHashMap<>();

    private NezhaHideUtils() {
    }

    public static int getReloadCount() {
        return sReloadCount.get();
    }

    public static void resetCache() {
        sSnapshot = EMPTY_SNAPSHOT;
        sReloadCount.set(0);
    }

    public static boolean isProtectedTarget(String packageName) {
        return packageName == null || packageName.isEmpty() || CORE_PROTECTED_TARGETS.contains(packageName);
    }

    private static boolean containsInt(int[] arr, int target) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == target) {
                return true;
            }
        }
        return false;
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
            // 0. Global Safe Mode Fuse (zero extra work when safe_mode=1)
            if ("1".equals(SystemProperties.get(PROP_SAFE_MODE, "0"))) {
                return false;
            }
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

            // 1. Immutable volatile snapshot lookup (reloads ONLY when hide_apps_ver changes)
            Snapshot snap = sSnapshot;
            if (!ver.equals(snap.ver)) {
                snap = reloadSnapshot(ver);
            }
            if (!snap.enabled || snap.config == null || !snap.config.hasAnyRule()) {
                return false;
            }

            // 2. Fast integer UID/appId pass-through before any reflection on caller
            final int callingAppId = callingUid >= 0 ? (callingUid % PER_USER_RANGE) : -1;
            if (callingAppId == 0) {
                return false;
            }
            if (callingAppId > 0 && callingAppId < FIRST_APPLICATION_UID && callingAppId != SYSTEM_UID) {
                return false;
            }

            final int rawTargetUid = extractAppId(targetPkgSetting);
            final int targetAppId = rawTargetUid >= 0 ? (rawTargetUid % PER_USER_RANGE) : -1;
            if (callingAppId > 0 && targetAppId > 0 && callingAppId == targetAppId) {
                return false;
            }

            // 3. Fast integer appId membership check when all targeted UIDs resolved
            if (snap.allAppIdsResolved && snap.hiddenAppIds.length > 0 && targetAppId > 0) {
                if (!containsInt(snap.hiddenAppIds, targetAppId)) {
                    return false;
                }
            }

            // 4. Target package membership check (global OR any caller-selective rule)
            final String targetPkg = extractPackageName(targetPkgSetting);
            if (isProtectedTarget(targetPkg) || !snap.config.allTargetedPkgs.contains(targetPkg)) {
                return false;
            }

            // 5. Caller metadata & rule evaluation
            final Set<String> callingPackages = extractCallingPackages(callingSetting);
            final boolean callingIsSystem = extractIsSystem(callingSetting);
            return evaluateFilter(callingUid, callingPackages, callingIsSystem, rawTargetUid, targetPkg, snap.config);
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
        if (cfg == null || !cfg.allTargetedPkgs.contains(targetPkg)) {
            return false;
        }

        final int callingAppId = callingUid >= 0 ? (callingUid % PER_USER_RANGE) : -1;
        final int targetAppId = targetUid >= 0 ? (targetUid % PER_USER_RANGE) : -1;

        // Always allow self-queries
        if (callingAppId > 0 && targetAppId > 0 && callingAppId == targetAppId) {
            return false;
        }
        final Set<String> callers = callingPackages != null ? callingPackages : Collections.emptySet();
        if (callers.contains(targetPkg)) {
            return false;
        }

        // Always allow NezhaControl (so user can launch hidden apps from Hidden Space)
        if (callers.contains(NEZHA_CONTROL_PKG)) {
            return false;
        }

        // Always allow root
        if (callingAppId == 0) {
            return false;
        }

        // Hardened system UID 1000 pass-through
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
                    return cfg.hiddenPkgs.contains(targetPkg) && cfg.hideFromSystemApps
                            || isHiddenByCallerRule(callers, targetPkg, cfg);
                }
            }
            return false;
        }

        // Always allow other fixed core system daemon UIDs (< 10000)
        if (callingAppId >= 0 && callingAppId < FIRST_APPLICATION_UID) {
            return false;
        }

        // isolatedProcess / null callingPackages protection (never NPE, never misfilter)
        if (callers.isEmpty()) {
            return false;
        }

        // Always allow core system UI / installer / permission / media callers
        for (String caller : callers) {
            if (CORE_ALWAYS_ALLOW_CALLERS.contains(caller)) {
                return false;
            }
        }

        // Wave 3: Per-caller selective hiding rules (takes effect even if target is visible on launcher)
        if (isHiddenByCallerRule(callers, targetPkg, cfg)) {
            return true;
        }

        // If target is NOT in global hidden_pkgs, leave visible for all other callers (e.g. launcher)
        if (!cfg.hiddenPkgs.contains(targetPkg)) {
            return false;
        }

        // Global hidden_pkgs scope checks
        if (callers.contains(PLAY_STORE_PKG)) {
            return cfg.hideFromPlayStore;
        }
        for (String launcher : LAUNCHER_PKGS) {
            if (callers.contains(launcher)) {
                return cfg.hideFromLauncher;
            }
        }
        for (String gms : GMS_PKGS) {
            if (callers.contains(gms)) {
                return cfg.hideFromGms;
            }
        }
        if (callingIsSystem) {
            return cfg.hideFromSystemApps;
        }
        for (String caller : callers) {
            if (EXPLICIT_FILTERABLE_SYSTEM_APPS.contains(caller)) {
                return cfg.hideFromSystemApps;
            }
        }
        return cfg.hideFromThirdParty;
    }

    private static boolean isHiddenByCallerRule(Set<String> callers, String targetPkg, HideConfig cfg) {
        if (cfg.callerRules.isEmpty() || callers.isEmpty()) {
            return false;
        }
        for (String caller : callers) {
            Set<String> hiddenForCaller = cfg.callerRules.get(caller);
            if (hiddenForCaller != null && hiddenForCaller.contains(targetPkg)) {
                return true;
            }
        }
        return false;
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

            Map<String, Set<String>> callerRules = parseCallerRules(obj);
            return new HideConfig(
                    pkgs,
                    callerRules,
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

    private static Map<String, Set<String>> parseCallerRules(JSONObject obj) {
        Map<String, Set<String>> out = new HashMap<>();
        try {
            JSONObject mapObj = obj.optJSONObject("caller_rules");
            if (mapObj != null) {
                Iterator<String> keys = mapObj.keys();
                while (keys.hasNext()) {
                    String caller = keys.next();
                    JSONArray targets = mapObj.optJSONArray(caller);
                    if (targets == null) continue;
                    Set<String> tSet = out.computeIfAbsent(caller.trim(), k -> new HashSet<>());
                    for (int i = 0; i < targets.length(); i++) {
                        String tp = targets.optString(i, "").trim();
                        if (!tp.isEmpty() && !isProtectedTarget(tp)) {
                            tSet.add(tp);
                        }
                    }
                }
                return out;
            }
            JSONArray arrRules = obj.optJSONArray("caller_rules");
            if (arrRules != null) {
                for (int i = 0; i < arrRules.length(); i++) {
                    JSONObject item = arrRules.optJSONObject(i);
                    if (item == null) continue;
                    String caller = item.optString("caller", "").trim();
                    JSONArray targets = item.optJSONArray("targets");
                    if (caller.isEmpty() || targets == null) continue;
                    Set<String> tSet = out.computeIfAbsent(caller, k -> new HashSet<>());
                    for (int j = 0; j < targets.length(); j++) {
                        String tp = targets.optString(j, "").trim();
                        if (!tp.isEmpty() && !isProtectedTarget(tp)) {
                            tSet.add(tp);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static Snapshot reloadSnapshot(String ver) {
        Snapshot current = sSnapshot;
        if (ver.equals(current.ver)) {
            return current;
        }
        if (Boolean.TRUE.equals(sInLoad.get())) {
            return current;
        }
        sInLoad.set(Boolean.TRUE);
        try {
            sReloadCount.incrementAndGet();
            String raw = null;
            Context sysCtx = getSystemContext();
            ContentResolver cr = sysCtx != null ? sysCtx.getContentResolver() : null;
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
            if (parsed == null || !parsed.hasAnyRule()) {
                Snapshot emptySnap = new Snapshot(ver, false, EMPTY_CONFIG, EMPTY_INT_ARRAY, Collections.emptyMap(), true);
                sSnapshot = emptySnap;
                return emptySnap;
            }
            int[] resolvedAppIds = EMPTY_INT_ARRAY;
            Map<String, Set<Integer>> callerUidMap = new HashMap<>();
            boolean allResolved = false;
            if (sysCtx != null && !parsed.allTargetedPkgs.isEmpty()) {
                try {
                    PackageManager pm = sysCtx.getPackageManager();
                    if (pm != null) {
                        Map<String, Integer> pkgToAppId = new HashMap<>();
                        int[] tmp = new int[parsed.allTargetedPkgs.size()];
                        int idx = 0;
                        boolean okAll = true;
                        for (String pkg : parsed.allTargetedPkgs) {
                            try {
                                int uid = pm.getPackageUid(pkg, 0);
                                if (uid > 0) {
                                    int appId = uid % PER_USER_RANGE;
                                    tmp[idx++] = appId;
                                    pkgToAppId.put(pkg, appId);
                                } else {
                                    okAll = false;
                                }
                            } catch (Throwable ignored) {
                                okAll = false;
                            }
                        }
                        resolvedAppIds = idx == tmp.length ? tmp : Arrays.copyOf(tmp, idx);
                        allResolved = okAll && idx == parsed.allTargetedPkgs.size();

                        for (Map.Entry<String, Set<String>> e : parsed.callerRules.entrySet()) {
                            Set<Integer> uids = new HashSet<>();
                            for (String tp : e.getValue()) {
                                Integer aid = pkgToAppId.get(tp);
                                if (aid != null) uids.add(aid);
                            }
                            if (!uids.isEmpty()) {
                                callerUidMap.put(e.getKey(), Collections.unmodifiableSet(uids));
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            Snapshot next = new Snapshot(ver, parsed.hasAnyRule(), parsed, resolvedAppIds, callerUidMap, allResolved);
            sSnapshot = next;
            return next;
        } catch (Throwable ignored) {
            return current;
        } finally {
            sInLoad.remove();
        }
    }

    private static Context getSystemContext() {
        try {
            Object app = ActivityThread.currentApplication();
            if (app instanceof Context) {
                return (Context) app;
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
                    return (Context) ctx;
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
        Object untracked = invokeNoArg(obj, "untrackedStorage");
        if (untracked != null && untracked != obj) {
            collectContainerItems(untracked, out);
            return;
        }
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
