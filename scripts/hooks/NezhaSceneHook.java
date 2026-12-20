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
        sLastDispatchMs = 0L;
        sDispatchCount.set(0);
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
            if (!"1".equals(SystemProperties.get(PROP_SCENE_AUTO_ENABLE, "0"))) {
                return;
            }
            if (newPkg == null || newPkg.isEmpty()) {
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

    /**
     * Optional overload accepting an ActivityRecord-like object (reflects packageName safely).
     */
    public static void onTopResumedActivityChanged(Object activityRecord) {
        if (activityRecord == null) return;
        try {
            if ("1".equals(SystemProperties.get(PROP_SAFE_MODE, "0"))
                    || !"1".equals(SystemProperties.get(PROP_SCENE_AUTO_ENABLE, "0"))) {
                return;
            }
            java.lang.reflect.Field f = activityRecord.getClass().getField("packageName");
            Object val = f.get(activityRecord);
            if (val instanceof String) {
                onTopResumedPackageChanged((String) val);
            }
        } catch (Throwable ignored) {
        }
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
        final boolean newTracked = snap.trackedPkgs.contains(newPkg);
        final boolean prevTracked = !prev.isEmpty() && snap.trackedPkgs.contains(prev);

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
