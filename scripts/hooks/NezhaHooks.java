package com.nezha.hooks;

import android.os.SystemProperties;

/**
 * Nezha ROM Framework Hook Bridge (Lock-Free / Zero-Binder).
 *
 * <p>Reads {@code persist.sys.nezha.*} directly via {@link android.os.SystemProperties},
 * which maps bionic's shared memory property area with zero Binder IPC and zero locks.
 * Safe to invoke on WindowManagerService ({@code WindowManagerGlobalLock}) and
 * PackageManagerService hot paths.
 *
 * <p>Global Safe Mode Fuse: setting {@code persist.sys.nezha.safe_mode=1} immediately
 * bypasses EVERY hook back to stock Android/HyperOS behavior with zero extra computation.
 */
public final class NezhaHooks {

    public static final String PROP_SAFE_MODE = "persist.sys.nezha.safe_mode";
    public static final String PROP_ALLOW_DOWNGRADE = "persist.sys.nezha.allow_downgrade";
    public static final String PROP_DISABLE_SIG_VERIFY = "persist.sys.nezha.disable_sig_verify";
    public static final String PROP_ALLOW_SIG_MISMATCH = "persist.sys.nezha.allow_sig_mismatch";
    public static final String PROP_SCREENSHOT_MODE = "persist.sys.nezha.screenshot_mode";
    public static final String PROP_SS_LIST = "persist.sys.nezha.ss_list";
    public static final String PROP_SS_LIST_CNT = "persist.sys.nezha.ss_list_cnt";
    public static final String PROP_SS_LIST_PREFIX = "persist.sys.nezha.ss_list_";
    public static final String PROP_FREEFORM_UNLIMITED = "persist.sys.nezha.freeform_unlimited";
    public static final String PROP_FORCE_HIGH_BLUR = "persist.sys.nezha.force_high_blur";
    public static final String PROP_SKIP_INSTALL_SCAN = "persist.sys.nezha.skip_install_scan";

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
     * Core Patch #1: Allow APK version downgrade installation.
     */
    public static boolean isAllowDowngrade() {
        try {
            if (isSafeModeEnabled()) {
                return false;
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
     * Native APK Install Security Scan Bypass (default ON = "1").
     */
    public static boolean isSkipInstallScan() {
        try {
            if (isSafeModeEnabled()) {
                return false;
            }
            return !"0".equals(SystemProperties.get(PROP_SKIP_INSTALL_SCAN, "1"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * WindowManager FLAG_SECURE bypass hook invoked by {@code WindowState.isSecureLocked()}.
     *
     * @param packageName Owning package name of the window (may be null).
     * @return {@code true} if {@code FLAG_SECURE} should be suppressed (allowing screenshots/casting).
     */
    public static boolean shouldBypassSecureFlag(String packageName) {
        try {
            if (isSafeModeEnabled()) {
                return false;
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
