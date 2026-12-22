package com.nezha.hooks;

import android.app.ActivityThread;
import android.os.SystemProperties;

/**
 * HyperOS 10-second SecurityCenter warning countdown shortener for framework.jar.
 *
 * Strictly zero inner classes, zero lambdas, zero locks, and instant safe_mode fuse.
 * Never modifies or re-signs SecurityCenter.apk. Instead shortens ONLY
 * `com.miui.securitycenter` CountDownTimer durations in [4000, 15000] ms to 100 ms
 * so `onFinish()` still fires normally with zero divide-by-zero risk.
 */
public final class NezhaUiHook {

    public static final String PROP_SAFE_MODE = "persist.sys.nezha.safe_mode";
    public static final String PROP_SKIP_COUNTDOWN = "persist.sys.nezha.skip_countdown";
    public static final String SECURITY_CENTER_PKG = "com.miui.securitycenter";

    public static final long MIN_WARNING_MS = 4000L;
    public static final long MAX_WARNING_MS = 15000L;
    public static final long SHORTENED_MS = 100L;

    private NezhaUiHook() {
    }

    public static long maybeShortenWarningCountdown(long millisInFuture) {
        try {
            if ("1".equals(SystemProperties.get(PROP_SAFE_MODE, "0"))) {
                return millisInFuture;
            }
            if ("0".equals(SystemProperties.get(PROP_SKIP_COUNTDOWN, "1"))) {
                return millisInFuture;
            }
            String pkg = ActivityThread.currentPackageName();
            if (SECURITY_CENTER_PKG.equals(pkg)
                    && millisInFuture >= MIN_WARNING_MS
                    && millisInFuture <= MAX_WARNING_MS) {
                return SHORTENED_MS;
            }
            return millisInFuture;
        } catch (Throwable ignored) {
            return millisInFuture;
        }
    }
}
