package com.nezha.control;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

/**
 * Boot-completed receiver (exempt system broadcast on Android 14-17, zero background polling):
 *   1. Immediately releases any stale Surge MCA ("bypass all 1") / smart_night ("0")
 *      charge-stop lock left over from an abnormal shutdown or crash.
 *   2. Re-arms event-driven BatteryWatchdogService only if a charge limit (80/85/90%) is active.
 *   3. One-shot applies native APK install scan bypass settings if enabled.
 *   4. One-shot applies saved native-like animation feel if user enabled boot auto-apply.
 *   5. One-shot applies saved game cache / Page Cache / UFS read-ahead (yielding to nezha_tuner).
 *   6. One-shot checks if Build.VERSION.INCREMENTAL changed (post-upgrade) and posts a single
 *      tappable notification jumping directly to ArtOptimizerActivity.
 */
public class BatteryWatchdogReceiver extends BroadcastReceiver {

    private static final String PREF_BOOT_STATE = "nezha_boot_state";
    private static final String KEY_LAST_BUILD_INC = "last_seen_build_incremental";
    private static final String CHANNEL_POST_OTA = "nezha_post_ota_art";
    private static final int NOTIF_POST_OTA_ID = 2026;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        final Context appCtx = context.getApplicationContext();
        final PendingResult pr = goAsync();
        new Thread(() -> {
            try {
                // 0. Ensure built-in KSU boot scripts are deployed into /data/adb/ after clean flash
                BootScriptSyncHelper.ensureSyncedOncePerProcess(true);

                // 1. Always restore normal charging on boot to clear any stale bypass lock
                BatteryChargeHelper.releaseChargingVoteOnUnplug();

                // 1b. Clear any stale temporary scene-applied 120Hz lock left from abnormal shutdown
                if (PrivilegedHelper.getPropBool(NezhaProps.PROP_SCENE_ACTIVE_LOCK, false)) {
                    DisplayRefreshHelper.setRefreshMode(appCtx, false);
                    PrivilegedHelper.setProp(NezhaProps.PROP_SCENE_ACTIVE_LOCK, "0");
                }

                // 1c. Restore original screen_off_timeout if Caffeine remained active across reboot
                com.nezha.control.tiles.CaffeineTileService.restoreIfNeeded(appCtx);

                // 2. Re-arm event-driven charge limit watchdog only if user enabled a charge limit
                int lim = PrivilegedHelper.getPropInt(NezhaProps.PROP_CHARGE_LIMIT, 0);
                if (lim >= 60) {
                    BatteryChargeHelper.setChargeLimit(lim);
                    BatteryWatchdogService.syncServiceState(appCtx);
                }

                // 3. One-shot apply native APK install scan bypass settings (no resident service)
                if (InstallerHelper.isSkipInstallScanEnabled()) {
                    InstallerHelper.applySkipInstallScan(true);
                }

                // 4. One-shot apply saved native-like animation feel if user enabled boot auto-apply
                if (AnimationHelper.isBootApplyEnabled()) {
                    AnimationHelper.applySavedConfigOnBoot(appCtx);
                }

                // 5. One-shot apply game boost cache limit / Page Cache / UFS read-ahead (no resident service)
                GameBoostHelper.applySavedConfigOnBoot(appCtx);

                // 6. One-shot post-upgrade ART optimization reminder
                maybeNotifyPostUpgradeArt(appCtx);
            } finally {
                pr.finish();
            }
        }).start();
    }

    private static void maybeNotifyPostUpgradeArt(Context ctx) {
        try {
            String currentInc = Build.VERSION.INCREMENTAL != null ? Build.VERSION.INCREMENTAL.trim() : "";
            if (currentInc.isEmpty()) {
                return;
            }
            SharedPreferences sp = ctx.getSharedPreferences(PREF_BOOT_STATE, Context.MODE_PRIVATE);
            String lastInc = sp.getString(KEY_LAST_BUILD_INC, "");
            if (lastInc == null || lastInc.isEmpty()) {
                sp.edit().putString(KEY_LAST_BUILD_INC, currentInc).apply();
                return;
            }
            if (lastInc.equals(currentInc)) {
                return;
            }
            sp.edit().putString(KEY_LAST_BUILD_INC, currentInc).apply();

            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_POST_OTA,
                    "系統升級後 ART 整理提醒",
                    NotificationManager.IMPORTANCE_DEFAULT
            );
            nm.createNotificationChannel(ch);

            Intent artIntent = new Intent(ctx, ArtOptimizerActivity.class);
            artIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(
                    ctx,
                    NOTIF_POST_OTA_ID,
                    artIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
            );

            Notification notif = new Notification.Builder(ctx, CHANNEL_POST_OTA)
                    .setSmallIcon(R.drawable.ic_stat_nezha)
                    .setContentTitle("系統已升級至 " + currentInc)
                    .setContentText("點擊前往執行一次「ART 快速整理」，補回桌面與常用 App 的滿血啟動速度")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            nm.notify(NOTIF_POST_OTA_ID, notif);
        } catch (Throwable ignored) {
        }
    }
}
