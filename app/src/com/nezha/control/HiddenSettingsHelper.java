package com.nezha.control;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

/**
 * Android Native Hidden Settings Shortcuts (NezhaControl v2.7.0).
 * All launches safely wrapped in try-catch so missing HyperOS activities never crash.
 */
public final class HiddenSettingsHelper {

    private HiddenSettingsHelper() {
    }

    public static boolean openNotificationHistory(Context ctx) {
        return launchAction(ctx, "android.settings.NOTIFICATION_HISTORY");
    }

    public static boolean openBatteryUsage(Context ctx) {
        return launchAction(ctx, "android.intent.action.POWER_USAGE_SUMMARY");
    }

    public static boolean openDeveloperOptions(Context ctx) {
        return launchAction(ctx, "android.settings.APPLICATION_DEVELOPMENT_SETTINGS");
    }

    public static boolean openRadioInfo(Context ctx) {
        if (ctx == null) return false;
        try {
            Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.setComponent(new ComponentName("com.android.phone", "com.android.phone.settings.RadioInfo"));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
        }
        try {
            Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.setComponent(new ComponentName("com.android.settings", "com.android.settings.RadioInfo"));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
        }
        // Fallback via Root am start on a background thread
        new Thread(() -> SuExecutor.execRoot(
                "am start -n com.android.phone/.settings.RadioInfo 2>/dev/null "
                        + "|| am start -n com.android.settings/.RadioInfo 2>/dev/null"
        ), "nezha-radio-info").start();
        return true;
    }

    private static boolean launchAction(Context ctx, String action) {
        if (ctx == null || action == null || action.isEmpty()) return false;
        try {
            Intent intent = new Intent(action);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
