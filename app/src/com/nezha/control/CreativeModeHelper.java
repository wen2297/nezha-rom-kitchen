package com.nezha.control;

import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Settings;

/**
 * Creative Shooting Mode helper for RAW / MotionCam video capture.
 * Snapshots original Do Not Disturb & screen-timeout values before enabling,
 * and cleanly restores them when disabled. Zero background polling.
 */
public final class CreativeModeHelper {

    private static final String PREF_NAME = "nezha_creative_mode";
    private static final String KEY_ACTIVE = "active";
    private static final String KEY_PREV_FILTER = "prev_dnd_filter";
    private static final String KEY_PREV_TIMEOUT = "prev_screen_timeout";

    public static final class Result {
        public final boolean ok;
        public final boolean needsDndPermission;
        public final String message;

        public Result(boolean ok, boolean needsDndPermission, String message) {
            this.ok = ok;
            this.needsDndPermission = needsDndPermission;
            this.message = message;
        }
    }

    private CreativeModeHelper() {
    }

    public static boolean isActive(Context ctx) {
        return ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).getBoolean(KEY_ACTIVE, false);
    }

    public static Result setCreativeMode(Context ctx, boolean enable) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);

        if (enable) {
            if (nm != null && !nm.isNotificationPolicyAccessGranted()) {
                return new Result(false, true, "請先授予「勿擾存取權限」，才能在拍攝模式自動抑制浮動通知。");
            }
            int prevFilter = nm != null ? nm.getCurrentInterruptionFilter() : NotificationManager.INTERRUPTION_FILTER_ALL;
            String prevTimeout = PrivilegedHelper.getSetting(ctx, "system", "screen_off_timeout", "60000");

            sp.edit()
                    .putBoolean(KEY_ACTIVE, true)
                    .putInt(KEY_PREV_FILTER, prevFilter)
                    .putString(KEY_PREV_TIMEOUT, prevTimeout)
                    .apply();

            if (nm != null) {
                try {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY);
                } catch (Throwable ignored) {
                }
            }
            SuExecutor.execBatch(java.util.Arrays.asList(
                    "settings put system screen_off_timeout 600000",
                    "setprop " + NezhaProps.PROP_CREATIVE_MODE + " 1"
            ), SuExecutor.DEFAULT_TIMEOUT_MS);
            return new Result(true, false, "已開啟創作拍攝模式：已啟用勿擾並暫延長螢幕常亮至 10 分鐘");
        } else {
            int prevFilter = sp.getInt(KEY_PREV_FILTER, NotificationManager.INTERRUPTION_FILTER_ALL);
            String prevTimeout = sp.getString(KEY_PREV_TIMEOUT, "60000");
            if (nm != null && nm.isNotificationPolicyAccessGranted()) {
                try {
                    nm.setInterruptionFilter(prevFilter);
                } catch (Throwable ignored) {
                }
            }
            SuExecutor.execBatch(java.util.Arrays.asList(
                    "settings put system screen_off_timeout " + SuExecutor.shellQuote(prevTimeout),
                    "setprop " + NezhaProps.PROP_CREATIVE_MODE + " 0"
            ), SuExecutor.DEFAULT_TIMEOUT_MS);
            sp.edit().putBoolean(KEY_ACTIVE, false).apply();
            return new Result(true, false, "已關閉創作拍攝模式並還原原本勿擾與螢幕逾時設定");
        }
    }

    public static void openDndPolicySettings(Context ctx) {
        try {
            Intent intent = new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
        } catch (Throwable ignored) {
        }
    }
}
