package com.nezha.util;

import android.app.ActivityThread;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemProperties;
import android.provider.Settings;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Event-driven, deadlock-free top-activity scene switch hook for services.jar.
 *
 * Strictly zero blocking inside AMS / ATMS locks:
 *   1. Immediate return when safe_mode==1, scene_auto_enable!=1, or config empty.
 *   2. Immediate return when newPkg==null or equals lastPkg (dedup).
 *   3. Untracked <-> untracked app switches perform ZERO IPC, ZERO Handler posts,
 *      and ZERO allocations beyond a volatile field read/write.
 *   4. Only tracked <-> anything transitions post an asynchronous debounced explicit
 *      broadcast on a dedicated background HandlerThread (completely off ATMS locks).
 */
public final class NezhaSceneHook {

    public static final String PROP_SAFE_MODE = "persist.sys.nezha.safe_mode";
    public static final String PROP_SCENE_AUTO_ENABLE = "persist.sys.nezha.scene_auto_enable";
    public static final String PROP_SCENE_RULES_VER = "persist.sys.nezha.scene_rules_ver";
    public static final String SECURE_KEY_SCENE_RULES = "nezha_scene_rules";

    public static final String ACTION_SCENE_SWITCH = "com.nezha.control.action.SCENE_SWITCH";
    public static final String TARGET_PKG = "com.nezha.control";
    public static final String TARGET_RECEIVER = "com.nezha.control.SceneSwitchReceiver";
    public static final String EXTRA_PKG = "pkg";
    public static final String EXTRA_PREV_PKG = "prev_pkg";
    public static final String EXTRA_CAMERA_YIELD = "camera_yield";
    public static final String PROP_RING_MODE = "persist.sys.nezha.ring_mode";
    public static final String PERMISSION_RECEIVER = "android.permission.WRITE_SECURE_SETTINGS";

    public static final long DEBOUNCE_MS = 250L;

    public interface Dispatcher {
        void dispatch(String newPkg, String prevPkg);
    }

    public static final class SceneSnapshot {
        public final String ver;
        public final Set<String> trackedPkgs;

        public SceneSnapshot(String ver, Set<String> trackedPkgs) {
            this.ver = ver != null ? ver : "";
            this.trackedPkgs = trackedPkgs != null
                    ? Collections.unmodifiableSet(new HashSet<>(trackedPkgs))
                    : Collections.emptySet();
        }
    }

    private static final SceneSnapshot EMPTY_SNAPSHOT = new SceneSnapshot("", Collections.emptySet());
    private static volatile SceneSnapshot sSnapshot = EMPTY_SNAPSHOT;
    private static volatile String sLastPkg = "";
    private static volatile String sLastCamPkg = "";
    private static volatile long sLastDispatchMs = 0L;
    private static volatile Handler sAsyncHandler;
    private static final AtomicInteger sDispatchCount = new AtomicInteger(0);

    private static final Dispatcher DEFAULT_DISPATCHER = NezhaSceneHook::postAsyncBroadcast;

    private NezhaSceneHook() {
    }

    public static int getDispatchCount() {
        return sDispatchCount.get();
    }

    public static void resetStateForTest() {
        sSnapshot = EMPTY_SNAPSHOT;
        sLastPkg = "";
        sLastCamPkg = "";
        sLastDispatchMs = 0L;
        sDispatchCount.set(0);
    }

    public static boolean isCameraPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return false;
        }
        return "com.android.camera".equals(pkg)
                || "com.miui.camera".equals(pkg)
                || pkg.startsWith("com.xiaomi.camera");
    }

    /**
     * Evaluate whether focus ring mapping must yield (pause on camera entry / resume on exit).
     * Pure static helper for zero-logcat camera detection and desktop JVM unit tests.
     */
    public static boolean evaluateCameraYield(
            String newPkg,
            String prevPkg,
            String ringMode,
            Dispatcher dispatcher
    ) {
        if (ringMode == null || ringMode.isEmpty() || "off".equalsIgnoreCase(ringMode.trim())) {
            return false;
        }
        boolean enterCam = isCameraPackage(newPkg);
        boolean leaveCam = isCameraPackage(prevPkg);
        if (enterCam == leaveCam) {
            return false;
        }
        if (dispatcher != null) {
            dispatcher.dispatch(newPkg != null ? newPkg : "", prevPkg != null ? prevPkg : "");
        }
        return true;
    }

    /**
     * Primary hook entry invoked from services.jar when top resumed activity changes.
     * Guaranteed never to throw or block calling system_server thread.
     */
    public static void onTopResumedPackageChanged(String newPkg) {
        try {
            if ("1".equals(SystemProperties.get(PROP_SAFE_MODE, "0"))) {
                return;
            }
            if (newPkg == null || newPkg.isEmpty()) {
                return;
            }

            // Camera yield for focus ring mapping (works even when scene_auto_enable != 1)
            final String ringMode = SystemProperties.get(PROP_RING_MODE, "off");
            final String prevCam = sLastCamPkg;
            if (!newPkg.equals(prevCam)) {
                if (!isTransientOverlayPackage(newPkg) || !isCameraPackage(prevCam)) {
                    sLastCamPkg = newPkg;
                    evaluateCameraYield(newPkg, prevCam, ringMode, DEFAULT_DISPATCHER);
                }
            }

            if (!"1".equals(SystemProperties.get(PROP_SCENE_AUTO_ENABLE, "0"))) {
                return;
            }
            final String prev = sLastPkg;
            if (newPkg.equals(prev)) {
                return;
            }

            final String ver = SystemProperties.get(PROP_SCENE_RULES_VER, "");
            if (ver == null || ver.isEmpty() || "0".equals(ver)) {
                sLastPkg = newPkg;
                return;
            }

            SceneSnapshot snap = sSnapshot;
            if (!ver.equals(snap.ver)) {
                snap = reloadSnapshot(ver);
            }
            evaluateTransition(newPkg, snap, System.currentTimeMillis(), DEFAULT_DISPATCHER);
        } catch (Throwable ignored) {
        }
    }

    private static final class PkgAccessor {
        final Class<?> owner;
        final java.lang.reflect.Field pkgField;
        final java.lang.reflect.Field infoField;
        final java.lang.reflect.Field infoPkgField;
        final java.lang.reflect.Method getPkgMethod;

        PkgAccessor(
                Class<?> owner,
                java.lang.reflect.Field pkgField,
                java.lang.reflect.Field infoField,
                java.lang.reflect.Field infoPkgField,
                java.lang.reflect.Method getPkgMethod
        ) {
            this.owner = owner;
            this.pkgField = pkgField;
            this.infoField = infoField;
            this.infoPkgField = infoPkgField;
            this.getPkgMethod = getPkgMethod;
        }
    }

    private static volatile PkgAccessor sPkgAccessor;

    private static java.lang.reflect.Field findFieldSafe(Class<?> cls, String name) {
        try {
            java.lang.reflect.Field f = cls.getField(name);
            try {
                f.setAccessible(true);
            } catch (Throwable ignored) {
            }
            return f;
        } catch (Throwable ignored) {
        }
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            try {
                java.lang.reflect.Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
                cur = cur.getSuperclass();
            }
        }
        return null;
    }

    private static java.lang.reflect.Method findNoArgMethodSafe(Class<?> cls, String name) {
        try {
            java.lang.reflect.Method m = cls.getMethod(name);
            try {
                m.setAccessible(true);
            } catch (Throwable ignored) {
            }
            return m;
        } catch (Throwable ignored) {
        }
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            try {
                java.lang.reflect.Method m = cur.getDeclaredMethod(name);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
                cur = cur.getSuperclass();
            }
        }
        return null;
    }

    /**
     * Safely resolve package name from an ActivityRecord-like object without assuming a
     * single field layout across HyperOS versions. Lookup order:
     *   1. field `packageName` (String)
     *   2. field `info` -> field `packageName` (String)
     *   3. no-arg method `getPackageName()` (String)
     */
    public static String resolvePackageName(Object activityRecord) {
        if (activityRecord == null) return null;
        try {
            final Class<?> cls = activityRecord.getClass();
            PkgAccessor acc = sPkgAccessor;
            if (acc == null || acc.owner != cls) {
                java.lang.reflect.Field pkgField = findFieldSafe(cls, "packageName");
                java.lang.reflect.Field infoField = pkgField == null ? findFieldSafe(cls, "info") : null;
                java.lang.reflect.Field infoPkgField = null;
                if (infoField != null) {
                    Class<?> infoType = infoField.getType();
                    if (infoType != null && infoType != Object.class) {
                        infoPkgField = findFieldSafe(infoType, "packageName");
                    }
                }
                java.lang.reflect.Method getPkgMethod =
                        (pkgField == null && infoField == null) ? findNoArgMethodSafe(cls, "getPackageName") : null;
                acc = new PkgAccessor(cls, pkgField, infoField, infoPkgField, getPkgMethod);
                sPkgAccessor = acc;
            }

            if (acc.pkgField != null) {
                Object val = acc.pkgField.get(activityRecord);
                if (val instanceof String && !((String) val).isEmpty()) {
                    return (String) val;
                }
            }
            if (acc.infoField != null) {
                Object info = acc.infoField.get(activityRecord);
                if (info != null) {
                    java.lang.reflect.Field ipf = acc.infoPkgField != null
                            ? acc.infoPkgField
                            : findFieldSafe(info.getClass(), "packageName");
                    if (ipf != null) {
                        Object val = ipf.get(info);
                        if (val instanceof String && !((String) val).isEmpty()) {
                            return (String) val;
                        }
                    }
                }
            }
            if (acc.getPkgMethod != null) {
                Object val = acc.getPkgMethod.invoke(activityRecord);
                if (val instanceof String && !((String) val).isEmpty()) {
                    return (String) val;
                }
            }
            // Fallback for polymorphic/unusual runtime types where cached primary field was null
            if (acc.pkgField != null) {
                java.lang.reflect.Field infoField = findFieldSafe(cls, "info");
                if (infoField != null) {
                    Object info = infoField.get(activityRecord);
                    if (info != null) {
                        java.lang.reflect.Field ipf = findFieldSafe(info.getClass(), "packageName");
                        if (ipf != null) {
                            Object val = ipf.get(info);
                            if (val instanceof String && !((String) val).isEmpty()) {
                                return (String) val;
                            }
                        }
                    }
                }
            }
            if (acc.getPkgMethod == null) {
                java.lang.reflect.Method gm = findNoArgMethodSafe(cls, "getPackageName");
                if (gm != null) {
                    Object val = gm.invoke(activityRecord);
                    if (val instanceof String && !((String) val).isEmpty()) {
                        return (String) val;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * Hook overload accepting an ActivityRecord-like object (strict null-check + cached
     * fallback resolution via packageName -> info.packageName -> getPackageName()).
     */
    public static void onTopResumedActivityChanged(Object activityRecord) {
        if (activityRecord == null) return;
        try {
            if ("1".equals(SystemProperties.get(PROP_SAFE_MODE, "0"))
                    || !"1".equals(SystemProperties.get(PROP_SCENE_AUTO_ENABLE, "0"))) {
                return;
            }
            String pkg = resolvePackageName(activityRecord);
            if (pkg != null && !pkg.isEmpty()) {
                onTopResumedPackageChanged(pkg);
            }
        } catch (Throwable ignored) {
        }
    }

    private static final Set<String> TRANSIENT_OVERLAY_PKGS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "com.android.systemui",
            "com.miui.securitycenter",
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.miui.global.packageinstaller",
            "com.google.android.inputmethod.latin",
            "com.baidu.input_mi",
            "com.sohu.inputmethod.sogou.xiaomi",
            "com.iflytek.inputmethod.miui"
    )));

    public static boolean isTransientOverlayPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return false;
        }
        return TRANSIENT_OVERLAY_PKGS.contains(pkg) || pkg.contains("inputmethod");
    }

    /**
     * Deterministic transition evaluator (unit-testable on desktop JVM).
     */
    public static boolean evaluateTransition(
            String newPkg,
            SceneSnapshot snap,
            long nowMs,
            Dispatcher dispatcher
    ) {
        if (newPkg == null || newPkg.isEmpty() || snap == null || snap.trackedPkgs.isEmpty()) {
            return false;
        }
        final String prev = sLastPkg;
        if (newPkg.equals(prev)) {
            return false;
        }
        final boolean prevTracked = !prev.isEmpty() && snap.trackedPkgs.contains(prev);
        // Pulling notification shade, permission dialog, SecurityCenter toast, or IME
        // while inside a tracked game/camera must NOT exit the scene or overwrite sLastPkg.
        if (prevTracked && isTransientOverlayPackage(newPkg)) {
            return false;
        }
        final boolean newTracked = snap.trackedPkgs.contains(newPkg);

        sLastPkg = newPkg;

        // Fast zero-IPC exit when switching between two untracked apps (e.g. Launcher <-> Chrome)
        if (!newTracked && !prevTracked) {
            return false;
        }

        // Debounce rapid duplicate transitions
        if ((nowMs - sLastDispatchMs) < DEBOUNCE_MS && !newTracked) {
            return false;
        }
        sLastDispatchMs = nowMs;
        sDispatchCount.incrementAndGet();
        if (dispatcher != null) {
            dispatcher.dispatch(newPkg, prev);
        }
        return true;
    }

    public static Set<String> parseTrackedPackages(String rawBase64OrJson) {
        if (rawBase64OrJson == null || rawBase64OrJson.trim().isEmpty()) {
            return Collections.emptySet();
        }
        String text = rawBase64OrJson.trim();
        if (!text.startsWith("{")) {
            try {
                text = new String(Base64.getDecoder().decode(text), StandardCharsets.UTF_8).trim();
            } catch (Throwable ignored) {
                return Collections.emptySet();
            }
        }
        if (!text.startsWith("{")) {
            return Collections.emptySet();
        }
        try {
            JSONObject root = new JSONObject(text);
            Set<String> out = new HashSet<>();
            Iterator<String> it = root.keys();
            while (it.hasNext()) {
                String pkg = it.next().trim();
                JSONObject rule = root.optJSONObject(pkg);
                if (pkg.isEmpty() || rule == null) continue;
                boolean any = rule.optBoolean("high120", false)
                        || rule.optBoolean("gamePerf", false)
                        || rule.optBoolean("bypassCharge", false)
                        || rule.optBoolean("creativeMode", false);
                if (any) {
                    out.add(pkg);
                }
            }
            return out;
        } catch (Throwable ignored) {
            return Collections.emptySet();
        }
    }

    private static SceneSnapshot reloadSnapshot(String ver) {
        try {
            Context ctx = getSystemContext();
            ContentResolver cr = ctx != null ? ctx.getContentResolver() : null;
            String raw = cr != null ? Settings.Secure.getString(cr, SECURE_KEY_SCENE_RULES) : null;
            SceneSnapshot next = new SceneSnapshot(ver, parseTrackedPackages(raw));
            sSnapshot = next;
            return next;
        } catch (Throwable ignored) {
            return EMPTY_SNAPSHOT;
        }
    }

    private static synchronized Handler getAsyncHandler() {
        if (sAsyncHandler == null) {
            HandlerThread ht = new HandlerThread("nezha-scene-dispatch");
            ht.start();
            sAsyncHandler = new Handler(ht.getLooper());
        }
        return sAsyncHandler;
    }

    private static void postAsyncBroadcast(final String newPkg, final String prevPkg) {
        try {
            Handler h = getAsyncHandler();
            h.post(() -> {
                try {
                    Context ctx = getSystemContext();
                    if (ctx == null) return;
                    Intent intent = new Intent(ACTION_SCENE_SWITCH);
                    intent.setClassName(TARGET_PKG, TARGET_RECEIVER);
                    intent.putExtra(EXTRA_PKG, newPkg);
                    intent.putExtra(EXTRA_PREV_PKG, prevPkg);
                    intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND | Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                    ctx.sendBroadcast(intent, PERMISSION_RECEIVER);
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static Context getSystemContext() {
        try {
            Object app = ActivityThread.currentApplication();
            if (app instanceof Context) return (Context) app;
        } catch (Throwable ignored) {
        }
        try {
            ActivityThread at = ActivityThread.currentActivityThread();
            if (at != null) return at.getSystemContext();
        } catch (Throwable ignored) {
        }
        return null;
    }
}
