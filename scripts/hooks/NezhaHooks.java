package com.nezha.hooks;

import android.os.SystemProperties;

/**
 * Nezha ROM Framework Hook Bridge (Lock-Free / Zero-Binder).
 *
 * <p>Reads {@code persist.sys.nezha.*} and non-persistent {@code sys.nezha.*} directly
 * via {@link android.os.SystemProperties}, which maps bionic's shared memory property area
 * with zero Binder IPC and zero locks. Safe to invoke on WindowManagerService
 * ({@code WindowManagerGlobalLock}) and PackageManagerService hot paths.
 *
 * <p>Global Safe Mode Fuse: setting {@code persist.sys.nezha.safe_mode=1} immediately
 * bypasses EVERY hook back to stock Android/HyperOS behavior with zero extra computation.
 *
 * <p>Wave 2 additions:
 * <ul>
 *   <li>{@code sys.nezha.temp_screenshot}: non-persistent temporary FLAG_SECURE bypass (resets on reboot &amp; screen off).</li>
 *   <li>{@code sys.nezha.sig_bypass_until}: non-persistent epoch-ms deadline for timed install/signature bypass (resets on reboot).</li>
 * </ul>
 */
public final class NezhaHooks {

    public static final String PROP_SAFE_MODE = "persist.sys.nezha.safe_mode";
    public static final String PROP_ALLOW_DOWNGRADE = "persist.sys.nezha.allow_downgrade";
    public static final String PROP_DISABLE_SIG_VERIFY = "persist.sys.nezha.disable_sig_verify";
    public static final String PROP_ALLOW_SIG_MISMATCH = "persist.sys.nezha.allow_sig_mismatch";
    public static final String PROP_SCREENSHOT_MODE = "persist.sys.nezha.screenshot_mode";
    public static final String PROP_TEMP_SCREENSHOT = "sys.nezha.temp_screenshot";
    public static final String PROP_SIG_BYPASS_UNTIL = "sys.nezha.sig_bypass_until";
    public static final String PROP_SS_LIST = "persist.sys.nezha.ss_list";
    public static final String PROP_SS_LIST_CNT = "persist.sys.nezha.ss_list_cnt";
    public static final String PROP_SS_LIST_PREFIX = "persist.sys.nezha.ss_list_";
    public static final String PROP_FREEFORM_UNLIMITED = "persist.sys.nezha.freeform_unlimited";
    public static final String PROP_FORCE_HIGH_BLUR = "persist.sys.nezha.force_high_blur";
    public static final String PROP_SKIP_INSTALL_SCAN = "persist.sys.nezha.skip_install_scan";
    public static final String PROP_UNLOCK_FPS_THROTTLE = "persist.sys.nezha.unlock_fps_throttle";
    public static final String PROP_RELAX_BG_KILL = "persist.sys.nezha.relax_bg_kill";
    public static final String PROP_FAST_AUTO_BRIGHTNESS = "persist.sys.nezha.fast_auto_brightness";
    public static final String PROP_AOSP_TOUCH_FEEL = "persist.sys.nezha.aosp_touch_feel";
    public static final String PROP_AOSP_DIRECT_LAUNCH = "persist.sys.nezha.aosp_direct_launch";

    public static final int SCREENSHOT_MODE_OFF = 0;
    public static final int SCREENSHOT_MODE_GLOBAL = 1;
    public static final int SCREENSHOT_MODE_WHITELIST = 2;
    public static final int SCREENSHOT_MODE_BLACKLIST = 3;

    private static final int MAX_LIST_CHUNKS = 32;

    private NezhaHooks() {
    }

    /**
     * Global Safe Mode Fuse: when {@code persist.sys.nezha.safe_mode=1}, every hook
     * immediately returns stock behavior without reading any other config or state.
     */
    public static boolean isSafeModeEnabled() {
        try {
            return "1".equals(SystemProperties.get(PROP_SAFE_MODE, "0"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Timed on-demand signature/downgrade/install-scan bypass check.
     * Non-persistent property {@code sys.nezha.sig_bypass_until} holds epoch ms and
     * automatically clears on reboot.
     */
    public static boolean isTimedSigBypassActive() {
        return isTimedSigBypassActive(System.currentTimeMillis());
    }

    public static boolean isTimedSigBypassActive(long nowEpochMs) {
        try {
            if (isSafeModeEnabled()) {
                return false;
            }
            String raw = SystemProperties.get(PROP_SIG_BYPASS_UNTIL, "");
            if (raw == null || raw.isEmpty()) {
                return false;
            }
            long untilMs = Long.parseLong(raw.trim());
            return untilMs > 0L && nowEpochMs <= untilMs;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Temporary non-persistent screenshot bypass ({@code sys.nezha.temp_screenshot=1}).
     */
    public static boolean isTempScreenshotBypass() {
        try {
            if (isSafeModeEnabled()) {
                return false;
            }
            return "1".equals(SystemProperties.get(PROP_TEMP_SCREENSHOT, "0"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Core Patch #1: Allow APK version downgrade installation.
     */
    public static boolean isAllowDowngrade() {
        try {
            if (isSafeModeEnabled()) {
                return false;
            }
            if (isTimedSigBypassActive()) {
                return true;
            }
            return "1".equals(SystemProperties.get(PROP_ALLOW_DOWNGRADE, "0"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Core Patch #2: Disable strict APK cryptographic signature verification.
     */
    public static boolean isDisableSigVerify() {
        try {
            if (isSafeModeEnabled()) {
                return false;
            }
            if (isTimedSigBypassActive()) {
                return true;
            }
            return "1".equals(SystemProperties.get(PROP_DISABLE_SIG_VERIFY, "0"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Core Patch #3: Allow installing/updating an APK signed with a different certificate.
     */
    public static boolean isAllowSigMismatch() {
        try {
            if (isSafeModeEnabled()) {
                return false;
            }
            if (isTimedSigBypassActive()) {
                return true;
            }
            return "1".equals(SystemProperties.get(PROP_ALLOW_SIG_MISMATCH, "0"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * HyperOS Enhancement: Unlock simultaneous Freeform (小窗) window count limit (2 -> 8).
     */
    public static boolean isUnlockFreeformLimit() {
        try {
            if (isSafeModeEnabled()) {
                return false;
            }
            return "1".equals(SystemProperties.get(PROP_FREEFORM_UNLIMITED, "0"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * HyperOS Enhancement: Keep high-tier real-time cross-window glass blur enabled.
     */
    public static boolean isForceHighBlur() {
        try {
            if (isSafeModeEnabled()) {
                return false;
            }
            return "1".equals(SystemProperties.get(PROP_FORCE_HIGH_BLUR, "0"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Native APK Install Security Scan Bypass (default OFF = "0"; enabled by timed grant or manual override).
     */
    public static boolean isSkipInstallScan() {
        try {
            if (isSafeModeEnabled()) {
                return false;
            }
            if (isTimedSigBypassActive()) {
                return true;
            }
            return "1".equals(SystemProperties.get(PROP_SKIP_INSTALL_SCAN, "0"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * HyperOS Refresh-Rate Unthrottle switch ({@code persist.sys.nezha.unlock_fps_throttle}, default false).
     * Lock-free / zero-Binder read; bypassed immediately when {@code safe_mode=1}.
     */
    public static boolean isUnlockFpsThrottleEnabled() {
        try {
            if (isSafeModeEnabled()) {
                return false;
            }
            String v = SystemProperties.get(PROP_UNLOCK_FPS_THROTTLE, "0");
            return "1".equals(v) || "true".equalsIgnoreCase(v);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * HyperOS SmartPower / ProcessCleaner Relax Background Kill switch
     * ({@code persist.sys.nezha.relax_bg_kill}, default false).
     * Lock-free / zero-Binder read; bypassed immediately when {@code safe_mode=1}.
     */
    public static boolean isRelaxBgKillEnabled() {
        try {
            if (isSafeModeEnabled()) {
                return false;
            }
            String v = SystemProperties.get(PROP_RELAX_BG_KILL, "0");
            return "1".equals(v) || "true".equalsIgnoreCase(v);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * HyperOS Fast Auto-Brightness Response switch
     * ({@code persist.sys.nezha.fast_auto_brightness}, default false).
     * Lock-free / zero-Binder read; bypassed immediately when {@code safe_mode=1}.
     */
    public static boolean shouldUseFastAutoBrightness() {
        try {
            if (isSafeModeEnabled()) {
                return false;
            }
            String val = SystemProperties.get(PROP_FAST_AUTO_BRIGHTNESS, "0");
            return "1".equals(val) || "true".equalsIgnoreCase(val);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Near-AOSP touch slop, scroll friction, and long-press responsiveness switch
     * ({@code persist.sys.nezha.aosp_touch_feel}, default true when unset).
     * Pure math tuning with 0% extra battery drain; bypassed immediately when {@code safe_mode=1}.
     */
    public static boolean isAospTouchFeelEnabled() {
        try {
            if (isSafeModeEnabled()) {
                return false;
            }
            String val = SystemProperties.get(PROP_AOSP_TOUCH_FEEL, "1");
            return !("0".equals(val) || "false".equalsIgnoreCase(val));
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Tightens touch drag threshold by ~18% (clamped >= 4px) for crisp Pixel/AOSP responsiveness
     * across any display density without causing accidental drag misfires on normal taps.
     */
    public static int adjustTouchSlop(int origSlop) {
        try {
            if (origSlop <= 4 || !isAospTouchFeelEnabled()) {
                return origSlop;
            }
            int scaled = (origSlop * 82) / 100;
            return scaled < 4 ? 4 : scaled;
        } catch (Throwable t) {
            return origSlop;
        }
    }

    /**
     * Bypass redundant HyperOS launch telemetry/behavior recording on hot paths
     * ({@code persist.sys.nezha.aosp_direct_launch}, default true when unset).
     * Reduces CPU & I/O overhead per Activity/Service launch; bypassed immediately when {@code safe_mode=1}.
     */
    public static boolean isAospDirectLaunchEnabled() {
        try {
            if (isSafeModeEnabled()) {
                return false;
            }
            String val = SystemProperties.get(PROP_AOSP_DIRECT_LAUNCH, "1");
            return !("0".equals(val) || "false".equalsIgnoreCase(val));
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * WindowManager FLAG_SECURE bypass hook invoked by {@code WindowState.isSecureLocked()}.
     * Respects {@code persist.sys.nezha.safe_mode} first, then non-persistent
     * {@code sys.nezha.temp_screenshot}, then {@code persist.sys.nezha.screenshot_mode}.
     *
     * @param packageName Owning package name of the window (may be null).
     * @return {@code true} if {@code FLAG_SECURE} should be suppressed (allowing screenshots/casting).
     */
    public static boolean shouldBypassSecureFlag(String packageName) {
        try {
            if (isSafeModeEnabled()) {
                return false;
            }
            if ("1".equals(SystemProperties.get(PROP_TEMP_SCREENSHOT, "0"))) {
                return true;
            }
            final int mode = SystemProperties.getInt(PROP_SCREENSHOT_MODE, SCREENSHOT_MODE_OFF);
            switch (mode) {
                case SCREENSHOT_MODE_GLOBAL:
                    return true;
                case SCREENSHOT_MODE_WHITELIST:
                    return isPackageInList(packageName);
                case SCREENSHOT_MODE_BLACKLIST:
                    return !isPackageInList(packageName);
                case SCREENSHOT_MODE_OFF:
                default:
                    return false;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Checks whether {@code packageName} is present in the chunked system property list
     * ({@code persist.sys.nezha.ss_list_0..N}) or single property ({@code persist.sys.nezha.ss_list}).
     */
    public static boolean isPackageInList(String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return false;
        }
        try {
            if (isSafeModeEnabled()) {
                return false;
            }
            final int count = SystemProperties.getInt(PROP_SS_LIST_CNT, 0);
            if (count > 0) {
                final int limit = count > MAX_LIST_CHUNKS ? MAX_LIST_CHUNKS : count;
                for (int i = 0; i < limit; i++) {
                    final String chunk = SystemProperties.get(PROP_SS_LIST_PREFIX + i, "");
                    if (containsPackageToken(chunk, packageName)) {
                        return true;
                    }
                }
                return false;
            }
            final String single = SystemProperties.get(PROP_SS_LIST, "");
            return containsPackageToken(single, packageName);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Allocation-free comma-delimited exact token match.
     */
    private static boolean containsPackageToken(String list, String pkg) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        final int listLen = list.length();
        final int pkgLen = pkg.length();
        int idx = 0;
        while (idx <= listLen - pkgLen) {
            final int found = list.indexOf(pkg, idx);
            if (found < 0) {
                return false;
            }
            final boolean startOk = (found == 0) || (list.charAt(found - 1) == ',');
            final int end = found + pkgLen;
            final boolean endOk = (end == listLen) || (list.charAt(end) == ',');
            if (startOk && endOk) {
                return true;
            }
            idx = found + 1;
        }
        return false;
    }
}
