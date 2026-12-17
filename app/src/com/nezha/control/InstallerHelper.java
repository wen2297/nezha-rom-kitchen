package com.nezha.control;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;

import java.util.List;

/**
 * 100% ROM-Native APK Install Security Scan Bypass & Safe Native Installer Switch
 * (zero InstallerX, zero LSPosed, zero third-party app required).
 */
public final class InstallerHelper {

    public static final String PROP_SKIP_INSTALL_SCAN = "persist.sys.nezha.skip_install_scan";
    public static final String MIUI_INSTALLER_PKG = "com.miui.global.packageinstaller";
    public static final String GOOGLE_INSTALLER_PKG = "com.google.android.packageinstaller";
    public static final String AOSP_INSTALLER_PKG = "com.android.packageinstaller";

    public static final class NativeInstallerStatus {
        public final boolean skipScanEnabled;
        public final String verifiedFallbackPkg; // null if NO safe native fallback installer is enabled
        public final boolean miuiInstallerEnabled;

        public NativeInstallerStatus(boolean skipScanEnabled, String verifiedFallbackPkg, boolean miuiInstallerEnabled) {
            this.skipScanEnabled = skipScanEnabled;
            this.verifiedFallbackPkg = verifiedFallbackPkg;
            this.miuiInstallerEnabled = miuiInstallerEnabled;
        }

        public boolean canSafelySwitchToNative() {
            return verifiedFallbackPkg != null && !verifiedFallbackPkg.isEmpty();
        }
    }

    private InstallerHelper() {
    }

    public static boolean isSkipInstallScanEnabled() {
        return !"0".equals(PrivilegedHelper.getProp(PROP_SKIP_INSTALL_SCAN, "1"));
    }

    /**
     * Apply or revert native system settings + persist.sys.nezha.skip_install_scan via su.
     * Runs once on toggle (or one-shot on boot); zero background polling.
     */
    public static boolean applySkipInstallScan(boolean enable) {
        String propVal = enable ? "1" : "0";
        String setVal = enable ? "0" : "1";
        String script =
                "setprop " + PROP_SKIP_INSTALL_SCAN + " " + propVal + "\n"
                        + "settings put global package_verifier_enable " + setVal + "\n"
                        + "settings put global verifier_verify_adb_installs " + setVal + "\n"
                        + "settings put secure miui_install_verify " + setVal + "\n"
                        + "settings put secure security_scan_before_install " + setVal + "\n";
        return PrivilegedHelper.execRoot(script).ok;
    }

    /**
     * Strictly verify whether a native Google/AOSP PackageInstaller is installed, enabled,
     * AND actually resolves ACTION_VIEW for application/vnd.android.package-archive.
     * Returns its package name if 100% verified, otherwise null.
     */
    public static String detectVerifiedNativeFallback(Context ctx) {
        if (ctx == null) return null;
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent probe = new Intent(Intent.ACTION_VIEW);
            probe.setDataAndType(Uri.parse("content://com.nezha.probe/test.apk"),
                    "application/vnd.android.package-archive");
            List<ResolveInfo> handlers = pm.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY);
            if (handlers == null) return null;

            for (String candidate : new String[]{GOOGLE_INSTALLER_PKG, AOSP_INSTALLER_PKG}) {
                for (ResolveInfo ri : handlers) {
                    if (ri.activityInfo != null
                            && candidate.equals(ri.activityInfo.packageName)
                            && ri.activityInfo.enabled) {
                        int state = pm.getApplicationEnabledSetting(candidate);
                        if (state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                                && state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER) {
                            return candidate;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static NativeInstallerStatus inspectStatus(Context ctx) {
        boolean skip = isSkipInstallScanEnabled();
        String fallback = detectVerifiedNativeFallback(ctx);
        boolean miuiEnabled = true;
        try {
            PackageManager pm = ctx.getPackageManager();
            int st = pm.getApplicationEnabledSetting(MIUI_INSTALLER_PKG);
            miuiEnabled = (st != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    && st != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER);
        } catch (Throwable ignored) {
            miuiEnabled = false;
        }
        return new NativeInstallerStatus(skip, fallback, miuiEnabled);
    }

    /**
     * Toggle between MIUI PackageInstaller and verified native Google/AOSP PackageInstaller.
     * Hard safety guard: REFUSES to disable com.miui.global.packageinstaller if no verified
     * native fallback installer exists!
     */
    public static IntegrityHelper.OpResult setUseNativeInstaller(Context ctx, boolean useNative) {
        if (!useNative) {
            boolean ok = PrivilegedHelper.execRoot("pm enable " + MIUI_INSTALLER_PKG).ok;
            return new IntegrityHelper.OpResult(ok, ok ? "已切回小米原廠安裝器" : "切回小米原廠安裝器失敗");
        }
        String fallback = detectVerifiedNativeFallback(ctx);
        if (fallback == null) {
            return new IntegrityHelper.OpResult(
                    false,
                    "安全攔截：未偵測到可解析 APK 的原生 Google/AOSP 安裝器，禁止停用小米安裝器以防無法安裝 APK！"
            );
        }
        boolean ok = PrivilegedHelper.execRoot("pm disable-user --user 0 " + MIUI_INSTALLER_PKG).ok;
        return new IntegrityHelper.OpResult(
                ok,
                ok ? ("已切換為系統原生無倒數安裝器 (" + fallback + ")，隨時可一鍵切回") : "切換失敗"
        );
    }
}
